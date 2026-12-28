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
            "voya_v0.6.0-20261228-d8913-6-debug.apk",
            AppInfo.apkFileName("0.6.0", "20261228-d8913", 6L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.6.0-20261228-d8913-6-release.apk",
            AppInfo.apkFileName("0.6.0", "20261228-d8913", 6L, "release"),
        )
    }

    @Test
    fun releaseVersionAndBuildFormatAreCurrent() {
        assertEquals("0.6.0", BuildConfig.VERSION_NAME)
        assertEquals(6, BuildConfig.VERSION_CODE)
        assertTrue(
            BuildConfig.VOYA_BUILD_VERSION,
            BuildConfig.VOYA_BUILD_VERSION.matches(Regex("\\d{8}-[0-9a-f]{5}")),
        )
    }
}
