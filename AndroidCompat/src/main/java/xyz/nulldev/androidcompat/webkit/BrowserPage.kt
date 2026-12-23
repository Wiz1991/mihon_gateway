package xyz.nulldev.androidcompat.webkit

import android.webkit.WebViewClient

class WebDocument(val url: String, val data: String? = null, val mimeType: String = "text/html")

interface BrowserPage : AutoCloseable {
    val title: String
    fun load(client: WebViewClient?, interfaces: Map<String, Any>)
    fun evaluateJavascript(script: String): String?
}
