package it.x8k.brezza.core

sealed interface AssistantDirective {
    data object ReadLatestNotification : AssistantDirective
    data class DialPhone(val number: String) : AssistantDirective
    data class OpenSignalChat(val number: String) : AssistantDirective
    data class Speak(val text: String) : AssistantDirective
}
