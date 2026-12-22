package moe.radar.mihon_gateway.service

import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import moe.radar.mihon_gateway.proto.GetSourcePreferencesResponse
import moe.radar.mihon_gateway.proto.SourcePreference
import moe.radar.mihon_gateway.proto.SourcePreferenceKt
import moe.radar.mihon_gateway.proto.checkBoxPreference
import moe.radar.mihon_gateway.proto.editTextPreference
import moe.radar.mihon_gateway.proto.getSourcePreferencesResponse
import moe.radar.mihon_gateway.proto.listPreference
import moe.radar.mihon_gateway.proto.multiSelectListPreference
import moe.radar.mihon_gateway.proto.sourcePreference
import moe.radar.mihon_gateway.proto.switchPreference

fun toProto(screen: PreferenceScreen): GetSourcePreferencesResponse = getSourcePreferencesResponse {
    preferences += screen.preferences.filter { it.key != null }.map(::toProto).filter(::canBeChanged)
}

private fun canBeChanged(preference: SourcePreference): Boolean =
    preference.preferenceCase != SourcePreference.PreferenceCase.PREFERENCE_NOT_SET

private fun toProto(preference: Preference): SourcePreference = sourcePreference {
    key = preference.key
    title = preference.title?.toString().orEmpty()
    summary = preference.summary?.toString().orEmpty()
    visible = preference.visible
    copyKindAndValueFrom(preference)
}

private fun SourcePreferenceKt.Dsl.copyKindAndValueFrom(preference: Preference) {
    when (preference) {
        is SwitchPreferenceCompat -> switchPreference = switchPreference {
            currentValue = preference.currentValue as Boolean
        }
        is CheckBoxPreference -> checkBoxPreference = checkBoxPreference {
            currentValue = preference.currentValue as Boolean
        }
        is EditTextPreference -> editTextPreference = editTextPreference {
            currentValue = preference.currentValue as String? ?: ""
        }
        is ListPreference -> listPreference = listPreference {
            currentValue = preference.currentValue as String? ?: ""
            entries += preference.entries.orEmpty().map { it.toString() }
            entryValues += preference.entryValues.orEmpty().map { it.toString() }
        }
        is MultiSelectListPreference -> multiSelectListPreference = multiSelectListPreference {
            currentValue += (preference.currentValue as Set<*>?).orEmpty().map { it.toString() }
            entries += preference.entries.orEmpty().map { it.toString() }
            entryValues += preference.entryValues.orEmpty().map { it.toString() }
        }
    }
}
