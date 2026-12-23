package moe.radar.mihon_gateway.evasion

import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.IntInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import java.io.File

private const val FORBIDDEN = 403
private const val WEB_VIEW = "android/webkit/WebView"

private val TURNSTILE_WIDGETS = listOf("challenges.cloudflare.com/turnstile/", "turnstile.render(", "turnstile.execute(")
private const val TURNSTILE_ANSWER = "cf-turnstile-response"

private val CAPTCHA_WIDGETS = listOf(
    "hcaptcha.com/1/api.js", "hcaptcha.execute(",
    "recaptcha/api.js", "recaptcha/enterprise.js", "grecaptcha.execute(",
)
private val CAPTCHA_SERVICES = listOf(
    "2captcha.com", "rucaptcha.com", "anti-captcha.com", "capsolver.com", "capmonster.cloud", "deathbycaptcha.com",
    "nopecha.com", "nextcaptcha.com", "solvecaptcha.com", "flaresolverr", "byparr",
)

private val ANSWERS_TO_BROWSER_CHECKS = listOf(
    "anubis/api/pass-challenge", "jschallenge-validate", "check.ddos-guard.net", "cdn-cgi/challenge-platform",
)
private val PARTS_OF_WEBSHIELD_ANSWER = setOf("wsidchk", "pdata")
private val PASS_COOKIES = listOf("cf_clearance", "__ddg2_", "vShield", "anubis-auth", "waf_pass", "sucuri_cloudproxy")
private val STORES_A_COOKIE = setOf("okhttp3/Cookie\$Builder" to "name", "android/webkit/CookieManager" to "setCookie")

enum class CheckEvasion {
    TURNSTILE,
    CAPTCHA,
    BROWSER_CHECK,
    IGNORED_REFUSAL,
    ;

    val word: String = name.lowercase()
}

fun findCheckEvasions(jar: File): Set<CheckEvasion> {
    val code = readExtensionCode(jar)
    return code.methods.flatMapTo(sortedSetOf()) { evasionsSpelledOut(it) + evasionsByAskingAgain(it, code) } +
        code.scripts.flatMap(::widgetsIn)
}

private fun evasionsSpelledOut(method: CodeMethod): Set<CheckEvasion> = buildSet {
    method.texts.forEach { addAll(widgetsIn(it)) }
    if (TURNSTILE_ANSWER in method.texts) add(CheckEvasion.TURNSTILE)
    if (method.texts.any { it.containsOneOf(CAPTCHA_SERVICES) }) add(CheckEvasion.CAPTCHA)
    if (answersBrowserCheck(method) || makesUpPass(method)) add(CheckEvasion.BROWSER_CHECK)
}

private fun widgetsIn(text: String): Set<CheckEvasion> = buildSet {
    if (text.containsOneOf(TURNSTILE_WIDGETS)) add(CheckEvasion.TURNSTILE)
    if (text.containsOneOf(CAPTCHA_WIDGETS)) add(CheckEvasion.CAPTCHA)
}

private fun answersBrowserCheck(method: CodeMethod): Boolean =
    method.texts.any { it.containsOneOf(ANSWERS_TO_BROWSER_CHECKS) } ||
        method.texts.containsAll(PARTS_OF_WEBSHIELD_ANSWER) ||
        provesItsWork(method)

private fun provesItsWork(method: CodeMethod): Boolean =
    "challenge" in method.texts && method.texts.any { it.endsWith("nonce", ignoreCase = true) || it == "difficulty" }

private fun makesUpPass(method: CodeMethod): Boolean =
    method.texts.any { it.containsOneOf(PASS_COOKIES) } && method.calls.any { it.owner to it.name in STORES_A_COOKIE }

private fun evasionsByAskingAgain(method: CodeMethod, code: ExtensionCode): Set<CheckEvasion> {
    val secondRequests = secondRequestsIn(method)
    if (secondRequests.isEmpty()) return emptySet()

    val reached = code.reachedFrom(method)
    val opensBrowser = reached.any { step -> step.calls.any { it.owner == WEB_VIEW } }
    val seesRefusal = reached.any { step -> step.instructions.any(::comparesWithForbidden) }
    val seesCaptcha = method.texts.any { it.contains("captcha", ignoreCase = true) }
    val asksTheSame = secondRequests.any { it.isUnchanged }

    return buildSet {
        if (seesCaptcha && (opensBrowser || seesRefusal)) add(CheckEvasion.CAPTCHA)
        if (asksTheSame && opensBrowser) add(CheckEvasion.BROWSER_CHECK)
        if (seesRefusal && secondRequests.any { it.isUnchanged || it.hasOtherUserAgent }) {
            add(CheckEvasion.IGNORED_REFUSAL)
        }
    }
}

private fun comparesWithForbidden(instruction: AbstractInsnNode): Boolean = when (instruction) {
    is IntInsnNode -> instruction.operand == FORBIDDEN
    is LookupSwitchInsnNode -> FORBIDDEN in instruction.keys
    else -> false
}

private fun String.containsOneOf(words: List<String>): Boolean = words.any { contains(it, ignoreCase = true) }
