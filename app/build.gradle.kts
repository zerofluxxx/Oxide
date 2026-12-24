plugins {
    id("com.android.application")
}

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
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
