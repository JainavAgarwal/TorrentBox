package com.torrentbox.personal.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.torrentbox.personal.BuildConfig
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrentbox.personal.data.AppPrefs
import com.torrentbox.personal.data.FolderSource
import com.torrentbox.personal.data.FolderSourceStore
import com.torrentbox.personal.data.ReceivedFile
import com.torrentbox.personal.data.RelayUploadState
import com.torrentbox.personal.data.SharedFile
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.network.NetworkUtils
import com.torrentbox.personal.relay.RelayClient
import com.torrentbox.personal.service.TransferService
import com.torrentbox.personal.telemetry.Telemetry
import com.torrentbox.personal.util.QRGenerator
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TransferMode { LAN, INTERNET }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val serverState by TransferRepository.serverState.collectAsStateWithLifecycle()
    val sharedFiles by TransferRepository.sharedFiles.collectAsStateWithLifecycle()
    val receivedFiles by TransferRepository.receivedFiles.collectAsStateWithLifecycle()
    val relayUploads by TransferRepository.relayUploads.collectAsStateWithLifecycle()
    val folderSources by TransferRepository.folderSources.collectAsStateWithLifecycle()
    val privacyBannerSeen by AppPrefs.privacyBannerSeen(context)
        .collectAsStateWithLifecycle(initialValue = true)

    var mode by remember { mutableStateOf(TransferMode.LAN) }
    var linkSheetFor by remember { mutableStateOf<RelayUploadState?>(null) }

    // Auto-open the link sheet whenever a relay upload completes.
    LaunchedEffect(relayUploads) {
        val justDone = relayUploads.values.firstOrNull {
            it.shareUrl != null && (linkSheetFor?.sharedFileId != it.sharedFileId || linkSheetFor?.shareUrl == null)
        }
        if (justDone != null) linkSheetFor = justDone
    }

    // SAF tree picker for "Add custom folder"
    val treePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {}
            val displayName = treeUri.lastPathSegment
                ?.substringAfter(':')
                ?.substringAfterLast('/')
                ?.ifBlank { "Folder" }
                ?: "Folder"
            val src = FolderSourceStore.makeSafSource(
                treeUri.toString(),
                displayName
            )
            TransferRepository.addFolderSource(src)
            scope.launch {
                FolderSourceStore.save(
                    context,
                    TransferRepository.folderSources.value
                )
            }
            Telemetry.log("folders.saf.added", "name=$displayName")
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) {}
            }
            TransferRepository.addSharedFiles(context, uris)
            val total = TransferRepository.sharedFiles.value.sumOf { it.size }
            Telemetry.log("files.added", "count=${uris.size} totalBytes=$total mode=$mode")
        }
    }

    LaunchedEffect(Unit) {
        if (serverState.ip == null) {
            TransferRepository.updateServerState {
                it.copy(ip = NetworkUtils.getLocalIpAddress(context))
            }
        }
    }

    Scaffold(
        topBar = { TorrentBoxTopBar(serverState.running, onOpenSettings = onOpenSettings) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { pickLauncher.launch(arrayOf("*/*")) },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Add files") }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            // Privacy banner
            if (!privacyBannerSeen) {
                item {
                    PrivacyBanner(
                        onOpenSettings = {
                            scope.launch { AppPrefs.setPrivacyBannerSeen(context) }
                            onOpenSettings()
                        },
                        onDismiss = { scope.launch { AppPrefs.setPrivacyBannerSeen(context) } }
                    )
                }
            }

            // Mode picker
            item {
                ModePicker(mode = mode, onModeChange = { mode = it })
            }

            // Mode-specific hero card
            item {
                when (mode) {
                    TransferMode.LAN -> LanHeroCard(
                        ip = serverState.ip,
                        port = serverState.port,
                        running = serverState.running,
                        connectedPeers = serverState.connectedPeers,
                        onStart = {
                            Telemetry.log("ui.start_clicked")
                            TransferService.start(context)
                        },
                        onStop = {
                            Telemetry.log("ui.stop_clicked")
                            TransferService.stop(context)
                        },
                        onOpenSettings = onOpenSettings
                    )
                    TransferMode.INTERNET -> InternetHeroCard(hasFiles = sharedFiles.isNotEmpty())
                }
            }

            // Shared folders (LAN mode only)
            if (mode == TransferMode.LAN) {
                item {
                    SharedFoldersCard(
                        folders = folderSources,
                        onToggle = { id, enabled ->
                            TransferRepository.updateFolderSource(id) { it.withEnabled(enabled) }
                            scope.launch {
                                FolderSourceStore.save(context, TransferRepository.folderSources.value)
                            }
                        },
                        onRemove = { id ->
                            TransferRepository.removeFolderSource(id)
                            scope.launch {
                                FolderSourceStore.save(context, TransferRepository.folderSources.value)
                            }
                        },
                        onAddCustom = {
                            treePickerLauncher.launch(null)
                        }
                    )
                }
            }

            // Files section
            item {
                SectionHeader(
                    icon = Icons.Default.Upload,
                    title = if (sharedFiles.isEmpty()) "Your files" else "Your files (${sharedFiles.size})"
                )
            }

            if (sharedFiles.isEmpty()) {
                item {
                    EmptyFilesCard(
                        mode = mode,
                        onAdd = { pickLauncher.launch(arrayOf("*/*")) }
                    )
                }
            } else {
                items(sharedFiles, key = { it.id }) { file ->
                    FileCard(
                        file = file,
                        mode = mode,
                        relayState = relayUploads[file.id],
                        lanUrl = if (mode == TransferMode.LAN && serverState.running)
                            serverState.url else null,
                        onPrimaryAction = { m ->
                            if (m == TransferMode.LAN) {
                                val url = serverState.url
                                if (url != null) {
                                    copyToClipboard(context, url)
                                    Toast.makeText(context, "LAN URL copied", Toast.LENGTH_SHORT).show()
                                } else {
                                    TransferService.start(context)
                                    Toast.makeText(context, "Starting server…", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                startRelayUpload(context, scope, file)
                            }
                        },
                        onShareResult = { url ->
                            shareLinkExternally(context, url, file.name)
                        },
                        onOpenLinkSheet = { state ->
                            linkSheetFor = state
                        },
                        onRemove = {
                            TransferRepository.removeSharedFile(file.id)
                            TransferRepository.clearRelayState(file.id)
                        }
                    )
                }
                item {
                    OutlinedButton(
                        onClick = {
                            TransferRepository.clearSharedFiles()
                            Telemetry.log("ui.clear_all_files")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Clear all files") }
                }
            }

            // Received (only meaningful in LAN)
            if (receivedFiles.isNotEmpty()) {
                item {
                    SectionHeader(
                        icon = Icons.Default.Inbox,
                        title = "Received (${receivedFiles.size})"
                    )
                }
                items(receivedFiles, key = { it.path }) { ReceivedFileRow(it) }
            }

            item { Spacer(Modifier.height(72.dp)) }
        }
    }

    // Bottom-sheet: share link ready
    linkSheetFor?.let { state ->
        if (state.shareUrl != null) {
            val sheetState = rememberModalBottomSheetState()
            ModalBottomSheet(
                onDismissRequest = { linkSheetFor = null },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                ShareResultSheet(
                    fileName = sharedFiles.firstOrNull { it.id == state.sharedFileId }?.name
                        ?: "file",
                    shareUrl = state.shareUrl,
                    onCopy = {
                        copyToClipboard(context, state.shareUrl)
                        Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                    },
                    onShare = {
                        val name = sharedFiles.firstOrNull { it.id == state.sharedFileId }?.name ?: "file"
                        shareLinkExternally(context, state.shareUrl, name)
                    },
                    onClose = { linkSheetFor = null }
                )
            }
        }
    }
}

// ==================================================
// Top bar
// ==================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TorrentBoxTopBar(running: Boolean, onOpenSettings: () -> Unit) {
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("TorrentBox", fontWeight = FontWeight.SemiBold)
                if (running) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f)
                    ) {
                        Text(
                            "LIVE",
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        },
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
        )
    )
}

// ==================================================
// Mode picker (SegmentedButton)
// ==================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModePicker(mode: TransferMode, onModeChange: (TransferMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        SegmentedButton(
            selected = mode == TransferMode.LAN,
            onClick = { onModeChange(TransferMode.LAN) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            icon = { Icon(Icons.Default.Wifi, null, modifier = Modifier.size(18.dp)) },
            label = { Text("Nearby") }
        )
        SegmentedButton(
            selected = mode == TransferMode.INTERNET,
            onClick = { onModeChange(TransferMode.INTERNET) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            icon = { Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(18.dp)) },
            label = { Text("Online") }
        )
    }
}

// ==================================================
// LAN hero card (QR + URL + start/stop)
// ==================================================

@Composable
private fun LanHeroCard(
    ip: String?,
    port: Int,
    running: Boolean,
    connectedPeers: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val url = ip?.let { "http://$it:$port" }
    val totpEnrolled by com.torrentbox.personal.auth.TotpStore.enrolled.collectAsStateWithLifecycle()
    val requirePin by AppPrefs.requirePin(context).collectAsStateWithLifecycle(initialValue = true)
    // Phone does NOT know the TOTP code — it rotates every 30s on the
    // receiver's Google Authenticator app. Just show the base URL in the QR.
    val qrUrl = url
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(20.dp)
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    Icons.Default.Lan,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (running) "Server is live" else "Start Nearby server",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        if (running) {
                            if (connectedPeers > 0) "$connectedPeers connected · Wi-Fi only"
                            else "Waiting for devices · Wi-Fi only"
                        } else "Let devices on the same Wi-Fi download your files",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.5.sp
                    )
                }
                if (running) {
                    FilledTonalButton(
                        onClick = onStop,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    ) {
                        Icon(Icons.Default.Stop, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Stop")
                    }
                } else {
                    Button(onClick = onStart) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start")
                    }
                }
            }

            if (running && url != null) {
                Spacer(Modifier.height(14.dp))
                val qr = remember(qrUrl) { QRGenerator.generate(qrUrl ?: url, sizePx = 720) }
                if (qr != null) {
                    Box(
                        modifier = Modifier
                            .size(220.dp)
                            .background(Color.White, RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = "QR code",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .clickable { copyToClipboard(context, url) }
                    ) {
                        Icon(Icons.Default.Link, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(url, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Default.ContentCopy,
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Scan or open the link on another device on the same Wi-Fi",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.5.sp
                )

                // 2FA status chip
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (totpEnrolled) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSettings() }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (totpEnrolled) "🔐 Google Authenticator" else "⚠ 2FA not set up",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.3.sp,
                                color = if (totpEnrolled)
                                    MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (totpEnrolled)
                                    "Receivers enter the 6-digit code from their authenticator app."
                                else "Set up 2FA so receivers can sign in. Tap to open Settings.",
                                fontSize = 12.5.sp,
                                color = if (totpEnrolled)
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = null,
                            tint = if (totpEnrolled)
                                MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

// ==================================================
// Internet hero card (explainer)
// ==================================================

@Composable
private fun InternetHeroCard(hasFiles: Boolean) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CloudUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Online share",
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (hasFiles) "Tap Get link on any file below. You'll get a shareable URL — anyone with the link can download for 24 hours."
                else "Add a file, then tap Get link to upload it and receive a shareable URL.",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = 13.sp
            )
        }
    }
}

// ==================================================
// Empty-files card (different per mode)
// ==================================================

@Composable
private fun EmptyFilesCard(mode: TransferMode, onAdd: () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                Icons.Default.Upload,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "No files yet",
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when (mode) {
                    TransferMode.LAN -> "Add files to make them available over Wi-Fi"
                    TransferMode.INTERNET -> "Add files to get shareable internet links"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            Spacer(Modifier.height(14.dp))
            Button(onClick = onAdd) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add files")
            }
        }
    }
}

// ==================================================
// File card (the big one)
// ==================================================

@Composable
private fun FileCard(
    file: SharedFile,
    mode: TransferMode,
    relayState: RelayUploadState?,
    lanUrl: String?,
    onPrimaryAction: (TransferMode) -> Unit,
    onShareResult: (String) -> Unit,
    onOpenLinkSheet: (RelayUploadState) -> Unit,
    onRemove: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Row 1: icon + name + size + remove
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            fileEmoji(file.mimeType),
                            fontSize = 22.sp
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        file.name,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${humanBytes(file.size)} · ${file.mimeType.substringBefore('/')}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.5.sp
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Default.Delete,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Row 2: state-dependent action strip
            Spacer(Modifier.height(12.dp))
            when {
                relayState?.inProgress == true -> UploadingRow(relayState)
                relayState?.shareUrl != null -> ReadyRow(
                    url = relayState.shareUrl,
                    onCopy = { onOpenLinkSheet(relayState) },
                    onShare = { onShareResult(relayState.shareUrl) }
                )
                relayState?.error != null -> ErrorRow(
                    error = relayState.error,
                    onRetry = { onPrimaryAction(TransferMode.INTERNET) }
                )
                else -> DefaultActionsRow(
                    mode = mode,
                    lanReady = lanUrl != null,
                    onPrimary = { onPrimaryAction(mode) }
                )
            }
        }
    }
}

@Composable
private fun DefaultActionsRow(mode: TransferMode, lanReady: Boolean, onPrimary: () -> Unit) {
    Button(
        onClick = onPrimary,
        modifier = Modifier.fillMaxWidth()
    ) {
        val icon = if (mode == TransferMode.LAN) Icons.Default.QrCode2 else Icons.Default.Link
        val label = when {
            mode == TransferMode.LAN && lanReady -> "Copy Nearby link"
            mode == TransferMode.LAN -> "Start server & share"
            else -> "Get shareable link"
        }
        Icon(icon, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
private fun UploadingRow(state: RelayUploadState) {
    Column {
        LinearProgressIndicator(
            progress = { state.percent / 100f },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.CloudUpload,
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Uploading… ${state.percent}% · ${humanBytes(state.bytes)} / ${humanBytes(state.total)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.5.sp
            )
        }
    }
}

@Composable
private fun ReadyRow(url: String, onCopy: () -> Unit, onShare: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.CloudDone,
                null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Ready · expires in 24h",
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(8.dp))
        Row {
            Button(
                onClick = onShare,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share")
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = onCopy,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy")
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            url,
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ErrorRow(error: String, onRetry: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.ErrorOutline,
                null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Upload failed",
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            error.take(200),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
            Text("Retry")
        }
    }
}

// ==================================================
// Section header, received, privacy banner
// ==================================================

@Composable
private fun SectionHeader(icon: ImageVector, title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(title, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ReceivedFileRow(file: ReceivedFile) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ts = remember(file.receivedAt) {
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(file.receivedAt))
    }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    // Remember the source path so the result callback can resolve the file even
    // if the composition recomposes before it fires.
    var pendingSavePath by remember { mutableStateOf<String?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result: ActivityResult ->
        val dest = result.data?.data
        val src = pendingSavePath
        if (result.resultCode == android.app.Activity.RESULT_OK && dest != null && src != null) {
            copyFileToUri(context, scope, src, dest)
        }
        pendingSavePath = null
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
            .clickable { openReceivedFile(context, file) }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(14.dp)
        ) {
            Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${humanBytes(file.size)} · $ts",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "More actions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Open") },
                        leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                        onClick = {
                            menuOpen = false
                            openReceivedFile(context, file)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Share via…") },
                        leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = {
                            menuOpen = false
                            shareReceivedFile(context, file)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Save to Drive / Files…") },
                        leadingIcon = { Icon(Icons.Default.SaveAlt, null) },
                        onClick = {
                            menuOpen = false
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = file.mimeType.ifBlank { "*/*" }
                                putExtra(Intent.EXTRA_TITLE, file.name)
                            }
                            pendingSavePath = file.path
                            try {
                                saveLauncher.launch(intent)
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    "No file picker installed",
                                    Toast.LENGTH_SHORT
                                ).show()
                                pendingSavePath = null
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                "Delete",
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuOpen = false
                            confirmDelete = true
                        }
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete file?") },
            text = {
                Text(
                    "This will permanently delete \"${file.name}\" from this device. " +
                        "Any copies you've already saved elsewhere will be kept."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        deleteReceivedFile(context, file)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}

/**
 * Launches an ACTION_VIEW chooser for a received file so the user can open it
 * with any installed app that claims the MIME type (gallery, video player,
 * PDF reader, etc.). Uses FileProvider to hand out a content:// URI with
 * temporary read permission — required on API 24+.
 *
 * We deliberately re-derive the MIME type from the filename extension here
 * because browsers often upload with `application/octet-stream` which has no
 * registered handler → the chooser appears empty.
 */
private fun openReceivedFile(context: Context, file: ReceivedFile) {
    val uri = receivedFileUri(context, file) ?: run {
        Toast.makeText(context, "File no longer exists", Toast.LENGTH_SHORT).show()
        return
    }
    val resolved = resolveOpenMime(file)
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, resolved)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val chooser = Intent.createChooser(view, "Open \"${file.name}\"").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    Telemetry.log("received.open.try", "mime=$resolved ext=${file.name.substringAfterLast('.', "")}")
    // First try VIEW with the specific mime. If no app claims it, fall back to
    // wildcard so the user at least gets a full share-style picker (text editors,
    // archive extractors, etc. that accept arbitrary files).
    try {
        context.startActivity(chooser)
        return
    } catch (_: ActivityNotFoundException) {
        // fall through to generic wildcard
    } catch (t: Throwable) {
        Telemetry.error("received.open.view_failed", t)
    }

    if (resolved != "*/*") {
        val generic = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(Intent.createChooser(generic, "Open \"${file.name}\" with…").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            return
        } catch (_: ActivityNotFoundException) {
            // fall through
        }
    }

    // Last resort: launch ACTION_SEND so the user at least can forward it.
    Toast.makeText(
        context,
        "No app can open this file directly. Use Share via… or Save to Drive.",
        Toast.LENGTH_LONG
    ).show()
    Telemetry.log("received.open.no_app", "mime=$resolved")
}

/**
 * Returns a best-guess MIME type for opening [file] with ACTION_VIEW:
 * 1. If the stored mime is a specific type (not blank, not octet-stream), use it.
 * 2. Otherwise derive from the filename extension via MimeTypeMap.
 * 3. Fall back to wildcard mime which triggers the generic "Open with…" picker.
 */
private fun resolveOpenMime(file: ReceivedFile): String {
    val stored = file.mimeType.trim().lowercase()
    val isGeneric = stored.isBlank() ||
        stored == "application/octet-stream" ||
        stored == "binary/octet-stream" ||
        stored == "application/x-binary"
    if (!isGeneric) return stored
    val ext = file.name.substringAfterLast('.', "").lowercase().ifBlank { return "*/*" }
    val guessed = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    return guessed ?: "*/*"
}

/**
 * Launches an ACTION_SEND chooser for a received file so the user can share
 * it onwards to messaging/cloud apps.
 */
private fun shareReceivedFile(context: Context, file: ReceivedFile) {
    val uri = receivedFileUri(context, file) ?: run {
        Toast.makeText(context, "File no longer exists", Toast.LENGTH_SHORT).show()
        return
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        // Use */* for ACTION_SEND so messaging apps + cloud drives always appear.
        type = resolveOpenMime(file).takeUnless { it == "*/*" } ?: "*/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, "Share via").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app to share with", Toast.LENGTH_SHORT).show()
    }
}

private fun receivedFileUri(context: Context, file: ReceivedFile): Uri? {
    val f = File(file.path)
    if (!f.exists()) return null
    return try {
        FileProvider.getUriForFile(
            context,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            f
        )
    } catch (_: Throwable) {
        null
    }
}

/**
 * Streams a local file into a content:// URI chosen by ACTION_CREATE_DOCUMENT.
 * The destination URI is resolved by SAF to whichever cloud provider (Google
 * Drive, Dropbox, OneDrive, Files, etc.) the user picked. Runs on
 * Dispatchers.IO so large files don't block the main thread.
 */
private fun copyFileToUri(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    srcPath: String,
    destUri: Uri
) {
    val src = File(srcPath)
    if (!src.exists()) {
        Toast.makeText(context, "Source file no longer exists", Toast.LENGTH_SHORT).show()
        return
    }
    Toast.makeText(context, "Saving…", Toast.LENGTH_SHORT).show()
    Telemetry.log("received.saveToCloud.begin", "bytes=${src.length()}")
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val ok = try {
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                src.inputStream().use { inp ->
                    val buf = ByteArray(512 * 1024)
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                    }
                    out.flush()
                }
                true
            } ?: false
        } catch (t: Throwable) {
            Telemetry.error("received.saveToCloud.fail", t)
            false
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            if (ok) {
                Toast.makeText(context, "Saved ✓", Toast.LENGTH_SHORT).show()
                Telemetry.log("received.saveToCloud.done", "bytes=${src.length()}")
            } else {
                Toast.makeText(context, "Save failed", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/**
 * Deletes a received file from disk and removes its entry from the repository.
 * Any cloud copies the user already saved are unaffected.
 */
private fun deleteReceivedFile(context: Context, file: ReceivedFile) {
    val f = File(file.path)
    val removed = try { !f.exists() || f.delete() } catch (_: Throwable) { false }
    TransferRepository.removeReceivedFile(file.path)
    Toast.makeText(
        context,
        if (removed) "Deleted" else "Removed from list (file was already gone)",
        Toast.LENGTH_SHORT
    ).show()
    Telemetry.log("received.deleted", "bytes=${file.size}")
}

@Composable
private fun PrivacyBanner(onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "📊 Diagnostics are on",
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "TorrentBox sends anonymous diagnostics to help fix bugs. No file names or contents.",
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontSize = 12.5.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenSettings) { Text("Manage") }
                OutlinedButton(onClick = onDismiss) { Text("Got it") }
            }
        }
    }
}

// ==================================================
// Share-result bottom sheet
// ==================================================

@Composable
private fun ShareResultSheet(
    fileName: String,
    shareUrl: String,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("🎉 Link ready", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            fileName,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Expires in 24 hours",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(18.dp))
        val qr = remember(shareUrl) { QRGenerator.generate(shareUrl, sizePx = 720) }
        if (qr != null) {
            Box(
                modifier = Modifier
                    .size(220.dp)
                    .background(Color.White, RoundedCornerShape(14.dp))
                    .padding(12.dp)
            ) {
                Image(
                    bitmap = qr.asImageBitmap(),
                    contentDescription = "QR code to $shareUrl",
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Text(
                shareUrl,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth()) {
            Button(onClick = onShare, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share")
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy")
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Done") }
    }
}

// ==================================================
// Side-effect helpers
// ==================================================

private fun startRelayUpload(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    file: SharedFile
) {
    if (file.size > RelayClient.MAX_BYTES) {
        Toast.makeText(
            context,
            "Max file size is 5 GB for online share",
            Toast.LENGTH_LONG
        ).show()
        return
    }
    TransferRepository.setRelayState(
        RelayUploadState(sharedFileId = file.id, bytes = 0, total = file.size)
    )
    scope.launch {
        val result = RelayClient.upload(context, file.uri) { sent, total ->
            TransferRepository.setRelayState(
                RelayUploadState(
                    sharedFileId = file.id,
                    bytes = sent,
                    total = total
                )
            )
        }
        if (result.isSuccess) {
            val r = result.getOrNull()!!
            TransferRepository.setRelayState(
                RelayUploadState(
                    sharedFileId = file.id,
                    bytes = r.size,
                    total = r.size,
                    shareUrl = r.shareUrl
                )
            )
        } else {
            val err = result.exceptionOrNull()?.message ?: "Unknown error"
            TransferRepository.setRelayState(
                RelayUploadState(
                    sharedFileId = file.id,
                    bytes = 0,
                    total = file.size,
                    error = err
                )
            )
        }
    }
}

private fun shareLinkExternally(context: Context, url: String, name: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "Download '$name': $url\n(expires in 24h)")
    }
    context.startActivity(Intent.createChooser(intent, "Share link"))
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("TorrentBox", text))
}

private fun humanBytes(b: Long): String {
    if (b < 0) return ""
    if (b < 1024) return "$b B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = b.toDouble() / 1024
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (v < 10) String.format(Locale.US, "%.1f %s", v, units[i])
    else String.format(Locale.US, "%.0f %s", v, units[i])
}

// ==================================================
// Shared folders card
// ==================================================

@Composable
private fun SharedFoldersCard(
    folders: List<FolderSource>,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onAddCustom: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Shared folders",
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${folders.count { it.enabled }} of ${folders.size} on",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "Visible to anyone on your Wi-Fi who opens the link",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))

            if (folders.isEmpty()) {
                Text(
                    "No folders exposed. Add one below.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp
                )
            } else {
                folders.forEach { f ->
                    FolderSourceRow(f, onToggle, onRemove)
                }
            }

            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onAddCustom, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add custom folder")
            }
        }
    }
}

@Composable
private fun FolderSourceRow(
    source: FolderSource,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 6.dp)
    ) {
        Text(source.emoji, fontSize = 22.sp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(source.name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(
                when (source) {
                    is FolderSource.Media -> "System media · always available"
                    is FolderSource.Saf -> "Custom folder · browse & download"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
        }
        if (source is FolderSource.Saf) {
            IconButton(onClick = { onRemove(source.id) }) {
                Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = source.enabled,
            onCheckedChange = { onToggle(source.id, it) }
        )
    }
}

private fun fileEmoji(mime: String): String = when {
    mime.startsWith("image/") -> "🖼"
    mime.startsWith("video/") -> "🎬"
    mime.startsWith("audio/") -> "🎵"
    mime.startsWith("text/") -> "📝"
    mime == "application/pdf" -> "📕"
    mime.contains("zip") || mime.contains("compressed") || mime.contains("archive") -> "🗜"
    mime.contains("word") || mime.contains("document") -> "📄"
    mime.contains("sheet") || mime.contains("excel") -> "📊"
    mime.contains("presentation") || mime.contains("powerpoint") -> "📽"
    mime.contains("android") || mime.contains("apk") -> "📦"
    else -> "📁"
}
