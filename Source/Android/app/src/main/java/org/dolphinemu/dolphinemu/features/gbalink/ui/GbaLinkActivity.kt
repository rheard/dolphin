// SPDX-License-Identifier: GPL-2.0-or-later

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaButton
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkBridge
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkClient
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkProtocol
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkTransport
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkUsb
import org.dolphinemu.dolphinemu.features.gbalink.model.TcpTransport
import org.dolphinemu.dolphinemu.features.gbalink.model.UsbAccessoryTransport
import org.dolphinemu.dolphinemu.ui.main.ThemeProvider
import org.dolphinemu.dolphinemu.ui.theme.DolphinTheme
import org.dolphinemu.dolphinemu.utils.Log
import org.dolphinemu.dolphinemu.utils.ThemeHelper

/**
 * This device as a GBA: shows the screen from the bridge and sends the buttons back, over WiFi
 * or a USB cable.
 */
class GbaLinkActivity : AppCompatActivity(), ThemeProvider {
    override var themeId: Int = 0

    // Where to connect: a bridge on the network, or the USB cable.
    private var bridge: GbaLinkBridge? = null
    private var accessory: UsbAccessory? = null
    private var gbaPort = 1
    private var hapticsEnabled = true

    private lateinit var screenView: GbaScreenView
    private lateinit var controlsView: GbaControlsView
    private lateinit var haptics: GbaHaptics

    private val uiState = MutableStateFlow(GbaLinkUiState())
    private val framesThisSecond = AtomicInteger()

    @Volatile
    private var lastHeardFromBridge = 0L

    @Volatile
    private var client: GbaLinkClient? = null
    private var connectionJob: Job? = null
    private var touchButtons = 0
    private var keyButtons = 0
    private var stickButtons = 0
    private var wifiLock: WifiManager.WifiLock? = null

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val detached = IntentCompat.getParcelableExtra(
                intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java
            )
            if (detached != null && detached == accessory) client?.close()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        haptics = GbaHaptics(this)
        screenView = GbaScreenView(this)
        controlsView = GbaControlsView(this).apply {
            onButtonsChanged = { buttons, newlyPressed ->
                touchButtons = buttons
                sendButtons()
                if (newlyPressed != 0 && hapticsEnabled) haptics.click()
            }
        }

        readTarget(intent)
        startConnecting()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1000)
                    val silent = client != null &&
                        SystemClock.elapsedRealtime() - lastHeardFromBridge > SILENCE_MS
                    uiState.update {
                        it.copy(fps = framesThisSecond.getAndSet(0), bridgeSilent = silent)
                    }
                }
            }
        }

        setContent {
            DolphinTheme {
                GbaLinkScreen(
                    screenView = screenView,
                    controlsView = controlsView,
                    state = uiState.collectAsState().value,
                )
            }
        }
    }

    /** Plugging in during a session (or a new plug-in after "Unplugged") lands here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readTarget(intent)
        startConnecting()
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
        hideSystemBars()
        if (accessory == null) acquireWifiLock()
    }

    override fun onPause() {
        super.onPause()
        releaseWifiLock()
        controlsView.releaseAll()
        keyButtons = 0
        stickButtons = 0
        sendButtons()
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(detachReceiver)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        super.onDestroy()
        screenView.release()
    }

    private fun readTarget(intent: Intent) {
        accessory = IntentCompat.getParcelableExtra(intent, EXTRA_ACCESSORY, UsbAccessory::class.java)
        bridge = if (accessory == null) {
            GbaLinkBridge(
                name = intent.getStringExtra(EXTRA_NAME) ?: "",
                host = intent.getStringExtra(EXTRA_HOST) ?: "",
                port = intent.getIntExtra(EXTRA_PORT, GbaLinkProtocol.DEFAULT_PORT),
            )
        } else {
            null
        }
        gbaPort = intent.getIntExtra(EXTRA_GBA_PORT, gbaPort)
        hapticsEnabled = intent.getBooleanExtra(EXTRA_HAPTICS, hapticsEnabled)
        uiState.update {
            it.copy(usb = accessory != null, bridgeName = bridge?.name ?: "", gbaPort = gbaPort)
        }
        if (accessory != null) releaseWifiLock()
    }

    private fun startConnecting() {
        connectionJob?.cancel()
        connectionJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { stayConnected() }
        }
    }

    /**
     * Connects, and reconnects whenever the link drops, until the activity stops. Over USB it
     * stops when the cable is pulled; plugging back in brings a new intent.
     */
    private suspend fun stayConnected() {
        uiState.update { it.copy(connection = GbaLinkUiState.Connection.CONNECTING) }
        var retryDelay = FIRST_RETRY_DELAY_MS
        while (true) {
            val transport = openTransport()
            if (transport != null) {
                val ended = CompletableDeferred<Exception?>()
                val newClient = GbaLinkClient(transport, gbaPort, listenerFor(ended))
                client = newClient
                lastHeardFromBridge = SystemClock.elapsedRealtime()
                newClient.start()
                sendButtons()
                try {
                    ended.await()?.let { Log.info("[GbaLinkActivity] Lost the bridge: ${it.message}") }
                    retryDelay = FIRST_RETRY_DELAY_MS
                } finally {
                    client = null
                    newClient.close()
                }
            }
            val cable = accessory
            if (cable != null && !GbaLinkUsb.isAttached(this, cable)) {
                uiState.update { it.copy(connection = GbaLinkUiState.Connection.UNPLUGGED) }
                return
            }
            uiState.update { it.copy(connection = GbaLinkUiState.Connection.RECONNECTING) }
            delay(retryDelay)
            retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
        }
    }

    private suspend fun openTransport(): GbaLinkTransport? {
        val cable = accessory
        val network = bridge
        var transport: GbaLinkTransport? = null
        try {
            withContext(Dispatchers.IO) {
                transport = when {
                    cable != null -> UsbAccessoryTransport.open(this@GbaLinkActivity, cable)
                    network != null -> TcpTransport.connect(network.host, network.port)
                    else -> null
                }
            }
            return transport
        } catch (e: IOException) {
            Log.info("[GbaLinkActivity] Can't connect: ${e.message}")
        } catch (e: SecurityException) {
            Log.warning("[GbaLinkActivity] Not allowed to connect: ${e.message}")
        } catch (e: CancellationException) {
            transport?.close()
            throw e
        }
        return null
    }

    private fun listenerFor(ended: CompletableDeferred<Exception?>) =
        object : GbaLinkClient.Listener {
            override fun onConnected() {
                heardFromBridge()
                uiState.update { it.copy(connection = GbaLinkUiState.Connection.CONNECTED) }
            }

            override fun onStatus(state: String, source: String?) {
                heardFromBridge()
                uiState.update { it.copy(gbaState = state, testPattern = source == "test") }
            }

            override fun onFrame(pixels: ByteArray, offset: Int, width: Int, height: Int) {
                heardFromBridge()
                framesThisSecond.incrementAndGet()
                screenView.submitFrame(pixels, offset, width, height)
            }

            override fun onRoundTrip(milliseconds: Int) {
                heardFromBridge()
                uiState.update { it.copy(roundTripMs = milliseconds) }
            }

            override fun onDisconnected(error: Exception?) {
                ended.complete(error)
            }
        }

    private fun heardFromBridge() {
        lastHeardFromBridge = SystemClock.elapsedRealtime()
    }

    private fun sendButtons() {
        client?.setButtons(touchButtons or keyButtons or stickButtons)
    }

    // A controller paired with the phone works too. Face buttons go by position: the bottom one is
    // the GBA's B and the right one its A.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val flag = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> GbaButton.B
            KeyEvent.KEYCODE_BUTTON_B -> GbaButton.A
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> GbaButton.L
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> GbaButton.R
            KeyEvent.KEYCODE_BUTTON_START -> GbaButton.START
            KeyEvent.KEYCODE_BUTTON_SELECT -> GbaButton.SELECT
            KeyEvent.KEYCODE_DPAD_UP -> GbaButton.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> GbaButton.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> GbaButton.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> GbaButton.RIGHT
            else -> return super.dispatchKeyEvent(event)
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> keyButtons = keyButtons or flag
            KeyEvent.ACTION_UP -> keyButtons = keyButtons and flag.inv()
        }
        sendButtons()
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            event.actionMasked != MotionEvent.ACTION_MOVE
        ) {
            return super.dispatchGenericMotionEvent(event)
        }
        val x = event.getAxisValue(MotionEvent.AXIS_HAT_X) + event.getAxisValue(MotionEvent.AXIS_X)
        val y = event.getAxisValue(MotionEvent.AXIS_HAT_Y) + event.getAxisValue(MotionEvent.AXIS_Y)
        var mask = 0
        if (x < -STICK_THRESHOLD) mask = mask or GbaButton.LEFT
        if (x > STICK_THRESHOLD) mask = mask or GbaButton.RIGHT
        if (y < -STICK_THRESHOLD) mask = mask or GbaButton.UP
        if (y > STICK_THRESHOLD) mask = mask or GbaButton.DOWN
        stickButtons = mask
        sendButtons()
        return true
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** Keeps WiFi out of power saving while playing, which otherwise adds lag in bursts. */
    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock != null) return
        val wifiManager =
            applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager? ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifiManager.createWifiLock(mode, "Dolphin GBA Link").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        wifiLock?.release()
        wifiLock = null
    }

    companion object {
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_ACCESSORY = "accessory"
        private const val EXTRA_GBA_PORT = "gbaPort"
        private const val EXTRA_HAPTICS = "haptics"

        private const val FIRST_RETRY_DELAY_MS = 500L
        private const val MAX_RETRY_DELAY_MS = 4000L
        private const val SILENCE_MS = 5000L
        private const val STICK_THRESHOLD = 0.5f

        /** Connects to a bridge on the network. */
        @JvmStatic
        fun launch(context: Context, bridge: GbaLinkBridge, gbaPort: Int, haptics: Boolean) {
            context.startActivity(
                Intent(context, GbaLinkActivity::class.java)
                    .putExtra(EXTRA_HOST, bridge.host)
                    .putExtra(EXTRA_PORT, bridge.port)
                    .putExtra(EXTRA_NAME, bridge.name)
                    .putExtra(EXTRA_GBA_PORT, gbaPort)
                    .putExtra(EXTRA_HAPTICS, haptics)
            )
        }

        /** Connects over the USB cable; the app must already have permission for it. */
        @JvmStatic
        fun launch(context: Context, accessory: UsbAccessory, gbaPort: Int, haptics: Boolean) {
            context.startActivity(
                Intent(context, GbaLinkActivity::class.java)
                    .putExtra(EXTRA_ACCESSORY, accessory)
                    .putExtra(EXTRA_GBA_PORT, gbaPort)
                    .putExtra(EXTRA_HAPTICS, haptics)
            )
        }
    }
}

data class GbaLinkUiState(
    val connection: Connection = Connection.CONNECTING,
    val usb: Boolean = false,
    val bridgeName: String = "",
    val gbaPort: Int = 1,
    val gbaState: String = "waiting",
    val testPattern: Boolean = false,
    val bridgeSilent: Boolean = false,
    val fps: Int = 0,
    val roundTripMs: Int? = null,
) {
    enum class Connection { CONNECTING, CONNECTED, RECONNECTING, UNPLUGGED }
}
