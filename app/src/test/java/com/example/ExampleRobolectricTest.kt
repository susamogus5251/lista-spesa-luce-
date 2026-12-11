package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.LocalFamilyRepository
import com.example.model.FamilyRoles
import com.example.model.FamilySyncSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var repoA: LocalFamilyRepository
    private lateinit var repoB: LocalFamilyRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("SpesaVicino", appName)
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

        // Device B joins Device A via invite code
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

        // Device B checks off Latte Intero and adds Pane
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

        // Device A merges snapshot from Device B and receives remote sync events for notifications
        val snapshotFromB = repoB.buildFamilySnapshot(family.id)!!
        val eventsForA = repoA.mergeRemoteSnapshot(snapshotFromB, profA.profileId)

        assertEquals(1, eventsForA.addedItems.size)
        assertEquals("Pane Casereccio", eventsForA.addedItems.first().name)
        assertEquals(1, eventsForA.checkedItems.size)
        assertEquals("Latte Intero", eventsForA.checkedItems.first().name)

        // Owner promotes Marco and renames family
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
}
