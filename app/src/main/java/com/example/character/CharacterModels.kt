package com.example.character

import com.example.data.local.RoleplayCharacterEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class CharacterRating(val label: String) {
    SAFE("Safe"),
    MATURE("Mature")
}

@Serializable
data class ExampleDialogueTurn(
    val user: String = "",
    val character: String = ""
)

@Serializable
data class LorebookEntry(
    val key: String = "",
    val value: String = ""
)

data class RoleplayCharacterDraft(
    val id: Long = 0L,
    val displayName: String = "",
    val introduction: String = "",
    val rating: CharacterRating = CharacterRating.SAFE,
    val tags: List<String> = emptyList(),
    val creatorsNote: String = "",
    val avatarPath: String? = null,
    val backgroundPath: String? = null,
    val galleryPaths: List<String> = emptyList(),
    val realName: String = "",
    val gender: String = "Non-binary",
    val personality: String = "",
    val scenario: String = "",
    val exampleDialogues: List<ExampleDialogueTurn> = emptyList(),
    val firstMessage: String = "",
    val alternateFirstMessages: List<String> = emptyList(),
    val lorebook: List<LorebookEntry> = emptyList(),
    val systemPrompt: String = DEFAULT_ROLEPLAY_SYSTEM_PROMPT,
    val description: String = "",
    val postHistoryInstructions: String = "",
    val extensionsJson: String = "{}"
) {
    val effectiveCharName: String
        get() = realName.trim().ifBlank { displayName.trim() }.ifBlank { "Character" }

    fun toEntity(nowMs: Long = System.currentTimeMillis()): RoleplayCharacterEntity {
        val json = CharacterJson.codec
        val cleanDisplay = displayName.trim().ifBlank { realName.trim() }.take(MAX_NAME_CHARS)
        val cleanReal = realName.trim().ifBlank { cleanDisplay }.take(MAX_NAME_CHARS)
        return RoleplayCharacterEntity(
            id = id,
            displayName = cleanDisplay,
            introduction = introduction.trim().take(MAX_INTRO_CHARS),
            rating = rating.label,
            tagsJson = json.encodeToString(tags.take(MAX_TAGS_STORAGE)),
            creatorsNote = creatorsNote.trim().take(MAX_CREATORS_NOTE_CHARS),
            avatarPath = avatarPath,
            backgroundPath = backgroundPath,
            galleryPathsJson = json.encodeToString(galleryPaths.take(MAX_GALLERY_IMAGES)),
            realName = cleanReal,
            gender = gender.trim().ifBlank { "Non-binary" },
            personality = personality.trim().take(MAX_PERSONALITY_STORAGE_CHARS),
            scenario = scenario.trim().take(MAX_SCENARIO_STORAGE_CHARS),
            exampleDialoguesJson = json.encodeToString(
                exampleDialogues.filter { it.user.isNotBlank() || it.character.isNotBlank() }
            ),
            firstMessage = firstMessage.trim().take(MAX_FIRST_MESSAGE_STORAGE_CHARS),
            alternateFirstMessagesJson = json.encodeToString(
                alternateFirstMessages.map { it.trim().take(MAX_FIRST_MESSAGE_STORAGE_CHARS) }.filter { it.isNotBlank() }
            ),
            lorebookJson = json.encodeToString(
                lorebook.filter { it.key.isNotBlank() && it.value.isNotBlank() }
            ),
            systemPrompt = systemPrompt.trim().ifBlank { DEFAULT_ROLEPLAY_SYSTEM_PROMPT },
            description = description.trim().take(MAX_DESCRIPTION_CHARS),
            postHistoryInstructions = postHistoryInstructions.trim().take(MAX_POST_HISTORY_CHARS),
            extensionsJson = extensionsJson.ifBlank { "{}" },
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
    }

    companion object {
        const val MAX_NAME_CHARS = 100
        const val MAX_INTRO_CHARS = 80
        const val MAX_TAGS = 6
        const val MAX_TAGS_STORAGE = 24
        const val MAX_CREATORS_NOTE_CHARS = 2000
        const val MAX_PERSONALITY_CHARS = 5000
        const val MAX_PERSONALITY_STORAGE_CHARS = 32_768
        const val MAX_SCENARIO_CHARS = 2200
        const val MAX_SCENARIO_STORAGE_CHARS = 16_384
        const val MAX_FIRST_MESSAGE_CHARS = 2200
        const val MAX_FIRST_MESSAGE_STORAGE_CHARS = 16_384
        const val MAX_DESCRIPTION_CHARS = 65_536
        const val MAX_POST_HISTORY_CHARS = 16_384
        const val MAX_GALLERY_IMAGES = 10
        const val MAX_SEED_DESCRIPTION_CHARS = 2000

        const val DEFAULT_ROLEPLAY_SYSTEM_PROMPT =
            "You are {{char}}. Write the next reply from {{char}} in this never-ending conversation between {{char}} and {{user}}. Gestures and other non-verbal actions are written between asterisks (for example, *waves hello* or *moves closer*)."
    }
}

object CharacterJson {
    val codec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
}

fun RoleplayCharacterEntity.toDraft(): RoleplayCharacterDraft {
    val json = CharacterJson.codec
    val tags = runCatching { json.decodeFromString<List<String>>(tagsJson) }.getOrDefault(emptyList())
    val gallery = runCatching { json.decodeFromString<List<String>>(galleryPathsJson) }.getOrDefault(emptyList())
    val dialogues = runCatching { json.decodeFromString<List<ExampleDialogueTurn>>(exampleDialoguesJson) }.getOrDefault(emptyList())
    val alternates = runCatching { json.decodeFromString<List<String>>(alternateFirstMessagesJson) }.getOrDefault(emptyList())
    val lore = runCatching { json.decodeFromString<List<LorebookEntry>>(lorebookJson) }.getOrDefault(emptyList())
    val parsedRating = if (rating.equals("Mature", ignoreCase = true)) CharacterRating.MATURE else CharacterRating.SAFE

    return RoleplayCharacterDraft(
        id = id,
        displayName = displayName,
        introduction = introduction,
        rating = parsedRating,
        tags = tags,
        creatorsNote = creatorsNote,
        avatarPath = avatarPath,
        backgroundPath = backgroundPath,
        galleryPaths = gallery,
        realName = realName,
        gender = gender,
        personality = personality,
        scenario = scenario,
        exampleDialogues = dialogues,
        firstMessage = firstMessage,
        alternateFirstMessages = alternates,
        lorebook = lore,
        systemPrompt = systemPrompt.ifBlank { RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT },
        description = description,
        postHistoryInstructions = postHistoryInstructions,
        extensionsJson = extensionsJson.ifBlank { "{}" }
    )
}

object RoleplayPromptEngine {

    private val charMacroRegex = Regex("\\{\\{\\s*char\\s*\\}\\}", RegexOption.IGNORE_CASE)
    private val userMacroRegex = Regex("\\{\\{\\s*user\\s*\\}\\}", RegexOption.IGNORE_CASE)

    fun replaceMacros(text: String, charName: String, userName: String): String {
        val safeChar = charName.trim().ifBlank { "Character" }
        val safeUser = userName.trim().ifBlank { "User" }
        return text
            .replace(charMacroRegex, Regex.escapeReplacement(safeChar))
            .replace(userMacroRegex, Regex.escapeReplacement(safeUser))
    }

    fun formatExampleDialoguesRaw(turns: List<ExampleDialogueTurn>): String {
        if (turns.isEmpty()) return ""
        return turns.joinToString("\n\n") { turn ->
            buildString {
                append("# {{user}}: ${turn.user.trim()}")
                append("\n")
                append("# {{char}}: ${turn.character.trim()}")
            }
        }
    }

    fun parseExampleDialoguesRaw(raw: String): List<ExampleDialogueTurn> {
        if (raw.isBlank()) return emptyList()
        val turns = mutableListOf<ExampleDialogueTurn>()
        var currentUser: String? = null
        val userBuffer = StringBuilder()
        val charBuffer = StringBuilder()
        var readingChar = false

        fun flushTurn() {
            val u = userBuffer.toString().trim()
            val c = charBuffer.toString().trim()
            if (u.isNotEmpty() || c.isNotEmpty()) {
                turns.add(ExampleDialogueTurn(user = u, character = c))
            }
            userBuffer.clear()
            charBuffer.clear()
            currentUser = null
            readingChar = false
        }

        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("# {{user}}:", ignoreCase = true) -> {
                    if (readingChar || userBuffer.isNotEmpty()) {
                        flushTurn()
                    }
                    val rest = trimmed.substringAfter(":").trim()
                    userBuffer.append(rest)
                    currentUser = rest
                    readingChar = false
                }
                trimmed.startsWith("# {{char}}:", ignoreCase = true) -> {
                    val rest = trimmed.substringAfter(":").trim()
                    charBuffer.append(rest)
                    readingChar = true
                }
                readingChar -> {
                    if (charBuffer.isNotEmpty()) charBuffer.append("\n")
                    charBuffer.append(line)
                }
                currentUser != null || userBuffer.isNotEmpty() -> {
                    if (userBuffer.isNotEmpty()) userBuffer.append("\n")
                    userBuffer.append(line)
                }
            }
        }
        flushTurn()
        return turns
    }

    fun matchLorebookEntries(
        lorebook: List<LorebookEntry>,
        recentMessagesAndPrompt: List<String>
    ): List<LorebookEntry> {
        if (lorebook.isEmpty() || recentMessagesAndPrompt.isEmpty()) return emptyList()
        val haystack = recentMessagesAndPrompt.joinToString("\n").lowercase()
        return lorebook.filter { entry ->
            val keys = entry.key.split(",")
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
            keys.any { k -> haystack.contains(k) }
        }
    }

    fun buildEffectiveSystemPrompt(
        character: RoleplayCharacterDraft,
        userName: String,
        recentMessagesAndPrompt: List<String> = emptyList(),
        maxTotalChars: Int = 2800
    ): String {
        val charName = character.effectiveCharName
        val resolvedUser = userName.trim().ifBlank { "User" }
        val budget = maxTotalChars.coerceAtLeast(600)
        val sb = StringBuilder()

        fun appendSection(section: String) {
            if (section.isBlank()) return
            val remaining = budget - sb.length
            if (remaining <= 24) return
            if (sb.isNotEmpty()) sb.append("\n\n")
            val avail = (budget - sb.length).coerceAtLeast(0)
            if (avail > 0) {
                sb.append(if (section.length <= avail) section else section.take(avail))
            }
        }

        val coreSystem = replaceMacros(
            character.systemPrompt.ifBlank { RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT },
            charName,
            resolvedUser
        ).trim().take((budget * 0.35).toInt().coerceAtLeast(320))
        sb.append(coreSystem)

        if (character.description.isNotBlank()) {
            val desc = replaceMacros(character.description, charName, resolvedUser).trim().take(700)
            appendSection("[Character Description of $charName]\n$desc")
        }

        if (character.personality.isNotBlank()) {
            val pers = replaceMacros(character.personality, charName, resolvedUser).trim().take(600)
            appendSection("[Personality of $charName]\n$pers")
        }

        if (character.scenario.isNotBlank()) {
            val scen = replaceMacros(character.scenario, charName, resolvedUser).trim().take(500)
            appendSection("[Scenario]\n$scen")
        }

        val matchedLore = matchLorebookEntries(character.lorebook, recentMessagesAndPrompt)
        if (matchedLore.isNotEmpty()) {
            val loreText = buildString {
                append("[World & Lore Context]\n")
                matchedLore.take(3).forEach { lore ->
                    append("- ").append(lore.key.trim()).append(": ")
                        .append(replaceMacros(lore.value.trim(), charName, resolvedUser).take(220)).append("\n")
                }
            }.trimEnd()
            appendSection(loreText)
        }

        if (character.exampleDialogues.isNotEmpty()) {
            val examplesText = buildString {
                append("[Example Dialogues]\n")
                character.exampleDialogues.take(2).forEachIndexed { idx, turn ->
                    if (idx > 0) append("\n")
                    if (turn.user.isNotBlank()) {
                        append(resolvedUser).append(": ").append(replaceMacros(turn.user, charName, resolvedUser).take(200)).append("\n")
                    }
                    if (turn.character.isNotBlank()) {
                        append(charName).append(": ").append(replaceMacros(turn.character, charName, resolvedUser).take(240)).append("\n")
                    }
                }
            }.trimEnd()
            appendSection(examplesText)
        }

        if (character.postHistoryInstructions.isNotBlank()) {
            val post = replaceMacros(character.postHistoryInstructions, charName, resolvedUser).trim().take(360)
            appendSection("[Post-History Instructions]\n$post")
        }

        return sb.toString().trim()
    }
}

object LorebookImporter {

    fun parseSillyTavernJson(rawJson: String): Result<List<LorebookEntry>> = runCatching {
        val root = CharacterJson.codec.parseToJsonElement(rawJson)
        val cleaned = parseJsonElement(root)
        require(cleaned.isNotEmpty()) { "No valid lorebook key/content entries found in JSON file." }
        cleaned
    }

    fun parseJsonElement(root: JsonElement): List<LorebookEntry> {
        val extracted = mutableListOf<LorebookEntry>()
        when (root) {
            is JsonArray -> extractFromArray(root, extracted)
            is JsonObject -> {
                val entriesElem = root["entries"]
                when (entriesElem) {
                    is JsonObject -> entriesElem.values.forEach { extractEntryObject(it, extracted) }
                    is JsonArray -> extractFromArray(entriesElem, extracted)
                    else -> extractEntryObject(root, extracted)
                }
            }
            else -> return emptyList()
        }
        return extracted.filter { it.key.isNotBlank() && it.value.isNotBlank() }
    }

    private fun extractFromArray(arr: JsonArray, out: MutableList<LorebookEntry>) {
        arr.forEach { extractEntryObject(it, out) }
    }

    private fun extractEntryObject(element: JsonElement, out: MutableList<LorebookEntry>) {
        val obj = element as? JsonObject ?: return
        val enabled = (obj["enabled"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
        val disable = (obj["disable"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
        if (enabled == false || disable == true) return

        val keysElem = obj["key"] ?: obj["keys"] ?: obj["keywords"]
        val keyString = when (keysElem) {
            is JsonArray -> keysElem.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotBlank() }
                .joinToString(", ")
            is kotlinx.serialization.json.JsonPrimitive -> keysElem.contentOrNull?.trim().orEmpty()
            else -> ""
        }

        val content = (obj["content"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["value"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["description"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: ""

        if (keyString.isNotBlank() && content.isNotBlank()) {
            out.add(LorebookEntry(key = keyString, value = content.trim()))
        }
    }
}
