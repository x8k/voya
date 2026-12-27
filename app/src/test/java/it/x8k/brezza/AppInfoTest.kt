package it.x8k.brezza

import org.junit.Assert.assertEquals
import org.junit.Test

class AppInfoTest {
    @Test
    fun displayNameIsBrezza() {
        assertEquals("Brezza", AppInfo.displayName)
    }
}
