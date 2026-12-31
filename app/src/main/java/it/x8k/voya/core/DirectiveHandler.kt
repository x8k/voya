package it.x8k.voya.core

/** The result of handling a directive which needs controller-owned follow-up. */
sealed interface DirectiveCompletion {
    data object None : DirectiveCompletion
    data class ConfirmationPosted(val feedback: String) : DirectiveCompletion
}

fun interface DirectiveHandler {
    fun handle(directive: AssistantDirective)

    /**
     * Compatibility bridge for existing handlers. New handlers can return an outcome without
     * changing the original [handle] contract or requiring existing fakes to implement it.
     */
    fun handleWithCompletion(directive: AssistantDirective): DirectiveCompletion {
        handle(directive)
        return DirectiveCompletion.None
    }
}
