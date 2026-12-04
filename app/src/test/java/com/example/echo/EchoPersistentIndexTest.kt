package com.example.echo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EchoPersistentIndexTest {
    @Test fun overlappingWindowsCoverAClearPassageLateInALongRecording() = runTest {
        val spans = mutableListOf<LongRange>()
        val marker = 111L * ECHO_RATE
        val windows = EchoReferenceWindows { start, pcm ->
            spans += start until start + pcm.size
            if (marker in spans.last()) assertEquals(7.toShort(), pcm[(marker - start).toInt()])
        }
        val end = 137L * ECHO_RATE
        for (sample in 0L until end) {
            if (windows.append(if (sample == marker) 7 else 0)) windows.flush()
        }
        windows.finish()
        assertTrue(spans.count { marker in it } >= 1)
        assertEquals(0L, spans.first().first)
        assertEquals(end - 1, spans.last().last)
        assertTrue(spans.zipWithNext().all { (a, b) -> a.last - b.first + 1 == ECHO_INDEX_OVERLAP.toLong() })
    }

    @Test fun partialTracksStayHiddenAndIndexedEvidenceSurvivesReopening() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val query = LongArray(100) { posting(it, it * 4) }
        EchoIndexDatabase(context).use { index ->
            val db = index.writableDatabase
            db.execSQL("INSERT INTO recording(id, track, stamp, seen) VALUES(1,'intended','v1',1)")
            for (id in 2..115) {
                db.execSQL("INSERT INTO recording(id, track, stamp, seen, status) VALUES(?,?,?,1,1)",
                    arrayOf<Any>(id, "other-$id", "v1"))
                db.writeWindow(id.toLong(), 0L, LongArray(25) { posting(1_000 + id * 25 + it, it) },
                    FloatArray(0), LongArray(0))
            }
            db.writeWindow(1, 106L * ECHO_RATE, LongArray(query.size) { posting(it, it * 4 + 250) },
                FloatArray(0), LongArray(0))
            assertTrue(db.acousticCandidates(query).isEmpty())
            db.execSQL("UPDATE recording SET status=1 WHERE id=1")
        }
        EchoIndexDatabase(context).use { index ->
            val db = index.writableDatabase
            assertEquals(listOf(EchoIndexCandidate("intended", "v1")), db.acousticCandidates(query))
            db.execSQL("INSERT INTO recording(id, track, stamp, seen, status) VALUES(116,'second','v1',1,1)")
            db.writeWindow(116, 0L, LongArray(query.size) { posting(it, it * 4 + 80) }, FloatArray(0), LongArray(0))
            assertEquals(setOf("intended", "second"), db.acousticCandidates(query).map { it.id }.toSet())
            db.execSQL("DELETE FROM recording WHERE id IN (1,116)")
            assertTrue(db.acousticCandidates(query).isEmpty())
            assertTrue(!db.exists("SELECT 1 FROM feature WHERE recording=1"))
        }
    }

    private fun posting(hash: Int, frame: Int): Long = (hash.toLong() shl 32) or frame.toLong()
}
