// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkBridge
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkSetupViewModel
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkUsb
import org.dolphinemu.dolphinemu.ui.main.ThemeProvider
import org.dolphinemu.dolphinemu.ui.theme.DolphinTheme
import org.dolphinemu.dolphinemu.utils.ThemeHelper

/** Picks a bridge (on the network or the USB cable) and a GBA port, then starts [GbaLinkActivity]. */
class GbaLinkSetupActivity : AppCompatActivity(), ThemeProvider {
    override var themeId: Int = 0

    private val viewModel: GbaLinkSetupViewModel by viewModels()

    private var permissionReceiver: BroadcastReceiver? = null

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshUsb()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.discoverBridges() }
        }

        setContent {
            DolphinTheme {
                GbaLinkSetupScreen(
                    onBackClicked = { finish() },
                    usbAttached = viewModel.usbAttached.collectAsState().value,
                    onUsbClicked = ::startUsbSession,
                    bridges = viewModel.bridges.collectAsState().value,
                    onBridgeClicked = ::startSession,
                    gbaPort = viewModel.gbaPort.collectAsState().value,
                    onGbaPortChanged = viewModel::setGbaPort,
                    address = viewModel.address.collectAsState().value,
                    addressError = viewModel.addressError.collectAsState().value,
                    onAddressChanged = viewModel::setAddress,
                    onConnectClicked = { viewModel.typedBridge()?.let(::startSession) },
                    haptics = viewModel.haptics.collectAsState().value,
                    onHapticsChanged = viewModel::setHaptics,
                )
            }
        }
    }

    private fun startSession(bridge: GbaLinkBridge) {
        GbaLinkActivity.launch(this, bridge, viewModel.gbaPort.value, viewModel.haptics.value)
    }

    /**
     * Plugged in, but Android's offer to open Dolphin was dismissed (or the app was already open):
     * ask for the cable here instead.
     */
    private fun startUsbSession() {
        val accessory = GbaLinkUsb.attachedAccessory(this)
        val usbManager = GbaLinkUsb.usbManager(this)
        if (accessory == null || usbManager == null) {
            refreshUsb()
            return
        }
        if (usbManager.hasPermission(accessory)) {
            GbaLinkActivity.launch(this, accessory, viewModel.gbaPort.value, viewModel.haptics.value)
            return
        }
        if (permissionReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                unregisterReceiver(this)
                permissionReceiver = null
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    startUsbSession()
                }
            }
        }
        permissionReceiver = receiver
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val request = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags
        )
        usbManager.requestPermission(accessory, request)
    }

    private fun refreshUsb() {
        viewModel.setUsbAttached(GbaLinkUsb.attachedAccessory(this) != null)
    }

    override fun setTheme(themeId: Int) {
        super.setTheme(themeId)
        this.themeId = themeId
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            detachReceiver,
            IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onResume() {
        ThemeHelper.setCorrectTheme(this)
        super.onResume()
        refreshUsb()
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(detachReceiver)
    }

    override fun onDestroy() {
        super.onDestroy()
        permissionReceiver?.let { unregisterReceiver(it) }
        permissionReceiver = null
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "org.dolphinemu.dolphinemu.GBA_LINK_USB_PERMISSION"

        @JvmStatic
        fun launch(context: Context) {
            context.startActivity(Intent(context, GbaLinkSetupActivity::class.java))
        }
    }
}
