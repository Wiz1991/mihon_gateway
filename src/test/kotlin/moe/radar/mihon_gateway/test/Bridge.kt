package moe.radar.mihon_gateway.test

import android.webkit.JavascriptInterface

class Bridge {
    private var remembered = ""

    @JavascriptInterface
    fun remember(text: String, number: Int, isNew: Boolean) {
        remembered = "$text $number $isNew"
    }

    @JavascriptInterface
    fun lastRemembered(): String = remembered
}
