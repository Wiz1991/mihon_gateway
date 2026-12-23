package moe.radar.mihon_gateway.extension

import moe.radar.mihon_gateway.evasion.CheckEvasion
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

private const val FILE_NAME = "held-back.properties"

class HeldBack(release: ExtensionRelease, val evasions: Set<CheckEvasion>) : Exception(
    "Version ${release.versionName} gets around checks of the site: ${wordsOf(evasions)}",
)

class HeldBackReleases(folder: File) {
    private val file = File(folder, FILE_NAME)
    private val findings = ConcurrentHashMap(read())

    fun evasionsOf(packageName: String, versionCode: Int): Set<CheckEvasion> {
        val finding = findings[packageName] ?: return emptySet()
        return if (finding.versionCode == versionCode) finding.evasions else emptySet()
    }

    @Synchronized
    fun add(release: ExtensionRelease, evasions: Set<CheckEvasion>) {
        findings[release.packageName] = Finding(release.versionCode, evasions)
        write()
    }

    @Synchronized
    fun remove(packageName: String) {
        if (findings.remove(packageName) != null) write()
    }

    private fun read(): Map<String, Finding> {
        if (!file.exists()) return emptyMap()
        val lines = Properties().apply { file.reader().use(::load) }
        return lines.entries.associate { (packageName, finding) -> packageName.toString() to parse(finding.toString()) }
    }

    private fun write() {
        val lines = Properties().apply {
            findings.forEach { (packageName, finding) -> setProperty(packageName, finding.toString()) }
        }
        val unfinished = file.resolveSibling("$FILE_NAME.new")
        unfinished.writer().use { lines.store(it, null) }
        Files.move(unfinished.toPath(), file.toPath(), REPLACE_EXISTING)
    }
}

fun wordsOf(evasions: Set<CheckEvasion>): String = evasions.joinToString(",") { it.word }

private class Finding(val versionCode: Int, val evasions: Set<CheckEvasion>) {
    override fun toString() = "$versionCode ${wordsOf(evasions)}"
}

private fun parse(finding: String): Finding {
    val (versionCode, words) = finding.split(" ", limit = 2)
    return Finding(versionCode.toInt(), CheckEvasion.entries.filter { it.word in words.split(",") }.toSet())
}
