import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
}

val appVersionName = "1.0.1"
val geckoViewVersion = "162.0.20261218144139"
val privacyPrefsDir = layout.buildDirectory.dir("generated/privacyPrefs").get().asFile

android {
    namespace = "com.oxide.browser"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.oxide.browser"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = appVersionName

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main").java.srcDir(privacyPrefsDir)
        getByName("main").kotlin.srcDir(privacyPrefsDir)
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:$geckoViewVersion")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.activity:activity:1.13.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.work:work-runtime:2.10.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val geckoPrefsConfig = configurations.detachedConfiguration(
    dependencies.create("org.mozilla.geckoview:geckoview-arm64-v8a:$geckoViewVersion"),
).apply {
    isTransitive = false
}

val generatePrivacyPrefs = tasks.register("generatePrivacyPrefs") {
    val outputDir = privacyPrefsDir
    inputs.property("geckoViewVersion", geckoViewVersion)
    outputs.dir(outputDir)

    doLast {
        val aar = geckoPrefsConfig.resolve().single { it.name.endsWith(".aar") }
        val prefRegex = Regex(
            """(?m)^\s*(?:pref|sticky_pref|lockPref|defaultPref)\s*\(\s*["']([^"']+)["']\s*,\s*(true|false)\s*\)""",
        )
        val prefs = sortedMapOf<String, Boolean>()

        fun scanText(text: String) {
            for (match in prefRegex.findAll(text)) {
                val key = match.groupValues[1]
                val lower = key.lowercase()
                val telemetry = lower.contains("telemetry") ||
                    lower.startsWith("datareporting.") ||
                    lower.startsWith("app.shield.") ||
                    lower.startsWith("app.normandy.") ||
                    lower.startsWith("browser.ping-centre.") ||
                    lower.startsWith("browser.crashreports.") ||
                    lower.startsWith("browser.tabs.crashreporting.") ||
                    lower.startsWith("breakpad.")
                if (telemetry && !lower.endsWith(".opt-out")) {
                    prefs[key] = false
                }
            }
        }

        fun leShort(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xff) or
                ((bytes[offset + 1].toInt() and 0xff) shl 8)

        fun leInt(bytes: ByteArray, offset: Int): Int =
            leShort(bytes, offset) or (leShort(bytes, offset + 2) shl 16)

        // GeckoView's omni.ja puts the central directory before the local
        // entries, which java.util.zip.ZipFile rejects, so read it directly.
        fun scanOmniJa(bytes: ByteArray) {
            val minEocd = maxOf(0, bytes.size - 65557)
            val eocd = (bytes.size - 22 downTo minEocd).firstOrNull { offset ->
                bytes[offset] == 'P'.code.toByte() &&
                    bytes[offset + 1] == 'K'.code.toByte() &&
                    bytes[offset + 2] == 5.toByte() &&
                    bytes[offset + 3] == 6.toByte()
            } ?: return
            val count = leShort(bytes, eocd + 10)
            val cdOffset = leInt(bytes, eocd + 16)
            var pos = cdOffset
            repeat(count) {
                if (pos + 46 > bytes.size ||
                    bytes[pos] != 'P'.code.toByte() ||
                    bytes[pos + 1] != 'K'.code.toByte() ||
                    bytes[pos + 2] != 1.toByte() ||
                    bytes[pos + 3] != 2.toByte()
                ) {
                    return
                }
                val method = leShort(bytes, pos + 10)
                val compressedSize = leInt(bytes, pos + 20)
                val nameLength = leShort(bytes, pos + 28)
                val extraLength = leShort(bytes, pos + 30)
                val commentLength = leShort(bytes, pos + 32)
                val localOffset = leInt(bytes, pos + 42)
                val name = String(bytes, pos + 46, nameLength, Charsets.UTF_8)
                pos += 46 + nameLength + extraLength + commentLength
                if (!name.endsWith(".js")) return@repeat
                if (localOffset + 30 > bytes.size) return@repeat
                val localNameLength = leShort(bytes, localOffset + 26)
                val localExtraLength = leShort(bytes, localOffset + 28)
                val dataStart = localOffset + 30 + localNameLength + localExtraLength
                if (dataStart + compressedSize > bytes.size) return@repeat
                val compressed = bytes.copyOfRange(dataStart, dataStart + compressedSize)
                val raw = when (method) {
                    0 -> compressed
                    8 -> {
                        val inflater = Inflater(true)
                        try {
                            InflaterInputStream(
                                compressed.inputStream(),
                                inflater,
                            ).use { it.readBytes() }
                        } finally {
                            inflater.end()
                        }
                    }
                    else -> return@repeat
                }
                scanText(raw.toString(Charsets.UTF_8))
            }
        }

        ZipFile(aar).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory && entry.name.endsWith(".ja")) {
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    scanOmniJa(bytes)
                }
            }
        }

        val file = outputDir.resolve("com/oxide/browser/GeneratedPrivacyPrefs.kt")
        file.parentFile.mkdirs()
        file.writeText(
            buildString {
                appendLine("package com.oxide.browser")
                appendLine()
                appendLine("// Generated from GeckoView $geckoViewVersion defaults. Do not edit.")
                appendLine("internal object GeneratedPrivacyPrefs {")
                appendLine("    val booleanPrefs: Map<String, Boolean> = mapOf(")
                for ((key, value) in prefs) {
                    val literalKey = key.replace("\\", "\\\\").replace("\"", "\\\"")
                    appendLine("        \"$literalKey\" to $value,")
                }
                appendLine("    )")
                appendLine("}")
            },
        )
        println("Generated ${prefs.size} privacy prefs from GeckoView $geckoViewVersion")
    }
}

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(generatePrivacyPrefs)
}

base {
    archivesName.set("Oxide browser")
}

android {
    signingConfigs {
        create("release") {
            storeFile = file(System.getProperty("user.home") + "/oxide-release.jks")
            storePassword = providers.gradleProperty("OXIDE_PASS").orNull
            keyAlias = "oxide"
            keyPassword = providers.gradleProperty("OXIDE_PASS").orNull
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

tasks.register("renameReleaseApk") {
    doLast {
        val dir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        val source = dir.resolve("Oxide browser-release.apk")
        if (source.exists()) {
            source.copyTo(
                dir.resolve("Oxide browser-$appVersionName-release.apk"),
                overwrite = true,
            )
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy("renameReleaseApk")
}
