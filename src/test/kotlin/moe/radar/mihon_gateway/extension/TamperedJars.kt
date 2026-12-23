package moe.radar.mihon_gateway.extension

import moe.radar.mihon_gateway.evasion.classFilesOf
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.reflect.KClass

fun withUnsignedClass(jar: ByteArray): ByteArray {
    val files = unzip(jar)
    val anyClass = files.entries.first { it.key.endsWith(".class") }.value
    return zip(files + ("keiyoushi/Smuggled.class" to anyClass))
}

fun withClassPathToElsewhere(jar: ByteArray): ByteArray {
    val files = unzip(jar)
    val manifest = files.getValue("META-INF/MANIFEST.MF").decodeToString()
        .replaceFirst("\r\n", "\r\nClass-Path: http://mirror.example/extra.jar\r\n")
    return zip(files + ("META-INF/MANIFEST.MF" to manifest.toByteArray()))
}

fun withSignaturesOnly(jar: ByteArray): ByteArray = zip(unzip(jar).filterKeys { it.startsWith("META-INF/") })

fun withClasses(jar: ByteArray, vararg classes: KClass<*>): ByteArray =
    zip(unzip(jar).filterKeys { !it.startsWith("META-INF/") } + classes.flatMap(::classFilesOf))

fun withDocumentType(jar: ByteArray): ByteArray {
    val files = unzip(jar).filterKeys { !it.startsWith("META-INF/") }
    val manifest = files.getValue("AndroidManifest.xml").decodeToString()
        .replaceFirst("<manifest", "<!DOCTYPE manifest><manifest")
    return zip(files + ("AndroidManifest.xml" to manifest.toByteArray()))
}

private fun unzip(jar: ByteArray): Map<String, ByteArray> = ZipInputStream(jar.inputStream()).use { archive ->
    generateSequence { archive.nextEntry }.associate { it.name to archive.readBytes() }
}

fun zip(files: Map<String, ByteArray>): ByteArray {
    val jar = ByteArrayOutputStream()
    ZipOutputStream(jar).use { archive ->
        for ((name, content) in files) {
            archive.putNextEntry(ZipEntry(name))
            archive.write(content)
        }
    }
    return jar.toByteArray()
}
