package com.example.character

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.example.inference.LiteRtLmInferenceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

enum class CharacterMediaSlot(val dirName: String, val maxImageSizeBytes: Long, val maxDimensionPx: Int) {
    AVATAR("avatars", 15L * 1024 * 1024, 4200),
    BACKGROUND("backgrounds", 15L * 1024 * 1024, 2500),
    GALLERY("gallery", 15L * 1024 * 1024, 4200)
}

class CharacterMediaManager(private val context: Context) {

    private val rootDir = File(context.filesDir, "characters").apply { mkdirs() }

    suspend fun importPickedMedia(uri: Uri, slot: CharacterMediaSlot): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri)?.lowercase().orEmpty()
            val isMp4 = mime.contains("video/mp4") || mime.endsWith("/mp4")
            if (isMp4 && slot != CharacterMediaSlot.AVATAR) {
                error("Only PNG, JPG, GIF, or WEBP images are supported for ${slot.name.lowercase()}.")
            }

            val reportedSize = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst()) c.getLong(idx) else -1L
            } ?: -1L

            val maxBytes = if (isMp4) 10L * 1024 * 1024 else slot.maxImageSizeBytes
            if (reportedSize > maxBytes) {
                val limitMb = maxBytes / (1024 * 1024)
                error("Selected file exceeds the ${limitMb} MB limit.")
            }

            val ext = when {
                isMp4 -> "mp4"
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                else -> "jpg"
            }

            val slotDir = File(rootDir, slot.dirName).apply { mkdirs() }
            val destFile = File(slotDir, "${slot.dirName}_${UUID.randomUUID()}.$ext")

            resolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    val copied = input.copyTo(output)
                    if (copied <= 0L) {
                        destFile.delete()
                        error("Selected file is empty.")
                    }
                    if (copied > maxBytes) {
                        destFile.delete()
                        val limitMb = maxBytes / (1024 * 1024)
                        error("Selected file exceeds the ${limitMb} MB limit.")
                    }
                }
            } ?: error("Unable to read selected media.")

            if (!isMp4 && ext != "gif") {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(destFile.absolutePath, bounds)
                val w = bounds.outWidth
                val h = bounds.outHeight
                if (w > 0 && h > 0 && (w > slot.maxDimensionPx || h > slot.maxDimensionPx)) {
                    destFile.delete()
                    error("Image dimensions (${w}x${h}) exceed ${slot.maxDimensionPx}x${slot.maxDimensionPx} pixels.")
                }
            }

            destFile.absolutePath
        }
    }

    fun deleteMediaFileIfLocal(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            if (file.absolutePath.startsWith(rootDir.absolutePath) && file.exists()) {
                file.delete()
            }
        }
    }
}

class CharacterGeneratorService(
    private val inferenceEngine: LiteRtLmInferenceEngine
) {

    suspend fun autoGenerateFromDetails(
        seedName: String,
        description: String,
        gender: String,
        rating: CharacterRating,
        existingDraft: RoleplayCharacterDraft
    ): Result<RoleplayCharacterDraft> {
        val cleanDesc = description.trim()
        if (cleanDesc.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a short character description first."))
        }

        val targetName = seedName.trim().ifBlank { "a fitting original character name" }
        val systemInstruction = """
            You are an expert roleplay character designer.
            Always respond with ONE valid JSON object only (no markdown fences, no commentary outside JSON).
            Use {{char}} to refer to the character and {{user}} to refer to the user inside personality, scenario, exampleDialogues, firstMessage, alternateFirstMessages, lorebook, and systemPrompt.
            Respect rating: ${rating.label}.
        """.trimIndent()

        val prompt = """
            Create a complete roleplay character profile from these small details:
            - Preferred Name: $targetName
            - Gender: $gender
            - Rating: ${rating.label}
            - Core Details / Idea: $cleanDesc

            Return strictly valid JSON with these exact keys:
            {
              "displayName": "short display name (<= 40 chars)",
              "realName": "full character name (<= 60 chars)",
              "introduction": "catchy 1-line UI blurb (<= 75 chars)",
              "tags": ["tag1", "tag2", "tag3", "tag4"],
              "creatorsNote": "short tips for chatting with {{char}}",
              "personality": "detailed traits, voice, habits, motivations of {{char}} (2-4 paragraphs)",
              "scenario": "vivid starting situation and setting between {{char}} and {{user}}",
              "exampleDialogues": [
                {"user": "short user line to {{char}}", "character": "*action* immersive in-character reply from {{char}}"},
                {"user": "second user line", "character": "*action* second reply showing {{char}}'s tone"}
              ],
              "firstMessage": "rich opening message from {{char}} to {{user}} with *actions* and dialogue",
              "alternateFirstMessages": [
                "alternate opening greeting from {{char}} in another mood or moment"
              ],
              "lorebook": [
                {"key": "important place, item, or faction keyword", "value": "concise lore fact injected when key appears"},
                {"key": "second keyword", "value": "concise lore fact about {{char}}'s world"}
              ],
              "systemPrompt": "You are {{char}}. Write the next reply from {{char}} in this never-ending conversation between {{char}} and {{user}}. Gestures and other non-verbal actions are written between asterisks (for example, *waves hello* or *moves closer*)."
            }
        """.trimIndent()

        val res = inferenceEngine.generateBlockingForAgent(
            prompt = prompt,
            systemInstruction = systemInstruction,
            temperature = 0.7,
            topP = 0.92,
            topK = 40
        )

        return res.mapCatching { rawOutput ->
            parseGeneratedCharacter(
                rawOutput = rawOutput,
                seedName = seedName,
                description = cleanDesc,
                gender = gender,
                rating = rating,
                existingDraft = existingDraft
            )
        }
    }

    private fun parseGeneratedCharacter(
        rawOutput: String,
        seedName: String,
        description: String,
        gender: String,
        rating: CharacterRating,
        existingDraft: RoleplayCharacterDraft
    ): RoleplayCharacterDraft {
        val jsonBlock = extractBalancedJsonObject(rawOutput)
        val obj = runCatching {
            if (jsonBlock != null) CharacterJson.codec.parseToJsonElement(jsonBlock) as? JsonObject else null
        }.getOrNull()

        val fallbackName = seedName.trim().ifBlank {
            description.split(Regex("\\s+")).take(2).joinToString(" ").replaceFirstChar { it.uppercase() }
                .ifBlank { "Aria" }
        }

        if (obj == null) {
            val cleanText = rawOutput.trim()
            return existingDraft.copy(
                displayName = fallbackName.take(RoleplayCharacterDraft.MAX_NAME_CHARS),
                realName = fallbackName.take(RoleplayCharacterDraft.MAX_NAME_CHARS),
                gender = gender,
                rating = rating,
                introduction = description.take(RoleplayCharacterDraft.MAX_INTRO_CHARS),
                personality = cleanText.take(RoleplayCharacterDraft.MAX_PERSONALITY_CHARS),
                scenario = "You meet {{char}} in a quiet setting shaped by: $description".take(RoleplayCharacterDraft.MAX_SCENARIO_CHARS),
                firstMessage = "*glances toward {{user}} with a subtle smile* \"I've been expecting you, {{user}}.\"".take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS),
                systemPrompt = existingDraft.systemPrompt.ifBlank { RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT }
            )
        }

        fun elementToText(elem: kotlinx.serialization.json.JsonElement?): String {
            return when (elem) {
                is kotlinx.serialization.json.JsonPrimitive -> elem.contentOrNull?.trim().orEmpty()
                is JsonArray -> elem.joinToString("\n") { elementToText(it) }.trim()
                is JsonObject -> elem.entries.joinToString("\n") { (k, v) -> "$k: ${elementToText(v)}" }.trim()
                else -> ""
            }
        }

        fun str(key: String): String = elementToText(obj[key])

        val displayName = str("displayName").ifBlank { str("realName") }.ifBlank { fallbackName }
            .take(RoleplayCharacterDraft.MAX_NAME_CHARS)
        val realName = str("realName").ifBlank { displayName }.take(RoleplayCharacterDraft.MAX_NAME_CHARS)
        val introduction = str("introduction").ifBlank { description }.take(RoleplayCharacterDraft.MAX_INTRO_CHARS)

        val tags = (obj["tags"] as? JsonArray)
            ?.map { elementToText(it) }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            ?.take(RoleplayCharacterDraft.MAX_TAGS)
            ?: emptyList()

        val dialogues = (obj["exampleDialogues"] as? JsonArray)?.mapNotNull { elem ->
            val dObj = elem as? JsonObject ?: return@mapNotNull null
            val u = elementToText(dObj["user"])
            val c = elementToText(dObj["character"])
            if (u.isBlank() && c.isBlank()) null else ExampleDialogueTurn(user = u, character = c)
        } ?: emptyList()

        val alternates = (obj["alternateFirstMessages"] as? JsonArray)
            ?.map { elementToText(it) }
            ?.filter { it.isNotBlank() }
            ?.map { it.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS) }
            ?: emptyList()

        val lorebook = (obj["lorebook"] as? JsonArray)?.mapNotNull { elem ->
            val lObj = elem as? JsonObject ?: return@mapNotNull null
            val k = elementToText(lObj["key"])
            val v = elementToText(lObj["value"])
            if (k.isBlank() || v.isBlank()) null else LorebookEntry(key = k, value = v)
        } ?: emptyList()

        return existingDraft.copy(
            displayName = displayName,
            realName = realName,
            gender = gender,
            rating = rating,
            introduction = introduction,
            tags = tags,
            creatorsNote = str("creatorsNote").take(RoleplayCharacterDraft.MAX_CREATORS_NOTE_CHARS),
            personality = str("personality").ifBlank { description }.take(RoleplayCharacterDraft.MAX_PERSONALITY_CHARS),
            scenario = str("scenario").ifBlank { "You meet {{char}} in a scene shaped by: $description" }.take(RoleplayCharacterDraft.MAX_SCENARIO_CHARS),
            exampleDialogues = dialogues,
            firstMessage = str("firstMessage").ifBlank { "*looks up as {{user}} approaches.* \"Hello, {{user}}.\"" }.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_CHARS),
            alternateFirstMessages = alternates,
            lorebook = lorebook,
            systemPrompt = str("systemPrompt").ifBlank { RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT }
        )
    }

    private fun extractBalancedJsonObject(raw: String): String? {
        val cleaned = raw.trim()
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false
        for (i in cleaned.indices) {
            val ch = cleaned[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') {
                    if (depth == 0) start = i
                    depth++
                } else if (ch == '}' && depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        return cleaned.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }
}
