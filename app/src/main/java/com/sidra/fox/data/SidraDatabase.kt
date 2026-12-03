package com.sidra.fox.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Index
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chat_messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val pinned: Boolean = false,
    val feedback: Int = 0
)

@Entity(tableName = "knowledge_pairs", indices = [Index(value = ["questionKey"], unique = true)])
data class KnowledgeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val question: String,
    val answer: String,
    val source: String = "manual",
    val questionKey: String
)

@Dao
interface SidraDao {
    @Query("SELECT * FROM chat_messages ORDER BY timestamp ASC, id ASC")
    fun observeMessages(): Flow<List<MessageEntity>>

    @Insert
    suspend fun insertMessage(message: MessageEntity): Long

    @Query("UPDATE chat_messages SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE chat_messages SET feedback = :feedback WHERE id = :id")
    suspend fun setFeedback(id: Long, feedback: Int)

    @Query("DELETE FROM chat_messages")
    suspend fun clearMessages()

    @Query("DELETE FROM chat_messages WHERE id IN (:ids)")
    suspend fun deleteMessages(ids: List<Long>)

    @Query("SELECT * FROM knowledge_pairs ORDER BY id ASC")
    suspend fun allKnowledge(): List<KnowledgeEntity>

    @Query("SELECT COUNT(*) FROM knowledge_pairs")
    fun observeKnowledgeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertKnowledge(items: List<KnowledgeEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertKnowledge(item: KnowledgeEntity): Long

    @Query("DELETE FROM knowledge_pairs")
    suspend fun clearKnowledge()

    @Query("SELECT DISTINCT source FROM knowledge_pairs")
    suspend fun knowledgeSources(): List<String>
}

@Database(
    entities = [MessageEntity::class, KnowledgeEntity::class],
    version = 1,
    exportSchema = false
)
abstract class SidraDatabase : RoomDatabase() {
    abstract fun dao(): SidraDao

    companion object {
        @Volatile private var INSTANCE: SidraDatabase? = null

        fun get(context: Context): SidraDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SidraDatabase::class.java,
                    "sidra_fox.db"
                ).build().also { INSTANCE = it }
            }
    }
}
