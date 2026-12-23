package com.example.jam

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Authoritative HTTP REST client for WavTape-Jam-Backend.
 * Contains zero server secrets; authenticates room operations with short-lived Bearer membership tokens.
 */
internal class JamApiClient(
    baseUrl: String = JamConfig.DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')

    suspend fun health(shallow: Boolean = false): JSONObject =
        executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/health" + if (shallow) "?shallow=1" else "")
                .get()
                .build()
        )

    suspend fun createRoom(
        displayName: String,
        mode: JamRoomMode = JamRoomMode.HOST_ONLY,
        requireInvite: Boolean = false,
        deviceId: String? = null
    ): JamRoomAuthResponse {
        val body = JSONObject().apply {
            put("displayName", JamTrackMapper.sanitizeDisplayName(displayName))
            put("mode", mode.wireValue)
            put("requireInvite", requireInvite)
            if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
        }
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return parseAuthResponse(json)
    }

    suspend fun getInvitePreview(inviteId: String): JamInvitePreview {
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/invite/${inviteId.trim()}")
                .get()
                .build()
        )
        return JamJson.parseInvitePreview(json.getJSONObject("invite"))
    }

    suspend fun joinByInvite(
        inviteId: String,
        displayName: String,
        deviceId: String? = null
    ): JamRoomAuthResponse {
        val body = JSONObject().apply {
            put("displayName", JamTrackMapper.sanitizeDisplayName(displayName))
            if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
        }
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/invite/${inviteId.trim()}/join")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return parseAuthResponse(json)
    }

    suspend fun joinByCode(
        roomCode: String,
        displayName: String,
        inviteId: String? = null,
        deviceId: String? = null
    ): JamRoomAuthResponse {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val body = JSONObject().apply {
            put("displayName", JamTrackMapper.sanitizeDisplayName(displayName))
            if (!inviteId.isNullOrBlank()) put("inviteId", inviteId.trim())
            if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
        }
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/join")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return parseAuthResponse(json)
    }

    suspend fun getRoom(roomCode: String, token: String): Pair<JamRoomSnapshot, JamParticipant> {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        )
        return JamJson.parseRoomSnapshot(json.getJSONObject("room")) to
            JamJson.parseParticipant(json.getJSONObject("participant"))
    }

    suspend fun getRoomState(
        roomCode: String,
        token: String,
        sinceSeq: Int? = null,
        includeChat: Boolean = true
    ): Triple<JamRoomSnapshot, JamParticipant, Pair<JamReplayResult?, List<JamChatMessage>>> {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val params = buildList {
            if (sinceSeq != null && sinceSeq >= 0) add("sinceSeq=$sinceSeq")
            if (includeChat) add("includeChat=1")
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/state$query")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        )
        val room = JamJson.parseRoomSnapshot(json.getJSONObject("room"))
        val participant = JamJson.parseParticipant(json.getJSONObject("participant"))
        val replay = json.optJSONObject("replay")?.let(JamJson::parseReplay)
        val chat = JamJson.parseChatHistory(json.optJSONArray("chatHistory"))
        return Triple(room, participant, replay to chat)
    }

    suspend fun refreshToken(roomCode: String, token: String): JamTokenRefreshResponse {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/token/refresh")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamTokenRefreshResponse(
            token = json.getString("token"),
            tokenExpiresAt = json.getLong("tokenExpiresAt"),
            role = JamRole.fromWire(json.optString("role"))
        )
    }

    suspend fun leaveRoom(roomCode: String, token: String): JamLeaveResponse {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/leave")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamLeaveResponse(
            left = json.optBoolean("left", true),
            newHostId = json.optString("newHostId").takeIf { it.isNotBlank() && !json.isNull("newHostId") },
            room = JamJson.parseRoomSnapshot(json.getJSONObject("room"))
        )
    }

    suspend fun closeRoom(roomCode: String, token: String): JamRoomSnapshot {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/close")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamJson.parseRoomSnapshot(json.getJSONObject("room"))
    }

    suspend fun setRoomMode(
        roomCode: String,
        token: String,
        mode: JamRoomMode,
        requireInvite: Boolean? = null
    ): JamRoomSnapshot {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val body = JSONObject().apply {
            put("mode", mode.wireValue)
            if (requireInvite != null) put("requireInvite", requireInvite)
        }
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/mode")
                .header("Authorization", "Bearer $token")
                .patch(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamJson.parseRoomSnapshot(json.getJSONObject("room"))
    }

    suspend fun rotateInvite(roomCode: String, token: String): JamRotateInviteResponse {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/invite/rotate")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamRotateInviteResponse(
            inviteId = json.getString("inviteId"),
            room = JamJson.parseRoomSnapshot(json.getJSONObject("room"))
        )
    }

    suspend fun setParticipantRole(
        roomCode: String,
        token: String,
        targetParticipantId: String,
        role: JamRole
    ): JamRoomSnapshot {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val body = JSONObject().put("role", role.wireValue)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/participants/${targetParticipantId.trim()}/role")
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        return JamJson.parseRoomSnapshot(json.getJSONObject("room"))
    }

    suspend fun kickParticipant(
        roomCode: String,
        token: String,
        targetParticipantId: String
    ): JamRoomSnapshot {
        val code = JamTrackMapper.normalizeRoomCode(roomCode)
        val json = executeJson(
            Request.Builder()
                .url("$normalizedBaseUrl/api/jam/rooms/$code/participants/${targetParticipantId.trim()}")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
        )
        return JamJson.parseRoomSnapshot(json.getJSONObject("room"))
    }

    fun webSocketUrl(path: String = JamConfig.WEBSOCKET_PATH): String {
        val wsBase = when {
            normalizedBaseUrl.startsWith("https://", ignoreCase = true) ->
                "wss://" + normalizedBaseUrl.removePrefix("https://").removePrefix("HTTPS://")
            normalizedBaseUrl.startsWith("http://", ignoreCase = true) ->
                "ws://" + normalizedBaseUrl.removePrefix("http://").removePrefix("HTTP://")
            else -> "wss://$normalizedBaseUrl"
        }
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return "$wsBase$cleanPath"
    }

    private fun parseAuthResponse(json: JSONObject): JamRoomAuthResponse = JamRoomAuthResponse(
        room = JamJson.parseRoomSnapshot(json.getJSONObject("room")),
        participant = JamJson.parseParticipant(json.getJSONObject("participant")),
        token = json.getString("token"),
        tokenExpiresAt = json.getLong("tokenExpiresAt"),
        websocketPath = json.optString("websocketPath", JamConfig.WEBSOCKET_PATH)
    )

    private suspend fun executeJson(request: Request): JSONObject = withContext(Dispatchers.IO) {
        val call = httpClient.newCall(request)
        try {
            call.execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                if (!response.isSuccessful) {
                    val error = runCatching {
                        JamJson.parseError(JSONObject(rawBody), response.code, retryAfter)
                    }.getOrElse {
                        JamError(
                            code = when (response.code) {
                                401 -> "UNAUTHORIZED"
                                403 -> "FORBIDDEN"
                                404 -> "ROOM_NOT_FOUND"
                                409 -> "CONFLICT"
                                410 -> "ROOM_CLOSED"
                                429 -> "RATE_LIMITED"
                                else -> "HTTP_${response.code}"
                            },
                            message = "Server returned HTTP ${response.code}.",
                            retryAfterSeconds = retryAfter,
                            httpStatus = response.code
                        )
                    }
                    throw JamApiException(error)
                }
                if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
            }
        } catch (cancelled: CancellationException) {
            call.cancel()
            throw cancelled
        } catch (apiError: JamApiException) {
            throw apiError
        } catch (io: IOException) {
            throw JamApiException(
                JamError(
                    code = "NETWORK_ERROR",
                    message = "Couldn't reach WavTape Jam. Check your internet connection."
                ),
                io
            )
        } catch (err: Exception) {
            throw JamApiException(
                JamError(
                    code = "INVALID_RESPONSE",
                    message = "Received an unexpected response from WavTape Jam."
                ),
                err
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
