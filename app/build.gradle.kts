import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

plugins {
    id("com.android.application")
}

fun gitOutput(directory: File, vararg command: String): String? = try {
    val process = ProcessBuilder(*command)
        .directory(directory)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    if (process.waitFor() == 0) output else null
} catch (_: Exception) {
    null
}

val commitTimestamp = gitOutput(rootDir, "git", "log", "-1", "--format=%ct")?.toLongOrNull()
val gitBuildDate = commitTimestamp?.let {
    DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT).format(
        Instant.ofEpochSecond(it).atZone(ZoneOffset.UTC),
    )
}
val buildDate = System.getenv("VOYA_BUILD_DATE")
    ?.trim()
    ?.takeIf { Regex("\\d{8}").matches(it) }
    ?: gitBuildDate
    ?: "19700101"
val buildSha = (System.getenv("VOYA_BUILD_SHA")
    ?.trim()
    ?: gitOutput(rootDir, "git", "rev-parse", "HEAD"))
    ?.takeIf { Regex("[0-9a-fA-F]{5,40}").matches(it) }
    ?.take(5)
    ?.lowercase()
    ?: "00000"
val buildVersion = "$buildDate-$buildSha"

android {
    namespace = "it.x8k.voya"
    compileSdk = 37

    defaultConfig {
        applicationId = "it.x8k.voya"
        minSdk = 26
        targetSdk = 37
        versionCode = 7
        versionName = "0.7.0"
        buildConfigField("String", "VOYA_BUILD_VERSION", "\"$buildVersion\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        lintConfig = file("lint.xml")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val buildType = variant.buildType ?: variant.name
        variant.outputs.forEach { output ->
            output.outputFileName.set(
                output.versionName.orElse("unknown").zip(output.versionCode.orElse(0)) { versionName, versionCode ->
                    "voya_v$versionName-$buildVersion-$versionCode-$buildType.apk"
                },
            )
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
