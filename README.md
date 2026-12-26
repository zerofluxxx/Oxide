# Oxide

A privacy-focused Android browser built with Kotlin and GeckoView.

## Features

- Extension support
- Private tabs
- Download manager
- Bookmarks and history
- Dynamic redirect filtering

## Build and test

Run `./gradlew testDebugUnitTest assembleDebug` to run unit tests and build the debug APK. GitHub Actions runs the same checks on pushes and pull requests.

## Release signing

Release signing credentials stay outside the repository and CI logs. Configure signing locally through private Gradle properties or environment variables; never commit keystores, passwords, or signing properties.
