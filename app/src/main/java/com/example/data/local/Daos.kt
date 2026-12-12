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
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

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

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC, id ASC")
    fun observeMessages(conversationId: Long): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC, id ASC")
    suspend fun getMessagesOnce(conversationId: Long): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(msg: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET content = :content WHERE id = :messageId")
    suspend fun updateMessageContent(messageId: Long, content: String)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun clearMessages(conversationId: Long)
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

@Dao
interface AgentTaskDao {
    @Query("SELECT * FROM agent_tasks ORDER BY updatedAtMs DESC LIMIT 30")
    fun observeRecent(): Flow<List<AgentTaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AgentTaskEntity)

    @Query("DELETE FROM agent_tasks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface McpServerDao {
    @Query("SELECT * FROM mcp_server_configs ORDER BY serverId ASC")
    fun observeConfigs(): Flow<List<McpServerConfigEntity>>

    @Query("SELECT * FROM mcp_server_configs")
    suspend fun getConfigsOnce(): List<McpServerConfigEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConfig(config: McpServerConfigEntity)

    @Query("UPDATE mcp_server_configs SET enabled = :enabled WHERE serverId = :serverId")
    suspend fun setEnabled(serverId: String, enabled: Boolean)

    @Query("SELECT * FROM mcp_server_logs ORDER BY timestampMs DESC, id DESC LIMIT 200")
    fun observeLogs(): Flow<List<McpServerLogEntity>>

    @Insert
    suspend fun insertLog(log: McpServerLogEntity)

    @Query("DELETE FROM mcp_server_logs")
    suspend fun clearLogs()
}
