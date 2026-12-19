package com.daraza.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A saved assistant conversation. Holds chat text only: never API keys, never audio. */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * One message. [kind] says how to show it; [payload] is a small JSON document (a proposal, choices or the figures behind an
 * answer) and [status] tracks a proposal or question (PENDING, EXECUTED, CANCELLED, ...). Financial records are never copied
 * here: a proposal stores only what is needed to show and re-validate it.
 */
@Entity(
    tableName = "conversation_messages",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversation_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversation_id", "created_at")],
)
data class ConversationMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val kind: String,
    val text: String,
    val payload: String?,
    val status: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

data class ConversationListRow(val id: String, val title: String, @ColumnInfo(name = "updated_at") val updatedAt: Long, @ColumnInfo(name = "message_count") val messageCount: Int)

@Dao
interface ConversationDao {
    @Insert suspend fun insertConversation(entity: ConversationEntity)
    @Insert suspend fun insertMessage(entity: ConversationMessageEntity)

    @Query("UPDATE conversations SET updated_at = :at WHERE id = :id")
    suspend fun touch(id: String, at: Long)

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    @Query("UPDATE conversation_messages SET status = :status, payload = COALESCE(:payload, payload) WHERE id = :id")
    suspend fun updateMessage(id: String, status: String?, payload: String?)

    @Query("SELECT c.id AS id, c.title AS title, c.updated_at AS updated_at, (SELECT COUNT(*) FROM conversation_messages m WHERE m.conversation_id = c.id) AS message_count FROM conversations c ORDER BY c.updated_at DESC LIMIT :limit")
    fun observeConversations(limit: Int): Flow<List<ConversationListRow>>

    /** The newest [limit] messages, returned oldest first (the inner query picks the newest, the outer orders them for display). */
    @Query("SELECT * FROM (SELECT * FROM conversation_messages WHERE conversation_id = :conversationId ORDER BY created_at DESC LIMIT :limit) ORDER BY created_at ASC")
    fun observeMessages(conversationId: String, limit: Int): Flow<List<ConversationMessageEntity>>

    @Query("SELECT * FROM (SELECT * FROM conversation_messages WHERE conversation_id = :conversationId ORDER BY created_at DESC LIMIT :limit) ORDER BY created_at ASC")
    suspend fun recentMessages(conversationId: String, limit: Int): List<ConversationMessageEntity>

    @Query("SELECT COALESCE(MAX(created_at), 0) FROM conversation_messages WHERE conversation_id = :conversationId")
    suspend fun lastMessageTime(conversationId: String): Long

    @Query("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id = :conversationId")
    suspend fun messageCount(conversationId: String): Int

    @Query("SELECT id FROM conversations ORDER BY updated_at DESC LIMIT 1")
    suspend fun latestConversationId(): String?

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getConversation(id: String): ConversationEntity?

    @Query("SELECT * FROM conversation_messages WHERE id = :id")
    suspend fun getMessage(id: String): ConversationMessageEntity?

    @Query("DELETE FROM conversation_messages WHERE id = :id")
    suspend fun deleteMessage(id: String)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM conversations")
    suspend fun deleteAll()
}
