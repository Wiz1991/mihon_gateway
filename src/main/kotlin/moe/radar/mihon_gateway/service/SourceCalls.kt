package moe.radar.mihon_gateway.service

import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.sourcePreferences
import io.github.oshai.kotlinlogging.KotlinLogging
import moe.radar.mihon_gateway.extension.ExtensionIndex
import moe.radar.mihon_gateway.extension.ExtensionInstaller
import moe.radar.mihon_gateway.extension.InstalledExtension
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.proto.GetRequestLimitResponse
import moe.radar.mihon_gateway.proto.GetSourcePreferencesResponse
import moe.radar.mihon_gateway.proto.ListSourcesResponse
import moe.radar.mihon_gateway.proto.SetSourcePreferenceRequest
import moe.radar.mihon_gateway.proto.SetSourcePreferenceRequest.ValueCase
import moe.radar.mihon_gateway.proto.Source
import moe.radar.mihon_gateway.proto.getRequestLimitResponse
import moe.radar.mihon_gateway.proto.listSourcesResponse
import moe.radar.mihon_gateway.proto.sourcePreference
import moe.radar.mihon_gateway.proto.switchPreference
import xyz.nulldev.androidcompat.androidimpl.CustomContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val NO_LIMIT = 0
private const val PROXY_ROTATION = "gateway_proxy_rotation"

class SourceCalls(
    private val index: ExtensionIndex,
    private val installed: InstalledExtensions,
    private val installer: ExtensionInstaller,
    private val network: NetworkHelper,
) {
    private val logger = KotlinLogging.logger {}

    private val whileItsPreferencesChange = ConcurrentHashMap<Long, ReentrantLock>()

    fun list(): ListSourcesResponse = listSourcesResponse {
        sources += installed.all().flatMap { extension ->
            extension.sourcesById.values.mapNotNull { toProtoOrLeaveOut(it, extension) }
        }
    }

    suspend fun preferences(sourceId: Long): GetSourcePreferencesResponse {
        val source = installed.requireSource(sourceId)
        val own = if (source is ConfigurableSource) {
            logFailure { askSource(source, "preferences") { toProto(preferenceScreen(source)) } }
        } else {
            GetSourcePreferencesResponse.getDefaultInstance()
        }
        val rotation = sourcePreference {
            key = PROXY_ROTATION
            title = "Proxy rotation"
            summary = network.sourceProxies.description
            visible = true
            switchPreference = switchPreference { currentValue = network.sourceProxies.enabled(sourceId) }
        }
        return own.toBuilder().addPreferences(0, rotation).build()
    }

    suspend fun changePreference(request: SetSourcePreferenceRequest): GetSourcePreferencesResponse {
        if (request.key == PROXY_ROTATION) {
            installed.requireSource(request.sourceId)
            if (!request.hasBoolValue()) throw refused("$PROXY_ROTATION takes a boolean")
            logFailure {
                explainFailure(::refusedBecauseOf) { network.sourceProxies.setEnabled(request.sourceId, request.boolValue) }
            }
            return preferences(request.sourceId)
        }
        val source = requireConfigurable(request.sourceId)
        val screen = logFailure { askSource(source, "preferences") { preferenceScreen(source) } }
        val preference = screen.preferences.find { it.key == request.key }
            ?: throw refused("Source ${request.sourceId} has no preference '${request.key}'")
        val value = valueFor(preference, request)

        logFailure { explainFailure(::refusedBecauseOf) { changeAndRestart(source, preference, value) } }
        return preferences(request.sourceId)
    }

    suspend fun requestLimit(sourceId: Long): GetRequestLimitResponse {
        val source = installed.requireSource(sourceId)
        return logFailure {
            askSource(source, "limit") {
                val unusedCopy = installer.newCopyOf(sourceId) as? HttpSource
                getRequestLimitResponse {
                    requestsPerMinute = unusedCopy?.let { findRequestLimit(it, network.client) } ?: NO_LIMIT
                }
            }
        }
    }

    private fun changeAndRestart(source: ConfigurableSource, preference: Preference, value: Any) =
        whileItsPreferencesChange.computeIfAbsent(source.id) { ReentrantLock() }.withLock {
            source.sourcePreferences().putBackWhenThisFails(preference.key) {
                check(preference.callChangeListener(value)) {
                    "The extension did not accept '$value' for '${preference.key}'"
                }
                preference.saveNewValue(value)
                installer.recreateSourcesWithNewPreferences(source.id)
            }
        }

    private fun toProtoOrLeaveOut(source: CatalogueSource, extension: InstalledExtension): Source? {
        val packageName = extension.release.packageName
        return runCatching { toProto(source, extension, icon = index.find(packageName)?.iconUrl.orEmpty()) }
            .onFailure { logger.warn(it) { "Left out a source of $packageName, because it could not describe itself" } }
            .getOrNull()
    }

    private fun requireConfigurable(sourceId: Long): ConfigurableSource =
        installed.requireSource(sourceId) as? ConfigurableSource ?: throw refused("Source $sourceId has no preferences")
}

private fun preferenceScreen(source: ConfigurableSource): PreferenceScreen =
    PreferenceScreen(CustomContext()).also {
        it.sharedPreferences = source.sourcePreferences()
        source.setupPreferenceScreen(it)
    }

private fun valueFor(preference: Preference, request: SetSourcePreferenceRequest): Any {
    val (type, value) = when (request.valueCase) {
        ValueCase.BOOL_VALUE -> "Boolean" to request.boolValue
        ValueCase.STRING_VALUE -> "String" to request.stringValue
        ValueCase.STRING_LIST_VALUE -> "Set<String>" to request.stringListValue.valuesList.toSet()
        else -> throw refused("No value for '${preference.key}'")
    }
    if (type != preference.defaultValueType) {
        throw refused("'${preference.key}' takes a ${preference.defaultValueType}, not a $type")
    }
    if (preference is ListPreference && preference.entryValues.orEmpty().none { it.toString() == value }) {
        throw refused("'$value' is not one of the choices for '${preference.key}'")
    }
    return value
}

private inline fun SharedPreferences.putBackWhenThisFails(key: String, change: () -> Unit) {
    val storedTexts = all.filterKeys { it == key || it.startsWith("$key.") }.mapValues { it.value.toString() }
    try {
        change()
    } catch (failure: Throwable) {
        val editor = edit().remove(key)
        storedTexts.forEach(editor::putString)
        editor.apply()
        throw failure
    }
}
