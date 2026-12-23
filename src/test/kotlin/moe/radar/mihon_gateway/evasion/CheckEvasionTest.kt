package moe.radar.mihon_gateway.evasion

import moe.radar.mihon_gateway.evasion.CheckEvasion.BROWSER_CHECK
import moe.radar.mihon_gateway.evasion.CheckEvasion.CAPTCHA
import moe.radar.mihon_gateway.evasion.CheckEvasion.IGNORED_REFUSAL
import moe.radar.mihon_gateway.evasion.CheckEvasion.TURNSTILE
import moe.radar.mihon_gateway.extension.Release
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.reflect.KClass
import kotlin.test.assertEquals

class CheckEvasionTest {
    private fun assertEvades(expected: CheckEvasion, vararg sources: KClass<*>) {
        for (source in sources) {
            assertEquals(setOf(expected), findCheckEvasions(madeUpPackage(source)), source.simpleName)
        }
    }

    private fun assertHarmless(vararg sources: KClass<*>) {
        for (source in sources) assertEquals(emptySet(), findCheckEvasions(madeUpPackage(source)), source.simpleName)
    }

    @Test
    fun `a source that answers Turnstile itself is recognised`() {
        assertEvades(TURNSTILE, RendersTurnstileItself::class, SendsTurnstileAnswer::class)
    }

    @Test
    fun `a page that an extension brings along can answer Turnstile too`() {
        val page = mapOf("assets/check.html" to "<script>turnstile.render('#check')</script>")

        assertEquals(setOf(TURNSTILE), findCheckEvasions(madeUpPackage(files = page)))
    }

    @Test
    fun `a source that solves captchas, or lets a service do it, is recognised`() {
        assertEvades(CAPTCHA, SolvesCaptchaInOwnPage::class, PaysCaptchaService::class)
    }

    @Test
    fun `a source that calculates the answer to a browser check is recognised`() {
        assertEvades(BROWSER_CHECK, AnswersAnubis::class, AnswersWebShield::class, ProvesItsWork::class)
    }

    @Test
    fun `a source that lets a hidden browser pass the check and then asks again is recognised`() {
        assertEvades(BROWSER_CHECK, PassesCheckInBrowser::class)
    }

    @Test
    fun `a source that makes up the cookie of a passed check is recognised`() {
        assertEvades(BROWSER_CHECK, MakesUpClearance::class)
    }

    @Test
    fun `a source that asks again after a 403 is recognised, whatever its shield is called`() {
        assertEvades(
            IGNORED_REFUSAL,
            FetchesShieldCookie::class,
            KeepsAskingWhenRefused::class,
            DisguisesAfterRefusal::class,
        )
    }

    @Test
    fun `a source that only talks about a check, or leaves it to the person, is harmless`() {
        assertHarmless(ExplainsTheRefusal::class, ShowsTheCheckToThePerson::class, NoticesTheCheck::class)
    }

    @Test
    fun `a source that renews an expired link or login after a 403 is harmless`() {
        assertHarmless(SignsPicturesAgain::class, RenewsLogin::class)
    }

    @Test
    fun `a source that waits when the site asks it to is harmless`() {
        assertHarmless(WaitsWhenAskedTo::class)
    }

    @Test
    fun `a source that reads pages in a browser without a check is harmless`() {
        assertHarmless(ReadsPagesInBrowser::class)
    }

    @Test
    fun `real releases without such code are harmless`() {
        for (release in Release.entries) {
            val jar = File.createTempFile("release", ".jar").apply { deleteOnExit(); writeBytes(release.jar) }

            assertEquals(emptySet(), findCheckEvasions(jar), release.name)
        }
    }
}
