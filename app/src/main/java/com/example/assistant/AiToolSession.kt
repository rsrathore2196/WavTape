package com.example.assistant

import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

internal fun ConnectionStore.aiToolAvailability() = state.map { it.assistant.takeIf(AssistantConnection::available)?.revision }
    .distinctUntilChanged()

/** User-invoked tools follow the AI connection independently of the recommendation provider. */
internal suspend fun <T> ConnectionStore.withAiTool(timeoutMs: Long, work: suspend (AssistantConnection) -> T?): T? {
    val connection = state.value.assistant.takeIf(AssistantConnection::available) ?: return null
    fun current() = state.value.assistant.let { it.available && it.revision == connection.revision }
    return try {
        withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                val request = async { if (current()) work(connection) else null }
                val ended = async { state.first { !current() } }
                try {
                    select<T?> {
                        request.onAwait { it.takeIf { current() } }
                        ended.onAwait { null }
                    }
                } finally {
                    request.cancel()
                    ended.cancel()
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: AssistantApiException) {
        noteAssistantFailure(connection, error)
        null
    } catch (_: Exception) {
        null
    }
}
