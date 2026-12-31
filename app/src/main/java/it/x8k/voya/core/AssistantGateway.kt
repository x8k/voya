package it.x8k.voya.core

data class AssistantContext(
    val locale: String = "it-IT",
)

fun interface AssistantGateway {
    fun interpret(command: String, context: AssistantContext): AssistantDirective
}

enum class ConversationRole {
    USER,
    ASSISTANT,
}

enum class ConversationMode {
    CHAT,
    SEARCH,
}

data class ConversationTurn(
    val role: ConversationRole,
    val text: String,
)

data class SearchRequest(
    val query: String,
    val history: List<ConversationTurn>,
)

fun interface AssistantGatewayProvider {
    fun get(): AssistantGateway

    /** Creates the cancellation context for one actual worker execution, when supported. */
    fun newRequestScope(): AssistantRequestScope? = null

    fun search(request: SearchRequest): String {
        throw AssistantException(
            "Runtime search is not configured",
            "La ricerca web non è disponibile. Verifica la configurazione dell'agent.",
        )
    }
}

open class AssistantException(
    message: String,
    val userMessage: String? = null,
) : Exception(message)
