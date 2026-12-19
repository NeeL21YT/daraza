package com.daraza.app.ai.conversation

import com.daraza.app.data.local.ConversationDao
import com.daraza.app.data.local.ConversationEntity
import com.daraza.app.data.local.ConversationMessageEntity
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class MessageKind { USER, ASSISTANT, ANSWER, PROPOSAL, CHOICES, RESULT, ERROR }

data class StoredMessage(
    val id: String,
    val conversationId: String,
    val kind: MessageKind,
    val text: String,
    val payload: String?,
    val status: String?,
    val createdAt: Long,
)

data class NewMessage(val kind: MessageKind, val text: String, val payload: String? = null, val status: String? = null)

data class ConversationSummary(val id: String, val title: String, val updatedAt: Long, val messageCount: Int)

/** Local assistant history. Stores chat text and small proposal documents only: no API keys, no audio, no copies of ledger tables. */
interface ConversationRepository {
    suspend fun create(): String
    suspend fun latestConversationId(): String?
    suspend fun append(conversationId: String, message: NewMessage): StoredMessage
    suspend fun updateMessage(messageId: String, status: String?, payload: String? = null)
    suspend fun deleteMessage(messageId: String)
    suspend fun message(messageId: String): StoredMessage?
    /** The newest [limit] messages, oldest first. Long histories are shown in pages by raising [limit]. */
    fun observeMessages(conversationId: String, limit: Int): Flow<List<StoredMessage>>
    suspend fun recentMessages(conversationId: String, limit: Int): List<StoredMessage>
    suspend fun messageCount(conversationId: String): Int
    fun observeConversations(limit: Int): Flow<List<ConversationSummary>>
    suspend fun delete(conversationId: String)
    suspend fun deleteAll()
}

class RoomConversationRepository(private val dao: ConversationDao, private val clock: Clock) : ConversationRepository {

    override suspend fun create(): String {
        val id = UUID.randomUUID().toString()
        val now = clock.millis()
        dao.insertConversation(ConversationEntity(id, NEW_TITLE, now, now))
        return id
    }

    override suspend fun latestConversationId(): String? = dao.latestConversationId()

    override suspend fun append(conversationId: String, message: NewMessage): StoredMessage {
        // Strictly increasing timestamps keep the order exact even for messages written in the same millisecond.
        val at = maxOf(clock.millis(), dao.lastMessageTime(conversationId) + 1)
        val entity = ConversationMessageEntity(UUID.randomUUID().toString(), conversationId, message.kind.name, message.text, message.payload, message.status, at)
        dao.insertMessage(entity)
        dao.touch(conversationId, at)
        if (message.kind == MessageKind.USER && dao.getConversation(conversationId)?.title == NEW_TITLE) dao.setTitle(conversationId, titleFrom(message.text))
        return entity.toStored()
    }

    override suspend fun updateMessage(messageId: String, status: String?, payload: String?) = dao.updateMessage(messageId, status, payload)
    override suspend fun deleteMessage(messageId: String) = dao.deleteMessage(messageId)
    override suspend fun message(messageId: String) = dao.getMessage(messageId)?.toStored()
    override fun observeMessages(conversationId: String, limit: Int) = dao.observeMessages(conversationId, limit).map { l -> l.map { it.toStored() } }
    override suspend fun recentMessages(conversationId: String, limit: Int) = dao.recentMessages(conversationId, limit).map { it.toStored() }
    override suspend fun messageCount(conversationId: String) = dao.messageCount(conversationId)
    override fun observeConversations(limit: Int) = dao.observeConversations(limit).map { l -> l.map { ConversationSummary(it.id, it.title, it.updatedAt, it.messageCount) } }
    override suspend fun delete(conversationId: String) = dao.deleteConversation(conversationId)
    override suspend fun deleteAll() = dao.deleteAll()

    private fun ConversationMessageEntity.toStored() = StoredMessage(
        id, conversationId, MessageKind.entries.firstOrNull { it.name == kind } ?: MessageKind.ASSISTANT, text, payload, status, createdAt,
    )

    companion object {
        const val NEW_TITLE = "New conversation"
        fun titleFrom(text: String): String = text.trim().replace(Regex("\\s+"), " ").let { if (it.length <= 48) it else it.take(47).trimEnd() + "…" }
    }
}
