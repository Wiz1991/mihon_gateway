package moe.radar.mihon_gateway.extension

import com.android.apksig.ApkSigner
import eu.kanade.tachiyomi.util.lang.Hash
import jdk.security.jarsigner.JarSigner
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

private const val NAME = "test"
private const val PASSWORD = "only for this test run"

object OwnSignature {
    private val folder = Files.createTempDirectory("signature").toFile().apply { deleteOnExit() }
    private val entry by lazy { createKey() }

    val sha256: String by lazy { Hash.sha256(entry.certificate.encoded) }

    fun onApk(apk: ByteArray): ByteArray = signed(apk) { unsigned, signed ->
        val signer = ApkSigner.SignerConfig.Builder(NAME, entry.privateKey, listOf(entry.certificate as X509Certificate))
        ApkSigner.Builder(listOf(signer.build())).setInputApk(unsigned).setOutputApk(signed).build().sign()
    }

    fun onJar(jar: ByteArray): ByteArray = signed(jar) { unsigned, signed ->
        ZipFile(unsigned).use { archive ->
            signed.outputStream().use { JarSigner.Builder(entry).build().sign(archive, it) }
        }
    }

    private fun signed(content: ByteArray, sign: (unsigned: File, signed: File) -> Unit): ByteArray {
        val unsigned = File(folder, "unsigned").apply { writeBytes(content) }
        val signed = File(folder, "signed")
        sign(unsigned, signed)
        return signed.readBytes().also { unsigned.delete(); signed.delete() }
    }

    private fun createKey(): KeyStore.PrivateKeyEntry {
        val file = File(folder, "keys")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val exitCode = ProcessBuilder(
            keytool, "-genkeypair", "-alias", NAME, "-dname", "CN=$NAME", "-keyalg", "RSA",
            "-storetype", "PKCS12", "-storepass", PASSWORD, "-keystore", file.path,
        ).inheritIO().start().waitFor()
        check(exitCode == 0) { "keytool could not create a key" }

        val password = PASSWORD.toCharArray()
        val keys = KeyStore.getInstance(file, password)
        return KeyStore.PrivateKeyEntry(keys.getKey(NAME, password) as PrivateKey, keys.getCertificateChain(NAME))
    }
}
