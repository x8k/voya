package it.x8k.voya

import org.junit.Assert.assertEquals
import org.junit.Test

class AppInfoTest {
    @Test
    fun displayNameIsVoya() {
        assertEquals("Voya", AppInfo.displayName)
    }
}
