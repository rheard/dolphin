// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.dolphinemu.dolphinemu.DolphinApplication

/**
 * GBA Link's choices, kept with the app's other UI preferences. They don't need Dolphin's
 * emulation config, so GBA Link works before Dolphin has set up its user folder.
 */
object GbaLinkPreferences {
    private const val KEY_ADDRESS = "gbaLinkAddress"
    private const val KEY_GBA_PORT = "gbaLinkGbaPort"
    private const val KEY_HAPTICS = "gbaLinkHaptics"

    private val preferences: SharedPreferences
        get() = PreferenceManager.getDefaultSharedPreferences(DolphinApplication.getAppContext())

    /** The bridge address typed by hand, "host" or "host:port". */
    var address: String
        get() = preferences.getString(KEY_ADDRESS, "") ?: ""
        set(value) = preferences.edit { putString(KEY_ADDRESS, value) }

    /** Which GBA this device is, 1 to 4. */
    var gbaPort: Int
        get() = preferences.getInt(KEY_GBA_PORT, 1).coerceIn(1, 4)
        set(value) = preferences.edit { putInt(KEY_GBA_PORT, value.coerceIn(1, 4)) }

    var haptics: Boolean
        get() = preferences.getBoolean(KEY_HAPTICS, true)
        set(value) = preferences.edit { putBoolean(KEY_HAPTICS, value) }
}
