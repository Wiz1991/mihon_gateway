package moe.radar.mihon_gateway.browser

import com.microsoft.playwright.Page

private val JAVASCRIPT_INTERFACE =
    Class.forName("android.webkit.JavascriptInterface").asSubclass(Annotation::class.java)

fun Page.letScriptsCall(target: Any, name: String) {
    val methods = target.javaClass.methods.filter { it.isAnnotationPresent(JAVASCRIPT_INTERFACE) }
    if (methods.isEmpty()) return

    exposeBinding("__playwright_$name") { _, args ->
        val method = methods.find { it.name == args[0] }
            ?: throw IllegalArgumentException("No method '${args[0]}' on interface '$name'")
        val converted = args.drop(1).zip(method.parameterTypes, ::convertArg)
        method.invoke(target, *converted.toTypedArray())
    }

    val methodStubs = methods.joinToString(", ") { method ->
        val params = method.parameters.indices.joinToString(", ") { "a$it" }
        "${method.name}: async function($params) { return await __playwright_$name('${method.name}', $params); }"
    }
    addInitScript("window.$name = { $methodStubs };")
}

private fun convertArg(value: Any?, targetType: Class<*>): Any? {
    if (value == null) return null
    val number = value as? Number ?: value.toString().toBigDecimalOrNull()
    return when (targetType.kotlin) {
        String::class -> value.toString()
        Boolean::class -> value.toString().toBoolean()
        Int::class -> number?.toInt()
        Long::class -> number?.toLong()
        Float::class -> number?.toFloat()
        Double::class -> number?.toDouble()
        else -> value
    }
}
