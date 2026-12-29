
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
            "voya_v0.7.0-20261228-d8913-7-debug.apk",
            AppInfo.apkFileName("0.7.0", "20261228-d8913", 7L, "debug"),
        )
    }

    @Test
    fun apkFileNameIncludesReleaseType() {
        assertEquals(
            "voya_v0.7.0-20261228-d8913-7-release.apk",
            AppInfo.apkFileName("0.7.0", "20261228-d8913", 7L, "release"),
        )
    }

    @Test
    fun releaseVersionAndBuildFormatAreCurrent() {
        assertEquals("0.7.0", BuildConfig.VERSION_NAME)
        assertEquals(7, BuildConfig.VERSION_CODE)
        assertTrue(
            BuildConfig.VOYA_BUILD_VERSION,
            BuildConfig.VOYA_BUILD_VERSION.matches(Regex("\\d{8}-[0-9a-f]{5}")),
        )
    }
}
