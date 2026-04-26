package com.torrentbox.personal.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrentbox.personal.BuildConfig
import com.torrentbox.personal.data.AppPrefs
import com.torrentbox.personal.data.CloudUploader
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.data.TrustedDeviceStore
import com.torrentbox.personal.service.TransferService
import com.torrentbox.personal.telemetry.Telemetry
import kotlinx.coroutines.launch
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import android.content.Intent
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val telemetryEnabled by AppPrefs.telemetryEnabled(context)
        .collectAsStateWithLifecycle(initialValue = true)
    val requirePin by AppPrefs.requirePin(context)
        .collectAsStateWithLifecycle(initialValue = true)
    val strictMode by AppPrefs.strictMode(context)
        .collectAsStateWithLifecycle(initialValue = false)
    val httpsEnabled by AppPrefs.httpsEnabled(context)
        .collectAsStateWithLifecycle(initialValue = false)
    val trustedDevices by TransferRepository.trustedDevices.collectAsStateWithLifecycle()
    var showWhatCollected by remember { mutableStateOf(false) }
    var showDisablePinConfirm by remember { mutableStateOf(false) }
    var confirmRevokeAll by remember { mutableStateOf(false) }
    var showHttpsInfo by remember { mutableStateOf(false) }
    val cloudDestUri by AppPrefs.cloudDestUri(context)
        .collectAsStateWithLifecycle(initialValue = null)
    val cloudDestLabel by AppPrefs.cloudDestLabel(context)
        .collectAsStateWithLifecycle(initialValue = null)
    val cloudAutoUpload by AppPrefs.cloudAutoUpload(context)
        .collectAsStateWithLifecycle(initialValue = true)

    val pickCloudTree = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Throwable) {}
            val label = CloudUploader.deriveLabel(treeUri)
            scope.launch {
                AppPrefs.setCloudDest(context, treeUri.toString(), label)
                // Default: enable auto-upload after first pick.
                AppPrefs.setCloudAutoUpload(context, true)
                Telemetry.log("cloud.dest.picked", "label=$label")
            }
            Toast.makeText(context, "Cloud destination set: $label", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            // ----- Cloud backup -------
            SettingsCard {
                Text("☁ Cloud backup", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Pick a folder in Google Drive, Dropbox, OneDrive, or any cloud app. " +
                        "Every file you receive will auto-save there.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp
                )
                Spacer(Modifier.height(10.dp))

                if (cloudDestUri.isNullOrBlank()) {
                    androidx.compose.material3.Button(
                        onClick = { pickCloudTree.launch(null) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pick destination folder")
                    }
                    Text(
                        "Tip: inside the Android picker, tap the menu (☰) and pick Drive / Dropbox / OneDrive.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Destination",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                cloudDestLabel ?: "Cloud folder",
                                fontWeight = FontWeight.Medium,
                                fontSize = 15.sp
                            )
                        }
                        OutlinedButton(onClick = { pickCloudTree.launch(null) }) {
                            Text("Change", fontSize = 12.5.sp)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Auto-upload received files",
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (cloudAutoUpload)
                                    "New files will be copied to the folder above."
                                else "Auto-upload disabled. Use ⋮ → Upload now on each file.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = cloudAutoUpload,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    AppPrefs.setCloudAutoUpload(context, enabled)
                                    Telemetry.log("cloud.auto.${if (enabled) "on" else "off"}")
                                }
                            }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                AppPrefs.setCloudDest(context, null, null)
                                Telemetry.log("cloud.dest.unlinked")
                            }
                            Toast.makeText(
                                context,
                                "Cloud destination removed",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("Remove destination")
                    }
                }
            }

            // ----- Security ---------
            SettingsCard {
                Text("🔐 LAN security", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Require PIN to browse",
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            if (requirePin)
                                "Peers must enter your 6-digit PIN (or be trusted) before seeing any files."
                            else "⚠ Anyone on your Wi-Fi can browse shared folders without a PIN.",
                            color = if (requirePin) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.error,
                            fontSize = 12.5.sp
                        )
                    }
                    Switch(
                        checked = requirePin,
                        onCheckedChange = { enabled ->
                            if (!enabled) {
                                showDisablePinConfirm = true
                            } else {
                                scope.launch {
                                    AppPrefs.setRequirePin(context, true)
                                    Telemetry.log("settings.pin.on")
                                }
                            }
                        }
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                // Strict mode toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Approve each new device",
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "Even with the right PIN, you must tap Allow on this phone for every new device. Trusted devices skip this.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                    }
                    Switch(
                        checked = strictMode,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                AppPrefs.setStrictMode(context, enabled)
                                Telemetry.log("settings.strict.${if (enabled) "on" else "off"}")
                            }
                        }
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                // HTTPS toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Serve over HTTPS",
                                fontWeight = FontWeight.Medium
                            )
                            androidx.compose.material3.TextButton(
                                onClick = { showHttpsInfo = !showHttpsInfo },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 6.dp, vertical = 0.dp
                                )
                            ) { Text(if (showHttpsInfo) "Hide" else "What's this?", fontSize = 12.sp) }
                        }
                        Text(
                            "Encrypts file data end-to-end over Wi-Fi. Browsers show a one-time warning.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                        if (showHttpsInfo) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "TorrentBox generates a self-signed certificate stored on this phone. " +
                                "Browsers will warn \"your connection is not private\" the first time — that's expected. " +
                                "Click \"Advanced\" → \"Proceed\" to continue. After that, data is AES-encrypted in transit.\n\n" +
                                "The HTTPS server runs on port ${serverPortPlusOne()} (HTTP stays on 8080). Visit https://<phone-ip>:${serverPortPlusOne()}/",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            "Requires server restart to take effect.",
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Switch(
                        checked = httpsEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                AppPrefs.setHttpsEnabled(context, enabled)
                                Telemetry.log("settings.https.${if (enabled) "on" else "off"}")
                            }
                            Toast.makeText(
                                context,
                                "Stop and start the server to apply",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Trusted devices",
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            if (trustedDevices.isEmpty())
                                "Devices that tick \"Remember this device\" on the PIN screen will appear here."
                            else "${trustedDevices.size} device${if (trustedDevices.size == 1) "" else "s"} skip the PIN on your Wi-Fi.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                    }
                    if (trustedDevices.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { confirmRevokeAll = true },
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) { Text("Revoke all") }
                    }
                }

                if (trustedDevices.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    trustedDevices.forEach { device ->
                        TrustedDeviceRow(
                            label = device.label,
                            firstSeenAt = device.firstSeenAt,
                            lastUsedAt = device.lastUsedAt,
                            onRevoke = {
                                scope.launch {
                                    TrustedDeviceStore.remove(context, device.id)
                                    Telemetry.log("settings.trusted.revoked")
                                }
                            }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                OutlinedButton(
                    onClick = {
                        TransferService.currentServer?.disconnectAllPeers()
                        Telemetry.log("settings.sessions.disconnected")
                        Toast.makeText(context, "All active sessions disconnected", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Disconnect all active sessions")
                }
                Text(
                    "This kicks any device currently connected. Trusted devices can reconnect without re-entering the PIN.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // Diagnostics toggle
            SettingsCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Send diagnostics to developer",
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "Anonymous logs help spot and fix bugs faster.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                    }
                    Switch(
                        checked = telemetryEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                AppPrefs.setTelemetryEnabled(context, enabled)
                                if (enabled) Telemetry.log("settings.diagnostics.on")
                            }
                        }
                    )
                }
            }

            // What gets collected
            SettingsCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "What gets sent?",
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { showWhatCollected = !showWhatCollected }) {
                        Text(if (showWhatCollected) "Hide" else "Show")
                    }
                }
                if (showWhatCollected) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        """
                        ✅ Sent:
                        • Event names (e.g. server.start, download.done)
                        • File sizes and MIME types
                        • Your device's Wi-Fi IP (to debug connectivity)
                        • Android version, device model, app version
                        • Timings, transfer speeds, error stack traces
                        • Peer browser user-agent

                        ❌ Never sent:
                        • File contents or file names
                        • Contacts, photos, or other personal data
                        • Your Google account, email, phone number
                        • Peers' IP addresses
                        • Any public IP (logs only see your local 192.168.* address)
                        """.trimIndent(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.5.sp
                    )
                }
            }

            // Version info
            SettingsCard {
                Text("Version", fontWeight = FontWeight.Medium)
                Text(
                    "TorrentBox ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
                Text(
                    "Telemetry endpoint: ${BuildConfig.TELEMETRY_URL}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.5.sp
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showDisablePinConfirm) {
        AlertDialog(
            onDismissRequest = { showDisablePinConfirm = false },
            title = { Text("Disable PIN protection?") },
            text = {
                Text(
                    "Without a PIN, anyone on your Wi-Fi who knows your phone's IP can browse your shared folders. " +
                        "Only disable this on networks you trust (e.g. your own home)."
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        showDisablePinConfirm = false
                        scope.launch {
                            AppPrefs.setRequirePin(context, false)
                            Telemetry.log("settings.pin.off")
                        }
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Disable") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDisablePinConfirm = false }) { Text("Keep enabled") }
            }
        )
    }

    if (confirmRevokeAll) {
        AlertDialog(
            onDismissRequest = { confirmRevokeAll = false },
            title = { Text("Revoke all trusted devices?") },
            text = {
                Text(
                    "All ${trustedDevices.size} trusted device${if (trustedDevices.size == 1) "" else "s"} will need to enter the PIN again next time they connect."
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        confirmRevokeAll = false
                        scope.launch {
                            TrustedDeviceStore.clearAll(context)
                            TransferService.currentServer?.disconnectAllPeers()
                            Telemetry.log("settings.trusted.revoked_all")
                        }
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Revoke all") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmRevokeAll = false }) { Text("Cancel") }
            }
        )
    }
}

private fun serverPortPlusOne(): Int = 8081

@Composable
private fun TrustedDeviceRow(
    label: String,
    firstSeenAt: Long,
    lastUsedAt: Long,
    onRevoke: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(
                "Trusted since ${fmt.format(Date(firstSeenAt))} · last used ${fmt.format(Date(lastUsedAt))}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
        }
        androidx.compose.material3.TextButton(
            onClick = onRevoke,
            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            )
        ) { Text("Revoke") }
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), content = content)
    }
}

private typealias ColumnScope = androidx.compose.foundation.layout.ColumnScope

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("TorrentBox", text))
}
