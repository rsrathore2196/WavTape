package com.example.search

import com.example.data.remote.YouTubeAudioStreamService
import java.io.IOException

internal class SearchAuthenticationExpired : IOException("Search sign-in expired")

/** A single immutable credential snapshot for a committed search and all its continuations. */
internal class SearchDiscoverySession private constructor(
    private val connectedRequest: (suspend (String, String, String, String?, String?) -> String)?
) {
    val authenticated: Boolean get() = connectedRequest != null

    suspend fun request(query: String, region: String, language: String, params: String? = null,
        continuation: String? = null): String {
        val operation = if (params == null) "searchAll" else "search"
        return connectedRequest?.invoke(query, region, language, params, continuation)
            ?: YouTubeAudioStreamService.discoveryResponse(operation, query, region, params, continuation, language)
    }

    companion object {
        val Anonymous = SearchDiscoverySession(null)

        fun connected(transport: suspend (String, String, String, String?, String?) -> String) =
            SearchDiscoverySession(transport)
    }
}
