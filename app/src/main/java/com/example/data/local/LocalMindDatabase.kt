package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        DownloadedModelEntity::class,
        DownloadHistoryEntity::class,
        ConversationEntity::class,
        ChatMessageEntity::class,
        AgentTaskEntity::class,
        McpServerConfigEntity::class,
        McpServerLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class LocalMindDatabase : RoomDatabase() {
    abstract fun downloadedModelDao(): DownloadedModelDao
    abstract fun downloadHistoryDao(): DownloadHistoryDao
    abstract fun conversationDao(): ConversationDao
    abstract fun agentTaskDao(): AgentTaskDao
    abstract fun mcpServerDao(): McpServerDao

    companion object {
        @Volatile
        private var INSTANCE: LocalMindDatabase? = null

        fun getInstance(context: Context): LocalMindDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocalMindDatabase::class.java,
                    "localmind_workstation.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
