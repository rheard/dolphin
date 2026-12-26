// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.dolphinemu.dolphinemu.utils.Log
import org.json.JSONException
import org.json.JSONObject

/** A GBA Link bridge announcing itself on the local network. */
data class GbaLinkBridge(val name: String, val host: String, val port: Int)

/** Listens for the announcements the bridge broadcasts once a second. */
object GbaLinkDiscovery {
    private const val FORGET_AFTER_MS = 4000L
    private const val RECEIVE_TIMEOUT_MS = 1000
    private const val RETRY_DELAY_MS = 3000L

    /**
     * The bridges heard from in the last few seconds. Listens only while collected, and keeps
     * retrying if listening fails (for example before the local network permission is granted).
     */
    fun bridges(context: Context): Flow<List<GbaLinkBridge>> = flow {
        val wifiManager =
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager?
        // Some devices drop broadcast packets to save power unless an app holds this lock.
        val lock = wifiManager?.createMulticastLock("Dolphin GBA Link discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            while (true) {
                try {
                    DatagramSocket(null as SocketAddress?).use { socket ->
                        socket.reuseAddress = true
                        socket.broadcast = true
                        socket.soTimeout = RECEIVE_TIMEOUT_MS
                        socket.bind(InetSocketAddress(GbaLinkProtocol.DISCOVERY_PORT))

                        val seen = LinkedHashMap<String, Pair<GbaLinkBridge, Long>>()
                        val buffer = ByteArray(2048)
                        var emitted: List<GbaLinkBridge>? = null
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val packet = DatagramPacket(buffer, buffer.size)
                            try {
                                socket.receive(packet)
                                parse(packet)?.let {
                                    seen[it.host] = it to SystemClock.elapsedRealtime()
                                }
                            } catch (_: SocketTimeoutException) {
                            }
                            val now = SystemClock.elapsedRealtime()
                            seen.entries.removeAll { now - it.value.second > FORGET_AFTER_MS }
                            val bridges = seen.values.map { it.first }
                            if (bridges != emitted) {
                                emit(bridges)
                                emitted = bridges
                            }
                        }
                    }
                } catch (e: IOException) {
                    Log.warning("[GbaLinkDiscovery] Can't listen for bridges: ${e.message}")
                } catch (e: SecurityException) {
                    Log.warning("[GbaLinkDiscovery] Not allowed to listen for bridges: ${e.message}")
                }
                emit(emptyList())
                delay(RETRY_DELAY_MS)
            }
        } finally {
            lock?.release()
        }
    }.flowOn(Dispatchers.IO)

    private fun parse(packet: DatagramPacket): GbaLinkBridge? {
        return try {
            val json = JSONObject(
                String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
            )
            if (json.optString("service") != "gbalink") return null
            val host = packet.address?.hostAddress ?: return null
            GbaLinkBridge(
                name = json.optString("name").ifBlank { host },
                host = host,
                port = json.optInt("native_port", GbaLinkProtocol.DEFAULT_PORT),
            )
        } catch (_: JSONException) {
            null
        }
    }
}
