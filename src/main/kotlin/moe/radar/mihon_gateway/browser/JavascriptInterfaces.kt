package moe.radar.mihon_gateway.browser

import com.google.gson.Gson
import com.microsoft.playwright.Page

private val JAVASCRIPT_INTERFACE =
    Class.forName("android.webkit.JavascriptInterface").asSubclass(Annotation::class.java)

fun Page.exposeJavascriptInterface(target: Any, name: String) {
    val methods = target.javaClass.methods.filter { it.isAnnotationPresent(JAVASCRIPT_INTERFACE) }
    if (methods.isEmpty()) return

    val binding = "__playwright_$name"
    exposeBinding(binding) { _, args ->
        val method = methods.find { it.name == args[0] && it.parameterCount == args.size - 1 }
            ?: throw IllegalArgumentException("Unknown JavaScript interface method")
        val converted = args.drop(1).zip(method.parameterTypes, ::convertArg)
        check(method.trySetAccessible())
        method.invoke(target, *converted.toTypedArray())
    }

    val json = Gson()
    val functions = methods.map { it.name }.distinct().joinToString(", ") { method ->
        val key = json.toJson(method)
        "[$key]: (...args) => window[${json.toJson(binding)}]($key, ...args)"
    }
    val script = "window[${json.toJson(name)}] = { $functions };"
    addInitScript(script)
    evaluate(script)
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
