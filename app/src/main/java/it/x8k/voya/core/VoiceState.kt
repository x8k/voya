package it.x8k.voya.core

/** The host-visible lifecycle of the current voice turn. */
enum class VoiceState {
    STANDBY,
    LISTENING,
    PROCESSING,
    SPEAKING,
}

enum class VoiceTerminalCause {
    COMPLETED,
    ERROR,
    TIMEOUT,
}

/**
 * A versioned view of the controller's current voice turn. Controller value fields are
 * immutable; coordinator delivery metadata is separate and excluded from equality.
 *
 * [activationRequestId] is null for ordinary controller publications. A coordinator convergence
 * publication sets it to the finishing request while reading the latest state at delivery time.
 */
data class VoiceSnapshot(
    val state: VoiceState,
    val sessionToken: CombadgeController.SessionToken?,
    val version: Long,
    val terminalCause: VoiceTerminalCause? = null,
) {
    /* Delivery metadata is deliberately excluded from the controller value's equality contract. */
    private var deliveryActivationRequestId: Long? = null

    val activationRequestId: Long?
        get() = deliveryActivationRequestId

    internal fun withActivationRequestId(requestId: Long): VoiceSnapshot {
        val delivered = copy()
        delivered.deliveryActivationRequestId = requestId
        return delivered
    }
}

fun interface VoiceStateListener {
    fun onVoiceStateChanged(snapshot: VoiceSnapshot)
}
