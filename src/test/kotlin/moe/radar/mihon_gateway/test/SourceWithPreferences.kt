package moe.radar.mihon_gateway.test

import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.sourcePreferences

private const val ID = 4242L

class SourceWithPreferences : FakeSource(name = "Site with preferences", baseUrl = storedAddress()), ConfigurableSource {
    override val id = ID

    init {
        require(baseUrl.startsWith("https://")) { "The address needs https" }
        require(storedLanguages().isNotEmpty()) { "Choose a language" }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screen.addPreference(EditTextPreference(screen.context).apply {
            key = "address"
            title = "Address"
            setDefaultValue("https://example.com")
            setOnPreferenceChangeListener { _, address -> address != "https://" }
        })
        screen.addPreference(SwitchPreferenceCompat(screen.context).apply {
            key = "hide_paid"
            title = "Hide paid chapters"
        })
        screen.addPreference(CheckBoxPreference(screen.context).apply {
            key = "small_covers"
            title = "Small covers"
            setDefaultValue(true)
        })
        screen.addPreference(ListPreference(screen.context).apply {
            key = "quality"
            title = "Quality"
            entries = arrayOf("Small", "Large")
            entryValues = arrayOf("s", "l")
            setDefaultValue("s")
        })
        screen.addPreference(MultiSelectListPreference(screen.context).apply {
            key = "languages"
            title = "Languages"
            entries = arrayOf("English", "French")
            entryValues = arrayOf("en", "fr")
            setDefaultValue(setOf("en"))
        })
    }

    companion object {
        fun forgetPreferences() = sourcePreferences("source_$ID").edit().clear().apply()
    }
}

private fun storedLanguages(): Set<String> = sourcePreferences("source_$ID").getStringSet("languages", setOf("en"))!!

private fun storedAddress(): String = sourcePreferences("source_$ID").getString("address", "https://example.com")!!
