package com.example.character

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.CharacterDao
import com.example.data.local.RoleplayCharacterEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class PngCharacterCardImporter(
    private val context: Context,
    private val characterDao: CharacterDao
) {

    private val stagingDir = File(context.cacheDir, "card_import_staging").apply { mkdirs() }
    private val avatarDestDir = File(context.filesDir, "characters/avatars").apply { mkdirs() }

    suspend fun stageAndParsePngCard(uri: Uri): Result<StagedCharacterCardImport> = withContext(Dispatchers.IO) {
        var stagedFile: File? = null
        runCatching {
            val resolver = context.contentResolver
            val reportedSize = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getLong(idx) else -1L
            } ?: -1L

            if (reportedSize > PngCharacterCardParser.MAX_PNG_FILE_BYTES) {
                error("Selected PNG exceeds the ${PngCharacterCardParser.MAX_PNG_FILE_BYTES / (1024 * 1024)} MB limit.")
            }

            stagingDir.mkdirs()
            val tempFile = File(stagingDir, "card_${UUID.randomUUID()}.png")
            stagedFile = tempFile

            // Stream raw binary PNG bytes verbatim — NEVER use Bitmap.compress()
            var copiedBytes = 0L
            resolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        copiedBytes += read.toLong()
                        if (copiedBytes > PngCharacterCardParser.MAX_PNG_FILE_BYTES) {
                            error("Selected PNG exceeds the ${PngCharacterCardParser.MAX_PNG_FILE_BYTES / (1024 * 1024)} MB limit.")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: error("Unable to open selected PNG file.")

            if (copiedBytes <= 0L) {
                error("Selected PNG file is empty.")
            }

            val existingNames = characterDao.getAllOnce().flatMap {
                listOf(it.displayName, it.realName)
            }.toSet()

            val parsed = PngCharacterCardParser.parseFromFile(
                pngFile = tempFile,
                existingNames = existingNames
            ).getOrThrow()

            StagedCharacterCardImport(
                stagedPngPath = tempFile.absolutePath,
                parsedCard = parsed,
                fileSizeBytes = copiedBytes
            )
        }.onFailure {
            runCatching { stagedFile?.delete() }
        }
    }

    suspend fun confirmAndSaveImport(
        staged: StagedCharacterCardImport,
        customDisplayName: String? = null
    ): Result<RoleplayCharacterEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val stagedFile = File(staged.stagedPngPath)
            require(stagedFile.exists() && stagedFile.length() > 0L) {
                "Staged PNG file is missing. Please select the character card again."
            }

            val existingNames = characterDao.getAllOnce().map { it.displayName }.toSet()
            val requestedName = customDisplayName?.trim().orEmpty()
                .ifBlank { staged.parsedCard.draft.displayName }
            val safeUniqueDisplayName = PngCharacterCardParser.resolveUniqueName(requestedName, existingNames)

            avatarDestDir.mkdirs()
            val finalAvatarFile = File(avatarDestDir, "avatars_${UUID.randomUUID()}.png")

            // Copy original PNG binary byte-for-byte without re-encoding so embedded chunks remain intact
            stagedFile.inputStream().buffered().use { input ->
                finalAvatarFile.outputStream().buffered().use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }

            runCatching { stagedFile.delete() }

            val now = System.currentTimeMillis()
            val entity = staged.parsedCard.draft.copy(
                id = 0L,
                displayName = safeUniqueDisplayName.take(RoleplayCharacterDraft.MAX_NAME_CHARS),
                avatarPath = finalAvatarFile.absolutePath
            ).toEntity(nowMs = now)

            val insertedId = characterDao.upsert(entity)
            entity.copy(id = insertedId)
        }
    }

    suspend fun discardStagedImport(staged: StagedCharacterCardImport?) = withContext(Dispatchers.IO) {
        if (staged != null) {
            runCatching { File(staged.stagedPngPath).delete() }
        }
    }
}
