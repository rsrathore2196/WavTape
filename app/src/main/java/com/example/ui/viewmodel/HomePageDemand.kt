package com.example.ui.viewmodel

/** One speculative page per gesture. The same flight can be promoted at the visible tail. */
internal class HomePageDemand {
    enum class Priority { PREFETCH, VISIBLE }

    private var requestedCount: Int? = null
    private var promoted = false

    fun update(movingForward: Boolean, itemCount: Int, remaining: Int?): Priority? {
        if (!movingForward) {
            requestedCount = null
            promoted = false
            return null
        }
        if (remaining == null || remaining !in 0..2) return null
        if (requestedCount == null) {
            requestedCount = itemCount
            promoted = remaining == 0
            return if (promoted) Priority.VISIBLE else Priority.PREFETCH
        }
        if (requestedCount == itemCount && remaining == 0 && !promoted) {
            promoted = true
            return Priority.VISIBLE
        }
        return null
    }
}
