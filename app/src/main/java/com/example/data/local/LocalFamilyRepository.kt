package com.example.data.local

import androidx.room.withTransaction
import com.example.model.ActivityAction
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.FamilySyncSnapshot
import com.example.model.KnownPeer
import com.example.model.LocalUserProfile
import com.example.model.RemoteSyncEvents
import com.example.model.ShoppingItem
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

class LocalFamilyRepository(
    private val db: AppDatabase
) {
    private val profileDao = db.profileDao()
    private val familyDao = db.familyDao()
    private val memberDao = db.familyMemberDao()
    private val itemDao = db.shoppingItemDao()
    private val activityDao = db.familyActivityDao()
    private val knownPeerDao = db.knownPeerDao()

    private val random = SecureRandom()

    fun observeActiveProfile(): Flow<LocalUserProfile?> = profileDao.observeActiveProfile()

    fun observeAllProfiles(): Flow<List<LocalUserProfile>> = profileDao.observeAllProfiles()

    fun observeFamiliesForProfile(profileId: String): Flow<List<Family>> =
        familyDao.observeFamiliesForProfile(profileId)

    fun observeMembers(familyId: String): Flow<List<FamilyMember>> =
        memberDao.observeActiveMembers(familyId)

    fun observeShoppingItems(familyId: String): Flow<List<ShoppingItem>> =
        itemDao.observeActiveItems(familyId)

    fun observeActivities(familyId: String): Flow<List<FamilyActivity>> =
        activityDao.observeActivities(familyId)

    suspend fun getActiveProfile(): LocalUserProfile? = profileDao.getActiveProfile()

    suspend fun registerOrActivateProfile(
        username: String,
        customProfileId: String? = null
    ): Result<LocalUserProfile> = runCatching {
        val cleanName = username.trim()
        require(cleanName.length >= 2) { "Inserisci un nome utente di almeno 2 caratteri." }

        val cleanId = customProfileId?.trim()?.uppercase()?.replace(" ", "")
            ?.takeIf { it.isNotBlank() }
            ?: generatePairedProfileId(cleanName)

        require(cleanId.length >= 4) {
            "L'identificativo unico deve contenere almeno 4 caratteri."
        }

        val now = System.currentTimeMillis()
        var savedProfile: LocalUserProfile? = null
        db.withTransaction {
            val existing = profileDao.getProfileById(cleanId)
            val profile = LocalUserProfile(
                profileId = cleanId,
                username = cleanName,
                activeFamilyId = existing?.activeFamilyId,
                isActive = true,
                createdAtMillis = existing?.createdAtMillis ?: now,
                updatedAtMillis = now
            )
            profileDao.deactivateAllProfiles()
            profileDao.upsertProfile(profile)
            if (existing != null && existing.username != cleanName) {
                memberDao.updateUsernameAcrossFamilies(cleanId, cleanName, now)
            }
            savedProfile = profile
        }
        checkNotNull(savedProfile)
    }

    suspend fun activateExistingProfile(profile: LocalUserProfile): Result<Unit> = runCatching {
        db.withTransaction {
            profileDao.deactivateAllProfiles()
            profileDao.upsertProfile(
                profile.copy(
                    isActive = true,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun deleteLocalProfile(profileId: String): Result<Unit> = runCatching {
        profileDao.deleteProfile(profileId)
    }

    suspend fun signOutToRegistration(): Result<Unit> = runCatching {
        profileDao.deactivateAllProfiles()
    }

    suspend fun updateOwnUsername(profileId: String, newUsername: String): Result<Unit> = runCatching {
        val clean = newUsername.trim()
        require(clean.length >= 2) { "Il nome utente deve avere almeno 2 caratteri." }
        val now = System.currentTimeMillis()
        db.withTransaction {
            profileDao.updateUsername(profileId, clean, now)
            memberDao.updateUsernameAcrossFamilies(profileId, clean, now)
        }
    }

    suspend fun createFamily(
        familyName: String,
        creatorProfileId: String,
        creatorUsername: String
    ): Result<Family> = runCatching {
        val cleanName = familyName.trim()
        require(cleanName.isNotEmpty()) { "Inserisci un nome per la famiglia." }
        val now = System.currentTimeMillis()
        val familyId = UUID.randomUUID().toString()
        val inviteCode = generateInviteCode()

        val family = Family(
            id = familyId,
            name = cleanName,
            inviteCode = inviteCode,
            ownerProfileId = creatorProfileId,
            createdAtMillis = now,
            updatedAtMillis = now,
            deleted = false
        )
        val ownerMember = FamilyMember(
            id = "${familyId}_$creatorProfileId",
            familyId = familyId,
            profileId = creatorProfileId,
            username = creatorUsername,
            role = FamilyRoles.OWNER,
            joinedAtMillis = now,
            updatedAtMillis = now,
            removed = false
        )

        db.withTransaction {
            familyDao.upsertFamily(family)
            memberDao.upsertMember(ownerMember)
            profileDao.updateActiveFamily(creatorProfileId, familyId, now)
        }
        family
    }

    suspend fun renameFamily(familyId: String, newName: String): Result<Family> = runCatching {
        val clean = newName.trim()
        require(clean.isNotEmpty()) { "Il nome della famiglia non può essere vuoto." }
        val existing = familyDao.getFamilyById(familyId)
            ?: error("Famiglia non trovata.")
        val updated = existing.copy(
            name = clean,
            updatedAtMillis = System.currentTimeMillis()
        )
        familyDao.upsertFamily(updated)
        updated
    }

    suspend fun regenerateInviteCode(familyId: String): Result<Family> = runCatching {
        val existing = familyDao.getFamilyById(familyId)
            ?: error("Famiglia non trovata.")
        val updated = existing.copy(
            inviteCode = generateInviteCode(),
            updatedAtMillis = System.currentTimeMillis()
        )
        familyDao.upsertFamily(updated)
        updated
    }

    suspend fun switchActiveFamily(profileId: String, familyId: String): Result<Unit> = runCatching {
        profileDao.updateActiveFamily(profileId, familyId, System.currentTimeMillis())
    }

    suspend fun promoteOrDemoteMember(
        familyId: String,
        actorProfileId: String,
        targetMember: FamilyMember,
        newRole: String
    ): Result<Unit> = runCatching {
        val family = familyDao.getFamilyById(familyId) ?: error("Famiglia non trovata.")
        require(family.ownerProfileId == actorProfileId) {
            "Solo il creatore della famiglia può modificare i ruoli."
        }
        require(targetMember.profileId != family.ownerProfileId) {
            "Il creatore mantiene il ruolo di Amministratore."
        }
        memberDao.upsertMember(
            targetMember.copy(
                role = newRole,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeMember(
        familyId: String,
        actorProfileId: String,
        targetMember: FamilyMember
    ): Result<Unit> = runCatching {
        val family = familyDao.getFamilyById(familyId) ?: error("Famiglia non trovata.")
        val members = memberDao.getAllMembersForSync(familyId)
        val actorMember = members.firstOrNull { it.profileId == actorProfileId && !it.removed }
        require(
            family.ownerProfileId == actorProfileId || actorMember?.role == FamilyRoles.OWNER
        ) {
            "Solo un amministratore può rimuovere un familiare."
        }
        require(targetMember.profileId != family.ownerProfileId) {
            "Non è possibile rimuovere il creatore della famiglia."
        }
        memberDao.upsertMember(
            targetMember.copy(
                removed = true,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun leaveFamily(familyId: String, profileId: String): Result<Unit> = runCatching {
        val now = System.currentTimeMillis()
        val memberId = "${familyId}_$profileId"
        val existing = memberDao.getMemberById(memberId)
        if (existing != null) {
            memberDao.upsertMember(
                existing.copy(
                    removed = true,
                    updatedAtMillis = now
                )
            )
        }
        val remaining = memberDao.getAllMembersForSync(familyId).filter { !it.removed }
        val fam = familyDao.getFamilyById(familyId)
        if (fam != null) {
            if (remaining.isNotEmpty() && fam.ownerProfileId == profileId) {
                val nextOwner = remaining.firstOrNull { it.role == FamilyRoles.OWNER } ?: remaining.first()
                familyDao.upsertFamily(fam.copy(ownerProfileId = nextOwner.profileId, updatedAtMillis = now))
                if (nextOwner.role != FamilyRoles.OWNER) {
                    memberDao.upsertMember(nextOwner.copy(role = FamilyRoles.OWNER, updatedAtMillis = now))
                }
            } else if (remaining.isEmpty()) {
                familyDao.upsertFamily(fam.copy(deleted = true, updatedAtMillis = now))
            }
        }
        profileDao.updateActiveFamily(profileId, null, now)
    }

    suspend fun addItem(
        familyId: String,
        name: String,
        quantity: Long,
        unit: String,
        category: String,
        note: String?,
        actorProfileId: String,
        actorName: String
    ): Result<ShoppingItem> = runCatching {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Inserisci il nome dell'articolo." }
        val now = System.currentTimeMillis()
        val itemId = UUID.randomUUID().toString()
        val item = ShoppingItem(
            id = itemId,
            familyId = familyId,
            name = cleanName,
            quantity = quantity.coerceAtLeast(1L),
            unit = unit.ifBlank { "pz" },
            category = category,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            checked = false,
            addedByProfileId = actorProfileId,
            addedByName = actorName,
            checkedByProfileId = null,
            checkedByName = null,
            createdAtMillis = now,
            updatedAtMillis = now,
            deleted = false
        )
        val activity = FamilyActivity(
            id = UUID.randomUUID().toString(),
            familyId = familyId,
            itemId = itemId,
            itemName = cleanName,
            action = ActivityAction.ADDED.name,
            actorProfileId = actorProfileId,
            actorName = actorName,
            createdAtMillis = now
        )
        db.withTransaction {
            itemDao.upsertItem(item)
            activityDao.insertActivity(activity)
        }
        item
    }

    suspend fun toggleItemChecked(
        item: ShoppingItem,
        actorProfileId: String,
        actorName: String
    ): Result<Pair<ShoppingItem, FamilyActivity>> = runCatching {
        val now = System.currentTimeMillis()
        val nextChecked = !item.checked
        val updated = item.copy(
            checked = nextChecked,
            checkedByProfileId = actorProfileId,
            checkedByName = actorName,
            updatedAtMillis = now
        )
        val activity = FamilyActivity(
            id = UUID.randomUUID().toString(),
            familyId = item.familyId,
            itemId = item.id,
            itemName = item.name,
            action = if (nextChecked) ActivityAction.CHECKED.name else ActivityAction.UNCHECKED.name,
            actorProfileId = actorProfileId,
            actorName = actorName,
            createdAtMillis = now
        )
        db.withTransaction {
            itemDao.upsertItem(updated)
            activityDao.insertActivity(activity)
        }
        updated to activity
    }

    suspend fun updateItemDetails(
        itemId: String,
        name: String,
        quantity: Long,
        unit: String,
        category: String,
        note: String?
    ): Result<ShoppingItem> = runCatching {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Inserisci il nome dell'articolo." }
        val existing = itemDao.getItemById(itemId) ?: error("Articolo non trovato.")
        val updated = existing.copy(
            name = cleanName,
            quantity = quantity.coerceAtLeast(1L),
            unit = unit.ifBlank { "pz" },
            category = category,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            updatedAtMillis = System.currentTimeMillis()
        )
        itemDao.upsertItem(updated)
        updated
    }

    suspend fun deleteItem(
        item: ShoppingItem,
        actorProfileId: String,
        actorName: String
    ): Result<Pair<ShoppingItem, FamilyActivity>> = runCatching {
        val now = System.currentTimeMillis()
        val tombstone = item.copy(deleted = true, updatedAtMillis = now)
        val activity = FamilyActivity(
            id = UUID.randomUUID().toString(),
            familyId = item.familyId,
            itemId = item.id,
            itemName = item.name,
            action = ActivityAction.REMOVED.name,
            actorProfileId = actorProfileId,
            actorName = actorName,
            createdAtMillis = now
        )
        db.withTransaction {
            itemDao.upsertItem(tombstone)
            activityDao.insertActivity(activity)
        }
        tombstone to activity
    }

    suspend fun clearCheckedItems(items: List<ShoppingItem>): Result<Unit> = runCatching {
        if (items.isEmpty()) return@runCatching
        val now = System.currentTimeMillis()
        val tombstones = items.map { it.copy(deleted = true, updatedAtMillis = now) }
        itemDao.upsertItems(tombstones)
    }

    suspend fun getActivitiesForItemSince(familyId: String, itemId: String): List<FamilyActivity> =
        activityDao.getActivitiesForSync(familyId).filter { it.itemId == itemId }

    suspend fun syncRemoteFamiliesList(
        remoteFamilies: List<Family>,
        localProfileId: String
    ) {
        if (remoteFamilies.isEmpty()) return
        val now = System.currentTimeMillis()
        db.withTransaction {
            remoteFamilies.forEach { remote ->
                val local = familyDao.getFamilyById(remote.id)
                if (local == null) {
                    if (!remote.deleted) {
                        familyDao.upsertFamily(remote)
                    }
                } else if (remote.updatedAtMillis >= local.updatedAtMillis) {
                    familyDao.upsertFamily(remote)
                }
            }
            val profile = profileDao.getProfileById(localProfileId)
            val currentActive = profile?.activeFamilyId?.let { familyDao.getFamilyById(it) }
            if (currentActive == null || currentActive.deleted) {
                val firstValid = remoteFamilies.firstOrNull { !it.deleted }
                if (firstValid != null) {
                    profileDao.updateActiveFamily(localProfileId, firstValid.id, now)
                }
            }
        }
    }

    suspend fun applyRemoteMembers(
        familyId: String,
        remoteMembers: List<FamilyMember>,
        localProfileId: String
    ): Boolean {
        var removedLocalUser = false
        db.withTransaction {
            val existing = memberDao.getAllMembersForSync(familyId).associateBy { it.id }
            val toUpsert = mutableListOf<FamilyMember>()
            for (remote in remoteMembers) {
                val local = existing[remote.id]
                if (local == null || remote.updatedAtMillis >= local.updatedAtMillis) {
                    toUpsert.add(remote)
                    if (remote.profileId == localProfileId && remote.removed && local?.removed != true) {
                        removedLocalUser = true
                    }
                }
            }
            if (toUpsert.isNotEmpty()) {
                memberDao.upsertMembers(toUpsert)
            }
        }
        return removedLocalUser
    }

    suspend fun applyRemoteItems(
        familyId: String,
        remoteItems: List<ShoppingItem>,
        localProfileId: String,
        emitAlertsForNewItems: Boolean
    ): RemoteSyncEvents {
        val addedItems = mutableListOf<ShoppingItem>()
        val checkedItems = mutableListOf<ShoppingItem>()
        val uncheckedItems = mutableListOf<ShoppingItem>()
        db.withTransaction {
            val existing = itemDao.getAllItemsForSync(familyId).associateBy { it.id }
            val toUpsert = mutableListOf<ShoppingItem>()
            for (remote in remoteItems) {
                val local = existing[remote.id]
                if (local == null) {
                    toUpsert.add(remote)
                    if (emitAlertsForNewItems && !remote.deleted && remote.addedByProfileId != localProfileId) {
                        addedItems.add(remote)
                    }
                } else if (remote.updatedAtMillis > local.updatedAtMillis) {
                    toUpsert.add(remote)
                    if (!remote.deleted && local.deleted && remote.addedByProfileId != localProfileId) {
                        addedItems.add(remote)
                    } else if (!remote.deleted && !local.deleted && local.checked != remote.checked && remote.checkedByProfileId != localProfileId) {
                        if (remote.checked) checkedItems.add(remote) else uncheckedItems.add(remote)
                    }
                }
            }
            if (toUpsert.isNotEmpty()) {
                itemDao.upsertItems(toUpsert)
            }
        }
        return RemoteSyncEvents(
            addedItems = addedItems,
            checkedItems = checkedItems,
            uncheckedItems = uncheckedItems
        )
    }

    suspend fun applyRemoteActivities(activities: List<FamilyActivity>) {
        if (activities.isNotEmpty()) {
            activityDao.insertActivities(activities)
        }
    }

    // P2P Synchronization Operations & Battery/Data-Efficient Delta Helpers
    suspend fun getKnownPeersForFamily(familyId: String): List<KnownPeer> =
        knownPeerDao.getKnownPeersForFamily(familyId)

    suspend fun getKnownPeer(endpointKey: String): KnownPeer? =
        knownPeerDao.getKnownPeer(endpointKey)

    suspend fun upsertKnownPeer(peer: KnownPeer) {
        knownPeerDao.upsertKnownPeer(peer)
    }

    suspend fun updateKnownPeerSyncState(endpointKey: String, digest: String, syncedAtMillis: Long) {
        knownPeerDao.updateSyncState(endpointKey, digest, syncedAtMillis)
    }

    suspend fun computeFamilyDigest(familyId: String): String? {
        val family = familyDao.getFamilyById(familyId) ?: return null
        val members = memberDao.getAllMembersForSync(familyId).sortedBy { it.id }
        val items = itemDao.getAllItemsForSync(familyId).sortedBy { it.id }
        val activities = activityDao.getActivitiesForSync(familyId).sortedBy { it.id }
        val md = MessageDigest.getInstance("SHA-256")
        md.update("F:${family.id}:${family.updatedAtMillis}:${family.deleted}:${family.inviteCode}".toByteArray())
        members.forEach { m ->
            md.update("|M:${m.id}:${m.updatedAtMillis}:${m.role}:${m.removed}:${m.username}".toByteArray())
        }
        items.forEach { it ->
            md.update("|I:${it.id}:${it.updatedAtMillis}:${it.checked}:${it.deleted}:${it.quantity}:${it.name}".toByteArray())
        }
        activities.forEach { a ->
            md.update("|A:${a.id}:${a.createdAtMillis}".toByteArray())
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(24)
    }

    suspend fun buildDeltaSnapshot(familyId: String, sinceMillis: Long): FamilySyncSnapshot? {
        if (sinceMillis <= 0L) return buildFamilySnapshot(familyId)
        val family = familyDao.getFamilyById(familyId) ?: return null
        val members = memberDao.getAllMembersForSync(familyId)
            .filter { it.updatedAtMillis > sinceMillis }
        val items = itemDao.getAllItemsForSync(familyId)
            .filter { it.updatedAtMillis > sinceMillis }
        val activities = activityDao.getActivitiesForSync(familyId)
            .filter { it.createdAtMillis > sinceMillis }
        return FamilySyncSnapshot(
            family = family,
            members = members,
            items = items,
            activities = activities
        )
    }

    suspend fun buildFamilySnapshot(familyId: String): FamilySyncSnapshot? {
        val family = familyDao.getFamilyById(familyId) ?: return null
        val members = memberDao.getAllMembersForSync(familyId)
        val items = itemDao.getAllItemsForSync(familyId)
        val activities = activityDao.getActivitiesForSync(familyId)
        return FamilySyncSnapshot(
            family = family,
            members = members,
            items = items,
            activities = activities
        )
    }

    suspend fun findLocalFamilyByInviteCode(inviteCode: String): Family? {
        val cleanCode = inviteCode.trim().uppercase()
        if (cleanCode.isEmpty()) return null
        return familyDao.findActiveFamilyByInviteCode(cleanCode)
    }

    suspend fun acceptJoinRequestLocally(
        inviteCode: String,
        requesterProfileId: String,
        requesterUsername: String
    ): FamilySyncSnapshot? {
        val cleanCode = inviteCode.trim().uppercase()
        val family = familyDao.findActiveFamilyByInviteCode(cleanCode) ?: return null
        val now = System.currentTimeMillis()
        val memberId = "${family.id}_$requesterProfileId"
        val existingMember = memberDao.getMemberById(memberId)

        val member = FamilyMember(
            id = memberId,
            familyId = family.id,
            profileId = requesterProfileId,
            username = requesterUsername.trim().ifBlank { "Familiare" },
            role = existingMember?.role?.takeIf { !existingMember.removed } ?: FamilyRoles.MEMBER,
            joinedAtMillis = existingMember?.joinedAtMillis ?: now,
            updatedAtMillis = now,
            removed = false
        )
        memberDao.upsertMember(member)
        return buildFamilySnapshot(family.id)
    }

    suspend fun saveJoinedFamilySnapshot(
        snapshot: FamilySyncSnapshot,
        localProfileId: String
    ) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            familyDao.upsertFamily(snapshot.family)
            memberDao.upsertMembers(snapshot.members)
            itemDao.upsertItems(snapshot.items)
            activityDao.insertActivities(snapshot.activities)
            profileDao.updateActiveFamily(localProfileId, snapshot.family.id, now)
        }
    }

    suspend fun mergeRemoteSnapshot(
        snapshot: FamilySyncSnapshot,
        localProfileId: String
    ): RemoteSyncEvents {
        val addedItems = mutableListOf<ShoppingItem>()
        val checkedItems = mutableListOf<ShoppingItem>()
        val uncheckedItems = mutableListOf<ShoppingItem>()
        var removedLocalUser = false

        db.withTransaction {
            val localFamily = familyDao.getFamilyById(snapshot.family.id) ?: return@withTransaction
            val localMember = memberDao.getMemberById("${localFamily.id}_$localProfileId")

            // Do not accept sync if local user was removed and remote hasn't re-added them newer than removal
            val remoteLocalMember = snapshot.members.firstOrNull { it.profileId == localProfileId }
            if (localMember?.removed == true && (remoteLocalMember == null || remoteLocalMember.updatedAtMillis <= localMember.updatedAtMillis)) {
                return@withTransaction
            }

            if (snapshot.family.updatedAtMillis > localFamily.updatedAtMillis) {
                familyDao.upsertFamily(snapshot.family)
            }

            val existingMembers = memberDao.getAllMembersForSync(localFamily.id).associateBy { it.id }
            val membersToUpsert = mutableListOf<FamilyMember>()
            for (remoteMember in snapshot.members) {
                val existing = existingMembers[remoteMember.id]
                if (existing == null || remoteMember.updatedAtMillis > existing.updatedAtMillis) {
                    membersToUpsert.add(remoteMember)
                    if (remoteMember.profileId == localProfileId && remoteMember.removed && existing?.removed != true) {
                        removedLocalUser = true
                    }
                }
            }
            if (membersToUpsert.isNotEmpty()) {
                memberDao.upsertMembers(membersToUpsert)
            }

            val existingItems = itemDao.getAllItemsForSync(localFamily.id).associateBy { it.id }
            val itemsToUpsert = mutableListOf<ShoppingItem>()
            for (remoteItem in snapshot.items) {
                val local = existingItems[remoteItem.id]
                if (local == null) {
                    itemsToUpsert.add(remoteItem)
                    if (!remoteItem.deleted && remoteItem.addedByProfileId != localProfileId) {
                        addedItems.add(remoteItem)
                    }
                } else if (remoteItem.updatedAtMillis > local.updatedAtMillis) {
                    itemsToUpsert.add(remoteItem)
                    if (!remoteItem.deleted && local.deleted && remoteItem.addedByProfileId != localProfileId) {
                        addedItems.add(remoteItem)
                    } else if (!remoteItem.deleted && !local.deleted && local.checked != remoteItem.checked && remoteItem.checkedByProfileId != localProfileId) {
                        if (remoteItem.checked) {
                            checkedItems.add(remoteItem)
                        } else {
                            uncheckedItems.add(remoteItem)
                        }
                    }
                }
            }
            if (itemsToUpsert.isNotEmpty()) {
                itemDao.upsertItems(itemsToUpsert)
            }

            if (snapshot.activities.isNotEmpty()) {
                activityDao.insertActivities(snapshot.activities)
            }
        }

        return RemoteSyncEvents(
            addedItems = addedItems,
            checkedItems = checkedItems,
            uncheckedItems = uncheckedItems,
            removedLocalUser = removedLocalUser
        )
    }

    fun generateUniqueProfileId(): String = generatePairedProfileId("")

    fun generateRandomProfileSuffix(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString {
            repeat(6) {
                append(alphabet[random.nextInt(alphabet.length)])
            }
        }
    }

    fun generatePairedProfileId(
        username: String,
        suffix: String = generateRandomProfileSuffix()
    ): String {
        val alphaPrefix = username
            .uppercase()
            .replace("[^A-Z0-9]".toRegex(), "")
            .take(4)
            .let { if (it.length >= 2) it else "SPV" }
        val cleanSuffix = suffix.uppercase().replace("[^A-Z0-9]".toRegex(), "")
            .ifBlank { generateRandomProfileSuffix() }
        return "$alphaPrefix-$cleanSuffix"
    }

    private fun generateInviteCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString {
            repeat(6) {
                append(alphabet[random.nextInt(alphabet.length)])
            }
        }
    }
}
