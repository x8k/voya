package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectiveIntentPolicyTest {
    private val policy = DirectiveIntentPolicy

    @Test
    fun rejectsPhoneToolForGenericQuestion() {
        assertNull(
            policy.validatedDirective(
                "Che tempo fa a Milano",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
    }

    @Test
    fun acceptsPhoneOnlyWhenNumberWasDictated() {
        val command = "chiama +39 333 123 4567"

        assertEquals(
            AssistantDirective.DialPhone("+393331234567"),
            policy.validatedDirective(command, AssistantDirective.DialPhone("+393331234567")),
        )
        assertEquals(
            AssistantDirective.DialPhone("+393331234567"),
            policy.validatedDirective(command, AssistantDirective.DialPhone("393331234567")),
        )
        assertNull(
            policy.validatedDirective(command, AssistantDirective.DialPhone("+390212345678")),
        )
    }

    @Test
    fun rejectsPhoneToolWithoutDictatedNumber() {
        assertNull(
            policy.validatedDirective(
                "chiama",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
    }

    @Test
    fun acceptsLocalPhoneNumber() {
        assertEquals(
            AssistantDirective.DialPhone("0212345678"),
            policy.validatedDirective(
                "chiama 02 1234 5678",
                AssistantDirective.DialPhone("0212345678"),
            ),
        )
        assertNull(
            policy.validatedDirective(
                "chiama 02 1234 5678",
                AssistantDirective.DialPhone("12345678"),
            ),
        )
        assertNull(
            policy.validatedDirective(
                "chiama 333 123 4567",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
    }

    @Test
    fun acceptsFormattedNumberBeforeFollowingWords() {
        assertEquals(
            AssistantDirective.DialPhone("+393331234567"),
            policy.validatedDirective(
                "Chiama il +39 (333) 123-4567 alle 14",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
    }

    @Test
    fun distinguishesSignalFromPhone() {
        val command = "chiama su Signal +39 333 123 4567"

        assertEquals(
            AssistantDirective.OpenSignalChat("+393331234567"),
            policy.validatedDirective(command, AssistantDirective.OpenSignalChat("+393331234567")),
        )
        assertNull(
            policy.validatedDirective(command, AssistantDirective.DialPhone("+393331234567")),
        )
        assertEquals(
            AssistantDirective.OpenSignalChat("+393331234567"),
            policy.validatedDirective(
                "scrivi su Signal +39 333 123 4567",
                AssistantDirective.OpenSignalChat("+393331234567"),
            ),
        )
        assertEquals(
            AssistantDirective.OpenSignalChat("+393331234567"),
            policy.validatedDirective(
                "apri Signal +39 333 123 4567",
                AssistantDirective.OpenSignalChat("+393331234567"),
            ),
        )
    }

    @Test
    fun rejectsNegatedPhoneAndSignalIntents() {
        assertNull(
            policy.validatedDirective(
                "non chiamare +39 333 123 4567",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
        assertNull(
            policy.validatedDirective(
                "non aprire Signal +39 333 123 4567",
                AssistantDirective.OpenSignalChat("+393331234567"),
            ),
        )
    }

    @Test
    fun rejectsVerbSubstringWithoutAnActualPhoneIntent() {
        assertNull(
            policy.validatedDirective(
                "Dialo +39 333 123 4567",
                AssistantDirective.DialPhone("+393331234567"),
            ),
        )
    }

    @Test
    fun rejectsSignalReferenceWithoutAnAction() {
        assertNull(
            policy.validatedDirective(
                "Signal +39 333 123 4567",
                AssistantDirective.OpenSignalChat("+393331234567"),
            ),
        )
    }

    @Test
    fun speechDoesNotNeedToolIntent() {
        val directive = AssistantDirective.Speak("Non ho accesso ai dati meteo.")

        assertEquals(
            directive,
            policy.validatedDirective("Che tempo fa a Milano", directive),
        )
    }
}
