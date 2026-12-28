package it.x8k.brezza.core

fun interface DirectiveHandler {
    fun handle(directive: AssistantDirective)
}
