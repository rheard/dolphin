// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

/**
 * The protocol between GBA Link and the GBA Link bridge, which runs next to Dolphin on a computer
 * or Steam Deck and relays an integrated GBA's screen and buttons.
 *
 * Messages travel over a byte stream (TCP over WiFi, or a USB accessory): a little-endian u32
 * length of what follows, a kind byte and the payload. Text payloads are JSON. Binary payloads are
 * frames from the bridge, and button states and frame acknowledgements from the app.
 */
object GbaLinkProtocol {
    const val VERSION = 1

    /** TCP port the bridge listens on for this app, unless something else had taken it. */
    const val DEFAULT_PORT = 47120

    /** UDP port the bridge broadcasts its announcements to, once a second. */
    const val DISCOVERY_PORT = 47130

    const val KIND_TEXT = 1
    const val KIND_BINARY = 2

    /**
     * Over USB, each message starts with these bytes. The cable stays connected when either end
     * restarts, so the other end may join a stream mid-message; it skips to the next marker.
     */
    val SYNC_MARKER = byteArrayOf(0x47, 0x42, 0x41, 0x4C) // "GBAL"

    /** Far above a raw 240x160 frame, low enough to reject garbage early. */
    const val MAX_MESSAGE_SIZE = 1 shl 20

    /** Binary message types. */
    const val TYPE_FRAME = 1
    const val TYPE_INPUT = 0x10
    const val TYPE_ACK = 0x11

    /** Frame header: type, GBA port, width (u16), height (u16), encoding, 0, sequence (u32). */
    const val FRAME_HEADER_SIZE = 12
    const val ENCODING_RAW = 0
    const val ENCODING_ZLIB = 1
}

/** GBA buttons in the GBA's own bit order, which the bridge and Dolphin's GBA pad also use. */
object GbaButton {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val SELECT = 1 shl 2
    const val START = 1 shl 3
    const val RIGHT = 1 shl 4
    const val LEFT = 1 shl 5
    const val UP = 1 shl 6
    const val DOWN = 1 shl 7
    const val R = 1 shl 8
    const val L = 1 shl 9
}
