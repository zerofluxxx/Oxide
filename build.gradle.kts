buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // Match the Kotlin stdlib that GeckoView 162 is built against.
        // AGP 9.x has built-in Kotlin support, so no kotlin-android plugin is needed.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
