package it.x8k.brezza.core

enum class CallChannel {
    PHONE,
    SIGNAL,
}

data class CallRequest(
    val channel: CallChannel,
    val number: String,
) {
    init {
        require(PhoneNumber.parse(number) != null) { "Invalid phone number" }
    }
}

fun interface CallRequestNotifier {
    fun notify(request: CallRequest)
}
