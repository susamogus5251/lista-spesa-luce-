package com.example.data.remote

import android.content.Context
import android.util.Log
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.FamilySyncSnapshot
import com.example.model.ShoppingItem
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

private const val TAG = "CloudFamilyRepo"
private val ID_REGEX = Regex("^[a-zA-Z0-9_\\-]+$")
private val INVITE_CODE_REGEX = Regex("^[A-Z0-9]{4,16}$")
private val PROFILE_ID_REGEX = Regex("^[A-Za-z0-9\\-_]{4,32}$")

data class RemoteUserRecord(
    val uid: String,
    val profileId: String,
    val username: String,
    val activeFamilyId: String?
)

data class RemoteFamilyDoc(
    val family: Family,
    val ownerUid: String,
    val memberUids: List<String>
)

data class RemoteMemberDoc(
    val uid: String,
    val member: FamilyMember,
    val memberUids: List<String>
)

data class RemoteItemDoc(
    val item: ShoppingItem,
    val memberUids: List<String>,
    val updatedByUid: String
)

data class RemoteActivityDoc(
    val activity: FamilyActivity,
    val memberUids: List<String>,
    val createdByUid: String
)

class CloudFamilyRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Accesso con Google richiesto per sincronizzare nel cloud.")
    }

    private fun DocumentSnapshot.tsMillis(field: String): Long =
        getTimestamp(field, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDate()?.time
            ?: System.currentTimeMillis()

    private fun DocumentSnapshot.longOrDefault(field: String, default: Long): Long =
        (get(field) as? Number)?.toLong() ?: default

    @Suppress("UNCHECKED_CAST")
    private fun DocumentSnapshot.stringList(field: String): List<String> =
        (get(field) as? List<*>)?.mapNotNull { it as? String }?.distinct() ?: emptyList()

    private fun DocumentSnapshot.toRemoteFamilyDoc(): RemoteFamilyDoc? {
        val name = getString("name")?.takeIf { it.isNotBlank() } ?: return null
        val inviteCode = getString("inviteCode")?.takeIf { it.isNotBlank() } ?: return null
        val ownerUid = getString("ownerUid")?.takeIf { it.isNotBlank() } ?: return null
        val ownerProfileId = getString("ownerProfileId")?.takeIf { it.isNotBlank() } ?: return null
        val memberUids = stringList("memberUids")
        val deleted = getBoolean("deleted") ?: false
        return RemoteFamilyDoc(
            family = Family(
                id = id,
                name = name,
                inviteCode = inviteCode,
                ownerProfileId = ownerProfileId,
                createdAtMillis = tsMillis("createdAt"),
                updatedAtMillis = tsMillis("updatedAt"),
                deleted = deleted
            ),
            ownerUid = ownerUid,
            memberUids = memberUids
        )
    }

    private fun DocumentSnapshot.toRemoteMemberDoc(familyId: String): RemoteMemberDoc? {
        val memberUid = getString("uid")?.takeIf { it.isNotBlank() } ?: id
        val profileId = getString("profileId")?.takeIf { it.isNotBlank() } ?: return null
        val username = getString("username")?.takeIf { it.isNotBlank() } ?: "Familiare"
        val role = getString("role")?.takeIf { it in listOf(FamilyRoles.OWNER, FamilyRoles.MEMBER) }
            ?: FamilyRoles.MEMBER
        val removed = getBoolean("removed") ?: false
        return RemoteMemberDoc(
            uid = memberUid,
            member = FamilyMember(
                id = "${familyId}_$profileId",
                familyId = familyId,
                profileId = profileId,
                username = username,
                role = role,
                joinedAtMillis = tsMillis("createdAt"),
                updatedAtMillis = tsMillis("updatedAt"),
                removed = removed
            ),
            memberUids = stringList("memberUids")
        )
    }

    private fun DocumentSnapshot.toRemoteItemDoc(familyId: String): RemoteItemDoc? {
        val name = getString("name")?.takeIf { it.isNotBlank() } ?: return null
        val addedByProfileId = getString("addedByProfileId")?.takeIf { it.isNotBlank() } ?: return null
        val addedByName = getString("addedByName")?.takeIf { it.isNotBlank() } ?: "Familiare"
        val checked = getBoolean("checked") ?: false
        val deleted = getBoolean("deleted") ?: false
        val item = ShoppingItem(
            id = id,
            familyId = familyId,
            name = name,
            quantity = longOrDefault("quantity", 1L).coerceIn(1L, 9999L),
            unit = getString("unit")?.takeIf { it.isNotBlank() } ?: "pz",
            category = getString("category")?.takeIf { it.isNotBlank() } ?: "Altro",
            note = getString("note")?.takeIf { it.isNotBlank() },
            checked = checked,
            addedByProfileId = addedByProfileId,
            addedByName = addedByName,
            checkedByProfileId = getString("checkedByProfileId")?.takeIf { it.isNotBlank() },
            checkedByName = getString("checkedByName")?.takeIf { it.isNotBlank() },
            createdAtMillis = tsMillis("createdAt"),
            updatedAtMillis = tsMillis("updatedAt"),
            deleted = deleted
        )
        return RemoteItemDoc(
            item = item,
            memberUids = stringList("memberUids"),
            updatedByUid = getString("updatedByUid").orEmpty()
        )
    }

    private fun DocumentSnapshot.toRemoteActivityDoc(familyId: String): RemoteActivityDoc? {
        val itemId = getString("itemId")?.takeIf { it.isNotBlank() } ?: return null
        val itemName = getString("itemName")?.takeIf { it.isNotBlank() } ?: return null
        val action = getString("action")?.takeIf { it.isNotBlank() } ?: "ADDED"
        val actorProfileId = getString("actorProfileId")?.takeIf { it.isNotBlank() } ?: return null
        val actorName = getString("actorName")?.takeIf { it.isNotBlank() } ?: "Familiare"
        return RemoteActivityDoc(
            activity = FamilyActivity(
                id = id,
                familyId = familyId,
                itemId = itemId,
                itemName = itemName,
                action = action,
                actorProfileId = actorProfileId,
                actorName = actorName,
                createdAtMillis = tsMillis("createdAt")
            ),
            memberUids = stringList("memberUids"),
            createdByUid = getString("createdByUid").orEmpty()
        )
    }

    private fun cleanProfileId(raw: String): String {
        val cleaned = raw.trim().replace("[^A-Za-z0-9\\-_]".toRegex(), "").take(32)
        return if (PROFILE_ID_REGEX.matches(cleaned)) cleaned else "SPV-${UUID.randomUUID().toString().take(6).uppercase()}"
    }

    private fun cleanUsername(raw: String): String {
        val clean = raw.trim().take(40)
        require(clean.length >= 2) { "Il nome utente deve contenere almeno 2 caratteri." }
        return clean
    }

    suspend fun fetchUserProfileOnce(uid: String): Result<RemoteUserRecord?> {
        val path = "users/$uid"
        return try {
            if (uid.isBlank() || auth.currentUser?.uid != uid) {
                return Result.success(null)
            }
            val snap = db.collection("users").document(uid).get().await()
            if (!snap.exists()) return Result.success(null)
            val profileId = snap.getString("profileId")?.takeIf { it.isNotBlank() } ?: return Result.success(null)
            val username = snap.getString("username")?.takeIf { it.isNotBlank() } ?: return Result.success(null)
            val activeFamilyId = snap.getString("activeFamilyId")?.takeIf { it.isNotBlank() }
            Result.success(RemoteUserRecord(uid, profileId, username, activeFamilyId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun upsertUserProfile(
        profileId: String,
        username: String,
        activeFamilyId: String?
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val safeProfileId = cleanProfileId(profileId)
            val safeUsername = cleanUsername(username)
            val safeFamilyId = activeFamilyId?.trim()?.takeIf { it.isNotBlank() && ID_REGEX.matches(it) }
            val ref = db.collection("users").document(uid)
            docPath = ref.path
            val existing = ref.get().await()
            if (!existing.exists()) {
                val payload = mapOf(
                    "uid" to uid,
                    "profileId" to safeProfileId,
                    "username" to safeUsername,
                    "activeFamilyId" to safeFamilyId,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                ref.set(payload).await()
            } else {
                val updates = mutableMapOf<String, Any>(
                    "profileId" to safeProfileId,
                    "username" to safeUsername,
                    "updatedAt" to FieldValue.serverTimestamp(),
                    "activeFamilyId" to (safeFamilyId ?: FieldValue.delete())
                )
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    fun observeMyFamilies(uid: String): Flow<List<RemoteFamilyDoc>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "families"
        db.collection(path)
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snapshot -> snapshot.documents.mapNotNull { it.toRemoteFamilyDoc() } }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                throw error
            }
            .collect { emit(it) }
    }

    fun observeFamilyMembers(familyId: String, uid: String): Flow<List<RemoteMemberDoc>> {
        if (familyId.isBlank() || uid.isBlank() || auth.currentUser?.uid != uid) {
            return flowOf(emptyList())
        }
        val path = "families/$familyId/members"
        return db.collection("families").document(familyId).collection("members")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snapshot -> snapshot.documents.mapNotNull { it.toRemoteMemberDoc(familyId) } }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                throw error
            }
    }

    fun observeFamilyItems(familyId: String, uid: String): Flow<List<RemoteItemDoc>> {
        if (familyId.isBlank() || uid.isBlank() || auth.currentUser?.uid != uid) {
            return flowOf(emptyList())
        }
        val path = "families/$familyId/items"
        return db.collection("families").document(familyId).collection("items")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snapshot -> snapshot.documents.mapNotNull { it.toRemoteItemDoc(familyId) } }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                throw error
            }
    }

    fun observeFamilyActivities(familyId: String, uid: String): Flow<List<RemoteActivityDoc>> {
        if (familyId.isBlank() || uid.isBlank() || auth.currentUser?.uid != uid) {
            return flowOf(emptyList())
        }
        val path = "families/$familyId/activities"
        return db.collection("families").document(familyId).collection("activities")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snapshot -> snapshot.documents.mapNotNull { it.toRemoteActivityDoc(familyId) } }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                    handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                }
                throw error
            }
    }

    suspend fun createFamilyRemote(
        family: Family,
        creatorProfileId: String,
        creatorUsername: String
    ): Result<Unit> {
        var docPath = "families/${family.id}"
        return try {
            val uid = requireUserId()
            require(ID_REGEX.matches(family.id)) { "ID famiglia non valido." }
            val cleanName = family.name.trim().take(80)
            require(cleanName.isNotEmpty()) { "Inserisci un nome per la famiglia." }
            val cleanCode = family.inviteCode.trim().uppercase()
            require(INVITE_CODE_REGEX.matches(cleanCode)) { "Codice invito non valido." }
            val safeProfileId = cleanProfileId(creatorProfileId)
            val safeUsername = cleanUsername(creatorUsername)

            val familyRef = db.collection("families").document(family.id)
            docPath = familyRef.path
            val familyPayload = mapOf(
                "name" to cleanName,
                "inviteCode" to cleanCode,
                "ownerUid" to uid,
                "ownerProfileId" to safeProfileId,
                "memberUids" to listOf(uid),
                "deleted" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            // Create parent family first so invite_codes and members rules can verify exists(families/familyId)
            familyRef.set(familyPayload).await()

            val batch = db.batch()
            val inviteRef = db.collection("invite_codes").document(cleanCode)
            batch.set(
                inviteRef,
                mapOf(
                    "familyId" to family.id,
                    "familyName" to cleanName,
                    "ownerUid" to uid,
                    "ownerProfileId" to safeProfileId,
                    "active" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )

            val memberRef = familyRef.collection("members").document(uid)
            batch.set(
                memberRef,
                mapOf(
                    "uid" to uid,
                    "familyId" to family.id,
                    "profileId" to safeProfileId,
                    "username" to safeUsername,
                    "role" to FamilyRoles.OWNER,
                    "removed" to false,
                    "memberUids" to listOf(uid),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()

            upsertUserProfile(safeProfileId, safeUsername, family.id)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun renameFamilyRemote(
        familyId: String,
        newName: String,
        inviteCode: String
    ): Result<Unit> {
        val docPath = "families/$familyId"
        return try {
            requireUserId()
            val cleanName = newName.trim().take(80)
            require(cleanName.isNotEmpty()) { "Il nome della famiglia non può essere vuoto." }
            val familyRef = db.collection("families").document(familyId)
            familyRef.update(
                mapOf(
                    "name" to cleanName,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            val cleanCode = inviteCode.trim().uppercase()
            if (INVITE_CODE_REGEX.matches(cleanCode)) {
                runCatching {
                    db.collection("invite_codes").document(cleanCode).update(
                        mapOf(
                            "familyName" to cleanName,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun regenerateInviteCodeRemote(
        family: Family,
        oldInviteCode: String,
        newInviteCode: String
    ): Result<Unit> {
        val docPath = "families/${family.id}"
        return try {
            val uid = requireUserId()
            val cleanNew = newInviteCode.trim().uppercase()
            require(INVITE_CODE_REGEX.matches(cleanNew)) { "Codice invito non valido." }
            val cleanOld = oldInviteCode.trim().uppercase()

            val batch = db.batch()
            batch.update(
                db.collection("families").document(family.id),
                mapOf(
                    "inviteCode" to cleanNew,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            if (cleanOld.isNotBlank() && cleanOld != cleanNew && INVITE_CODE_REGEX.matches(cleanOld)) {
                batch.update(
                    db.collection("invite_codes").document(cleanOld),
                    mapOf(
                        "active" to false,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.set(
                db.collection("invite_codes").document(cleanNew),
                mapOf(
                    "familyId" to family.id,
                    "familyName" to family.name.trim().take(80),
                    "ownerUid" to uid,
                    "ownerProfileId" to cleanProfileId(family.ownerProfileId),
                    "active" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun joinFamilyByInviteCodeRemote(
        inviteCode: String,
        localProfileId: String,
        localUsername: String
    ): Result<FamilySyncSnapshot> {
        var docPath = "invite_codes/$inviteCode"
        return try {
            val uid = requireUserId()
            val cleanCode = inviteCode.trim().uppercase()
            require(INVITE_CODE_REGEX.matches(cleanCode)) { "Codice invito non valido." }
            val safeProfileId = cleanProfileId(localProfileId)
            val safeUsername = cleanUsername(localUsername)

            docPath = "invite_codes/$cleanCode"
            val inviteSnap = db.collection("invite_codes").document(cleanCode).get().await()
            if (!inviteSnap.exists()) {
                return Result.failure(IllegalArgumentException("Nessuna lista trovata per il codice \"$cleanCode\"."))
            }
            val isActive = inviteSnap.getBoolean("active") ?: false
            if (!isActive) {
                return Result.failure(IllegalStateException("Questo codice di invito è scaduto o è stato sostituito."))
            }
            val familyId = inviteSnap.getString("familyId")?.takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("Codice invito incompleto."))

            docPath = "families/$familyId"
            val familyRef = db.collection("families").document(familyId)
            val familySnap = familyRef.get().await()
            val remoteFamily = familySnap.toRemoteFamilyDoc()
                ?: return Result.failure(IllegalStateException("La famiglia non è più disponibile."))
            if (remoteFamily.family.deleted) {
                return Result.failure(IllegalStateException("Questa lista è stata eliminata."))
            }

            val updatedMemberUids = if (uid in remoteFamily.memberUids) {
                remoteFamily.memberUids
            } else {
                val next = (remoteFamily.memberUids + uid).distinct()
                familyRef.update(
                    mapOf(
                        "memberUids" to next,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                next
            }

            val memberRef = familyRef.collection("members").document(uid)
            docPath = memberRef.path
            val existingMemberSnap = runCatching { memberRef.get().await() }.getOrNull()
            if (existingMemberSnap != null && existingMemberSnap.exists()) {
                memberRef.update(
                    mapOf(
                        "profileId" to safeProfileId,
                        "username" to safeUsername,
                        "removed" to false,
                        "memberUids" to updatedMemberUids,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                memberRef.set(
                    mapOf(
                        "uid" to uid,
                        "familyId" to familyId,
                        "profileId" to safeProfileId,
                        "username" to safeUsername,
                        "role" to if (remoteFamily.ownerUid == uid) FamilyRoles.OWNER else FamilyRoles.MEMBER,
                        "removed" to false,
                        "memberUids" to updatedMemberUids,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            upsertUserProfile(safeProfileId, safeUsername, familyId)

            val members = runCatching {
                familyRef.collection("members")
                    .whereArrayContains("memberUids", uid)
                    .get().await().documents.mapNotNull { it.toRemoteMemberDoc(familyId)?.member }
            }.getOrDefault(emptyList())

            val items = runCatching {
                familyRef.collection("items")
                    .whereArrayContains("memberUids", uid)
                    .get().await().documents.mapNotNull { it.toRemoteItemDoc(familyId)?.item }
            }.getOrDefault(emptyList())

            val activities = runCatching {
                familyRef.collection("activities")
                    .whereArrayContains("memberUids", uid)
                    .get().await().documents.mapNotNull { it.toRemoteActivityDoc(familyId)?.activity }
            }.getOrDefault(emptyList())

            Result.success(
                FamilySyncSnapshot(
                    family = remoteFamily.family,
                    members = members,
                    items = items,
                    activities = activities
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun upsertShoppingItemRemote(
        item: ShoppingItem,
        memberUids: List<String>
    ): Result<Unit> {
        val docPath = "families/${item.familyId}/items/${item.id}"
        return try {
            val uid = requireUserId()
            require(ID_REGEX.matches(item.familyId) && ID_REGEX.matches(item.id))
            val safeMemberUids = (memberUids + uid).distinct()
            val ref = db.collection("families").document(item.familyId)
                .collection("items").document(item.id)
            val existing = runCatching { ref.get().await() }.getOrNull()

            val safeName = item.name.trim().take(120).ifEmpty { "Articolo" }
            val safeQty = item.quantity.coerceIn(1L, 9999L)
            val safeUnit = item.unit.trim().take(24).ifEmpty { "pz" }
            val safeCat = item.category.trim().take(40).ifEmpty { "Altro" }
            val safeNote = item.note?.trim()?.take(300)?.takeIf { it.isNotEmpty() }
            val safeCheckedByPid = item.checkedByProfileId?.takeIf { PROFILE_ID_REGEX.matches(it) }
            val safeCheckedByName = item.checkedByName?.trim()?.take(40)?.takeIf { it.isNotEmpty() }

            if (existing == null || !existing.exists()) {
                val payload = mapOf(
                    "familyId" to item.familyId,
                    "name" to safeName,
                    "quantity" to safeQty,
                    "unit" to safeUnit,
                    "category" to safeCat,
                    "note" to safeNote,
                    "checked" to item.checked,
                    "addedByProfileId" to cleanProfileId(item.addedByProfileId),
                    "addedByName" to item.addedByName.trim().take(40).ifEmpty { "Familiare" },
                    "checkedByProfileId" to safeCheckedByPid,
                    "checkedByName" to safeCheckedByName,
                    "deleted" to item.deleted,
                    "memberUids" to safeMemberUids,
                    "updatedByUid" to uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                ref.set(payload).await()
            } else {
                val updates = mutableMapOf<String, Any>(
                    "name" to safeName,
                    "quantity" to safeQty,
                    "unit" to safeUnit,
                    "category" to safeCat,
                    "note" to (safeNote ?: FieldValue.delete()),
                    "checked" to item.checked,
                    "deleted" to item.deleted,
                    "memberUids" to safeMemberUids,
                    "updatedByUid" to uid,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (safeCheckedByPid != null) updates["checkedByProfileId"] = safeCheckedByPid
                if (safeCheckedByName != null) updates["checkedByName"] = safeCheckedByName
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun clearCheckedItemsRemote(
        familyId: String,
        items: List<ShoppingItem>,
        memberUids: List<String>
    ): Result<Unit> {
        val docPath = "families/$familyId/items"
        return try {
            val uid = requireUserId()
            if (items.isEmpty()) return Result.success(Unit)
            val safeMemberUids = (memberUids + uid).distinct()
            val itemsCol = db.collection("families").document(familyId).collection("items")
            items.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { item ->
                    batch.update(
                        itemsCol.document(item.id),
                        mapOf(
                            "deleted" to true,
                            "memberUids" to safeMemberUids,
                            "updatedByUid" to uid,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addActivityRemote(
        activity: FamilyActivity,
        memberUids: List<String>
    ): Result<Unit> {
        val docPath = "families/${activity.familyId}/activities/${activity.id}"
        return try {
            val uid = requireUserId()
            if (!ID_REGEX.matches(activity.id) || !ID_REGEX.matches(activity.itemId)) {
                return Result.success(Unit)
            }
            val safeMemberUids = (memberUids + uid).distinct()
            val payload = mapOf(
                "familyId" to activity.familyId,
                "itemId" to activity.itemId,
                "itemName" to activity.itemName.trim().take(120).ifEmpty { "Articolo" },
                "action" to activity.action.takeIf { it in listOf("ADDED", "CHECKED", "UNCHECKED", "REMOVED") }.orEmpty().ifEmpty { "ADDED" },
                "actorProfileId" to cleanProfileId(activity.actorProfileId),
                "actorName" to activity.actorName.trim().take(40).ifEmpty { "Familiare" },
                "memberUids" to safeMemberUids,
                "createdByUid" to uid,
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection("families").document(activity.familyId)
                .collection("activities").document(activity.id)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateMemberRoleRemote(
        familyId: String,
        targetMemberUid: String,
        newRole: String
    ): Result<Unit> {
        val docPath = "families/$familyId/members/$targetMemberUid"
        return try {
            requireUserId()
            db.document(docPath).update(
                mapOf(
                    "role" to newRole,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun removeMemberRemote(
        familyId: String,
        targetMemberUid: String,
        currentMemberUids: List<String>
    ): Result<Unit> {
        val docPath = "families/$familyId"
        return try {
            requireUserId()
            val updatedUids = currentMemberUids.filter { it != targetMemberUid }
                .ifEmpty { currentMemberUids }
            val familyRef = db.collection("families").document(familyId)
            familyRef.collection("members").document(targetMemberUid).update(
                mapOf(
                    "removed" to true,
                    "memberUids" to updatedUids,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            familyRef.update(
                mapOf(
                    "memberUids" to updatedUids,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            syncSubcollectionMemberUids(familyId, updatedUids)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun leaveFamilyRemote(
        family: Family,
        remainingRemoteMembers: List<RemoteMemberDoc>,
        currentMemberUids: List<String>
    ): Result<Unit> {
        val docPath = "families/${family.id}"
        return try {
            val uid = requireUserId()
            val familyRef = db.collection("families").document(family.id)
            val remoteFamily = familyRef.get().await().toRemoteFamilyDoc()
            val remainingActive = remainingRemoteMembers.filter { it.uid != uid && !it.member.removed }
            val remainingUids = currentMemberUids.filter { it != uid }

            // Mark own member record removed while still in memberUids
            familyRef.collection("members").document(uid).update(
                mapOf(
                    "removed" to true,
                    "memberUids" to remainingUids.ifEmpty { listOf(uid) },
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            if (remainingActive.isNotEmpty() && remainingUids.isNotEmpty()) {
                val updates = mutableMapOf<String, Any>(
                    "memberUids" to remainingUids,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (remoteFamily == null || remoteFamily.ownerUid == uid) {
                    val nextOwner = remainingActive.firstOrNull { it.member.role == FamilyRoles.OWNER }
                        ?: remainingActive.first()
                    if (nextOwner.member.role != FamilyRoles.OWNER) {
                        runCatching {
                            familyRef.collection("members").document(nextOwner.uid).update(
                                mapOf(
                                    "role" to FamilyRoles.OWNER,
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            ).await()
                        }
                    }
                    updates["ownerUid"] = nextOwner.uid
                    updates["ownerProfileId"] = cleanProfileId(nextOwner.member.profileId)
                }
                familyRef.update(updates).await()
            } else {
                // Last member leaving: keep [uid] to satisfy min-size 1 rule and mark deleted = true
                familyRef.update(
                    mapOf(
                        "deleted" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun syncSubcollectionMemberUids(
        familyId: String,
        targetMemberUids: List<String>
    ) {
        val uid = auth.currentUser?.uid ?: return
        if (familyId.isBlank() || targetMemberUids.isEmpty() || uid !in targetMemberUids) return
        val targetSet = targetMemberUids.toSet()
        try {
            val famRef = db.collection("families").document(familyId)
            val pendingUpdates = mutableListOf<Pair<com.google.firebase.firestore.DocumentReference, Map<String, Any>>>()

            val memberDocs = famRef.collection("members").whereArrayContains("memberUids", uid).get().await()
            memberDocs.documents.forEach { doc ->
                val cur = doc.stringList("memberUids").toSet()
                if (cur != targetSet) {
                    pendingUpdates.add(
                        doc.reference to mapOf(
                            "memberUids" to targetMemberUids,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            val itemDocs = famRef.collection("items").whereArrayContains("memberUids", uid).get().await()
            itemDocs.documents.forEach { doc ->
                val cur = doc.stringList("memberUids").toSet()
                if (cur != targetSet) {
                    pendingUpdates.add(
                        doc.reference to mapOf(
                            "memberUids" to targetMemberUids,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            val activityDocs = famRef.collection("activities").whereArrayContains("memberUids", uid).get().await()
            activityDocs.documents.forEach { doc ->
                val cur = doc.stringList("memberUids").toSet()
                if (cur != targetSet) {
                    pendingUpdates.add(
                        doc.reference to mapOf(
                            "memberUids" to targetMemberUids
                        )
                    )
                }
            }

            pendingUpdates.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { (ref, map) -> batch.update(ref, map) }
                batch.commit().await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Subcollection memberUids propagation warning", e)
        }
    }

    suspend fun fetchRemoteFamilySnapshotOnce(familyId: String): Result<FamilySyncSnapshot?> {
        val docPath = "families/$familyId"
        return try {
            val uid = auth.currentUser?.uid ?: return Result.success(null)
            val familyDoc = db.collection("families").document(familyId).get().await()
                .toRemoteFamilyDoc() ?: return Result.success(null)
            if (uid !in familyDoc.memberUids) return Result.success(null)

            val members = db.collection("families").document(familyId).collection("members")
                .whereArrayContains("memberUids", uid)
                .get().await().documents.mapNotNull { it.toRemoteMemberDoc(familyId)?.member }

            val items = db.collection("families").document(familyId).collection("items")
                .whereArrayContains("memberUids", uid)
                .get().await().documents.mapNotNull { it.toRemoteItemDoc(familyId)?.item }

            val activities = db.collection("families").document(familyId).collection("activities")
                .whereArrayContains("memberUids", uid)
                .get().await().documents.mapNotNull { it.toRemoteActivityDoc(familyId)?.activity }

            Result.success(
                FamilySyncSnapshot(
                    family = familyDoc.family,
                    members = members,
                    items = items,
                    activities = activities
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docPath)
            Result.failure(e)
        }
    }
}
