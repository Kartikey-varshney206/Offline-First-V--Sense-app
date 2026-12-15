package com.vsense.app

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(primaryKeys = ["scope"])
data class MailboxIndex(val scope: String, val cursor: Long = 0, val links: String = "[]")

@Entity(primaryKeys = ["scope", "id", "link"])
data class MailboxIncoming(
    val scope: String, val id: String, val link: String, val sequence: Long, val kind: String,
    val body: String, val sentAt: Long, val expiresAt: Long, val location: String?,
    val hasSnapshot: Boolean, val acknowledged: Boolean, val needsReceipt: Boolean,
)

@Entity(primaryKeys = ["scope", "id", "link"])
data class MailboxOutgoing(
    val scope: String, val id: String, val link: String, val recipient: String, val kind: String,
    val body: String, val sentAt: Long, val expiresAt: Long, val location: String?, val snapshot: String?,
    val status: String = "QUEUED", val acceptedAt: Long? = null, val receivedAt: Long? = null,
    val acknowledgedAt: Long? = null,
)

@Dao
interface MailboxDao {
    @Query("SELECT * FROM MailboxIndex WHERE scope=:scope")
    suspend fun index(scope: String): MailboxIndex?

    @Query("SELECT * FROM MailboxIndex WHERE scope=:scope")
    fun observeIndex(scope: String): Flow<MailboxIndex?>

    @Upsert suspend fun saveIndex(index: MailboxIndex)
    @Upsert suspend fun insertOutgoing(rows: List<MailboxOutgoing>)
    @Upsert suspend fun updateOutgoing(row: MailboxOutgoing)
    @Upsert suspend fun insertIncoming(rows: List<MailboxIncoming>)

    @Query("SELECT * FROM MailboxIncoming WHERE scope=:scope ORDER BY sentAt DESC, sequence DESC")
    fun observeInbox(scope: String): Flow<List<MailboxIncoming>>

    @Query("SELECT * FROM MailboxOutgoing WHERE scope=:scope ORDER BY sentAt DESC")
    fun observeOutbox(scope: String): Flow<List<MailboxOutgoing>>

    @Query("SELECT * FROM MailboxOutgoing WHERE scope=:scope AND status NOT IN ('EXPIRED', 'FAILED', 'REVOKED') AND (acknowledgedAt IS NULL OR snapshot IS NOT NULL) ORDER BY sentAt LIMIT 100")
    suspend fun pending(scope: String): List<MailboxOutgoing>

    @Query("SELECT * FROM MailboxOutgoing WHERE scope=:scope AND status='RADIO_QUEUED' ORDER BY (kind='SOS') DESC, sentAt LIMIT 100")
    suspend fun radioPending(scope: String): List<MailboxOutgoing>

    @Query("UPDATE MailboxOutgoing SET status='RADIO_QUEUED', snapshot=NULL WHERE scope=:scope AND acceptedAt IS NULL AND status='QUEUED'")
    suspend fun moveLegacyQueueToRadio(scope: String)

    @Query("SELECT * FROM MailboxIncoming WHERE scope=:scope AND needsReceipt=1 LIMIT 100")
    suspend fun pendingReceipts(scope: String): List<MailboxIncoming>

    @Query("SELECT EXISTS(SELECT 1 FROM MailboxIncoming WHERE scope=:scope AND id=:id AND link=:link)")
    suspend fun incomingExists(scope: String, id: String, link: String): Boolean

    @Query("UPDATE MailboxIncoming SET needsReceipt=0 WHERE scope=:scope AND id=:id AND link=:link AND sequence=:sequence")
    suspend fun receiptSent(scope: String, id: String, link: String, sequence: Long)

    @Query("UPDATE MailboxIncoming SET acknowledged=1, needsReceipt=0 WHERE scope=:scope AND id=:id AND link=:link")
    suspend fun acknowledge(scope: String, id: String, link: String)

    @Query("DELETE FROM MailboxIncoming WHERE scope=:scope AND (expiresAt<=:now OR link NOT IN (:links))")
    suspend fun filterInbox(scope: String, now: Long, links: List<String>)

    @Query("DELETE FROM MailboxIncoming WHERE scope=:scope")
    suspend fun clearInbox(scope: String)

    @Query("UPDATE MailboxOutgoing SET status='EXPIRED', location=NULL, snapshot=NULL WHERE scope=:scope AND expiresAt<=:now AND status NOT IN ('ACKNOWLEDGED','EXPIRED','FAILED','REVOKED')")
    suspend fun expire(scope: String, now: Long)

    @Query("DELETE FROM MailboxOutgoing WHERE scope=:scope AND sentAt<:cutoff")
    suspend fun pruneOutgoing(scope: String, cutoff: Long)
}

@Database(entities = [MailboxIndex::class, MailboxIncoming::class, MailboxOutgoing::class], version = 1, exportSchema = false)
abstract class MailboxDatabase : RoomDatabase() {
    abstract fun mailbox(): MailboxDao
}
