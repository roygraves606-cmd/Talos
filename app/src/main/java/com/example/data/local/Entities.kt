package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "downloaded_models")
data class DownloadedModelEntity(
    @PrimaryKey val repoId: String,
    val displayName: String,
    val architecture: String,
    val parameterBillions: Double,
    val quantization: String,
    val fileName: String,
    val localPath: String,
    val fileSizeBytes: Long,
    val sha256Expected: String?,
    val sha256Verified: Boolean,
    val license: String,
    val contextLength: Int,
    val supportsGpu: Boolean,
    val downloadedAtMs: Long,
    val lastLoadedAtMs: Long = 0L
)

@Entity(tableName = "download_history")
data class DownloadHistoryEntity(
    @PrimaryKey val id: String,
    val repoId: String,
    val fileName: String,
    val downloadUrl: String,
    val localPath: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: String,
    val errorMessage: String? = null,
    val sha256Expected: String? = null,
    val workRequestId: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val modelRepoId: String,
    val systemPrompt: String,
    val characterId: Long? = null,
    val userPersonaName: String = "User",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "roleplay_characters")
data class RoleplayCharacterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val displayName: String,
    val introduction: String,
    val rating: String = "Safe",
    val tagsJson: String = "[]",
    val creatorsNote: String = "",
    val avatarPath: String? = null,
    val backgroundPath: String? = null,
    val galleryPathsJson: String = "[]",
    val realName: String,
    val gender: String = "Non-binary",
    val personality: String,
    val scenario: String,
    val exampleDialoguesJson: String = "[]",
    val firstMessage: String,
    val alternateFirstMessagesJson: String = "[]",
    val lorebookJson: String = "[]",
    val systemPrompt: String,
    val description: String = "",
    val postHistoryInstructions: String = "",
    val extensionsJson: String = "{}",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("conversationId")]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String,
    val tokenCount: Int = 0,
    val inferenceMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "agent_tasks")
data class AgentTaskEntity(
    @PrimaryKey val id: String,
    val prompt: String,
    val status: String,
    val activeTool: String?,
    val stepsJson: String,
    val logsJson: String,
    val resultSummary: String?,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "mcp_server_configs")
data class McpServerConfigEntity(
    @PrimaryKey val serverId: String,
    val displayName: String,
    val enabled: Boolean,
    val preferredPort: Int,
    val description: String
)

@Entity(tableName = "mcp_server_logs")
data class McpServerLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val serverId: String,
    val level: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)
