package com.outlinevpn.client.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerDao {
    @Query(
        """
        SELECT * FROM servers
        ORDER BY
            CASE trustTier
                WHEN 'PERSONAL' THEN 0
                WHEN 'TRUSTED_FREE' THEN 1
                ELSE 2
            END ASC,
            CASE WHEN latencyMs > 0 THEN latencyMs ELSE 999999 END ASC,
            createdAt ASC
        """
    )
    fun observeAll(): Flow<List<ServerEntity>>

    @Query("SELECT * FROM servers WHERE id = :id")
    suspend fun getById(id: Long): ServerEntity?

    @Query("SELECT * FROM servers ORDER BY createdAt ASC")
    suspend fun getAllOnce(): List<ServerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(server: ServerEntity): Long

    @Update
    suspend fun update(server: ServerEntity)

    @Delete
    suspend fun delete(server: ServerEntity)

    @Query("DELETE FROM servers WHERE sourceUrl = :sourceUrl AND trustTier = 'COMMUNITY'")
    suspend fun deleteCommunityBySource(sourceUrl: String)

    @Query("DELETE FROM servers WHERE trustTier = 'COMMUNITY' AND (verified = 0 OR latencyMs <= 0)")
    suspend fun deleteUnusableCommunityServers(): Int

    @Query("UPDATE servers SET latencyMs = :latencyMs, verified = :verified, lastVerifiedAt = :checkedAt WHERE id = :serverId")
    suspend fun updateVerification(serverId: Long, latencyMs: Int, verified: Boolean, checkedAt: Long)

    @Query(
        "UPDATE servers SET resolvedIp = :ip, countryName = :country, countryCode = :code, " +
            "city = :city, isp = :isp, asn = :asn WHERE id = :serverId"
    )
    suspend fun updateGeoMetadata(
        serverId: Long,
        ip: String,
        country: String,
        code: String,
        city: String,
        isp: String,
        asn: String
    )
}

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY id ASC")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions ORDER BY id ASC")
    suspend fun getAllOnce(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE enabled = 1 ORDER BY id ASC")
    suspend fun getEnabledOnce(): List<SubscriptionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(sub: SubscriptionEntity): Long

    @Update
    suspend fun update(sub: SubscriptionEntity)

    @Delete
    suspend fun delete(sub: SubscriptionEntity)

    @Query("UPDATE subscriptions SET lastSyncedAt = :syncedAt, usableCount = :usable, totalFetchedCount = :total WHERE id = :id")
    suspend fun updateSyncStats(id: Long, syncedAt: Long, usable: Int, total: Int)
}

@Dao
interface TrafficDao {
    @Query("SELECT * FROM server_daily_traffic WHERE serverId = :serverId AND date = :date")
    suspend fun getServerDaily(serverId: Long, date: String): ServerDailyTrafficEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertServerDaily(entity: ServerDailyTrafficEntity)

    @Query(
        """
        SELECT 
            s.id AS serverId,
            COALESCE(SUM(CASE WHEN t.date = :today THEN t.txBytes ELSE 0 END), 0) AS dailyTx,
            COALESCE(SUM(CASE WHEN t.date = :today THEN t.rxBytes ELSE 0 END), 0) AS dailyRx,
            COALESCE(SUM(t.txBytes), 0) AS totalTx,
            COALESCE(SUM(t.rxBytes), 0) AS totalRx
        FROM servers s
        LEFT JOIN server_daily_traffic t ON s.id = t.serverId
        GROUP BY s.id
        """
    )
    fun observeServerTrafficSummaries(today: String): Flow<List<ServerTrafficSummary>>

    @Query("SELECT * FROM app_daily_traffic WHERE packageName = :packageName AND date = :date")
    suspend fun getAppDaily(packageName: String, date: String): AppDailyTrafficEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAppDaily(entity: AppDailyTrafficEntity)

    @Query(
        """
        SELECT
            packageName,
            MAX(uid) AS uid,
            MAX(appName) AS appName,
            COALESCE(SUM(CASE WHEN date = :today THEN txBytes ELSE 0 END), 0) AS dailyTx,
            COALESCE(SUM(CASE WHEN date = :today THEN rxBytes ELSE 0 END), 0) AS dailyRx,
            COALESCE(SUM(txBytes), 0) AS totalTx,
            COALESCE(SUM(rxBytes), 0) AS totalRx
        FROM app_daily_traffic
        GROUP BY packageName
        ORDER BY (totalTx + totalRx) DESC
        """
    )
    fun observeAppTrafficSummaries(today: String): Flow<List<AppTrafficSummary>>

    @Query("DELETE FROM server_daily_traffic")
    suspend fun clearServerTraffic()

    @Query("DELETE FROM app_daily_traffic")
    suspend fun clearAppTraffic()
}

@Database(
    entities = [
        ServerEntity::class,
        SubscriptionEntity::class,
        ServerDailyTrafficEntity::class,
        AppDailyTrafficEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class OutlineDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun trafficDao(): TrafficDao

    companion object {
        @Volatile
        private var INSTANCE: OutlineDatabase? = null

        fun getInstance(context: Context): OutlineDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OutlineDatabase::class.java,
                    "outline_vpn.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
