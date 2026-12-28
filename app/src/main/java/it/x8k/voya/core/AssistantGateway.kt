package it.x8k.voya.core

data class AssistantContext(
    val hasPendingNotification: Boolean,
    val locale: String = "it-IT",
    val allowNotificationRead: Boolean = false,
)

fun interface AssistantGateway {
    fun interpret(command: String, context: AssistantContext): AssistantDirective
}

fun interface AssistantGatewayProvider {
    fun get(): AssistantGateway
}

open class AssistantException(
    message: String,
    val userMessage: String? = null,
) : Exception(message)
