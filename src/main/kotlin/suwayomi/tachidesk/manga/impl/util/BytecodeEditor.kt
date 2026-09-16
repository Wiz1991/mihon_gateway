package suwayomi.tachidesk.manga.impl.util

/* Copyright (C) Contributors to the Suwayomi project
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/. */

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

object BytecodeEditor {
    /** Preserve stack frames, descriptors and modern class attributes while remapping Android types. */
    fun fixAndroidClasses(jarFile: Path) {
        // Verify the downloaded archive before transforming its signed bytes. The resulting
        // local runtime artifact cannot retain signatures for its original class bytes.
        java.util.jar.JarFile(jarFile.toFile(), true).use { jar ->
            jar.entries().asSequence().filter { !it.isDirectory }.forEach { entry ->
                jar.getInputStream(entry).use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
            }
        }
        FileSystems.newFileSystem(jarFile, null as ClassLoader?).use { jar ->
            val meta = jar.getPath("/META-INF")
            if (Files.isDirectory(meta)) Files.list(meta).use { entries ->
                entries.filter { it.fileName.toString().uppercase().let { name ->
                    name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC")
                } }.forEach { Files.delete(it) }
            }
            val manifestPath = jar.getPath("/META-INF/MANIFEST.MF")
            if (Files.exists(manifestPath)) {
                val manifest = Files.newInputStream(manifestPath).use { java.util.jar.Manifest(it) }
                manifest.entries.values.forEach { attributes ->
                    attributes.keys.removeIf { it.toString().contains("-Digest", ignoreCase = true) }
                }
                Files.newOutputStream(manifestPath).use { manifest.write(it) }
            }
            Files.walk(jar.getPath("/")).use { entries ->
                entries.filter { Files.isRegularFile(it) && it.toString().endsWith(".class") }.forEach { path ->
                    val reader = ClassReader(Files.readAllBytes(path))
                    val writer = ClassWriter(0)
                    val remapper = object : Remapper() {
                        override fun map(name: String): String = when (name) {
                            "java/text/SimpleDateFormat" -> "xyz/nulldev/androidcompat/replace/$name"
                            else -> name
                        }
                    }
                    reader.accept(ClassRemapper(writer, remapper), 0)
                    Files.write(path, writer.toByteArray())
                }
            }
        }
    }
}
