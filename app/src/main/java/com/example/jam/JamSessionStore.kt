package com.example.jam

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.performance.AppDispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Encrypted, Keystore-backed storage for Jam membership tokens and room session recovery.
 * Never stores secrets, backend keys, provider cookies, or audio URLs.
 */
internal class JamSessionStore(context: Context) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    @Volatile
    private var prefs: SharedPreferences? = null

    private suspend fun getPrefs(): SharedPreferences = withContext(AppDispatchers.Io) {
        prefs ?: mutex.withLock {
            prefs ?: run {
                val master = MasterKey.Builder(appContext)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    appContext,
                    PREFS_NAME,
                    master,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { prefs = it }
            }
        }
    }

    suspend fun getOrCreateDeviceId(): String = withContext(AppDispatchers.Io) {
        val store = getPrefs()
        val existing = store.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank() && existing.length in 4..64) return@withContext existing
        val generated = "wt_${UUID.randomUUID().toString().replace("-", "").take(24)}"
        store.edit().putString(KEY_DEVICE_ID, generated).apply()
        generated
    }

    suspend fun loadLastDisplayName(): String = withContext(AppDispatchers.Io) {
        getPrefs().getString(KEY_DISPLAY_NAME, "").orEmpty()
    }

    suspend fun saveLastDisplayName(name: String) = withContext(AppDispatchers.Io) {
        val sanitized = JamTrackMapper.sanitizeDisplayName(name)
        if (sanitized.isNotEmpty()) {
            getPrefs().edit().putString(KEY_DISPLAY_NAME, sanitized).apply()
        }
    }

    suspend fun saveSession(session: JamSessionCredentials) = withContext(AppDispatchers.Io) {
        getPrefs().edit()
            .putString(KEY_ROOM_CODE, session.roomCode)
            .putString(KEY_PARTICIPANT_ID, session.participantId)
            .putString(KEY_DISPLAY_NAME, session.displayName)
            .putString(KEY_ROLE, session.role.wireValue)
            .putString(KEY_TOKEN, session.token)
            .putLong(KEY_TOKEN_EXPIRES_AT, session.tokenExpiresAt)
            .putString(KEY_DEVICE_ID, session.deviceId)
            .putString(KEY_INVITE_ID, session.inviteId)
            .putInt(KEY_LAST_SEQ, session.lastSeq)
            .apply()
    }

    suspend fun updateToken(token: String, tokenExpiresAt: Long, role: JamRole) = withContext(AppDispatchers.Io) {
        val store = getPrefs()
        if (store.getString(KEY_ROOM_CODE, null).isNullOrBlank()) return@withContext
        store.edit()
            .putString(KEY_TOKEN, token)
            .putLong(KEY_TOKEN_EXPIRES_AT, tokenExpiresAt)
            .putString(KEY_ROLE, role.wireValue)
            .apply()
    }

    suspend fun updateLastSeq(lastSeq: Int) = withContext(AppDispatchers.Io) {
        val store = getPrefs()
        val current = store.getInt(KEY_LAST_SEQ, 0)
        if (lastSeq > current) {
            store.edit().putInt(KEY_LAST_SEQ, lastSeq).apply()
        }
    }

    suspend fun loadSession(): JamSessionCredentials? = withContext(AppDispatchers.Io) {
        val store = getPrefs()
        val roomCode = store.getString(KEY_ROOM_CODE, null)?.takeIf { it.isNotBlank() } ?: return@withContext null
        val participantId = store.getString(KEY_PARTICIPANT_ID, null)?.takeIf { it.isNotBlank() } ?: return@withContext null
        val token = store.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return@withContext null
        val deviceId = store.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() } ?: getOrCreateDeviceId()
        JamSessionCredentials(
            roomCode = roomCode,
            participantId = participantId,
            displayName = store.getString(KEY_DISPLAY_NAME, "Listener").orEmpty().ifBlank { "Listener" },
            role = JamRole.fromWire(store.getString(KEY_ROLE, null)),
            token = token,
            tokenExpiresAt = store.getLong(KEY_TOKEN_EXPIRES_AT, 0L),
            deviceId = deviceId,
            inviteId = store.getString(KEY_INVITE_ID, "").orEmpty(),
            lastSeq = store.getInt(KEY_LAST_SEQ, 0)
        )
    }

    suspend fun clearSession() = withContext(AppDispatchers.Io) {
        getPrefs().edit()
            .remove(KEY_ROOM_CODE)
            .remove(KEY_PARTICIPANT_ID)
            .remove(KEY_ROLE)
            .remove(KEY_TOKEN)
            .remove(KEY_TOKEN_EXPIRES_AT)
            .remove(KEY_INVITE_ID)
            .remove(KEY_LAST_SEQ)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "wavtape_jam_secure"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_ROOM_CODE = "room_code"
        private const val KEY_PARTICIPANT_ID = "participant_id"
        private const val KEY_ROLE = "role"
        private const val KEY_TOKEN = "token"
        private const val KEY_TOKEN_EXPIRES_AT = "token_expires_at"
        private const val KEY_INVITE_ID = "invite_id"
        private const val KEY_LAST_SEQ = "last_seq"
    }
}
