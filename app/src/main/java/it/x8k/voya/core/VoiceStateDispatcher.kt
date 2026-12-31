package it.x8k.voya.core

import java.util.ArrayDeque

/**
 * Serializes versioned VoiceState observations without invoking observers under the controller's
 * stateLock. The controller supplies the lock used to make registration plus snapshot capture
 * atomic, and a volatile revision reader used to suppress stale queued events.
 */
internal class VoiceStateDispatcher(
    private val stateLock: Any,
    private val currentVersion: () -> Long,
) {
    private class VoiceListenerRegistration(val listener: VoiceStateListener) {
        var lastVersion: Long = -1L
    }

    private data class PendingVoiceEvent(
        val snapshot: VoiceSnapshot,
        val target: VoiceListenerRegistration? = null,
    )

    /* Observer callbacks are serialized separately and always run outside stateLock. */
    private val voiceListenerLock = Any()
    private val voiceListeners = mutableListOf<VoiceListenerRegistration>()
    private val pendingVoiceEvents = ArrayDeque<PendingVoiceEvent>()
    private var voiceDispatchActive = false

    /** Registers and captures the initial snapshot atomically, then delivers outside stateLock. */
    internal fun addListener(
        listener: VoiceStateListener,
        snapshot: () -> VoiceSnapshot,
    ): VoiceSnapshot {
        val registration = VoiceListenerRegistration(listener)
        val current = synchronized(stateLock) {
            synchronized(voiceListenerLock) {
                voiceListeners.add(registration)
            }
            snapshot()
        }
        offerVoiceEvent(PendingVoiceEvent(current, registration))
        return current
    }

    internal fun removeListener(listener: VoiceStateListener) {
        synchronized(voiceListenerLock) {
            val iterator = voiceListeners.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().listener === listener) {
                    iterator.remove()
                    break
                }
            }
        }
    }

    internal fun offer(snapshot: VoiceSnapshot) {
        offerVoiceEvent(PendingVoiceEvent(snapshot))
    }

    private fun offerVoiceEvent(event: PendingVoiceEvent) {
        synchronized(voiceListenerLock) {
            pendingVoiceEvents.addLast(event)
            if (voiceDispatchActive) {
                return
            }
            voiceDispatchActive = true
        }
        drainVoiceEvents()
    }

    /** Delivers only current, newer revisions; a slow listener cannot reorder later transitions. */
    private fun drainVoiceEvents() {
        while (true) {
            val event = synchronized(voiceListenerLock) {
                if (pendingVoiceEvents.isEmpty()) {
                    voiceDispatchActive = false
                    null
                } else {
                    pendingVoiceEvents.removeFirst()
                }
            } ?: return
            val targets = synchronized(voiceListenerLock) {
                val target = event.target
                when {
                    target == null -> voiceListeners.toList()
                    voiceListeners.contains(target) -> listOf(target)
                    else -> emptyList()
                }
            }
            targets.forEach { registration ->
                val deliver = synchronized(voiceListenerLock) {
                    if (!voiceListeners.contains(registration) ||
                        registration.lastVersion >= event.snapshot.version ||
                        event.snapshot.version < currentVersion()
                    ) {
                        false
                    } else {
                        registration.lastVersion = event.snapshot.version
                        true
                    }
                }
                if (deliver) {
                    try {
                        registration.listener.onVoiceStateChanged(event.snapshot)
                    } catch (_: Exception) {
                        // An observer cannot prevent controller cleanup or other observers.
                    }
                }
            }
        }
    }
}
