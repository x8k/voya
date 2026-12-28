package it.x8k.voya

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInfoTest {
    @Test
    fun displayNameIsVoya() {
        assertEquals("Voya", AppInfo.displayName)
    }

    @Test
    fun apkFileNameIncludesVersionBuildAndDebugType() {
        assertEquals(
            "voya_v0.5.0-20261228-d8913-5-debug.apk",
            AppInfo.apkFileName("0.5.0", "20261228-d8913", 5L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.5.0-20261228-d8913-5-release.apk",
            AppInfo.apkFileName("0.5.0", "20261228-d8913", 5L, "release"),
        )
    }

    @Test
    fun releaseVersionAndBuildFormatAreCurrent() {
        assertEquals("0.5.0", BuildConfig.VERSION_NAME)
        assertEquals(5, BuildConfig.VERSION_CODE)
        assertTrue(
            BuildConfig.VOYA_BUILD_VERSION,
            BuildConfig.VOYA_BUILD_VERSION.matches(Regex("\\d{8}-[0-9a-f]{5}")),
        )
    }
}
