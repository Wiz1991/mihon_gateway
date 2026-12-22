package moe.radar.mihon_gateway.extension

import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.extension.github.ExtensionGithubApi
import java.util.zip.GZIPInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExtensionGithubApiTest {
    private val repository = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index"

    private fun captured(name: String): ByteArray =
        GZIPInputStream(javaClass.getResourceAsStream("/extensions/$name.gz")!!).use { it.readBytes() }

    @Test
    fun `the protobuf and the JSON index say the same`() {
        val binary = ExtensionGithubApi.parse(captured("index.pb"), "$repository.pb")
        val json = ExtensionGithubApi.parse(captured("index.json"), "$repository.json")

        assertTrue(binary.size > 1000)
        assertEquals(binary.map { it.copy(repo = "") }, json.map { it.copy(repo = "") })
        val asura = binary.single { it.pkgName.endsWith(".asurascans") }
        assertEquals("1.6.69", asura.versionName)
        assertEquals(6247824327199706550, asura.sources.single().id)
    }

    @Test
    fun `API versions 1_3 to 1_6 are supported`() {
        class Case(val version: String, val supported: Boolean, val because: String)
        val cases = listOf(
            Case("1.2", false, "it is older than the oldest we support"),
            Case("1.3.1", true, "it is the oldest we support"),
            Case("1.4.50", true, "the last number is the extension's own"),
            Case("1.6", true, "an API version has no number of an extension"),
            Case("1.6.69", true, "it is the newest we support"),
            Case("1.7.1", false, "it is newer than the newest we support"),
            Case("1.10", false, "it is ten, not one"),
            Case("2.0", false, "it is another main version"),
            Case("1.6.x", false, "every part has to be a number"),
            Case("1.6.1.1", false, "there are three parts at most"),
            Case("", false, "it says nothing"),
        )
        for (case in cases) {
            assertEquals(case.supported, ExtensionGithubApi.supports(case.version), "'${case.version}': ${case.because}")
        }
    }

    @Test
    fun `a broken entry is skipped and the others stay`() {
        fun entry(packageName: String, versionCode: Int, versionName: String) = """
            {"name":"Any","packageName":"$packageName","extensionLib":"1.6","versionCode":"$versionCode",
            "versionName":"$versionName","resources":{"apkUrl":"a.apk","iconUrl":"a.png"},"sources":[]}
        """
        val entries = listOf(
            entry("example.other_api", 1, "9.9.9"),
            entry("", 2, "1.6.2"),
            entry("example.good", 3, "1.6.3"),
            entry("example.good", 4, "1.6.4"),
        )
        val index = """{"signingKey":"cafebabe","extensionList":{"extensions":[${entries.joinToString()}]}}"""

        val offer = ExtensionGithubApi.parse(index.toByteArray(), "$repository.json").single()

        assertEquals("example.good", offer.pkgName)
        assertEquals(3, offer.versionCode)
        assertEquals("cafebabe", offer.signingKey)
    }

    @Test
    fun `an index in an unknown form is refused`() {
        assertFails { ExtensionGithubApi.parse(byteArrayOf(-1), "$repository.pb") }
        assertFails { ExtensionGithubApi.parse("{}".toByteArray(), "$repository.json") }
        val oldForm = assertFailsWith<IllegalArgumentException> {
            ExtensionGithubApi.parse("""[{"name":"Old","pkg":"example.old"}]""".toByteArray(), "$repository.json")
        }
        assertEquals("Legacy array repository index publishes no signing key and no JVM JAR", oldForm.message)
    }

    @Test
    fun `addresses must use https, except on this machine`() {
        ExtensionGithubApi.secure("https://mirror.example/index.json")
        ExtensionGithubApi.secure("http://127.0.0.1:8080/index.json")
        assertFailsWith<IllegalArgumentException> { ExtensionGithubApi.secure("http://mirror.example/index.json") }
    }
}
