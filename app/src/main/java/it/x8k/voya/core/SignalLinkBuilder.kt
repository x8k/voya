package it.x8k.voya.core

import java.net.URLEncoder

object SignalLinkBuilder {
    fun build(phoneNumber: PhoneNumber): String {
        val encoded = URLEncoder.encode(phoneNumber.value, "UTF-8")
        return "https://signal.me/#p/$encoded"
    }
}
