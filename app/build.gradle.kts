plugins {
    id("com.android.application")
}

val appVersionName = "1.0.0"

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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:162.0.20261218144139")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.activity:activity:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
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
