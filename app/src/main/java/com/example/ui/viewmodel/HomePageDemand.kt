package com.example.ui.viewmodel

/** Progress through newly appended rows can request another page in the same gesture. */
internal class HomePageDemand {
    enum class Priority { PREFETCH, VISIBLE }
    data class Request(val priority: Priority, val afterAppend: Boolean)

    private var requestedCount: Int? = null
    private var anchor = -1L
    private var promoted = false

    fun update(movingForward: Boolean, itemCount: Int, remaining: Int?, position: Long): Request? {
        if (!movingForward) {
            requestedCount = null
            promoted = false
            return null
        }
        if (remaining == null || remaining !in 0..2) return null
        val previous = requestedCount
        val append = previous != null && itemCount > previous && position > anchor
        if (previous == null || append) {
            requestedCount = itemCount
            anchor = position
            promoted = remaining == 0
            return Request(if (promoted) Priority.VISIBLE else Priority.PREFETCH, append)
        }
        if (previous == itemCount && remaining == 0 && !promoted) {
            promoted = true
            return Request(Priority.VISIBLE, afterAppend = false)
        }
        return null
    }
}
