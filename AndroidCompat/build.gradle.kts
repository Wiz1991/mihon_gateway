plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

repositories {
    mavenCentral()
    google()
    maven { url = uri("https://jitpack.io") }
    maven { url = uri("https://github.com/Suwayomi/Suwayomi-Server/raw/adb5578fe47f7098b861386635b53e5dec32ea46/") }
}

dependencies {
    // Shared bundle from Suwayomi (same as Config)
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.4.21")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.4.21")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-jdk8:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.13.0")
    implementation("io.insert-koin:koin-core:4.2.2")
    implementation("org.slf4j:slf4j-api:2.0.20")
    implementation("ch.qos.logback:logback-classic:1.6.8")
    implementation("io.github.oshai:kotlin-logging-jvm:8.0.7")
    implementation("ca.gosyer:kotlin-multiplatform-appdirs:2.0.0")
    implementation("io.reactivex:rxjava:1.3.8")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("com.typesafe:config:1.4.10")
    implementation("io.github.config4k:config4k:0.7.0")
    implementation("de.femtopedia.dex2jar:dex-translator:2.4.39")
    implementation("de.femtopedia.dex2jar:dex-tools:2.4.39")
    implementation("net.dongliu:apk-parser:2.6.10")
    implementation("com.fasterxml.jackson.core:jackson-annotations:2.23")

    // Android stub library
    implementation("com.github.Suwayomi:android-jar:1.0.0")

    // XML
    compileOnly("xmlpull:xmlpull:1.1.3.4a")

    // Config API
    implementation(project(":AndroidCompat:Config"))

    // APK sig verifier
    compileOnly("com.android.tools.build:apksig:9.5.3")

    // AndroidX annotations
    compileOnly("androidx.annotation:annotation:1.11.0")

    // Substitute for duktape-android/quickjs (GraalVM Polyglot)
    implementation("org.graalvm.polyglot:polyglot:25.6.5.1")
    implementation("org.graalvm.polyglot:js-community:25.6.5.1")

    // Kotlin wrapper around Java Preferences
    implementation("com.russhwolf:multiplatform-settings-jvm:1.3.0")
    implementation("com.russhwolf:multiplatform-settings-serialization-jvm:1.3.0")

    // Android version of SimpleDateFormat
    implementation("com.ibm.icu:icu4j:79.1")

    // OpenJDK lacks native JPEG encoder and native WEBP decoder
    implementation("com.twelvemonkeys.common:common-lang:3.15.3")
    implementation("com.twelvemonkeys.common:common-io:3.15.3")
    implementation("com.twelvemonkeys.common:common-image:3.15.3")
    implementation("com.twelvemonkeys.imageio:imageio-core:3.15.3")
    implementation("com.twelvemonkeys.imageio:imageio-metadata:3.15.3")
    implementation("com.twelvemonkeys.imageio:imageio-jpeg:3.15.3")
    implementation("com.twelvemonkeys.imageio:imageio-webp:3.15.3")
    implementation("com.github.usefulness:webp-imageio:0.11.0")
}
