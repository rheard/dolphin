// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.model

import android.content.Context
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.min

/**
 * GBA Link over a USB cable. When the phone is plugged into a computer or Steam Deck running the
 * bridge, the bridge switches it to Android Open Accessory mode and names itself with these
 * strings. Android then offers to open Dolphin, because res/xml/gba_link_accessory_filter.xml
 * matches them.
 */
object GbaLinkUsb {
    const val MANUFACTURER = "Dolphin Emulator"
    const val MODEL = "GBA Link"

    fun isGbaLink(accessory: UsbAccessory): Boolean =
        accessory.manufacturer == MANUFACTURER && accessory.model == MODEL

    fun usbManager(context: Context): UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as UsbManager?

    /** The bridge's accessory, if the phone is plugged into one. */
    fun attachedAccessory(context: Context): UsbAccessory? =
        usbManager(context)?.accessoryList?.firstOrNull(::isGbaLink)

    fun isAttached(context: Context, accessory: UsbAccessory): Boolean =
        usbManager(context)?.accessoryList?.contains(accessory) == true
}

class UsbAccessoryTransport private constructor(
    private val descriptor: ParcelFileDescriptor,
) : GbaLinkTransport {
    override val input: InputStream = AccessoryInputStream(FileInputStream(descriptor.fileDescriptor))
    override val output: OutputStream = FileOutputStream(descriptor.fileDescriptor)

    // USB has bandwidth to spare, so frames come raw and skip the time spent compressing them.
    override val compressFrames = false
    override val syncMarkers = true

    override fun close() = descriptor.close()

    companion object {
        @Throws(IOException::class)
        fun open(context: Context, accessory: UsbAccessory): UsbAccessoryTransport {
            val usbManager = GbaLinkUsb.usbManager(context) ?: throw IOException("No USB support")
            if (!usbManager.hasPermission(accessory)) throw IOException("No permission for the cable")
            // Fails while an earlier session's read is still pending; the caller retries.
            val descriptor = usbManager.openAccessory(accessory)
                ?: throw IOException("The cable is busy or gone")
            return UsbAccessoryTransport(descriptor)
        }
    }
}

/**
 * Reads the accessory in whole 16 KiB transfers. Android's accessory driver can drop the part of
 * a USB transfer that doesn't fit the read it was asked for, so this never asks for less.
 */
private class AccessoryInputStream(private val stream: FileInputStream) : InputStream() {
    private val buffer = ByteArray(16384)
    private var position = 0
    private var limit = 0

    override fun read(): Int {
        if (!fill()) return -1
        return buffer[position++].toInt() and 0xff
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!fill()) return -1
        val count = min(length, limit - position)
        System.arraycopy(buffer, position, bytes, offset, count)
        position += count
        return count
    }

    override fun available(): Int = limit - position

    override fun close() = stream.close()

    private fun fill(): Boolean {
        while (position >= limit) {
            val count = stream.read(buffer, 0, buffer.size)
            if (count < 0) return false
            position = 0
            limit = count // 0 for a zero-length packet; just read again
        }
        return true
    }
}
