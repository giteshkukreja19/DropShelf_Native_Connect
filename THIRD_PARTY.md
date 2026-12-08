# Third-party components

The transfer server and Mac/Android shell are developed from the project's own earlier 0.1.0 prototype. No RQuickShare, NearDrop or proprietary Google Quick Share source is embedded. Uses standard Python, OpenSSL-compatible command-line tooling, Apple system frameworks and Android SDK/JDK APIs installed by the user; these tools are governed by their own terms. No tool binaries are redistributed in this ZIP.

The Android build retrieves the pinned `com.journeyapps:zxing-android-embedded:4.3.0` QR scanning library (Apache-2.0) and transitive ZXing core dependencies (Apache-2.0). See https://github.com/journeyapps/zxing-android-embedded and https://github.com/zxing/zxing for original notices and license details. The Android app includes an Apache-2.0 license copy and dependency notice asset. Gradle 8.9 and Android Gradle Plugin 8.7.3 are build-time tools downloaded separately. Gradle distribution checksum: https://gradle.org/release-checksums/ (8.9 binary ZIP). No Google account authentication is used. Before public distribution, review the resolved dependency graph and all required notices, complete security and licensing reviews, and sign with a production key; debug builds are for local testing only.

Android v0.12.0 explicitly adds AndroidX Core 1.13.1 and Fragment 1.6.2 (and their resolved dependencies) from Google's Maven repository. AndroidX is Apache-2.0 licensed; upstream source and notices: https://github.com/androidx/androidx and https://developer.android.com/jetpack/androidx. Review the complete resolved dependency graph and preserve applicable notices before distribution. New UI and icon were authored for this project. No Apple assets or fonts are bundled.

Android 0.12.1 adds Kotlin BOM 1.8.22 for dependency version alignment; Kotlin standard libraries are Apache-2.0 licensed (https://github.com/JetBrains/kotlin).

0.14.0 uses the project owner’s own installed DropShelf icon when available, imported locally at build time. No original main-app artwork is bundled. No new third-party dependencies.
