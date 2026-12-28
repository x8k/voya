package it.x8k.voya

import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppInfoActivityTest {
    @Test
    fun showsAppVersionBuildTypeAndApkFileName() {
        val controller = Robolectric.buildActivity(AppInfoActivity::class.java)
        try {
            controller.setup()
            val activity = controller.get()
            val text = activity.findViewById<TextView>(R.id.app_info_details_text).text.toString()
            val expectedApkFileName = AppInfo.apkFileName(
                BuildConfig.VERSION_NAME,
                BuildConfig.VOYA_BUILD_VERSION,
                BuildConfig.VERSION_CODE.toLong(),
                BuildConfig.BUILD_TYPE,
            )

            assertTrue(text, text.contains("Applicazione: Voya"))
            assertTrue(text, text.contains("Versione: ${BuildConfig.VERSION_NAME}"))
            assertTrue(text, text.contains("Build version: ${BuildConfig.VOYA_BUILD_VERSION}"))
            assertTrue(text, text.contains("Version code: ${BuildConfig.VERSION_CODE}"))
            assertTrue(text, text.contains("Tipo build: ${BuildConfig.BUILD_TYPE}"))
            assertTrue(text, text.contains("File APK della build: $expectedApkFileName"))
        } finally {
            controller.destroy()
        }
    }
}
