import com.google.protobuf.gradle.id

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("com.google.protobuf") version "0.9.4"
    application
}

group = "moe.radar"
version = "1.0.0"

repositories {
    mavenCentral()
    google()
    maven { url = uri("https://jitpack.io") }
    maven {
        url =
            uri("https://github.com/Suwayomi/Suwayomi-Server/raw/adb5578fe47f7098b861386635b53e5dec32ea46/")
    }
}

dependencies {
    implementation("io.grpc:grpc-kotlin-stub:1.4.1")
    implementation("io.grpc:grpc-protobuf:1.76.0")
    implementation("io.grpc:grpc-services:1.76.0")
    implementation("com.google.protobuf:protobuf-kotlin:3.25.1")
    implementation("com.google.protobuf:protobuf-java-util:3.25.1")
    implementation("com.linecorp.armeria:armeria-grpc:1.33.4")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-jdk8:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.11.0")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-brotli:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-zstd:5.5.1")
    implementation("com.squareup.okio:okio:3.18.2")

    implementation("io.reactivex:rxjava:1.3.8")
    implementation("io.reactivex:rxandroid:1.2.1")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.13.0")

    implementation("io.insert-koin:koin-core:4.2.2")

    implementation("org.jsoup:jsoup:1.24.1")
    implementation("com.github.null2264:injekt-koin:ee267b2e27")

    implementation("org.ow2.asm:asm:9.11.1")
    implementation("org.ow2.asm:asm-commons:9.11.1")
    implementation("org.ow2.asm:asm-tree:9.11.1")
    implementation("org.ow2.asm:asm-analysis:9.11.1")

    implementation("net.dongliu:apk-parser:2.6.10")
    implementation("com.android.tools.build:apksig:9.5.3")

    implementation("androidx.annotation:annotation:1.11.0")

    implementation("com.russhwolf:multiplatform-settings-jvm:1.3.0")
    implementation("com.russhwolf:multiplatform-settings-serialization-jvm:1.3.0")

    implementation("xmlpull:xmlpull:1.1.3.4a")

    implementation("com.ibm.icu:icu4j:79.1")

    implementation("com.typesafe:config:1.4.10")
    implementation("io.github.config4k:config4k:0.7.0")

    implementation("io.github.oshai:kotlin-logging-jvm:8.0.7")
    implementation("ch.qos.logback:logback-classic:1.6.8")
    implementation("net.logstash.logback:logstash-logback-encoder:8.0")

    implementation(platform("io.opentelemetry:opentelemetry-bom:1.45.0"))
    implementation("io.opentelemetry:opentelemetry-api")
    implementation("io.opentelemetry:opentelemetry-sdk")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    implementation("io.opentelemetry:opentelemetry-sdk-extension-autoconfigure")
    implementation("io.opentelemetry:opentelemetry-extension-kotlin")
    implementation("io.opentelemetry.instrumentation:opentelemetry-runtime-telemetry-java8:2.11.0-alpha")

    implementation(project(":AndroidCompat"))
    implementation(project(":AndroidCompat:Config"))

    implementation("org.jetbrains.kotlin:kotlin-reflect")

    implementation("com.microsoft.playwright:playwright:1.66.1")

    testImplementation(kotlin("test"))
    testImplementation("io.grpc:grpc-netty-shaded:1.76.0")
    testImplementation("io.insert-koin:koin-test:4.2.2")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    testImplementation("com.github.Suwayomi:android-jar:1.0.0")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.1"
    }
    plugins {
        id("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.60.1"
        }
        id("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:1.4.1:jdk8@jar"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.plugins {
                id("grpc")
                id("grpckt")
            }
            it.builtins {
                id("kotlin")
            }
        }
    }
}

application {
    mainClass.set("moe.radar.mihon_gateway.Main")
}

tasks.test {
    useJUnitPlatform()
    environment("DATA_DIR", "$projectDir/build/test-data/data")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
        freeCompilerArgs.add("-opt-in=kotlin.time.ExperimentalTime")
        freeCompilerArgs.add("-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi")
    }
}
