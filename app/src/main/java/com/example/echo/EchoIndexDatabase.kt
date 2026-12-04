package com.example.echo

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.performance.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

private const val POSTING_LIMIT = 192
private const val MAX_ACOUSTIC_KEYS = 320
private const val MAX_MELODY_KEYS = 192

internal class EchoIndexDatabase(context: Context) : SQLiteOpenHelper(
    context, File(context.noBackupFilesDir, "echo-references.db").absolutePath, null, 1
) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE recording (
                id INTEGER PRIMARY KEY, track TEXT NOT NULL UNIQUE, stamp TEXT NOT NULL,
                seen INTEGER NOT NULL, status INTEGER NOT NULL DEFAULT 0,
                retry INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE feature (
                id INTEGER PRIMARY KEY, recording INTEGER NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
                start INTEGER NOT NULL, melody BLOB, UNIQUE(recording, start)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE acoustic (
                hash INTEGER NOT NULL, window INTEGER NOT NULL REFERENCES feature(id) ON DELETE CASCADE,
                frame INTEGER NOT NULL, PRIMARY KEY(hash, window, frame)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX acoustic_window ON acoustic(window)")
        db.execSQL("""
            CREATE TABLE melody (
                key INTEGER NOT NULL, window INTEGER NOT NULL REFERENCES feature(id) ON DELETE CASCADE,
                PRIMARY KEY(key, window)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX melody_window ON melody(window)")
        db.execSQL("CREATE TABLE scan_state (ready INTEGER NOT NULL)")
        db.execSQL("INSERT INTO scan_state VALUES (0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE acoustic")
        db.execSQL("DROP TABLE melody")
        db.execSQL("DROP TABLE feature")
        db.execSQL("DROP TABLE recording")
        db.execSQL("DROP TABLE scan_state")
        onCreate(db)
    }
}

internal inline fun SQLiteDatabase.inTransaction(block: () -> Unit) {
    beginTransactionNonExclusive()
    try {
        block()
        setTransactionSuccessful()
    } finally {
        endTransaction()
    }
}

internal fun SQLiteDatabase.exists(sql: String, vararg args: String) =
    rawQuery(sql, args).use { it.moveToFirst() }

internal fun SQLiteDatabase.writeWindow(recording: Long, start: Long, acoustic: LongArray,
    contour: FloatArray, melody: LongArray) = inTransaction {
    val feature = compileStatement("INSERT INTO feature(recording,start,melody) VALUES (?,?,?)").use { statement ->
        statement.bindLong(1, recording)
        statement.bindLong(2, start)
        if (contour.isNotEmpty()) {
            val encoded = ByteBuffer.allocate(contour.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            encoded.asFloatBuffer().put(contour)
            statement.bindBlob(3, encoded.array())
        }
        statement.executeInsert()
    }
    compileStatement("INSERT OR IGNORE INTO acoustic(hash,window,frame) VALUES (?,?,?)").use { statement ->
        statement.bindLong(2, feature)
        for (posting in acoustic) {
            statement.bindLong(1, posting ushr 32)
            statement.bindLong(3, posting and 0xffffffffL)
            statement.execute()
        }
    }
    compileStatement("INSERT OR IGNORE INTO melody(key,window) VALUES (?,?)").use { statement ->
        statement.bindLong(2, feature)
        for (posting in melody) {
            statement.bindLong(1, posting ushr 32)
            statement.execute()
        }
    }
}

internal data class EchoIndexCandidate(val id: String, val stamp: String)
private data class OffsetVote(val window: Long, val offset: Int)

/** Use the upstream landmark postings and the shared occurrence offset. No full fingerprint scan. */
internal suspend fun SQLiteDatabase.acousticCandidates(landmarks: LongArray): List<EchoIndexCandidate> {
    val byHash = landmarks.groupBy { it ushr 32 }
    if (byHash.size < 22) return emptyList()
    val stride = (byHash.size + MAX_ACOUSTIC_KEYS - 1) / MAX_ACOUSTIC_KEYS
    val votes = HashMap<OffsetVote, Int>()
    var searched = 0
    byHash.entries.forEachIndexed { index, (hash, query) ->
        if (index % stride != 0 || query.size > 6) return@forEachIndexed
        currentCoroutineContext().ensureActive()
        val offsets = HashSet<OffsetVote>()
        rawQuery("""
            SELECT a.window,a.frame FROM acoustic a JOIN feature f ON a.window=f.id
            JOIN recording r ON f.recording=r.id WHERE a.hash=? AND r.status=1 LIMIT ${POSTING_LIMIT + 1}
        """.trimIndent(), arrayOf(hash.toString())).use { cursor ->
            if (cursor.count > POSTING_LIMIT) return@use
            searched++
            while (cursor.moveToNext()) {
                for (landmark in query) {
                    val delta = cursor.getInt(1) - landmark.toInt()
                    // Adjacent bins tolerate a hop of jitter, and each distinct hash votes once per bin.
                    for (shift in -1..1) {
                        offsets += OffsetVote(cursor.getLong(0), (delta + shift) / 3)
                    }
                }
            }
        }
        offsets.forEach { votes.merge(it, 1, Int::plus) }
    }
    val minimum = maxOf(16, (searched * .17f).roundToInt())
    val best = votes.values.maxOrNull()?.takeIf { it >= minimum } ?: return emptyList()
    return votes.entries.asSequence().filter { it.value >= maxOf(minimum, (best * .79f).roundToInt()) }
        .sortedByDescending { it.value }.map { it.key.window }.distinct().take(32)
        .mapNotNull(::windowOwner).distinctBy { it.id }.take(4).toList()
}

internal suspend fun SQLiteDatabase.melodyCandidates(query: FloatArray): List<EchoIndexCandidate> {
    val keys = withContext(AppDispatchers.CpuBounded) { EchoNative.melodyKeys(query, true) ?: LongArray(0) }
    val bestKeys = HashMap<Long, Float>()
    keys.forEach { bestKeys.merge(it ushr 32, Float.fromBits(it.toInt()), ::maxOf) }
    val votes = HashMap<Long, Float>()
    for ((key, weight) in bestKeys.entries.sortedByDescending { it.value }.take(MAX_MELODY_KEYS)) {
        currentCoroutineContext().ensureActive()
        rawQuery("""
            SELECT m.window FROM melody m JOIN feature f ON m.window=f.id
            JOIN recording r ON f.recording=r.id WHERE m.key=? AND r.status=1 LIMIT ${POSTING_LIMIT + 1}
        """.trimIndent(), arrayOf(key.toString())).use { cursor ->
            if (cursor.count > POSTING_LIMIT) return@use
            while (cursor.moveToNext()) votes.merge(cursor.getLong(0), weight, Float::plus)
        }
    }
    val ranked = ArrayList<Pair<EchoIndexCandidate, Float>>()
    for ((id, _) in votes.entries.filter { it.value >= 2f }.sortedByDescending { it.value }.take(20)) {
        currentCoroutineContext().ensureActive()
        val payload = rawQuery("SELECT melody FROM feature WHERE id=?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getBlob(0) else null
        } ?: continue
        val contour = FloatArray(payload.size / 4)
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(contour)
        val cost = withContext(AppDispatchers.CpuBounded) { EchoNative.melodyError(query, contour) }
        if (cost <= .28f) windowOwner(id)?.let { ranked += it to cost }
    }
    val lowest = ranked.minOfOrNull { it.second } ?: return emptyList()
    return ranked.sortedBy { it.second }.takeWhile { it.second <= lowest + .07f }
        .map { it.first }.distinctBy { it.id }.take(4)
}

private fun SQLiteDatabase.windowOwner(window: Long): EchoIndexCandidate? = rawQuery(
    "SELECT r.track,r.stamp FROM recording r JOIN feature f ON r.id=f.recording WHERE f.id=? AND r.status=1",
    arrayOf(window.toString())
).use { if (it.moveToFirst()) EchoIndexCandidate(it.getString(0), it.getString(1)) else null }
