package it.x8k.voya.core

class NotificationInteractionWindow(
    private val durationMillis: Long = 4_000L,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private var expiresAt: Long? = null

    @Synchronized
    fun open() {
        expiresAt = now() + durationMillis
    }

    @Synchronized
    fun consume(): Boolean {
        val deadline = expiresAt
        expiresAt = null
        return deadline != null && now() <= deadline
    }

    @Synchronized
    fun clear() {
        expiresAt = null
    }
}
