package it.x8k.voya.core

fun interface DirectiveHandler {
    fun handle(directive: AssistantDirective)
}
