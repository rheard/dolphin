// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shows the GBA's screen with sharp pixels. Frames are drawn on a render thread of their own, as
 * soon as they arrive, so neither the network nor the UI thread waits on the display.
 */
class GbaScreenView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    private val renderThread = HandlerThread("GBA Link renderer").apply { start() }
    private val renderHandler = Handler(renderThread.looper)

    private val lock = Any()
    private var pending = ByteArray(240 * 160 * 2)
    private var pendingWidth = 0
    private var pendingHeight = 0
    private var drawScheduled = false

    // Only touched on the render thread.
    private var bitmap: Bitmap? = null
    private val paint = Paint().apply { isFilterBitmap = false }
    private val destination = Rect()

    @Volatile
    private var surfaceReady = false

    private val drawPending = Runnable {
        synchronized(lock) {
            drawScheduled = false
            val width = pendingWidth
            val height = pendingHeight
            var target = bitmap
            if (target == null || target.width != width || target.height != height) {
                target = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
                bitmap = target
            }
            // RGB565 is the bitmap's own format, so this is a plain copy.
            target.copyPixelsFromBuffer(ByteBuffer.wrap(pending, 0, width * height * 2))
        }
        render()
    }

    init {
        holder.addCallback(this)
    }

    /** Takes a frame in RGB565, little endian. Safe to call from any thread. */
    fun submitFrame(pixels: ByteArray, offset: Int, width: Int, height: Int) {
        val size = width * height * 2
        synchronized(lock) {
            if (pending.size < size) pending = ByteArray(size)
            System.arraycopy(pixels, offset, pending, 0, size)
            pendingWidth = width
            pendingHeight = height
            // A draw that's already scheduled will pick up these pixels.
            if (drawScheduled) return
            drawScheduled = true
        }
        renderHandler.post(drawPending)
    }

    fun release() {
        renderThread.quitSafely()
    }

    private fun render() {
        val frame = bitmap ?: return
        if (!surfaceReady) return
        val canvas: Canvas = try {
            holder.lockHardwareCanvas()
        } catch (_: RuntimeException) {
            null
        } ?: return
        try {
            destination.set(0, 0, canvas.width, canvas.height)
            canvas.drawBitmap(frame, null, destination, paint)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        renderHandler.post { render() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderHandler.post { render() }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        // The surface must not be drawn on after this returns, so wait out any draw in progress.
        val done = CountDownLatch(1)
        if (renderHandler.post { done.countDown() }) {
            done.await(500, TimeUnit.MILLISECONDS)
        }
    }
}
