package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadedModelDao {
    @Query("SELECT * FROM downloaded_models ORDER BY lastLoadedAtMs DESC, downloadedAtMs DESC")
    fun observeAll(): Flow<List<DownloadedModelEntity>>

    @Query("SELECT * FROM downloaded_models")
    suspend fun getAllOnce(): List<DownloadedModelEntity>

    @Query("SELECT * FROM downloaded_models WHERE repoId = :repoId LIMIT 1")
    suspend fun getByRepoId(repoId: String): DownloadedModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadedModelEntity)

    @Query("UPDATE downloaded_models SET lastLoadedAtMs = :ts WHERE repoId = :repoId")
    suspend fun markLoaded(repoId: String, ts: Long)

    @Query("DELETE FROM downloaded_models WHERE repoId = :repoId")
    suspend fun deleteByRepoId(repoId: String)
}

@Dao
interface DownloadHistoryDao {
    @Query("SELECT * FROM download_history ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<DownloadHistoryEntity>>

    @Query("SELECT * FROM download_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadHistoryEntity)

    @Query("DELETE FROM download_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM download_history WHERE status NOT IN ('QUEUED', 'DOWNLOADING', 'VERIFYING')")
    suspend fun getInactiveOnce(): List<DownloadHistoryEntity>

    @Query("DELETE FROM download_history WHERE status NOT IN ('QUEUED', 'DOWNLOADING', 'VERIFYING')")
    suspend fun deleteInactive()

    @Query("DELETE FROM download_history")
    suspend fun deleteAll()
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE isHidden = 0 ORDER BY updatedAtMs DESC")
    fun observeVisible(): Flow<List<ConversationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ConversationEntity): Long

    @Query("UPDATE conversations SET updatedAtMs = :ts, title = :title WHERE id = :id")
    suspend fun updateTitleAndTime(id: Long, title: String, ts: Long)

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ConversationEntity?

    @Query("UPDATE conversations SET systemPrompt = :prompt, updatedAtMs = :ts WHERE id = :id")
    suspend fun updateSystemPrompt(id: Long, prompt: String, ts: Long)

    @Query("UPDATE conversations SET userPersonaName = :userName, updatedAtMs = :ts WHERE id = :id")
    suspend fun updateUserPersonaName(id: Long, userName: String, ts: Long)

    @Query("UPDATE conversations SET isHidden = 1, updatedAtMs = :ts WHERE id = :id")
    suspend fun hideConversation(id: Long, ts: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC, id ASC")
    fun observeMessages(conversationId: Long): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId AND isHidden = 0 ORDER BY createdAtMs ASC, id ASC")
    fun observeVisibleMessages(conversationId: Long): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC, id ASC")
    suspend fun getMessagesOnce(conversationId: Long): List<ChatMessageEntity>

    @Query(
        """
        SELECT m.* FROM chat_messages AS m
        INNER JOIN conversations AS c ON m.conversationId = c.id
        WHERE c.characterId = :characterId AND (m.isHidden = 1 OR c.isHidden = 1)
        ORDER BY m.createdAtMs ASC, m.id ASC
        """
    )
    suspend fun getHiddenCharacterMessages(characterId: Long): List<ChatMessageEntity>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE conversationId = :conversationId AND isHidden = 1")
    fun observeHiddenMessageCount(conversationId: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE isHidden = 1")
    fun observeTotalHiddenMessageCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM conversations WHERE isHidden = 1")
    fun observeTotalHiddenThreadCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(msg: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET content = :content WHERE id = :messageId")
    suspend fun updateMessageContent(messageId: Long, content: String)

    @Query("UPDATE chat_messages SET isHidden = 1 WHERE conversationId = :conversationId")
    suspend fun hideMessagesInConversation(conversationId: Long)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun clearMessages(conversationId: Long)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId AND isHidden = 0")
    suspend fun clearVisibleMessages(conversationId: Long)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId AND isHidden = 1")
    suspend fun clearHiddenMessages(conversationId: Long)

    @Query("DELETE FROM chat_messages WHERE isHidden = 1")
    suspend fun deleteAllHiddenMessages()

    @Query("DELETE FROM conversations WHERE isHidden = 1")
    suspend fun deleteAllHiddenConversations()

    @Query("DELETE FROM chat_messages WHERE isHidden = 0")
    suspend fun deleteAllVisibleMessages()

    @Query("UPDATE conversations SET isHidden = 1, updatedAtMs = :ts WHERE id IN (SELECT DISTINCT conversationId FROM chat_messages WHERE isHidden = 1)")
    suspend fun markConversationsWithHiddenMessagesAsHidden(ts: Long)

    @Query("DELETE FROM conversations WHERE isHidden = 0")
    suspend fun deleteAllVisibleConversations()

    @Query("DELETE FROM chat_messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()
}

@Dao
interface CharacterDao {
    @Query("SELECT * FROM roleplay_characters ORDER BY updatedAtMs DESC, id DESC")
    fun observeAll(): Flow<List<RoleplayCharacterEntity>>

    @Query("SELECT * FROM roleplay_characters")
    suspend fun getAllOnce(): List<RoleplayCharacterEntity>

    @Query("SELECT * FROM roleplay_characters WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): RoleplayCharacterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RoleplayCharacterEntity): Long

    @Query("DELETE FROM roleplay_characters WHERE id = :id")
    suspend fun deleteById(id: Long)
}
