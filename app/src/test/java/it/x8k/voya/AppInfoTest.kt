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
            "voya_v0.5.0-20261228Z-d8913-5-debug.apk",
            AppInfo.apkFileName("0.5.0", "20261228Z-d8913", 5L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.5.0-20261228Z-d8913-5-release.apk",
            AppInfo.apkFileName("0.5.0", "20261228Z-d8913", 5L, "release"),
        )
    }
}
