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
            "voya_v0.1.0-1-debug.apk",
            AppInfo.apkFileName("0.1.0", 1L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.1.0-1-release.apk",
            AppInfo.apkFileName("0.1.0", 1L, "release"),
        )
    }
}
