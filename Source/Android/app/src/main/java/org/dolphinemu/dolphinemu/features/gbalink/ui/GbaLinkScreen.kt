// SPDX-License-Identifier: GPL-2.0-or-later

@file:OptIn(ExperimentalMaterial3AdaptiveApi::class)

package org.dolphinemu.dolphinemu.features.gbalink.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import org.dolphinemu.dolphinemu.R

private val SHELL_TOP = Color(0xFF2B2E6E)
private val SHELL_BOTTOM = Color(0xFF1E2052)
private val MESSAGE_BACKGROUND = Color(0xB8050614)
private val MESSAGE_TEXT = Color(0xFFC9CBFF)
private val STATUS_TEXT = Color(0x99E3E5FF)

@Composable
fun GbaLinkScreen(
    screenView: GbaScreenView,
    controlsView: GbaControlsView,
    state: GbaLinkUiState,
) {
    val density = LocalDensity.current
    val posture = currentWindowAdaptiveInfo().windowPosture

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(SHELL_TOP, SHELL_BOTTOM)))
    ) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        // Folded halfway like a laptop: the screen goes above the hinge, the buttons below.
        val hinge = if (posture.isTabletop) {
            posture.hingeList.firstOrNull { !it.isVertical && it.isSeparating }
        } else {
            null
        }
        val layout = remember(width, height, hinge?.bounds, density.density) {
            GbaLayout.compute(width, height, density.density, hinge?.bounds?.top, hinge?.bounds?.bottom)
        }

        AndroidView(
            factory = { controlsView },
            update = { it.gbaLayout = layout },
            modifier = Modifier.fillMaxSize(),
        )

        val screenArea = with(density) {
            Modifier
                .offset { IntOffset(layout.screen.left.roundToInt(), layout.screen.top.roundToInt()) }
                .size(layout.screen.width().toDp(), layout.screen.height().toDp())
        }
        AndroidView(factory = { screenView }, modifier = screenArea)

        val message = when (state.connection) {
            GbaLinkUiState.Connection.CONNECTING -> if (state.usb) {
                stringResource(R.string.gba_link_connecting_usb)
            } else {
                stringResource(R.string.gba_link_connecting, state.bridgeName)
            }

            GbaLinkUiState.Connection.RECONNECTING -> stringResource(R.string.gba_link_reconnecting)
            GbaLinkUiState.Connection.UNPLUGGED -> stringResource(R.string.gba_link_unplugged)
            GbaLinkUiState.Connection.CONNECTED -> when {
                state.bridgeSilent -> stringResource(R.string.gba_link_bridge_silent)
                state.gbaState == "live" -> null
                state.gbaState == "stopped" -> stringResource(R.string.gba_link_stopped, state.gbaPort)
                else -> stringResource(R.string.gba_link_waiting, state.gbaPort)
            }
        }
        if (message != null) {
            Box(
                modifier = screenArea.background(MESSAGE_BACKGROUND),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = message,
                    color = MESSAGE_TEXT,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        Text(
            text = statusLine(state),
            color = STATUS_TEXT,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 4.dp),
        )
    }
}

@Composable
private fun statusLine(state: GbaLinkUiState): String {
    val parts = mutableListOf(stringResource(R.string.gba_link_status_port, state.gbaPort))
    parts += stringResource(if (state.usb) R.string.gba_link_status_usb else R.string.gba_link_status_wifi)
    if (state.connection == GbaLinkUiState.Connection.CONNECTED) {
        if (state.gbaState == "live") {
            parts += stringResource(R.string.gba_link_status_fps, state.fps)
            if (state.testPattern) parts += stringResource(R.string.gba_link_status_test_pattern)
        }
        state.roundTripMs?.let { parts += stringResource(R.string.gba_link_status_ms, it) }
    }
    return parts.joinToString(" · ")
}
