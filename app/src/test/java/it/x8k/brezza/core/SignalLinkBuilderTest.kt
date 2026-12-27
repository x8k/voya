package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SignalLinkBuilderTest {
    @Test
    fun buildsOfficialChatLink() {
        val phoneNumber = PhoneNumber.parse("+39 333 123 4567")!!

        assertEquals(
            "https://signal.me/#p/%2B393331234567",
            SignalLinkBuilder.build(phoneNumber),
        )
    }
}
