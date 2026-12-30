package moe.radar.mihon_gateway.network

import android.content.SharedPreferences
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey

// SiteRequestTracing carries this context from newCall to OkHttp's worker, including for shared clients.
val CALLING_SOURCE = ContextKey.named<Long>("calling source")

class SourceProxies(
    private val choices: SharedPreferences,
    private val byDefault: Boolean,
    private val pool: ProxyPool,
) {
    val description: String
        get() {
            val rotation = pool.current?.rotation ?: return "No proxies"
            return when {
                rotation.proxies.size == 1 -> "Single proxy"
                rotation.rotateEvery == null -> "Fixed proxy"
                else -> "${rotation.rotateEvery.inWholeMinutes} min"
            }
        }

    @Synchronized
    fun enabled(sourceId: Long): Boolean = choices.getBoolean(sourceId.toString(), byDefault)

    @Synchronized
    fun setEnabled(sourceId: Long, enabled: Boolean) {
        val key = sourceId.toString()
        val before = if (choices.contains(key)) choices.getBoolean(key, false) else null
        if (!choices.edit().putBoolean(key, enabled).commit()) {
            val restore = choices.edit()
            if (before == null) restore.remove(key) else restore.putBoolean(key, before)
            restore.commit()
            error("Could not save proxy settings")
        }
    }

    fun forCall(context: Context = Context.current()): SiteProxySelector? {
        val source = context.get(CALLING_SOURCE)
        val useProxy = source?.let(::enabled) ?: byDefault
        if (!useProxy) return null
        return pool.current ?: throw ProxyDown("No proxies configured")
    }
}
