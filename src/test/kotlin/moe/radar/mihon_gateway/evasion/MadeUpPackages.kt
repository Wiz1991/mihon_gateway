package moe.radar.mihon_gateway.evasion

import moe.radar.mihon_gateway.extension.zip
import java.io.File
import kotlin.reflect.KClass

fun madeUpPackage(vararg classes: KClass<*>, files: Map<String, String> = emptyMap()): File {
    val content = classes.flatMap(::classFilesOf).toMap() + files.mapValues { it.value.toByteArray() }
    return File.createTempFile("made-up", ".jar").apply {
        deleteOnExit()
        writeBytes(zip(content))
    }
}

fun classFilesOf(type: KClass<*>): List<Pair<String, ByteArray>> {
    val root = File(type.java.protectionDomain.codeSource.location.toURI())
    val path = type.java.name.replace('.', '/')
    return File(root, path).parentFile.listFiles()!!
        .filter { it.name == "${type.simpleName}.class" || it.name.startsWith("${type.simpleName}$") }
        .map { it.relativeTo(root).path to it.readBytes() }
}
