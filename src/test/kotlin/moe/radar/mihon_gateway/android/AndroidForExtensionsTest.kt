package moe.radar.mihon_gateway.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.os.Looper
import android.text.Html
import android.util.LruCache
import android.webkit.WebView
import android.widget.AbsoluteLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import moe.radar.mihon_gateway.test.AndroidEnvironmentTest
import moe.radar.mihon_gateway.test.onMainThread
import org.junit.jupiter.api.Test
import org.koin.test.get
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val RED = 0xFFFF0000.toInt()
private const val BLUE = 0xFF0000FF.toInt()
private const val STEEL_BLUE = 0xFF336699.toInt()

class AndroidForExtensionsTest : AndroidEnvironmentTest() {
    private val context: Context = get<CustomContext>()

    private fun pngWithRedCorner(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, RED)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test
    fun `an extension gets the readers for JSON and ProtoBuf that Mihon gives it`() {
        assertNotNull(Injekt.get<Json>())
        assertNotNull(Injekt.get<ProtoBuf>())
    }

    @Test
    fun `a full cache forgets what was not used for longest`() {
        val cache = LruCache<String, String>(2)
        cache.put("first", "1")
        cache.put("second", "2")
        cache.get("first")
        cache.put("third", "3")

        assertEquals(mapOf("first" to "1", "third" to "3"), cache.snapshot())
    }

    @Test
    fun `work for the main dispatcher runs on the main thread`() = runBlocking {
        assertSame(Looper.getMainLooper(), withContext(Dispatchers.Main) { Looper.myLooper() })
        assertSame(Looper.getMainLooper(), context.mainLooper)
    }

    @Test
    fun `an extension can ask how dense the screen is`() {
        assertEquals(1f, context.resources.displayMetrics.density)
    }

    @Test
    fun `the network is there and reaches the internet`() {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        val abilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)

        assertTrue(abilities.hasCapability(NET_CAPABILITY_INTERNET))
    }

    @Test
    fun `an extension can ask for the size of an image without decoding it`() {
        val png = pngWithRedCorner(width = 40, height = 30)
        val onlyTheSize = BitmapFactory.Options().apply { inJustDecodeBounds = true }

        assertNull(BitmapFactory.decodeByteArray(png, 0, png.size, onlyTheSize))

        assertEquals(40 to 30, onlyTheSize.outWidth to onlyTheSize.outHeight)
    }

    @Test
    fun `an extension can read and change single pixels of an image`() {
        val png = pngWithRedCorner(width = 2, height = 1)
        val image = BitmapFactory.decodeByteArray(png, 0, png.size)

        assertEquals(RED, image.getPixel(0, 0))

        val copy = Bitmap.createBitmap(intArrayOf(RED, RED), 2, 1, image.config!!)
        copy.setPixel(1, 0, BLUE)

        assertEquals(listOf(RED, BLUE), listOf(copy.getPixel(0, 0), copy.getPixel(1, 0)))
    }

    @Test
    fun `a color survives the way to hue, saturation and brightness and back`() {
        val hueSaturationBrightness = FloatArray(3)
        Color.colorToHSV(STEEL_BLUE, hueSaturationBrightness)

        assertEquals(210f, hueSaturationBrightness[0])
        assertEquals(STEEL_BLUE, Color.HSVToColor(hueSaturationBrightness))
    }

    @Test
    fun `text can be read from HTML the way newer Android asks for it`() {
        assertEquals("Chapter 7", Html.fromHtml("<b>Chapter</b> 7", Html.FROM_HTML_MODE_LEGACY).toString())
    }

    @Test
    fun `a layout holds the WebView that an extension puts into it`() = onMainThread {
        val webView = WebView(context)
        val layout = AbsoluteLayout(context).apply { addView(webView) }

        assertSame(webView, layout.getChildAt(0))
        assertSame(layout, webView.parent)
    }

    @Test
    fun `a set that gets smaller leaves none of its old values behind`() {
        val preferences = context.getSharedPreferences("smaller_set", Context.MODE_PRIVATE)
        preferences.edit().putStringSet("genres", setOf("action", "drama", "horror")).commit()
        preferences.edit().putStringSet("genres", setOf("action")).commit()

        assertEquals(setOf("genres.0", "genres.size"), preferences.all.keys)
    }
}
