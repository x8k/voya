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
            "voya_v0.4.0-20261228-d8913-4-debug.apk",
            AppInfo.apkFileName("0.4.0", "20261228-d8913", 4L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.4.0-20261228-d8913-4-release.apk",
            AppInfo.apkFileName("0.4.0", "20261228-d8913", 4L, "release"),
        )
    }
}
