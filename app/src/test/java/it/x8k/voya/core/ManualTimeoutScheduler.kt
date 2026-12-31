package it.x8k.voya.core

/** Deterministic fake clock which can also deliver an entry after cancellation. */
class ManualTimeoutScheduler : VoiceSessionScheduler {
    class Entry internal constructor(
        val id: Long,
        val delayMillis: Long,
        val dueTimeMillis: Long,
        val action: () -> Unit,
    ) {
        @Volatile
        var cancelled: Boolean = false
            internal set

        @Volatile
        var fired: Boolean = false
            internal set
    }

    private var clockMillis = 0L
    private var sequence = 0L
    val entries = mutableListOf<Entry>()

    val currentTimeMillis: Long
        get() = synchronized(this) { clockMillis }

    override fun schedule(delayMillis: Long, action: () -> Unit): VoiceSessionTask {
        require(delayMillis >= 0L) { "Negative fake delay" }
        val entry = synchronized(this) {
            Entry(++sequence, delayMillis, clockMillis + delayMillis, action)
                .also(entries::add)
        }
        return VoiceSessionTask {
            entry.cancelled = true
        }
    }

    /** Fires due, non-cancelled entries in due/time order, including work they schedule. */
    fun advanceBy(deltaMillis: Long) {
        require(deltaMillis >= 0L) { "Negative fake clock delta" }
        synchronized(this) { clockMillis += deltaMillis }
        while (true) {
            val next = synchronized(this) {
                entries.filter {
                    !it.cancelled && !it.fired && it.dueTimeMillis <= clockMillis
                }.minWithOrNull(compareBy<Entry> { it.dueTimeMillis }.thenBy { it.id })
                    ?.also { it.fired = true }
            } ?: return
            next.action()
        }
    }

    /** Deliberately ignores cancellation and the fired flag to model a lost cancellation race. */
    fun fire(entry: Entry) {
        entry.fired = true
        entry.action()
    }

    fun entry(delayMillis: Long, occurrence: Int = 0): Entry =
        entries.filter { it.delayMillis == delayMillis }[occurrence]
}

/** Fires one selected budget inline to model a synchronous platform timeout. */
internal class ImmediateTimeoutScheduler(
    private val immediateDelayMillis: Long,
) : VoiceSessionScheduler {
    override fun schedule(delayMillis: Long, action: () -> Unit): VoiceSessionTask {
        if (delayMillis == immediateDelayMillis) {
            action()
        }
        return VoiceSessionTask { }
    }
}
