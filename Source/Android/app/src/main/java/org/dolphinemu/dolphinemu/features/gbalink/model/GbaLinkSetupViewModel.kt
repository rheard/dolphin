// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.dolphinemu.dolphinemu.DolphinApplication

class GbaLinkSetupViewModel : ViewModel() {
    private val _bridges = MutableStateFlow<List<GbaLinkBridge>>(emptyList())
    val bridges: StateFlow<List<GbaLinkBridge>> = _bridges.asStateFlow()

    private val _gbaPort = MutableStateFlow(GbaLinkPreferences.gbaPort)
    val gbaPort: StateFlow<Int> = _gbaPort.asStateFlow()

    private val _address = MutableStateFlow(GbaLinkPreferences.address)
    val address: StateFlow<String> = _address.asStateFlow()

    private val _addressError = MutableStateFlow(false)
    val addressError: StateFlow<Boolean> = _addressError.asStateFlow()

    private val _haptics = MutableStateFlow(GbaLinkPreferences.haptics)
    val haptics: StateFlow<Boolean> = _haptics.asStateFlow()

    private val _usbAttached = MutableStateFlow(false)
    val usbAttached: StateFlow<Boolean> = _usbAttached.asStateFlow()

    fun setUsbAttached(attached: Boolean) {
        _usbAttached.value = attached
    }

    /** Listens for bridges until cancelled; run it while the screen is visible. */
    suspend fun discoverBridges() {
        GbaLinkDiscovery.bridges(DolphinApplication.getAppContext()).collect { _bridges.value = it }
    }

    fun setGbaPort(port: Int) {
        _gbaPort.value = port
        GbaLinkPreferences.gbaPort = port
    }

    fun setAddress(address: String) {
        _address.value = address
        _addressError.value = false
        GbaLinkPreferences.address = address.trim()
    }

    fun setHaptics(enabled: Boolean) {
        _haptics.value = enabled
        GbaLinkPreferences.haptics = enabled
    }

    /** The typed address as host and port, or null (and an error shown) if it can't be one. */
    fun typedBridge(): GbaLinkBridge? {
        val bridge = parseAddress(_address.value)
        _addressError.value = bridge == null
        return bridge
    }

    companion object {
        /** Accepts "host" or "host:port". */
        fun parseAddress(text: String): GbaLinkBridge? {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val colon = trimmed.lastIndexOf(':')
            if (colon < 0) return GbaLinkBridge(trimmed, trimmed, GbaLinkProtocol.DEFAULT_PORT)
            val host = trimmed.substring(0, colon)
            val port = trimmed.substring(colon + 1).toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) return null
            return GbaLinkBridge(host, host, port)
        }
    }
}
