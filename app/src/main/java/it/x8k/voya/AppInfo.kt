package it.x8k.voya

object AppInfo {
    fun apkFileName(versionName: String, versionCode: Long, buildType: String): String =
        "voya_v$versionName-$versionCode-$buildType.apk"
}
