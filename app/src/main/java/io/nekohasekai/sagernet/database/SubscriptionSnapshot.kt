package io.nekohasekai.sagernet.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.Query

// One row per node avoids putting an entire subscription in one CursorWindow cell.
// Profile ID 0 stores the previous group and the fingerprint required to undo it.
@Entity(
    tableName = "subscription_snapshots",
    primaryKeys = ["groupId", "profileId"],
    foreignKeys = [ForeignKey(
        entity = ProxyGroup::class,
        parentColumns = ["id"],
        childColumns = ["groupId"],
        onDelete = ForeignKey.CASCADE
    )]
)
class SubscriptionSnapshot(
    val groupId: Long,
    val profileId: Long,
    val payload: ByteArray,
    val expected: ByteArray? = null
) {
    @androidx.room.Dao
    interface Dao {
        @Insert
        fun insert(rows: List<SubscriptionSnapshot>)

        @Query("SELECT * FROM subscription_snapshots WHERE groupId = :id ORDER BY profileId")
        fun read(id: Long): List<SubscriptionSnapshot>

        @Query("SELECT EXISTS(SELECT 1 FROM subscription_snapshots WHERE groupId = :id)")
        fun exists(id: Long): Boolean

        @Query("DELETE FROM subscription_snapshots WHERE groupId = :id")
        fun clear(id: Long)
    }
}
