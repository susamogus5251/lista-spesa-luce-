package com.example.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.GroceryCategory
import com.example.model.P2pNodeStatus
import com.example.model.ShoppingItem
import com.example.model.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingListScreen(
    activeFamily: Family?,
    activeMemberCount: Int,
    discoveredPeers: List<DiscoveredPeer>,
    p2pStatus: P2pNodeStatus,
    itemsUi: UiState<List<ShoppingItem>>,
    selectedCategoryFilter: String?,
    isBusy: Boolean,
    onSelectCategoryFilter: (String?) -> Unit,
    onCreateFamily: (String) -> Unit,
    onJoinFamilyByHost: (host: String, port: Int, inviteCode: String) -> Unit,
    onSyncNow: () -> Unit,
    onAddItem: (name: String, qty: Long, unit: String, category: GroceryCategory, note: String?) -> Unit,
    onToggleItem: (ShoppingItem) -> Unit,
    onUpdateItem: (id: String, name: String, qty: Long, unit: String, category: GroceryCategory, note: String?) -> Unit,
    onDeleteItem: (ShoppingItem) -> Unit,
    onClearChecked: () -> Unit,
    onNavigateToStores: () -> Unit
) {
    var quickName by remember { mutableStateOf("") }
    var showAddSheet by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<ShoppingItem?>(null) }

    if (activeFamily == null) {
        FamilyOnboardingSection(
            isBusy = isBusy,
            discoveredPeers = discoveredPeers,
            p2pStatus = p2pStatus,
            onCreateFamily = onCreateFamily,
            onJoinFamilyByHost = onJoinFamilyByHost
        )
        return
    }

    val allItems = (itemsUi as? UiState.Success)?.data.orEmpty()
    val pendingItems = allItems.filter { !it.checked }
    val checkedItems = allItems.filter { it.checked }
    val filteredItems = if (selectedCategoryFilter == null) {
        allItems
    } else {
        allItems.filter { it.category == selectedCategoryFilter }
    }
    val peersInFamily = discoveredPeers.count { it.familyId == activeFamily.id }

    Column(modifier = Modifier.fillMaxSize()) {
        // Family Sync Header & Quick Add Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable(onClick = onSyncNow)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = "Sincronizza P2P",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val peerLabel = if (peersInFamily > 0) {
                                "$peersInFamily online P2P"
                            } else {
                                "P2P pronto"
                            }
                            Text(
                                text = "${activeFamily.name} • $activeMemberCount familiari • $peerLabel",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (pendingItems.isEmpty()) "Tutto pronto in dispensa" else "${pendingItems.size} da prendere • ${checkedItems.size} nel carrello",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (pendingItems.isNotEmpty()) {
                        AssistChip(
                            onClick = onNavigateToStores,
                            modifier = Modifier.testTag("find_stores_chip"),
                            label = { Text("Dove comprare") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Storefront,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }
                }

                // Quick add input row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = quickName,
                        onValueChange = { quickName = it },
                        placeholder = { Text("Aggiungi articolo veloce...") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_add_input"),
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (quickName.isNotBlank()) {
                                    onAddItem(
                                        quickName.trim(),
                                        1L,
                                        "pz",
                                        inferCategory(quickName),
                                        null
                                    )
                                    quickName = ""
                                }
                            }
                        )
                    )
                    Button(
                        onClick = {
                            if (quickName.isNotBlank()) {
                                onAddItem(
                                    quickName.trim(),
                                    1L,
                                    "pz",
                                    inferCategory(quickName),
                                    null
                                )
                                quickName = ""
                            } else {
                                showAddSheet = true
                            }
                        },
                        modifier = Modifier
                            .height(54.dp)
                            .testTag("add_item_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Aggiungi articolo"
                        )
                    }
                }

                // Category filter chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedCategoryFilter == null,
                        onClick = { onSelectCategoryFilter(null) },
                        label = { Text("Tutti (${allItems.size})") }
                    )
                    GroceryCategory.entries.forEach { cat ->
                        val count = allItems.count { it.category == cat.label }
                        if (count > 0) {
                            FilterChip(
                                selected = selectedCategoryFilter == cat.label,
                                onClick = {
                                    onSelectCategoryFilter(
                                        if (selectedCategoryFilter == cat.label) null else cat.label
                                    )
                                },
                                label = { Text("${cat.label} ($count)") }
                            )
                        }
                    }
                }
            }
        }

        // Content area
        when (itemsUi) {
            is UiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            is UiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Text(
                            text = itemsUi.message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
            is UiState.Success -> {
                if (filteredItems.isEmpty()) {
                    EmptyShoppingState(
                        onOpenDetailsSheet = { showAddSheet = true },
                        onQuickSuggestion = { name, cat ->
                            onAddItem(name, 1L, "pz", cat, null)
                        }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val pendingFiltered = filteredItems.filter { !it.checked }
                        val checkedFiltered = filteredItems.filter { it.checked }

                        items(pendingFiltered, key = { it.id }) { item ->
                            ShoppingItemCard(
                                item = item,
                                onToggle = { onToggleItem(item) },
                                onEdit = { editingItem = item },
                                onDelete = { onDeleteItem(item) }
                            )
                        }

                        if (checkedFiltered.isNotEmpty()) {
                            item(key = "checked_header") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Nel carrello (${checkedFiltered.size})",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(
                                        onClick = onClearChecked,
                                        modifier = Modifier.testTag("clear_checked_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.CleaningServices,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Svuota presi")
                                    }
                                }
                            }

                            items(checkedFiltered, key = { it.id }) { item ->
                                ShoppingItemCard(
                                    item = item,
                                    onToggle = { onToggleItem(item) },
                                    onEdit = { editingItem = item },
                                    onDelete = { onDeleteItem(item) }
                                )
                            }
                        }

                        item(key = "bottom_spacer") {
                            Spacer(modifier = Modifier.height(72.dp))
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet || editingItem != null) {
        ItemEditorSheet(
            initialItem = editingItem,
            onDismiss = {
                showAddSheet = false
                editingItem = null
            },
            onSave = { name, qty, unit, category, note ->
                val target = editingItem
                if (target == null) {
                    onAddItem(name, qty, unit, category, note)
                } else {
                    onUpdateItem(target.id, name, qty, unit, category, note)
                }
                showAddSheet = false
                editingItem = null
            }
        )
    }
}

@Composable
private fun ShoppingItemCard(
    item: ShoppingItem,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val cardAlpha = if (item.checked) 0.68f else 1f
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(cardAlpha)
            .testTag("shopping_item_${item.id}"),
        colors = CardDefaults.cardColors(
            containerColor = if (item.checked) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .clickable(onClick = onToggle)
                    .testTag("toggle_item_${item.id}"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            if (item.checked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.primaryContainer
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (item.checked) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Spuntato",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "${item.quantity} ${item.unit}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }

                val attribution = if (item.checked && !item.checkedByName.isNullOrBlank()) {
                    "Spuntato da ${item.checkedByName}"
                } else {
                    "Aggiunto da ${item.addedByName} • ${item.category}"
                }
                Text(
                    text = attribution,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!item.note.isNullOrBlank()) {
                    Text(
                        text = item.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(
                onClick = onEdit,
                modifier = Modifier.testTag("edit_item_${item.id}")
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = "Modifica articolo",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_item_${item.id}")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Elimina articolo",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyShoppingState(
    onOpenDetailsSheet: () -> Unit,
    onQuickSuggestion: (String, GroceryCategory) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_empty_basket_art),
            contentDescription = "Lista della spesa vuota",
            modifier = Modifier
                .size(160.dp)
                .clip(RoundedCornerShape(28.dp)),
            contentScale = ContentScale.Crop
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Lista della spesa vuota",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Aggiungi i prodotti da comprare: i dispositivi della famiglia connessi in P2P riceveranno aggiornamenti e notifiche in tempo reale.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "Latte Intero" to GroceryCategory.LATTICINI,
                "Pane Casereccio" to GroceryCategory.PANETTERIA,
                "Pomodori" to GroceryCategory.ORTOFRUTTA,
                "Olio EVO" to GroceryCategory.DISPENSA
            ).forEach { (label, cat) ->
                AssistChip(
                    onClick = { onQuickSuggestion(label, cat) },
                    label = { Text("+ $label") }
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onOpenDetailsSheet,
            modifier = Modifier.testTag("open_add_sheet_button")
        ) {
            Icon(imageVector = Icons.Filled.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Aggiungi con quantità e reparto")
        }
    }
}

@Composable
private fun FamilyOnboardingSection(
    isBusy: Boolean,
    discoveredPeers: List<DiscoveredPeer>,
    p2pStatus: P2pNodeStatus,
    onCreateFamily: (String) -> Unit,
    onJoinFamilyByHost: (host: String, port: Int, inviteCode: String) -> Unit
) {
    var familyName by remember { mutableStateOf("Famiglia") }
    var inviteCode by remember { mutableStateOf("") }
    var hostInput by remember { mutableStateOf("") }
    var portInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.FamilyRestroom,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(52.dp)
        )
        Text(
            text = "Configura la tua Famiglia P2P",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = "Nessun server centrale: crea una lista familiare sul tuo dispositivo oppure collegati direttamente a un familiare sulla rete locale.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Nuova lista di famiglia", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = familyName,
                    onValueChange = { familyName = it },
                    label = { Text("Nome famiglia") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_family_name_input")
                )
                Button(
                    onClick = { onCreateFamily(familyName) },
                    enabled = !isBusy && familyName.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("onboarding_create_family_button")
                ) {
                    Text("Crea lista famiglia")
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.WifiTethering,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Unisciti a un familiare vicino (P2P)", style = MaterialTheme.typography.titleMedium)
                }

                Text(
                    text = p2pStatus.statusMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val familyPeers = discoveredPeers.filter { !it.familyName.isNullOrBlank() }
                if (familyPeers.isNotEmpty()) {
                    Text(
                        text = "Dispositivi trovati in rete locale (tocca per compilare):",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    familyPeers.forEach { peer ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    hostInput = peer.hostAddress
                                    portInput = peer.port.toString()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${peer.username} • ${peer.familyName}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${peer.hostAddress}:${peer.port} (${peer.profileId})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "Seleziona",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hostInput,
                        onValueChange = { hostInput = it },
                        label = { Text("IP familiare") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1.5f)
                            .testTag("onboarding_peer_ip_input")
                    )
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text("Porta") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("onboarding_peer_port_input")
                    )
                }

                OutlinedTextField(
                    value = inviteCode,
                    onValueChange = { inviteCode = it.uppercase().take(8) },
                    label = { Text("Codice invito (es. A7K9P2)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_invite_code_input")
                )

                val parsedPort = portInput.toIntOrNull()
                OutlinedButton(
                    onClick = {
                        if (parsedPort != null) {
                            onJoinFamilyByHost(hostInput.trim(), parsedPort, inviteCode)
                        }
                    },
                    enabled = !isBusy && hostInput.isNotBlank() && parsedPort != null && inviteCode.trim().length >= 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("onboarding_join_family_button")
                ) {
                    Text("Connetti e unisciti in P2P")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemEditorSheet(
    initialItem: ShoppingItem?,
    onDismiss: () -> Unit,
    onSave: (name: String, qty: Long, unit: String, category: GroceryCategory, note: String?) -> Unit
) {
    var name by remember(initialItem) { mutableStateOf(initialItem?.name.orEmpty()) }
    var quantity by remember(initialItem) { mutableLongStateOf(initialItem?.quantity ?: 1L) }
    var unit by remember(initialItem) { mutableStateOf(initialItem?.unit ?: "pz") }
    var category by remember(initialItem) {
        mutableStateOf(GroceryCategory.fromRaw(initialItem?.category))
    }
    var note by remember(initialItem) { mutableStateOf(initialItem?.note.orEmpty()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = if (initialItem == null) "Nuovo articolo" else "Modifica articolo",
                style = MaterialTheme.typography.headlineSmall
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome prodotto") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sheet_item_name_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { if (quantity > 1L) quantity -= 1L },
                        modifier = Modifier.testTag("sheet_qty_minus")
                    ) {
                        Icon(Icons.Filled.Remove, contentDescription = "Riduci quantità")
                    }
                    Text(
                        text = quantity.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    IconButton(
                        onClick = { if (quantity < 999L) quantity += 1L },
                        modifier = Modifier.testTag("sheet_qty_plus")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Aumenta quantità")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("pz", "kg", "g", "L", "conf").forEach { u ->
                        FilterChip(
                            selected = unit == u,
                            onClick = { unit = u },
                            label = { Text(u) }
                        )
                    }
                }
            }

            Text("Reparto", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GroceryCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = { category = cat },
                        label = { Text(cat.label) }
                    )
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Marca o nota (opzionale)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Annulla")
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            onSave(name.trim(), quantity, unit, category, note.trim().ifBlank { null })
                        }
                    },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.testTag("sheet_save_item_button")
                ) {
                    Text("Salva")
                }
            }
        }
    }
}

private fun inferCategory(name: String): GroceryCategory {
    val lower = name.lowercase()
    return when {
        listOf("mela", "pera", "banana", "pomodor", "insalata", "zucchin", "patat", "limon", "frutta", "verdur")
            .any { it in lower } -> GroceryCategory.ORTOFRUTTA
        listOf("latte", "uova", "formagg", "mozzarella", "yogurt", "burro", "parmigiano", "ricotta")
            .any { it in lower } -> GroceryCategory.LATTICINI
        listOf("pane", "focaccia", "brioche", "panini", "farina", "biscott", "grissini")
            .any { it in lower } -> GroceryCategory.PANETTERIA
        listOf("pollo", "carne", "manzo", "maiale", "prosciutto", "salame", "pesce", "salmone", "tonno")
            .any { it in lower } -> GroceryCategory.CARNE_PESCE
        listOf("acqua", "vino", "birra", "succo", "caffè", "caffe", "tè", "bibita")
            .any { it in lower } -> GroceryCategory.BEVANDE
        listOf("detersivo", "sapone", "shampoo", "carta", "dentifricio", "spugna", "candeggina")
            .any { it in lower } -> GroceryCategory.CASA_IGIENE
        listOf("pasta", "riso", "olio", "passata", "sale", "zucchero", "legumi")
            .any { it in lower } -> GroceryCategory.DISPENSA
        else -> GroceryCategory.ALTRO
    }
}
