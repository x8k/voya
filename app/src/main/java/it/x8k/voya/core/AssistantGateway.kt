package it.x8k.voya.core

data class AssistantContext(
    val locale: String = "it-IT",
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
