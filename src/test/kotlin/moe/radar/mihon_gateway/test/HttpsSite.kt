package moe.radar.mihon_gateway.test

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.test.assertEquals

private const val STORE_PASSWORD = "certificate of a test"

private val certificate: KeyStore by lazy {
    val folder = Files.createTempDirectory("certificate").toFile()
    val file = File(folder, "site.p12")
    val keytool = "${System.getProperty("java.home")}/bin/keytool"
    val arguments = "-genkeypair -alias site -keyalg EC -dname CN=site -storetype PKCS12 -keystore $file -storepass"
    val exitCode = ProcessBuilder(listOf(keytool) + arguments.split(" ") + STORE_PASSWORD).start().waitFor()
    assertEquals(0, exitCode, "keytool could not make a certificate")
    KeyStore.getInstance(file, STORE_PASSWORD.toCharArray()).also { folder.deleteRecursively() }
}

private val trustManagers by lazy {
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(certificate) }.trustManagers
}

private val tls: SSLContext by lazy {
    val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    keys.init(certificate, STORE_PASSWORD.toCharArray())
    SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trustManagers, null) }
}

fun httpsSite(): MockWebServer = MockWebServer().apply { useHttps(tls.socketFactory, false) }

fun OkHttpClient.Builder.trustHttpsSite(): OkHttpClient.Builder =
    sslSocketFactory(tls.socketFactory, trustManagers.single() as X509TrustManager).hostnameVerifier { _, _ -> true }
