/*
 * Copyright (C) 2026 crDroid Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.settings.iconsize

import android.content.Context
import android.os.Bundle
import com.android.launcher3.LauncherFiles
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.settings.preferences.CustomSeekBarPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import java.text.NumberFormat

/** Edits the icon and font sizes below a live preview of icons with their labels. */
class IconSizeSettingsFragment : SettingsBasePreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = LauncherFiles.SHARED_PREFERENCES_KEY
        setPreferencesFromResource(R.xml.launcher_icon_size_preferences, rootKey)

        val preview = findPreference<IconSizePreviewPreference>(KEY_PREVIEW) ?: return
        findPreference<CustomSeekBarPreference>(LauncherPrefs.ICON_SIZE.sharedPrefKey)?.apply {
            preview.maxIconScale = max
            setOnValueDraggedListener { preview.iconScale = it }
            setOnPreferenceChangeListener { _, newValue ->
                preview.iconScale = newValue as Int
                true
            }
        }
        findPreference<CustomSeekBarPreference>(LauncherPrefs.FONT_SIZE.sharedPrefKey)?.apply {
            preview.maxFontScale = max
            setOnValueDraggedListener { preview.fontScale = it }
            setOnPreferenceChangeListener { _, newValue ->
                preview.fontScale = newValue as Int
                true
            }
        }
    }

    companion object {
        private const val KEY_PREVIEW = "icon_size_preview"

        /** Returns the icon and font sizes in use, for display as a summary. */
        @JvmStatic
        fun getSummary(context: Context): String {
            val format = NumberFormat.getPercentInstance()
            return context.getString(
                R.string.icon_font_size_summary,
                format.format(LauncherPrefs.ICON_SIZE.get(context) / 100f),
                format.format(LauncherPrefs.FONT_SIZE.get(context) / 100f),
            )
        }
    }
}
