// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import android.os.SystemClock
import java.io.DataInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.Inflater
import org.dolphinemu.dolphinemu.BuildConfig
import org.json.JSONException
import org.json.JSONObject

/**
 * One session with the bridge over a [GbaLinkTransport]: it receives the GBA's screen and sends
 * the buttons. A reader thread handles everything that arrives and a writer thread everything that
 * leaves, so the UI thread never touches the network.
 */
class GbaLinkClient(
    private val transport: GbaLinkTransport,
    private val gbaPort: Int,
    private val listener: Listener,
) {
    interface Listener {
        /** The bridge accepted the session. */
        fun onConnected()

        /**
         * The GBA's state: "waiting" (nothing from Dolphin yet), "live" or "stopped". The source is
         * "dolphin", or "test" for the bridge's test pattern.
         */
        fun onStatus(state: String, source: String?)

        /** A frame in RGB565, little endian, row by row. Called on the reader thread. */
        fun onFrame(pixels: ByteArray, offset: Int, width: Int, height: Int)

        fun onRoundTrip(milliseconds: Int)

        /** The session ended, with null after [close]. Called once, from any thread. */
        fun onDisconnected(error: Exception?)
    }

    private val outgoing = LinkedBlockingQueue<ByteArray>()
    private val disconnected = AtomicBoolean(false)
    private val sync = transport.syncMarkers

    @Volatile
    private var buttons = 0

    @Volatile
    private var closed = false

    private var writer: Thread? = null

    // Only touched by the reader thread.
    private var pixels = ByteArray(240 * 160 * 2)

    fun start() {
        sendHello()
        writer = Thread(::writeLoop, "GBA Link writer").apply { start() }
        Thread(::readLoop, "GBA Link reader").start()
    }

    private fun sendHello() {
        sendText(
            JSONObject()
                .put("type", "hello")
                .put("version", GbaLinkProtocol.VERSION)
                .put("port", gbaPort)
                .put("compress", transport.compressFrames)
                .put("client", "Dolphin ${BuildConfig.VERSION_NAME}")
        )
    }

    /** Sends the buttons now if they changed. They're also resent regularly as a heartbeat. */
    fun setButtons(mask: Int) {
        if (mask != buttons) {
            buttons = mask
            outgoing.offer(buttonsMessage())
        }
    }

    fun close() {
        if (closed) return
        closed = true
        if (sync) {
            // Over USB the bridge answers a goodbye. That answer ends this end's pending read, which
            // the accessory driver needs before the cable can be opened again.
            Thread({
                try {
                    transport.output.write(textMessage(JSONObject().put("type", "bye")))
                } catch (_: IOException) {
                }
                SystemClock.sleep(BYE_GRACE_MS)
                closeQuietly()
            }, "GBA Link closer").start()
        } else {
            closeQuietly()
        }
        reportDisconnected(null)
    }

    private fun fail(error: Exception) {
        if (closed) return
        closed = true
        closeQuietly()
        reportDisconnected(error)
    }

    private fun closeQuietly() {
        try {
            transport.close()
        } catch (_: IOException) {
        }
        writer?.interrupt()
    }

    private fun reportDisconnected(error: Exception?) {
        if (disconnected.compareAndSet(false, true)) {
            listener.onDisconnected(error)
        }
    }

    private fun readLoop() {
        val input = DataInputStream(transport.input)
        val header = ByteArray(5)
        var payload = ByteArray(1 shl 16)
        val inflater = Inflater()
        try {
            while (!closed) {
                if (sync) skipToMarker(input)
                input.readFully(header)
                val length = readU32(header, 0)
                if (length < 1 || length > GbaLinkProtocol.MAX_MESSAGE_SIZE) {
                    if (sync) continue // Joined mid-stream; find the next message.
                    throw IOException("Bad message length $length")
                }
                val size = length - 1
                if (payload.size < size) payload = ByteArray(size)
                input.readFully(payload, 0, size)
                when (header[4].toInt() and 0xff) {
                    GbaLinkProtocol.KIND_TEXT ->
                        handleText(String(payload, 0, size, StandardCharsets.UTF_8))

                    GbaLinkProtocol.KIND_BINARY -> handleBinary(payload, size, inflater)
                }
            }
        } catch (e: Exception) {
            fail(e)
        } finally {
            inflater.end()
        }
    }

    private fun skipToMarker(input: DataInputStream) {
        val marker = GbaLinkProtocol.SYNC_MARKER
        var matched = 0
        while (matched < marker.size) {
            val byte = input.readByte()
            matched = when (byte) {
                marker[matched] -> matched + 1
                marker[0] -> 1
                else -> 0
            }
        }
    }

    private fun handleText(text: String) {
        val message = try {
            JSONObject(text)
        } catch (e: JSONException) {
            if (sync) return // Garbage from joining mid-stream.
            throw e
        }
        when (message.optString("type")) {
            "hello" -> listener.onConnected()
            // The bridge restarted, or met this session mid-way: start over.
            "reset" -> sendHello()
            "status" -> listener.onStatus(
                message.optString("state"),
                if (message.isNull("source")) null else message.optString("source"),
            )

            "pong" -> {
                val sent = message.optDouble("t", Double.NaN)
                if (!sent.isNaN()) {
                    listener.onRoundTrip((nowMillis() - sent).toInt().coerceAtLeast(0))
                }
            }
        }
    }

    private fun handleBinary(payload: ByteArray, size: Int, inflater: Inflater) {
        if (size < GbaLinkProtocol.FRAME_HEADER_SIZE ||
            payload[0].toInt() != GbaLinkProtocol.TYPE_FRAME
        ) {
            return
        }
        val width = readU16(payload, 2)
        val height = readU16(payload, 4)
        val encoding = payload[6].toInt() and 0xff
        sendAck(readU32(payload, 8))

        val frameSize = width * height * 2
        if (frameSize == 0 || frameSize > GbaLinkProtocol.MAX_MESSAGE_SIZE) return
        val dataStart = GbaLinkProtocol.FRAME_HEADER_SIZE
        val dataSize = size - dataStart
        when (encoding) {
            GbaLinkProtocol.ENCODING_RAW -> if (dataSize >= frameSize) {
                listener.onFrame(payload, dataStart, width, height)
            }

            GbaLinkProtocol.ENCODING_ZLIB -> {
                if (pixels.size < frameSize) pixels = ByteArray(frameSize)
                inflater.reset()
                inflater.setInput(payload, dataStart, dataSize)
                var produced = 0
                while (produced < frameSize && !inflater.finished()) {
                    val count = inflater.inflate(pixels, produced, frameSize - produced)
                    if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    produced += count
                }
                if (produced == frameSize) listener.onFrame(pixels, 0, width, height)
            }
        }
    }

    private fun writeLoop() {
        val output = transport.output
        var nextHeartbeat = 0L
        var nextPing = 0L
        try {
            while (!closed) {
                outgoing.poll(WRITER_TICK_MS, TimeUnit.MILLISECONDS)?.let { output.write(it) }
                val now = SystemClock.elapsedRealtime()
                if (now >= nextHeartbeat) {
                    // Lets the bridge release the buttons of a phone that goes quiet.
                    output.write(buttonsMessage())
                    nextHeartbeat = now + HEARTBEAT_MS
                }
                if (now >= nextPing) {
                    output.write(textMessage(JSONObject().put("type", "ping").put("t", nowMillis())))
                    nextPing = now + PING_MS
                }
            }
        } catch (_: InterruptedException) {
            // Closing.
        } catch (e: IOException) {
            fail(e)
        }
    }

    private fun buttonsMessage(): ByteArray {
        val mask = buttons
        return message(
            GbaLinkProtocol.KIND_BINARY,
            byteArrayOf(GbaLinkProtocol.TYPE_INPUT.toByte(), 0, mask.toByte(), (mask shr 8).toByte()),
        )
    }

    private fun sendAck(sequence: Int) {
        val payload = ByteArray(8)
        payload[0] = GbaLinkProtocol.TYPE_ACK.toByte()
        writeU32(payload, 4, sequence)
        outgoing.offer(message(GbaLinkProtocol.KIND_BINARY, payload))
    }

    private fun sendText(json: JSONObject) {
        outgoing.offer(textMessage(json))
    }

    private fun textMessage(json: JSONObject): ByteArray =
        message(GbaLinkProtocol.KIND_TEXT, json.toString().toByteArray(StandardCharsets.UTF_8))

    private fun message(kind: Int, payload: ByteArray): ByteArray {
        val start = if (sync) GbaLinkProtocol.SYNC_MARKER.size else 0
        val message = ByteArray(start + 5 + payload.size)
        if (sync) GbaLinkProtocol.SYNC_MARKER.copyInto(message)
        writeU32(message, start, payload.size + 1)
        message[start + 4] = kind.toByte()
        payload.copyInto(message, start + 5)
        return message
    }

    companion object {
        private const val WRITER_TICK_MS = 100L
        private const val BYE_GRACE_MS = 300L
        private const val HEARTBEAT_MS = 500L
        private const val PING_MS = 2000L

        private fun nowMillis(): Double = System.nanoTime() / 1_000_000.0

        private fun readU16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

        private fun readU32(bytes: ByteArray, offset: Int): Int =
            readU16(bytes, offset) or (readU16(bytes, offset + 2) shl 16)

        private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
            for (i in 0 until 4) bytes[offset + i] = (value shr (8 * i)).toByte()
        }
    }
}
