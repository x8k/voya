package it.x8k.voya

object AppInfo {
    const val displayName: String = "Voya"

    fun apkFileName(
        versionName: String,
        buildVersion: String,
        versionCode: Long,
        buildType: String,
    ): String = "voya_v$versionName-$buildVersion-$versionCode-$buildType.apk"
}
