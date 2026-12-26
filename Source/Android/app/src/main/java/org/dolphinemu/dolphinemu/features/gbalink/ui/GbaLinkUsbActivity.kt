// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.app.Activity
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.core.content.IntentCompat
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkPreferences
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkUsb

/**
 * Android starts this when the phone is plugged into the GBA Link bridge and Dolphin is picked to
 * handle it. It only hands the cable to [GbaLinkActivity], which stays private to the app.
 */
class GbaLinkUsbActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val accessory = IntentCompat.getParcelableExtra(
            intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java
        )
        if (intent.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED &&
            accessory != null &&
            GbaLinkUsb.isGbaLink(accessory)
        ) {
            GbaLinkActivity.launch(
                this, accessory, GbaLinkPreferences.gbaPort, GbaLinkPreferences.haptics
            )
        }
        finish()
    }
}
