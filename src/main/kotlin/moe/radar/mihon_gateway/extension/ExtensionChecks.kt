package moe.radar.mihon_gateway.extension

import eu.kanade.tachiyomi.util.lang.Hash
import org.w3c.dom.Element
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import suwayomi.tachidesk.manga.impl.extension.github.OnlineExtension
import suwayomi.tachidesk.manga.impl.util.PackageTools
import java.io.File
import java.io.OutputStream
import java.util.jar.JarEntry
import java.util.jar.JarFile
import javax.xml.parsers.DocumentBuilderFactory

private val PACKAGE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")
private val SIGNATURE_FILE = Regex("META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|DSA|EC))", RegexOption.IGNORE_CASE)

fun readRelease(apk: File): ExtensionRelease {
    val info = PackageTools.getPackageInfo(apk.path)
    require(info.packageName.matches(PACKAGE_NAME)) { "Invalid extension package name" }
    require(info.reqFeatures.orEmpty().any { it.name == PackageTools.EXTENSION_FEATURE }) {
        "APK is not a Tachiyomi extension"
    }
    require(ExtensionGithubApi.supports(info.versionName)) {
        "Extension API of version ${info.versionName} is not supported"
    }

    val metadata = info.applicationInfo.metaData
    val sourceClass = requireNotNull(metadata.getString(PackageTools.METADATA_SOURCE_CLASS)) {
        "APK names no source class"
    }
    return ExtensionRelease(
        packageName = info.packageName,
        name = info.applicationInfo.nonLocalizedLabel.toString(),
        versionName = info.versionName,
        versionCode = info.versionCode,
        isNsfw = metadata.getString(PackageTools.METADATA_NSFW) == "1",
        sourceOrFactoryClass = fullClassName(info.packageName, sourceClass),
        signingKeySha256 = PackageTools.getSignatureHash(info).orEmpty(),
    )
}

private fun fullClassName(packageName: String, className: String): String =
    if (className.startsWith(".")) packageName + className else className

fun requireMatchesOffer(release: ExtensionRelease, offer: OnlineExtension) {
    require(release.packageName == offer.pkgName) {
        "Package name mismatch: expected ${offer.pkgName}, got ${release.packageName}"
    }
    require(release.versionCode == offer.versionCode) { "APK version differs from repository index" }
    require(release.signingKeySha256 == offer.signingKey) { "APK is not signed by the repository signing key" }
}

fun requireEveryFileSigned(jar: File, signingKeySha256: String) {
    JarFile(jar, true).use { archive ->
        requireNoClassPath(archive)
        val entries = archive.entries().toList().filter { !it.isDirectory && !SIGNATURE_FILE.matches(it.name) }
        require(entries.isNotEmpty()) { "Repository JAR has no signed entries" }
        for (entry in entries) {
            require(signingKeySha256 in signersOf(archive, entry)) {
                "Repository JAR entry ${entry.name} is not signed by the repository signing key"
            }
        }
    }
}

private fun requireNoClassPath(archive: JarFile) {
    require(archive.manifest?.mainAttributes?.getValue("Class-Path") == null) {
        "Repository JAR manifest declares a Class-Path the signature does not cover"
    }
}

private fun signersOf(archive: JarFile, entry: JarEntry): List<String> {
    // Java knows who signed an entry only once it was read to its end.
    readFully(archive, entry)
    return entry.codeSigners.orEmpty()
        .flatMap { it.signerCertPath.certificates }
        .map { Hash.sha256(it.encoded) }
}

private fun readFully(archive: JarFile, entry: JarEntry) {
    archive.getInputStream(entry).use { it.transferTo(OutputStream.nullOutputStream()) }
}

fun requireBuiltFromSameRelease(jar: File, release: ExtensionRelease) {
    val manifest = readAndroidManifest(jar)
    require(
        manifest.getAttribute("package") == release.packageName &&
            manifest.getAttribute("android:versionCode") == release.versionCode.toString(),
    ) { "Repository JAR was built from a different release than the APK" }
}

private fun readAndroidManifest(jar: File): Element = JarFile(jar).use { archive ->
    val entry = requireNotNull(archive.getEntry("AndroidManifest.xml")) { "Repository JAR has no manifest" }
    val parser = DocumentBuilderFactory.newInstance()
        .apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        .newDocumentBuilder()
    archive.getInputStream(entry).use { parser.parse(it).documentElement }
}
