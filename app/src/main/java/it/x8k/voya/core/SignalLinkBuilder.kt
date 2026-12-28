package it.x8k.voya.core

object SignalLinkBuilder {
    const val INTERNATIONAL_NUMBER_MESSAGE =
        "Per Signal usa un numero internazionale con prefisso, per esempio +39."

    fun build(phoneNumber: PhoneNumber): String? {
        if (!phoneNumber.value.startsWith("+")) {
            return null
        }
        return "https://signal.me/#p/${phoneNumber.value}"
    }
}
