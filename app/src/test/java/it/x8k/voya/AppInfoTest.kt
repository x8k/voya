package it.x8k.voya

import org.junit.Assert.assertEquals
import org.junit.Test

class AppInfoTest {
    @Test
    fun displayNameIsVoya() {
        assertEquals("Voya", AppInfo.displayName)
    }

    @Test
    fun apkFileNameIncludesVersionBuildAndDebugType() {
        assertEquals(
            "voya_v0.2.0-20261228-d8913-2-debug.apk",
            AppInfo.apkFileName("0.2.0", "20261228-d8913", 2L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.2.0-20261228-d8913-2-release.apk",
            AppInfo.apkFileName("0.2.0", "20261228-d8913", 2L, "release"),
        )
    }
}
