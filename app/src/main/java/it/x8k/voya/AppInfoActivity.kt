package it.x8k.voya

import android.app.Activity
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class AppInfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageInfo = readPackageInfo()
        val unknown = getString(R.string.app_info_unknown)
        val appName = applicationInfo.loadLabel(packageManager)
            ?.toString()
            ?.trim()
            ?.ifEmpty { unknown }
            ?: unknown
        val versionName = packageInfo.versionName?.trim().orEmpty().ifEmpty { unknown }
        val versionCode = readVersionCode(packageInfo)
        val buildVersion = BuildConfig.VOYA_BUILD_VERSION.trim().ifEmpty { unknown }
        val buildType = BuildConfig.BUILD_TYPE.trim().ifEmpty { unknown }
        val apkFileName = AppInfo.apkFileName(versionName, buildVersion, versionCode, buildType)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.app_info_title)
            textSize = 28f
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            id = R.id.app_info_details_text
            text = getString(
                R.string.app_info_details,
                appName,
                versionName,
                buildVersion,
                versionCode,
                buildType,
                apkFileName,
            )
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(24))
            setTextIsSelectable(true)
        })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun readPackageInfo(): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            legacyPackageInfo()
        }

    private fun readVersionCode(packageInfo: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            legacyVersionCode(packageInfo)
        }

    @Suppress("DEPRECATION")
    private fun legacyPackageInfo(): PackageInfo = packageManager.getPackageInfo(packageName, 0)

    @Suppress("DEPRECATION")
    private fun legacyVersionCode(packageInfo: PackageInfo): Long = packageInfo.versionCode.toLong()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
