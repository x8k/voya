package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SignalLinkBuilderTest {
    @Test
    fun buildsOfficialChatLinkWithReadableE164Plus() {
        val phoneNumber = PhoneNumber.parse("+39 333 123 4567")!!

        assertEquals(
            "https://signal.me/#p/+393331234567",
            SignalLinkBuilder.build(phoneNumber),
        )
    }

    @Test
    fun rejectsLocalNumberForSignal() {
        val phoneNumber = PhoneNumber.parse("02 1234 5678")!!

        assertEquals(null, SignalLinkBuilder.build(phoneNumber))
    }
}
