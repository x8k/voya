package it.x8k.brezza.core

object AssistantContract {
    const val ACTION_ASSIST = "android.intent.action.ASSIST"
    const val ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND"

    fun isActivationAction(action: String?): Boolean =
        action == ACTION_ASSIST || action == ACTION_VOICE_COMMAND
}
