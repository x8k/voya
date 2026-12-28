package it.x8k.brezza.core

data class AssistantContext(
    val hasPendingNotification: Boolean,
    val locale: String = "it-IT",
)

fun interface AssistantGateway {
    fun interpret(command: String, context: AssistantContext): AssistantDirective
}

fun interface AssistantGatewayProvider {
    fun get(): AssistantGateway
}

class AssistantException(
    message: String,
    val userMessage: String? = null,
) : Exception(message)
