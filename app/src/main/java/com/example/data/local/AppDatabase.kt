package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.KnownPeer
import com.example.model.LocalUserProfile
import com.example.model.ShoppingItem
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM local_profiles WHERE isActive = 1 LIMIT 1")
    fun observeActiveProfile(): Flow<LocalUserProfile?>

    @Query("SELECT * FROM local_profiles WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveProfile(): LocalUserProfile?

    @Query("SELECT * FROM local_profiles WHERE profileId = :profileId LIMIT 1")
    suspend fun getProfileById(profileId: String): LocalUserProfile?

    @Query("SELECT * FROM local_profiles ORDER BY updatedAtMillis DESC")
    fun observeAllProfiles(): Flow<List<LocalUserProfile>>

    @Query("UPDATE local_profiles SET isActive = 0")
    suspend fun deactivateAllProfiles()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: LocalUserProfile)

    @Query("DELETE FROM local_profiles WHERE profileId = :profileId")
    suspend fun deleteProfile(profileId: String)

    @Query("UPDATE local_profiles SET activeFamilyId = :familyId, updatedAtMillis = :updatedAt WHERE profileId = :profileId")
    suspend fun updateActiveFamily(profileId: String, familyId: String?, updatedAt: Long)

    @Query("UPDATE local_profiles SET username = :username, updatedAtMillis = :updatedAt WHERE profileId = :profileId")
    suspend fun updateUsername(profileId: String, username: String, updatedAt: Long)
}

@Dao
interface FamilyDao {
    @Query(
        """
        SELECT f.* FROM families f
        INNER JOIN family_members m ON f.id = m.familyId
        WHERE f.deleted = 0 AND m.profileId = :profileId AND m.removed = 0
        ORDER BY f.updatedAtMillis DESC
        """
    )
    fun observeFamiliesForProfile(profileId: String): Flow<List<Family>>

    @Query("SELECT * FROM families WHERE id = :familyId LIMIT 1")
    suspend fun getFamilyById(familyId: String): Family?

    @Query("SELECT * FROM families WHERE inviteCode = :inviteCode AND deleted = 0 LIMIT 1")
    suspend fun findActiveFamilyByInviteCode(inviteCode: String): Family?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFamily(family: Family)
}

@Dao
interface FamilyMemberDao {
    @Query("SELECT * FROM family_members WHERE familyId = :familyId AND removed = 0 ORDER BY role DESC, joinedAtMillis ASC")
    fun observeActiveMembers(familyId: String): Flow<List<FamilyMember>>

    @Query("SELECT * FROM family_members WHERE familyId = :familyId")
    suspend fun getAllMembersForSync(familyId: String): List<FamilyMember>

    @Query("SELECT * FROM family_members WHERE id = :memberId LIMIT 1")
    suspend fun getMemberById(memberId: String): FamilyMember?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMember(member: FamilyMember)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMembers(members: List<FamilyMember>)

    @Query("UPDATE family_members SET username = :username, updatedAtMillis = :updatedAt WHERE profileId = :profileId AND removed = 0")
    suspend fun updateUsernameAcrossFamilies(profileId: String, username: String, updatedAt: Long)
}

@Dao
interface ShoppingItemDao {
    @Query("SELECT * FROM shopping_items WHERE familyId = :familyId AND deleted = 0 ORDER BY checked ASC, createdAtMillis DESC")
    fun observeActiveItems(familyId: String): Flow<List<ShoppingItem>>

    @Query("SELECT * FROM shopping_items WHERE familyId = :familyId")
    suspend fun getAllItemsForSync(familyId: String): List<ShoppingItem>

    @Query("SELECT * FROM shopping_items WHERE id = :itemId LIMIT 1")
    suspend fun getItemById(itemId: String): ShoppingItem?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItem(item: ShoppingItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<ShoppingItem>)
}

@Dao
interface FamilyActivityDao {
    @Query("SELECT * FROM family_activities WHERE familyId = :familyId ORDER BY createdAtMillis DESC LIMIT 40")
    fun observeActivities(familyId: String): Flow<List<FamilyActivity>>

    @Query("SELECT * FROM family_activities WHERE familyId = :familyId ORDER BY createdAtMillis DESC LIMIT 60")
    suspend fun getActivitiesForSync(familyId: String): List<FamilyActivity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertActivity(activity: FamilyActivity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertActivities(activities: List<FamilyActivity>)
}

@Dao
interface KnownPeerDao {
    @Query("SELECT * FROM known_peers WHERE familyId = :familyId ORDER BY lastSeenMillis DESC")
    suspend fun getKnownPeersForFamily(familyId: String): List<KnownPeer>

    @Query("SELECT * FROM known_peers WHERE endpointKey = :endpointKey LIMIT 1")
    suspend fun getKnownPeer(endpointKey: String): KnownPeer?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKnownPeer(peer: KnownPeer)

    @Query("UPDATE known_peers SET lastSyncedDigest = :digest, lastSyncedAtMillis = :syncedAtMillis, lastSeenMillis = :syncedAtMillis WHERE endpointKey = :endpointKey")
    suspend fun updateSyncState(endpointKey: String, digest: String, syncedAtMillis: Long)

    @Query("DELETE FROM known_peers WHERE familyId = :familyId")
    suspend fun clearPeersForFamily(familyId: String)
}

@Database(
    entities = [
        LocalUserProfile::class,
        Family::class,
        FamilyMember::class,
        ShoppingItem::class,
        FamilyActivity::class,
        KnownPeer::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun familyDao(): FamilyDao
    abstract fun familyMemberDao(): FamilyMemberDao
    abstract fun shoppingItemDao(): ShoppingItemDao
    abstract fun familyActivityDao(): FamilyActivityDao
    abstract fun knownPeerDao(): KnownPeerDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `known_peers` (
                        `endpointKey` TEXT NOT NULL,
                        `profileId` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `familyId` TEXT NOT NULL,
                        `familyName` TEXT,
                        `hostAddress` TEXT NOT NULL,
                        `port` INTEGER NOT NULL,
                        `lastSyncedDigest` TEXT,
                        `lastSyncedAtMillis` INTEGER NOT NULL,
                        `lastSeenMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`endpointKey`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "spesavicino_p2p.db"
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
            }
        }
    }
}
