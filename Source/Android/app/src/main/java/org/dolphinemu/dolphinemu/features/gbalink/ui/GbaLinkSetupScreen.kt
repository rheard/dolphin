// SPDX-License-Identifier: GPL-2.0-or-later

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)

package org.dolphinemu.dolphinemu.features.gbalink.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale
import org.dolphinemu.dolphinemu.R
import org.dolphinemu.dolphinemu.features.gbalink.model.GbaLinkBridge
import org.dolphinemu.dolphinemu.ui.theme.DolphinScaffold
import org.dolphinemu.dolphinemu.ui.theme.DolphinTheme
import org.dolphinemu.dolphinemu.ui.theme.MenuSpacer
import org.dolphinemu.dolphinemu.ui.theme.OutlinedBox

@Composable
fun GbaLinkSetupScreen(
    onBackClicked: () -> Unit,
    usbAttached: Boolean,
    onUsbClicked: () -> Unit,
    bridges: List<GbaLinkBridge>,
    onBridgeClicked: (GbaLinkBridge) -> Unit,
    gbaPort: Int,
    onGbaPortChanged: (Int) -> Unit,
    address: String,
    addressError: Boolean,
    onAddressChanged: (String) -> Unit,
    onConnectClicked: () -> Unit,
    haptics: Boolean,
    onHapticsChanged: (Boolean) -> Unit,
) {
    val localNetworkPermission = rememberLocalNetworkPermission()

    DolphinScaffold(
        title = { Text(stringResource(R.string.gba_link_title)) },
        navigationIcon = {
            IconButton(onClick = onBackClicked) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.gba_link_back),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .padding(horizontal = DolphinTheme.scaffoldPadding)
                .padding(bottom = DolphinTheme.scaffoldPadding)
        ) {
            Text(
                text = stringResource(R.string.gba_link_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.secondary,
            )

            MenuSpacer()

            SectionTitle(R.string.gba_link_gba_port)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                for (port in 1..4) {
                    SegmentedButton(
                        selected = port == gbaPort,
                        onClick = { onGbaPortChanged(port) },
                        shape = SegmentedButtonDefaults.itemShape(index = port - 1, count = 4),
                    ) {
                        Text(port.toString())
                    }
                }
            }

            MenuSpacer()

            if (usbAttached) {
                SectionTitle(R.string.gba_link_plugged_in)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.gba_link_usb_cable)) },
                    supportingContent = {
                        Text(stringResource(R.string.gba_link_usb_cable_description))
                    },
                    leadingContent = { Icon(Icons.Filled.Usb, contentDescription = null) },
                    modifier = Modifier.clickable(onClick = onUsbClicked),
                )
                MenuSpacer()
            }

            SectionTitle(R.string.gba_link_found)
            if (bridges.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.gba_link_searching),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                bridges.forEach { bridge ->
                    ListItem(
                        headlineContent = { Text(bridge.name) },
                        supportingContent = { Text(bridge.host) },
                        leadingContent = { Icon(Icons.Filled.Wifi, contentDescription = null) },
                        modifier = Modifier.clickable { onBridgeClicked(bridge) },
                    )
                }
            }

            MenuSpacer()

            SectionTitle(R.string.gba_link_by_address)
            OutlinedTextField(
                value = address,
                onValueChange = onAddressChanged,
                label = { Text(stringResource(R.string.gba_link_address)) },
                placeholder = { Text(stringResource(R.string.gba_link_address_hint)) },
                isError = addressError,
                supportingText = if (addressError) {
                    { Text(stringResource(R.string.gba_link_address_invalid)) }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { onConnectClicked() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onConnectClicked, enabled = address.isNotBlank()) {
                Text(stringResource(R.string.gba_link_connect))
            }

            MenuSpacer()

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onHapticsChanged(!haptics) }
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.gba_link_haptics),
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = haptics, onCheckedChange = onHapticsChanged)
            }

            if (localNetworkPermission != null && !localNetworkPermission.status.isGranted) {
                MenuSpacer()
                LocalNetworkPermissionInfo(localNetworkPermission)
            }

            MenuSpacer()

            Text(
                text = stringResource(R.string.gba_link_bridge_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}

@Composable
private fun SectionTitle(@StringRes textId: Int) {
    Text(
        text = stringResource(textId),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/** Android 17 asks before apps reach the local network, which is all GBA Link uses. */
@Composable
private fun rememberLocalNetworkPermission(): PermissionState? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return null
    val permission = rememberPermissionState(Manifest.permission.ACCESS_LOCAL_NETWORK)
    LaunchedEffect(Unit) {
        if (!permission.status.isGranted && !permission.status.shouldShowRationale) {
            permission.launchPermissionRequest()
        }
    }
    return permission
}

@Composable
private fun LocalNetworkPermissionInfo(permission: PermissionState) {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }

    OutlinedBox(
        label = {
            Icon(
                imageVector = Icons.Filled.Warning,
                tint = MaterialTheme.colorScheme.error,
                contentDescription = null,
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.gba_link_local_network_permission_info),
                color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = {
                    if (!asked || permission.status.shouldShowRationale) {
                        asked = true
                        permission.launchPermissionRequest()
                    } else {
                        // Denied for good: only the app's settings page can grant it now.
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        )
                    }
                },
            ) {
                Text(stringResource(R.string.gba_link_give_permission))
            }
        }
    }
}
