package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.BuildConfig
import com.example.model.ActivityAction
import com.example.model.BackgroundSyncConfig
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.LocalUserProfile
import com.example.model.P2pNodeStatus
import com.example.model.UiState
import com.example.p2p.InviteLinkCodec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FamilySyncScreen(
    currentProfile: LocalUserProfile,
    activeFamily: Family?,
    familiesUi: UiState<List<Family>>,
    membersUi: UiState<List<FamilyMember>>,
    activityUi: UiState<List<FamilyActivity>>,
    discoveredPeers: List<DiscoveredPeer>,
    p2pStatus: P2pNodeStatus,
    backgroundSyncConfig: BackgroundSyncConfig = BackgroundSyncConfig(),
    inviteLink: String? = null,
    onUpdateUsername: (String) -> Unit,
    onSwitchProfile: () -> Unit,
    onSwitchFamily: (String) -> Unit,
    onCreateFamily: (String) -> Unit,
    onRenameFamily: (String) -> Unit,
    onRegenerateInviteCode: () -> Unit,
    onLeaveFamily: () -> Unit,
    onJoinByInviteLink: (String) -> Unit,
    onJoinFamilyByHost: (host: String, port: Int, inviteCode: String) -> Unit,
    onSyncNow: () -> Unit,
    onToggleBackgroundSync: (Boolean) -> Unit = {},
    onToggleWifiOnlySync: (Boolean) -> Unit = {},
    onToggleMemberRole: (FamilyMember) -> Unit,
    onRemoveMember: (FamilyMember) -> Unit,
    onShowFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showEditUsernameDialog by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showRenameFamilyDialog by remember { mutableStateOf(false) }
    var showJoinDialog by remember { mutableStateOf(false) }
    var showLeaveConfirmDialog by remember { mutableStateOf(false) }
    var memberToRemove by remember { mutableStateOf<FamilyMember?>(null) }

    fun checkNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    var notificationsGranted by remember { mutableStateOf(checkNotificationPermission()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = checkNotificationPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
        onShowFeedback(
            if (granted) "Notifiche in tempo reale attivate!"
            else "Puoi abilitare le notifiche dalle impostazioni di Android."
        )
    }

    val families = (familiesUi as? UiState.Success)?.data.orEmpty()
    val members = (membersUi as? UiState.Success)?.data.orEmpty()
    val activities = (activityUi as? UiState.Success)?.data.orEmpty()
    val isOwner = activeFamily?.ownerProfileId == currentProfile.profileId
    val onlineProfileIds = remember(discoveredPeers) {
        discoveredPeers.map { it.profileId }.toSet()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("family_lazy_column"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Screen Title
        item(key = "family_screen_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Famiglia & Sync",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Gestisci membri, inviti e sincronizzazione tra dispositivi",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. User Profile Card
        item(key = "user_profile_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(22.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = currentProfile.username.take(1).uppercase(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentProfile.username,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "ID: ${currentProfile.profileId}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    IconButton(
                        onClick = { showEditUsernameDialog = true },
                        modifier = Modifier.testTag("edit_username_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Modifica nome utente"
                        )
                    }
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("ID Profilo", currentProfile.profileId))
                            onShowFeedback("ID ${currentProfile.profileId} copiato!")
                        },
                        modifier = Modifier.testTag("copy_own_id_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = "Copia ID profilo"
                        )
                    }
                    IconButton(
                        onClick = onSwitchProfile,
                        modifier = Modifier.testTag("switch_profile_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = "Cambia profilo locale",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 2. Family Management & Invite Link (high priority for ease of use)
        item(key = "family_controls") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(22.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FamilyRestroom,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = activeFamily?.name ?: "Nessuna famiglia",
                                style = MaterialTheme.typography.titleLarge
                            )
                        }

                        if (activeFamily != null) {
                            Row {
                                if (isOwner) {
                                    IconButton(
                                        onClick = { showRenameFamilyDialog = true },
                                        modifier = Modifier.testTag("rename_family_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Edit,
                                            contentDescription = "Rinomina famiglia"
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { showLeaveConfirmDialog = true },
                                    modifier = Modifier.testTag("leave_family_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                        contentDescription = "Lascia famiglia",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }

                    if (families.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            families.forEach { fam ->
                                FilterChip(
                                    selected = fam.id == activeFamily?.id,
                                    onClick = { onSwitchFamily(fam.id) },
                                    label = { Text(fam.name) }
                                )
                            }
                        }
                    }

                    if (activeFamily != null) {
                        val effectiveLink = inviteLink ?: InviteLinkCodec.buildInviteLink(
                            family = activeFamily,
                            hostAddress = p2pStatus.localIpAddress,
                            port = p2pStatus.localPort,
                            ownerProfileId = currentProfile.profileId
                        )

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(
                                            text = "Invita un familiare (anche da lontano)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "Codice: ${activeFamily.inviteCode}",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Row {
                                        if (isOwner) {
                                            IconButton(
                                                onClick = onRegenerateInviteCode,
                                                modifier = Modifier.testTag("regenerate_invite_button")
                                            ) {
                                                Icon(Icons.Filled.Refresh, contentDescription = "Rigenera invito")
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                clipboard?.setPrimaryClip(
                                                    ClipData.newPlainText("Codice Famiglia", activeFamily.inviteCode)
                                                )
                                                onShowFeedback("Codice ${activeFamily.inviteCode} copiato!")
                                            },
                                            modifier = Modifier.testTag("copy_invite_button")
                                        ) {
                                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copia codice invito")
                                        }
                                    }
                                }

                                Text(
                                    text = effectiveLink,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("family_invite_link_preview")
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            clipboard?.setPrimaryClip(
                                                ClipData.newPlainText("Link invito SpesaVicino", effectiveLink)
                                            )
                                            onShowFeedback("Link di invito copiato!")
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("copy_invite_link_button")
                                    ) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Copia link")
                                    }
                                    Button(
                                        onClick = {
                                            val shareText = "Unisciti alla lista \"${activeFamily.name}\" su SpesaVicino!\nTocca il link o incollalo nell'app:\n$effectiveLink"
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, shareText)
                                            }
                                            runCatching {
                                                context.startActivity(Intent.createChooser(shareIntent, "Condividi link di invito"))
                                            }.onFailure {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                clipboard?.setPrimaryClip(ClipData.newPlainText("Link invito SpesaVicino", effectiveLink))
                                                onShowFeedback("Link di invito copiato negli appunti!")
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("share_invite_button")
                                    ) {
                                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Condividi")
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showCreateDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_create_family_dialog")
                        ) {
                            Icon(Icons.Filled.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Crea famiglia")
                        }
                        Button(
                            onClick = { showJoinDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_join_family_dialog")
                        ) {
                            Icon(Icons.Filled.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Unisciti")
                        }
                    }
                }
            }
        }

        // 3. Notifications card
        item(key = "notifications_card") {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (notificationsGranted) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    }
                ),
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (notificationsGranted) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff,
                        contentDescription = null,
                        tint = if (notificationsGranted) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        }
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (notificationsGranted) "Notifiche in tempo reale attive" else "Attiva le notifiche",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (notificationsGranted) {
                                "Ricevi avvisi quando qualcuno aggiunge o spunta un prodotto."
                            } else {
                                "Abilita le notifiche per sapere subito cosa cambia nella lista."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Button(
                            onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            modifier = Modifier.testTag("enable_notifications_button")
                        ) {
                            Text("Attiva")
                        }
                    }
                }
            }
        }

        // 4. Sync & Network Card
        item(key = "p2p_network_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(22.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WifiTethering,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sincronizzazione",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = p2pStatus.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    val lastSyncText = p2pStatus.lastSyncMillis?.let { millis ->
                        val fmt = SimpleDateFormat("HH:mm:ss", Locale.ITALIAN).format(Date(millis))
                        "Ultimo agg.: $fmt • Dispositivi locali: ${discoveredPeers.size}"
                    } ?: "Dispositivi locali vicini: ${discoveredPeers.size}"

                    Text(
                        text = lastSyncText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onSyncNow,
                            enabled = activeFamily != null,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("p2p_sync_now_button")
                        ) {
                            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sincronizza")
                        }
                        OutlinedButton(
                            onClick = { showJoinDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_join_from_p2p_button")
                        ) {
                            Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Usa link")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BatterySaver,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Sync in background smart",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = if (backgroundSyncConfig.enabled) {
                                        "Aggiornamenti leggeri in background."
                                    } else {
                                        "Sincronizza solo mentre l'app è aperta."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = backgroundSyncConfig.enabled,
                            onCheckedChange = onToggleBackgroundSync,
                            modifier = Modifier.testTag("background_sync_switch")
                        )
                    }

                    if (backgroundSyncConfig.enabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = backgroundSyncConfig.wifiOnly,
                                onClick = { onToggleWifiOnlySync(!backgroundSyncConfig.wifiOnly) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Wifi,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("Solo Wi-Fi (0 dati mobili)") },
                                modifier = Modifier.testTag("wifi_only_sync_chip")
                            )
                        }
                    }

                    val bgSyncInfo = buildString {
                        backgroundSyncConfig.lastBackgroundSyncMillis?.let { bgMillis ->
                            val fmt = SimpleDateFormat("HH:mm", Locale.ITALIAN).format(Date(bgMillis))
                            append("Ultimo sync background: $fmt")
                        }
                        if (p2pStatus.skippedNoChangeSyncs > 0 || p2pStatus.estimatedBytesSaved > 0L) {
                            if (isNotEmpty()) append(" • ")
                            append("Risparmiati ${formatBytesCompact(p2pStatus.estimatedBytesSaved)}")
                        }
                    }
                    if (bgSyncInfo.isNotEmpty()) {
                        Text(
                            text = bgSyncInfo,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("sync_efficiency_stats_text")
                        )
                    }
                }
            }
        }

        // 5. Members list
        if (members.isNotEmpty()) {
            item(key = "members_title") {
                Text(
                    text = "Membri (${members.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            items(members, key = { "member_${it.id}" }) { member ->
                val isSelf = member.profileId == currentProfile.profileId
                val isPeerOnline = isSelf || member.profileId in onlineProfileIds
                val isCreator = member.profileId == activeFamily?.ownerProfileId

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isPeerOnline) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (isSelf) "${member.username} (Tu)" else member.username,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${member.profileId} • ${if (isPeerOnline) "Online" else "Offline"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = if (member.role == FamilyRoles.OWNER) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = if (member.role == FamilyRoles.OWNER) "Admin" else "Membro",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }

                            if (isOwner && !isSelf && !isCreator) {
                                IconButton(
                                    onClick = { onToggleMemberRole(member) },
                                    modifier = Modifier.testTag("toggle_role_${member.profileId}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AdminPanelSettings,
                                        contentDescription = "Cambia ruolo familiare",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { memberToRemove = member },
                                    modifier = Modifier.testTag("remove_member_${member.profileId}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PersonRemove,
                                        contentDescription = "Rimuovi familiare",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 6. Live activity feed
        item(key = "activity_title") {
            Text(
                text = "Attività recente",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (activities.isEmpty()) {
            item(key = "activity_empty") {
                Text(
                    text = "Le aggiunte e le spunte dei familiari appariranno qui.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(activities, key = { "act_${it.id}" }) { event ->
                ActivityEventRow(event = event)
            }
        }

        item(key = "family_version_footer") {
            Text(
                text = "SpesaVicino • Versione ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 72.dp)
                    .testTag("family_app_version_text")
            )
        }
    }

    if (showEditUsernameDialog) {
        var newUsername by remember(currentProfile.username) { mutableStateOf(currentProfile.username) }
        AlertDialog(
            onDismissRequest = { showEditUsernameDialog = false },
            title = { Text("Modifica nome") },
            text = {
                OutlinedTextField(
                    value = newUsername,
                    onValueChange = { newUsername = it },
                    label = { Text("Nome utente") },
                    singleLine = true,
                    modifier = Modifier.testTag("dialog_edit_username_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newUsername.trim().length >= 2) {
                            onUpdateUsername(newUsername)
                            showEditUsernameDialog = false
                        }
                    },
                    enabled = newUsername.trim().length >= 2,
                    modifier = Modifier.testTag("dialog_confirm_edit_username")
                ) {
                    Text("Salva")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditUsernameDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showCreateDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Nuova famiglia") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Nome della famiglia") },
                    singleLine = true,
                    modifier = Modifier.testTag("dialog_create_family_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newName.isNotBlank()) {
                            onCreateFamily(newName)
                            showCreateDialog = false
                        }
                    },
                    enabled = newName.isNotBlank(),
                    modifier = Modifier.testTag("dialog_confirm_create_family")
                ) {
                    Text("Crea")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showRenameFamilyDialog && activeFamily != null) {
        var famName by remember(activeFamily.name) { mutableStateOf(activeFamily.name) }
        AlertDialog(
            onDismissRequest = { showRenameFamilyDialog = false },
            title = { Text("Rinomina famiglia") },
            text = {
                OutlinedTextField(
                    value = famName,
                    onValueChange = { famName = it },
                    label = { Text("Nuovo nome famiglia") },
                    singleLine = true,
                    modifier = Modifier.testTag("dialog_rename_family_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (famName.isNotBlank()) {
                            onRenameFamily(famName)
                            showRenameFamilyDialog = false
                        }
                    },
                    enabled = famName.isNotBlank(),
                    modifier = Modifier.testTag("dialog_confirm_rename_family")
                ) {
                    Text("Salva")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameFamilyDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showJoinDialog) {
        var inviteInput by remember { mutableStateOf("") }
        var selectedPeer by remember { mutableStateOf<DiscoveredPeer?>(null) }
        val familyPeers = discoveredPeers.filter { !it.familyName.isNullOrBlank() }
        val parsed = InviteLinkCodec.parse(inviteInput)

        AlertDialog(
            onDismissRequest = { showJoinDialog = false },
            title = { Text("Unisciti tramite link di invito") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (familyPeers.isNotEmpty()) {
                        Text(
                            text = "Famiglie rilevate sullo stesso Wi-Fi:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        familyPeers.take(4).forEach { peer ->
                            val isSelected = selectedPeer?.endpointKey == peer.endpointKey
                            Surface(
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedPeer = if (isSelected) null else peer }
                            ) {
                                Text(
                                    text = "${peer.username} • ${peer.familyName} (${peer.profileId})",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = inviteInput,
                        onValueChange = { inviteInput = it },
                        label = { Text("Incolla link di invito o codice") },
                        placeholder = { Text("spesavicino://invite?... oppure A7K9P2") },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (pasted.isNotBlank()) {
                                        inviteInput = pasted.trim()
                                    }
                                },
                                modifier = Modifier.testTag("dialog_paste_invite_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentPaste,
                                    contentDescription = "Incolla link di invito"
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_join_family_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val peer = selectedPeer
                        if (peer != null && parsed != null && parsed.host == null) {
                            onJoinFamilyByHost(peer.hostAddress, peer.port, parsed.inviteCode)
                        } else {
                            onJoinByInviteLink(inviteInput)
                        }
                        showJoinDialog = false
                    },
                    enabled = parsed != null,
                    modifier = Modifier.testTag("dialog_confirm_join_button")
                ) {
                    Text("Unisciti")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJoinDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showLeaveConfirmDialog && activeFamily != null) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirmDialog = false },
            title = { Text("Lasciare \"${activeFamily.name}\"?") },
            text = {
                Text("Non riceverai più gli aggiornamenti e le notifiche di questa lista.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onLeaveFamily()
                        showLeaveConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("dialog_confirm_leave_button")
                ) {
                    Text("Lascia")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirmDialog = false }) { Text("Annulla") }
            }
        )
    }

    memberToRemove?.let { target ->
        AlertDialog(
            onDismissRequest = { memberToRemove = null },
            title = { Text("Rimuovere ${target.username}?") },
            text = {
                Text("Il dispositivo con ID ${target.profileId} verrà scollegato dalla lista familiare.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRemoveMember(target)
                        memberToRemove = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("dialog_confirm_remove_member")
                ) {
                    Text("Rimuovi")
                }
            },
            dismissButton = {
                TextButton(onClick = { memberToRemove = null }) { Text("Annulla") }
            }
        )
    }
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    return if (kb < 1024.0) {
        String.format(Locale.ITALIAN, "%.1f KB", kb)
    } else {
        String.format(Locale.ITALIAN, "%.2f MB", kb / 1024.0)
    }
}

@Composable
private fun ActivityEventRow(event: FamilyActivity) {
    val action = ActivityAction.fromRaw(event.action)
    val (icon, verb) = when (action) {
        ActivityAction.ADDED -> Icons.Filled.AddCircleOutline to "ha aggiunto"
        ActivityAction.CHECKED -> Icons.Filled.CheckCircle to "ha spuntato"
        ActivityAction.UNCHECKED -> Icons.AutoMirrored.Filled.Undo to "ha rimesso in lista"
        ActivityAction.REMOVED -> Icons.Filled.Delete to "ha rimosso"
    }
    val timeText = SimpleDateFormat("HH:mm • dd/MM", Locale.ITALIAN)
        .format(Date(event.createdAtMillis))

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${event.actorName} $verb ${event.itemName}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
