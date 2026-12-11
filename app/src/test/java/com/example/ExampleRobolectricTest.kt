package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.local.LocalFamilyRepository
import com.example.model.FamilyRoles
import com.example.model.FamilySyncSnapshot
import com.example.p2p.InviteLinkCodec
import com.example.p2p.P2pWireCodec
import com.example.p2p.PeerToPeerSyncManager
import com.example.sync.BackgroundSyncScheduler
import com.example.sync.BackgroundSyncWorker
import com.example.sync.SyncPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var repoA: LocalFamilyRepository
    private lateinit var repoB: LocalFamilyRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repoA = LocalFamilyRepository(dbA)
        repoB = LocalFamilyRepository(dbB)
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
    }

    @Test
    fun `read string and version from context`() {
        val appName = context.getString(R.string.app_name)
        assertEquals("SpesaVicino", appName)
        assertEquals("0.0.0.1", BuildConfig.VERSION_NAME)
    }

    @Test
    fun `paired profile id generation delete and family lifecycle`() = runBlocking {
        val paired = repoA.generatePairedProfileId("Giulia Rossi", "7K2M9P")
        assertEquals("GIUL-7K2M9P", paired)

        val fallbackPaired = repoA.generatePairedProfileId("A", "99XX88")
        assertEquals("SPV-99XX88", fallbackPaired)

        val prof = repoA.registerOrActivateProfile("Giulia", paired).getOrThrow()
        val fam = repoA.createFamily("Casa Giulia", prof.profileId, prof.username).getOrThrow()
        assertEquals(fam.id, repoA.getActiveProfile()?.activeFamilyId)

        // Updating same profile name preserves activeFamilyId
        val updated = repoA.registerOrActivateProfile("Giulia R.", prof.profileId).getOrThrow()
        assertEquals(fam.id, updated.activeFamilyId)

        // Leaving as only member marks family deleted
        repoA.leaveFamily(fam.id, prof.profileId).getOrThrow()
        assertNull(repoA.findLocalFamilyByInviteCode(fam.inviteCode))

        // Deleting local profile removes it
        repoA.deleteLocalProfile(prof.profileId).getOrThrow()
        val all = repoA.observeAllProfiles().first()
        assertTrue(all.none { it.profileId == prof.profileId })
    }

    @Test
    fun `gzip wire codec compresses large snapshots and roundtrips`() {
        val largePayload = JSONObject().apply {
            put("type", "SYNC_EXCHANGE")
            put("items", JSONArray().apply {
                repeat(30) { idx ->
                    put(
                        JSONObject().apply {
                            put("id", "item-$idx")
                            put("name", "Prodotto Alimentare Ripetitivo Numero $idx")
                            put("category", "Latticini & Uova")
                        }
                    )
                }
            })
        }
        val (wireLine, bytesSaved) = P2pWireCodec.encodeWireLine(largePayload)
        assertTrue("Expected gzip envelope", wireLine.contains("\"gz\""))
        assertTrue("Expected positive byte savings", bytesSaved > 0L)

        val decoded = P2pWireCodec.decodeWireLine(wireLine)
        assertEquals("SYNC_EXCHANGE", decoded.getString("type"))
        assertEquals(30, decoded.getJSONArray("items").length())
    }

    @Test
    fun `digest detects unchanged state and delta builder sends only newer changes`() = runBlocking {
        val prof = repoA.registerOrActivateProfile("Giulia", "GIUL-DIGEST").getOrThrow()
        val fam = repoA.createFamily("Casa Digest", prof.profileId, prof.username).getOrThrow()
        val firstItem = repoA.addItem(
            familyId = fam.id,
            name = "Pasta",
            quantity = 2L,
            unit = "pz",
            category = "Dispensa",
            note = null,
            actorProfileId = prof.profileId,
            actorName = prof.username
        ).getOrThrow()

        val digest1 = repoA.computeFamilyDigest(fam.id)
        val digest1Repeat = repoA.computeFamilyDigest(fam.id)
        assertNotNull(digest1)
        assertEquals(digest1, digest1Repeat)

        val watermark = System.currentTimeMillis()
        delay(5L)
        repoA.addItem(
            familyId = fam.id,
            name = "Olio EVO",
            quantity = 1L,
            unit = "L",
            category = "Dispensa",
            note = null,
            actorProfileId = prof.profileId,
            actorName = prof.username
        ).getOrThrow()

        val digest2 = repoA.computeFamilyDigest(fam.id)
        assertNotEquals(digest1, digest2)

        val delta = repoA.buildDeltaSnapshot(fam.id, watermark)!!
        assertEquals(1, delta.items.size)
        assertEquals("Olio EVO", delta.items.first().name)
        assertTrue(delta.items.none { it.id == firstItem.id })
    }

    @Test
    fun `p2p family join syncs items and emits remote notifications`() = runBlocking {
        val profA = repoA.registerOrActivateProfile("Giulia", "SPV-AAA111").getOrThrow()
        val profB = repoB.registerOrActivateProfile("Marco", "SPV-BBB222").getOrThrow()

        val family = repoA.createFamily("Casa Rossi", profA.profileId, profA.username).getOrThrow()
        repoA.addItem(
            familyId = family.id,
            name = "Latte Intero",
            quantity = 2L,
            unit = "L",
            category = "Latticini & Uova",
            note = null,
            actorProfileId = profA.profileId,
            actorName = profA.username
        ).getOrThrow()

        val joinSnapshot: FamilySyncSnapshot? = repoA.acceptJoinRequestLocally(
            inviteCode = family.inviteCode,
            requesterProfileId = profB.profileId,
            requesterUsername = profB.username
        )
        assertNotNull(joinSnapshot)
        repoB.saveJoinedFamilySnapshot(joinSnapshot!!, profB.profileId)

        val itemsOnB = repoB.observeShoppingItems(family.id).first()
        assertEquals(1, itemsOnB.size)
        assertEquals("Latte Intero", itemsOnB.first().name)

        repoB.toggleItemChecked(itemsOnB.first(), profB.profileId, profB.username).getOrThrow()
        repoB.addItem(
            familyId = family.id,
            name = "Pane Casereccio",
            quantity = 1L,
            unit = "pz",
            category = "Panetteria",
            note = null,
            actorProfileId = profB.profileId,
            actorName = profB.username
        ).getOrThrow()

        val snapshotFromB = repoB.buildFamilySnapshot(family.id)!!
        val eventsForA = repoA.mergeRemoteSnapshot(snapshotFromB, profA.profileId)

        assertEquals(1, eventsForA.addedItems.size)
        assertEquals("Pane Casereccio", eventsForA.addedItems.first().name)
        assertEquals(1, eventsForA.checkedItems.size)
        assertEquals("Latte Intero", eventsForA.checkedItems.first().name)

        val membersOnA = repoA.observeMembers(family.id).first()
        val marcoMember = membersOnA.first { it.profileId == profB.profileId }
        repoA.promoteOrDemoteMember(family.id, profA.profileId, marcoMember, FamilyRoles.OWNER).getOrThrow()
        repoA.renameFamily(family.id, "Famiglia Rossi").getOrThrow()

        val updatedSnapshotA = repoA.buildFamilySnapshot(family.id)!!
        repoB.mergeRemoteSnapshot(updatedSnapshotA, profB.profileId)

        val familiesOnB = repoB.observeFamiliesForProfile(profB.profileId).first()
        assertTrue(familiesOnB.any { it.name == "Famiglia Rossi" })
        val marcoUpdated = repoB.observeMembers(family.id).first().first { it.profileId == profB.profileId }
        assertEquals(FamilyRoles.OWNER, marcoUpdated.role)
    }

    @Test
    fun `real loopback tcp invite link join delta sync and unchanged digest skip`() = runBlocking {
        val profA = repoA.registerOrActivateProfile("Giulia", "GIUL-LOOP01").getOrThrow()
        val profB = repoB.registerOrActivateProfile("Marco", "MARC-LOOP02").getOrThrow()
        val famA = repoA.createFamily("Casa Loopback", profA.profileId, profA.username).getOrThrow()
        repoA.addItem(
            familyId = famA.id,
            name = "Pomodori",
            quantity = 1L,
            unit = "kg",
            category = "Ortofrutta",
            note = null,
            actorProfileId = profA.profileId,
            actorName = profA.username
        ).getOrThrow()

        val p2pA = PeerToPeerSyncManager(context, repoA) { _, _ -> }
        val p2pB = PeerToPeerSyncManager(context, repoB) { _, _ -> }
        try {
            p2pA.start(profA, famA)
            p2pB.start(profB, null)

            var portA = 0
            repeat(30) {
                portA = p2pA.nodeStatus.value.localPort
                if (portA > 0) return@repeat
                delay(50L)
            }
            assertTrue("Server socket A should bind to a port", portA > 0)

            val link = InviteLinkCodec.buildInviteLink(
                family = famA,
                hostAddress = "127.0.0.1",
                port = portA,
                ownerProfileId = profA.profileId
            )

            val joinedSnap = p2pB.joinViaInviteLink(link).getOrThrow()
            assertEquals(famA.id, joinedSnap.family.id)
            assertEquals(1, joinedSnap.items.size)
            assertEquals("Pomodori", joinedSnap.items.first().name)

            p2pB.updateActiveState(profB, joinedSnap.family)

            // Subsequent sync with no changes should hit SYNC_UNCHANGED and avoid sending items
            val beforeSkipped = p2pB.nodeStatus.value.skippedNoChangeSyncs
            val syncedPeers = p2pB.syncFamilyWithAllPeers(famA.id)
            assertTrue(syncedPeers >= 1)
            assertTrue(p2pB.nodeStatus.value.skippedNoChangeSyncs > beforeSkipped)

            // Device B adds an item -> incremental delta sync reaches Device A
            repoB.addItem(
                familyId = famA.id,
                name = "Mozzarella",
                quantity = 2L,
                unit = "pz",
                category = "Latticini & Uova",
                note = null,
                actorProfileId = profB.profileId,
                actorName = profB.username
            ).getOrThrow()

            p2pB.syncFamilyWithAllPeers(famA.id)
            val itemsOnA = repoA.observeShoppingItems(famA.id).first()
            assertTrue(itemsOnA.any { it.name == "Mozzarella" })
        } finally {
            p2pA.shutdown()
            p2pB.shutdown()
        }
    }

    @Test
    fun `background sync scheduler configures unmetered battery-safe work and worker succeeds`() = runBlocking {
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        val workManager = WorkManager.getInstance(context)

        val syncPrefs = SyncPreferences(context)
        syncPrefs.setBackgroundSyncEnabled(true)
        syncPrefs.setWifiOnly(true)

        BackgroundSyncScheduler.syncScheduleWithPreferences(context)
        val periodicInfos = workManager.getWorkInfosForUniqueWork(BackgroundSyncScheduler.UNIQUE_PERIODIC_WORK).get()
        assertEquals(1, periodicInfos.size)
        val constraints = periodicInfos.first().constraints
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresBatteryNotLow())

        BackgroundSyncScheduler.scheduleDeferredPendingSync(context)
        val deferredInfos = workManager.getWorkInfosForUniqueWork(BackgroundSyncScheduler.UNIQUE_DEFERRED_WORK).get()
        assertEquals(1, deferredInfos.size)
        assertEquals(NetworkType.UNMETERED, deferredInfos.first().constraints.requiredNetworkType)

        // Worker runs cleanly even with no active family
        val worker = TestListenableWorkerBuilder<BackgroundSyncWorker>(context).build()
        val result = worker.doWork()
        assertEquals(androidx.work.ListenableWorker.Result.success(), result)

        // Disabling background sync cancels scheduled work
        syncPrefs.setBackgroundSyncEnabled(false)
        BackgroundSyncScheduler.syncScheduleWithPreferences(context)
        val cancelled = workManager.getWorkInfosForUniqueWork(BackgroundSyncScheduler.UNIQUE_PERIODIC_WORK).get()
        assertTrue(cancelled.all { it.state == WorkInfo.State.CANCELLED })
        assertFalse(syncPrefs.isBackgroundSyncEnabled())
    }
}
