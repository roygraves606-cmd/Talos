package com.example.speech.models

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Persisted record for a downloaded/installed TTS model pack stored strictly under
 * application-private storage (`files/tts_models/`). Completely isolated from
 * `LocalMindDatabase` (`localmind_workstation.db`).
 */
@Entity(tableName = "tts_installed_models")
data class InstalledTtsModelEntity(
    @PrimaryKey val id: String,
    val repoId: String,
    val displayName: String,
    val categoryName: String,
    val runtimeKindName: String,
    val installDirPath: String,
    val totalSizeBytes: Long,
    val license: String?,
    val languagesCsv: String,
    val accentsCsv: String,
    val voiceCount: Int?,
    val sha256AllVerified: Boolean,
    val sha256PartialVerified: Boolean,
    val manifestJson: String,
    val offlineReady: Boolean,
    val isActive: Boolean = false,
    val installedAtMs: Long = System.currentTimeMillis()
)

/**
 * Persisted record for a TTS model/voice-pack download task supporting pause, resume,
 * retry, cancellation, and duplicate prevention.
 */
@Entity(tableName = "tts_download_tasks")
data class TtsDownloadTaskEntity(
    @PrimaryKey val taskId: String,
    val modelId: String,
    val repoId: String,
    val displayName: String,
    val categoryName: String,
    val runtimeKindName: String,
    val installDirPath: String,
    val manifestJson: String,
    val license: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val completedFilesCount: Int,
    val totalFilesCount: Int,
    val currentFileName: String?,
    val status: String,
    val errorMessage: String?,
    val workRequestId: String?,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface TtsInstalledModelDao {
    @Query("SELECT * FROM tts_installed_models ORDER BY installedAtMs DESC")
    fun observeAll(): Flow<List<InstalledTtsModelEntity>>

    @Query("SELECT * FROM tts_installed_models WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InstalledTtsModelEntity?

    @Query("SELECT * FROM tts_installed_models WHERE repoId = :repoId LIMIT 1")
    suspend fun getByRepoId(repoId: String): InstalledTtsModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: InstalledTtsModelEntity)

    @Query("UPDATE tts_installed_models SET isActive = CASE WHEN id = :activeId THEN 1 ELSE 0 END")
    suspend fun setActiveModel(activeId: String?)

    @Query("DELETE FROM tts_installed_models WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface TtsDownloadTaskDao {
    @Query("SELECT * FROM tts_download_tasks ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<TtsDownloadTaskEntity>>

    @Query("SELECT * FROM tts_download_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): TtsDownloadTaskEntity?

    @Query("SELECT * FROM tts_download_tasks WHERE repoId = :repoId LIMIT 1")
    suspend fun getByRepoId(repoId: String): TtsDownloadTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TtsDownloadTaskEntity)

    @Query("DELETE FROM tts_download_tasks WHERE taskId = :taskId")
    suspend fun deleteById(taskId: String)
}

@Database(
    entities = [
        InstalledTtsModelEntity::class,
        TtsDownloadTaskEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class TtsModelsDatabase : RoomDatabase() {
    abstract fun installedModelDao(): TtsInstalledModelDao
    abstract fun downloadTaskDao(): TtsDownloadTaskDao

    companion object {
        const val DATABASE_NAME = "tts_models.db"

        @Volatile
        private var instance: TtsModelsDatabase? = null

        fun getInstance(context: Context): TtsModelsDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    TtsModelsDatabase::class.java,
                    DATABASE_NAME
                ).build().also { instance = it }
            }
        }
    }
}
