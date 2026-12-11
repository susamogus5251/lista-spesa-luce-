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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.model.ActivityAction
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.LocalUserProfile
import com.example.model.P2pNodeStatus
import com.example.model.UiState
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
    onUpdateUsername: (String) -> Unit,
    onSwitchProfile: () -> Unit,
    onSwitchFamily: (String) -> Unit,
    onCreateFamily: (String) -> Unit,
    onRenameFamily: (String) -> Unit,
    onRegenerateInviteCode: () -> Unit,
    onLeaveFamily: () -> Unit,
    onJoinFamilyByHost: (host: String, port: Int, inviteCode: String) -> Unit,
    onConnectManualPeer: (host: String, port: Int) -> Unit,
    onSyncNow: () -> Unit,
    onToggleMemberRole: (FamilyMember) -> Unit,
    onRemoveMember: (FamilyMember) -> Unit,
    onShowFeedback: (String) -> Unit
) {
    val context = LocalContext.current

    var showEditUsernameDialog by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showRenameFamilyDialog by remember { mutableStateOf(false) }
    var showJoinDialog by remember { mutableStateOf(false) }
    var showManualPeerDialog by remember { mutableStateOf(false) }
    var showLeaveConfirmDialog by remember { mutableStateOf(false) }
    var memberToRemove by remember { mutableStateOf<FamilyMember?>(null) }

    var notificationsGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Local profile card (Username + Unique Profile ID)
        item(key = "user_profile_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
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
                                text = "ID Univoco: ${currentProfile.profileId}",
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
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }

        // Notifications status card
        item(key = "notifications_card") {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (notificationsGranted) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                ),
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (notificationsGranted) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff,
                        contentDescription = null,
                        tint = if (notificationsGranted) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (notificationsGranted) "Notifiche in tempo reale attive" else "Attiva notifiche in tempo reale",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (notificationsGranted) {
                                "Avviso immediato quando un familiare aggiunge o spunta un articolo in P2P."
                            } else {
                                "Consenti le notifiche per sapere subito quando la lista cambia."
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

        // Peer-to-Peer Direct Network Status Card
        item(key = "p2p_network_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(22.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.WifiTethering,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Connessione Peer-to-Peer",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = p2pStatus.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    val lastSyncText = p2pStatus.lastSyncMillis?.let { millis ->
                        val fmt = SimpleDateFormat("HH:mm:ss", Locale.ITALIAN).format(Date(millis))
                        "Ultima sincronizzazione P2P: $fmt • Dispositivi rilevati: ${discoveredPeers.size}"
                    } ?: "Dispositivi rilevati in rete locale: ${discoveredPeers.size}"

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
                            modifier = Modifier
                                .weight(1f)
                                .testTag("p2p_sync_now_button")
                        ) {
                            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sincronizza")
                        }
                        OutlinedButton(
                            onClick = { showManualPeerDialog = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("p2p_manual_connect_button")
                        ) {
                            Text("Connetti IP")
                        }
                    }
                }
            }
        }

        // Family management & switcher
        item(key = "family_controls") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(
                                            text = "Codice invito famiglia P2P",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = activeFamily.inviteCode,
                                            style = MaterialTheme.typography.titleLarge,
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
                                                Icon(Icons.Filled.Refresh, contentDescription = "Rigenera codice invito")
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
                                        IconButton(
                                            onClick = {
                                                val endpointHint = if (p2pStatus.localIpAddress != null && p2pStatus.localPort > 0) {
                                                    " Indirizzo P2P: ${p2pStatus.localIpAddress}:${p2pStatus.localPort}"
                                                } else ""
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(
                                                        Intent.EXTRA_TEXT,
                                                        "Unisciti alla lista \"${activeFamily.name}\" su SpesaVicino! Codice invito: ${activeFamily.inviteCode}.$endpointHint"
                                                    )
                                                }
                                                context.startActivity(Intent.createChooser(shareIntent, "Condividi invito famiglia"))
                                            },
                                            modifier = Modifier.testTag("share_invite_button")
                                        ) {
                                            Icon(Icons.Filled.Share, contentDescription = "Condividi invito famiglia")
                                        }
                                    }
                                }

                                if (p2pStatus.localIpAddress != null && p2pStatus.localPort > 0) {
                                    Text(
                                        text = "Endpoint locale: ${p2pStatus.localIpAddress}:${p2pStatus.localPort}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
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
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_join_family_dialog")
                        ) {
                            Icon(Icons.Filled.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Unisciti P2P")
                        }
                    }
                }
            }
        }

        // Members management list
        if (members.isNotEmpty()) {
            item(key = "members_title") {
                Text(
                    text = "Gestione membri (${members.size})",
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
                                    text = "${member.profileId} • ${if (isPeerOnline) "Online P2P" else "Offline"}",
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
                                    MaterialTheme.colorScheme.surfaceVariant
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

        // Live activity feed
        item(key = "activity_title") {
            Text(
                text = "Attività in tempo reale",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (activities.isEmpty()) {
            item(key = "activity_empty") {
                Text(
                    text = "Le aggiunte e le spunte dei familiari appariranno qui in tempo reale.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(activities, key = { "act_${it.id}" }) { event ->
                ActivityEventRow(event = event)
            }
        }

        item(key = "family_bottom_spacer") {
            Spacer(modifier = Modifier.height(72.dp))
        }
    }

    if (showEditUsernameDialog) {
        var newUsername by remember(currentProfile.username) { mutableStateOf(currentProfile.username) }
        AlertDialog(
            onDismissRequest = { showEditUsernameDialog = false },
            title = { Text("Modifica nome utente") },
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
                    enabled = newUsername.trim().length >= 2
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
                    enabled = newName.isNotBlank()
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
                    enabled = famName.isNotBlank()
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
        var host by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showJoinDialog = false },
            title = { Text("Unisciti a una famiglia in P2P") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (discoveredPeers.isNotEmpty()) {
                        Text(
                            text = "Dispositivi vicini rilevati:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        discoveredPeers.take(4).forEach { peer ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        host = peer.hostAddress
                                        port = peer.port.toString()
                                    }
                            ) {
                                Text(
                                    text = "${peer.username} (${peer.familyName ?: "Senza famiglia"}) • ${peer.hostAddress}:${peer.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            label = { Text("IP") },
                            singleLine = true,
                            modifier = Modifier.weight(1.5f)
                        )
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("Porta") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.uppercase().take(8) },
                        label = { Text("Codice invito") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_join_family_input")
                    )
                }
            },
            confirmButton = {
                val parsedPort = port.toIntOrNull()
                Button(
                    onClick = {
                        if (host.isNotBlank() && parsedPort != null && code.trim().length >= 6) {
                            onJoinFamilyByHost(host.trim(), parsedPort, code)
                            showJoinDialog = false
                        }
                    },
                    enabled = host.isNotBlank() && parsedPort != null && code.trim().length >= 6
                ) {
                    Text("Unisciti")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJoinDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showManualPeerDialog) {
        var host by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualPeerDialog = false },
            title = { Text("Connetti dispositivo P2P") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Inserisci indirizzo IP e porta mostrati nell'app di un altro familiare.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Indirizzo IP (es. 192.168.1.42)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("Porta TCP") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                val parsedPort = port.toIntOrNull()
                Button(
                    onClick = {
                        if (host.isNotBlank() && parsedPort != null) {
                            onConnectManualPeer(host.trim(), parsedPort)
                            showManualPeerDialog = false
                        }
                    },
                    enabled = host.isNotBlank() && parsedPort != null
                ) {
                    Text("Connetti")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualPeerDialog = false }) { Text("Annulla") }
            }
        )
    }

    if (showLeaveConfirmDialog && activeFamily != null) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirmDialog = false },
            title = { Text("Lasciare \"${activeFamily.name}\"?") },
            text = {
                Text("Non riceverai più gli aggiornamenti e le notifiche P2P di questa lista.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onLeaveFamily()
                        showLeaveConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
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
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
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

@Composable
private fun ActivityEventRow(event: FamilyActivity) {
    val action = ActivityAction.fromRaw(event.action)
    val (icon, verb) = when (action) {
        ActivityAction.ADDED -> Icons.Filled.AddCircleOutline to "ha aggiunto"
        ActivityAction.CHECKED -> Icons.Filled.CheckCircle to "ha spuntato"
        ActivityAction.UNCHECKED -> Icons.Filled.Undo to "ha rimesso in lista"
        ActivityAction.REMOVED -> Icons.Filled.Delete to "ha rimosso"
    }
    val timeText = SimpleDateFormat("HH:mm • dd/MM", Locale.ITALIAN)
        .format(Date(event.createdAtMillis))

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
