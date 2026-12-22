package moe.radar.mihon_gateway.extension

import moe.radar.mihon_gateway.extension.Release.ASURA
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtensionChecksTest {
    private fun released(file: String) =
        readRelease(File(javaClass.getResource("/extensions/$file")!!.toURI()))

    @Test
    fun `an APK says whether the extension is for adults`() {
        val forAdults = released("tachiyomi-en.testadults-v1.6.69.apk")
        val forEveryone = released("tachiyomi-en.asurascans-v1.6.69.apk")

        assertEquals("eu.kanade.tachiyomi.extension.en.testadults", forAdults.packageName)
        assertTrue(forAdults.isNsfw)
        assertFalse(forEveryone.isNsfw)
    }

    @Test
    fun `a JAR whose Android manifest has a document type is refused, because that can read files`(@TempDir folder: File) {
        val jar = File(folder, "extension.jar").apply { writeBytes(withDocumentType(ASURA.jar)) }

        val failure = assertFails { requireBuiltFromSameRelease(jar, released("tachiyomi-en.asurascans-v1.6.69.apk")) }

        assertContains(failure.message!!, "DOCTYPE is disallowed")
    }
}
