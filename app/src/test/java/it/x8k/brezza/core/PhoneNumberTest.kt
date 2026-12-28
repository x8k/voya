package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNumberTest {
    @Test
    fun normalizesInternationalNumber() {
        assertEquals(
            PhoneNumber.parse("+39 333 123 4567")?.value,
            "+393331234567",
        )
    }

    @Test
    fun acceptsLocalNumberWithLeadingZero() {
        assertEquals(PhoneNumber.parse("02 1234 5678")?.value, "0212345678")
    }

    @Test
    fun rejectsInvalidNumbers() {
        assertNull(PhoneNumber.parse("+0212345678"))
        assertEquals("+390212345678", PhoneNumber.parse("+39 02 1234 5678")?.value)
        assertNull(PhoneNumber.parse("123"))
        assertNull(PhoneNumber.parse("call-me-maybe"))
        assertNull(PhoneNumber.parse("+1234567890123456"))
        assertNull(PhoneNumber.parse("12+34567890"))
        assertNull(PhoneNumber.parse("++393331234567"))
        assertNull(PhoneNumber.parse("１２３４５６７８"))
    }
}
