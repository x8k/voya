package it.x8k.voya.core

/** Confined to the creating thread; Android activities and services create it on main. */
class SessionCleanupOwner {
    private val ownerThread = Thread.currentThread()
    private var token: CombadgeController.SessionToken? = null

    fun replace(token: CombadgeController.SessionToken?) {
        checkOwnerThread()
        this.token = token
    }

    fun clear() = replace(null)

    fun owns(token: CombadgeController.SessionToken): Boolean {
        checkOwnerThread()
        return this.token == token
    }

    fun finishIfOwned(
        token: CombadgeController.SessionToken,
        cleanup: () -> Unit,
    ): Boolean {
        checkOwnerThread()
        if (this.token != token) {
            return false
        }
        this.token = null
        cleanup()
        return true
    }

    private fun checkOwnerThread() {
        check(Thread.currentThread() == ownerThread) {
            "SessionCleanupOwner must be used on its creating thread"
        }
    }
}
