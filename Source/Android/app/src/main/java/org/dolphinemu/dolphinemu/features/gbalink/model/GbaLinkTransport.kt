// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** A byte stream to the bridge. */
interface GbaLinkTransport : Closeable {
    val input: InputStream
    val output: OutputStream

    /** Whether to ask for compressed frames: worth it over WiFi, not over USB. */
    val compressFrames: Boolean

    /** Whether messages start with [GbaLinkProtocol.SYNC_MARKER] (USB). */
    val syncMarkers: Boolean
        get() = false
}

class TcpTransport private constructor(private val socket: Socket) : GbaLinkTransport {
    override val input: InputStream = BufferedInputStream(socket.getInputStream(), 1 shl 16)
    override val output: OutputStream = socket.getOutputStream()
    override val compressFrames = true

    override fun close() = socket.close()

    companion object {
        private const val CONNECT_TIMEOUT_MS = 4000

        // The bridge answers a ping every 2 seconds, so this much silence means the link is gone.
        private const val READ_TIMEOUT_MS = 7000

        @Throws(IOException::class)
        fun connect(host: String, port: Int): TcpTransport {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            return TcpTransport(socket)
        }
    }
}
