package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DownloadedModelEntity::class,
        DownloadHistoryEntity::class,
        ConversationEntity::class,
        ChatMessageEntity::class,
        RoleplayCharacterEntity::class,
        AgentTaskEntity::class,
        McpServerConfigEntity::class,
        McpServerLogEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class LocalMindDatabase : RoomDatabase() {
    abstract fun downloadedModelDao(): DownloadedModelDao
    abstract fun downloadHistoryDao(): DownloadHistoryDao
    abstract fun conversationDao(): ConversationDao
    abstract fun characterDao(): CharacterDao
    abstract fun agentTaskDao(): AgentTaskDao
    abstract fun mcpServerDao(): McpServerDao

    companion object {
        @Volatile
        private var INSTANCE: LocalMindDatabase? = null

        private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
            db.query("PRAGMA table_info(`$table`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                if (nameIdx < 0) return false
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameIdx).equals(column, ignoreCase = true)) {
                        return true
                    }
                }
            }
            return false
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            table: String,
            column: String,
            definition: String
        ) {
            if (!hasColumn(db, table, column)) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `roleplay_characters` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `introduction` TEXT NOT NULL,
                        `rating` TEXT NOT NULL,
                        `tagsJson` TEXT NOT NULL,
                        `creatorsNote` TEXT NOT NULL,
                        `avatarPath` TEXT,
                        `backgroundPath` TEXT,
                        `galleryPathsJson` TEXT NOT NULL,
                        `realName` TEXT NOT NULL,
                        `gender` TEXT NOT NULL,
                        `personality` TEXT NOT NULL,
                        `scenario` TEXT NOT NULL,
                        `exampleDialoguesJson` TEXT NOT NULL,
                        `firstMessage` TEXT NOT NULL,
                        `alternateFirstMessagesJson` TEXT NOT NULL,
                        `lorebookJson` TEXT NOT NULL,
                        `systemPrompt` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                addColumnIfMissing(db, "conversations", "characterId", "INTEGER DEFAULT NULL")
                addColumnIfMissing(db, "conversations", "userPersonaName", "TEXT NOT NULL DEFAULT 'User'")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "roleplay_characters", "description", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "roleplay_characters", "postHistoryInstructions", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "roleplay_characters", "extensionsJson", "TEXT NOT NULL DEFAULT '{}'")
            }
        }

        fun getInstance(context: Context): LocalMindDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocalMindDatabase::class.java,
                    "localmind_workstation.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
