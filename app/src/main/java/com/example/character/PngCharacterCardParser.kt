package com.example.character

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Inflater

data class ExtractedPngMetadataChunk(
    val chunkType: String,
    val keyword: String,
    val rawText: String
)

enum class CharacterCardFormatSpec(val label: String) {
    SILLYTAVERN_V3("SillyTavern V3"),
    SILLYTAVERN_V2("SillyTavern V2"),
    SILLYTAVERN_V1("SillyTavern V1"),
    HAMMER_AI("HammerAI Card")
}

data class ParsedCharacterCard(
    val draft: RoleplayCharacterDraft,
    val spec: CharacterCardFormatSpec,
    val sourceChunkType: String,
    val sourceKeyword: String,
    val originalName: String,
    val duplicateOfName: String?,
    val rawJson: String
)

data class StagedCharacterCardImport(
    val stagedPngPath: String,
    val parsedCard: ParsedCharacterCard,
    val fileSizeBytes: Long
)

object PngCharacterCardParser {

    const val MAX_PNG_FILE_BYTES: Long = 20L * 1024L * 1024L
    const val MAX_METADATA_CHUNK_BYTES: Int = 8 * 1024 * 1024
    const val MAX_DECOMPRESSED_TEXT_BYTES: Int = 10 * 1024 * 1024

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47,
        0x0D, 0x0A, 0x1A, 0x0A
    )

    private val KNOWN_ROOT_KEYS = setOf(
        "spec", "spec_version", "data",
        "name", "description", "personality", "scenario",
        "first_mes", "mes_example", "creator_notes", "creatorcomment",
        "system_prompt", "post_history_instructions", "alternate_greetings",
        "tags", "character_book", "extensions", "creator", "character_version",
        "avatar", "chat", "create_date", "talkativeness", "fav"
    )

    private val KNOWN_DATA_KEYS = setOf(
        "name", "description", "personality", "scenario",
        "first_mes", "mes_example", "creator_notes", "creatorcomment",
        "system_prompt", "post_history_instructions", "alternate_greetings",
        "tags", "character_book", "extensions", "creator", "character_version",
        "nickname", "introduction", "gender", "rating", "nsfw", "avatar",
        "background", "assets", "group_only_greetings", "creation_date", "modification_date"
    )

    fun parseFromFile(
        pngFile: File,
        existingNames: Set<String> = emptySet(),
        maxFileSizeBytes: Long = MAX_PNG_FILE_BYTES
    ): Result<ParsedCharacterCard> = runCatching {
        require(pngFile.exists() && pngFile.isFile) { "Selected PNG file could not be read." }
        require(pngFile.length() > 0L) { "Selected PNG file is empty." }
        require(pngFile.length() <= maxFileSizeBytes) {
            "PNG file is too large (${pngFile.length() / (1024 * 1024)} MB). Maximum allowed is ${maxFileSizeBytes / (1024 * 1024)} MB."
        }
        pngFile.inputStream().buffered().use { stream ->
            parseFromStream(stream, existingNames, maxFileSizeBytes).getOrThrow()
        }
    }

    fun parseFromBytes(
        pngBytes: ByteArray,
        existingNames: Set<String> = emptySet(),
        maxFileSizeBytes: Long = MAX_PNG_FILE_BYTES
    ): Result<ParsedCharacterCard> = runCatching {
        require(pngBytes.size.toLong() <= maxFileSizeBytes) {
            "PNG file exceeds the ${maxFileSizeBytes / (1024 * 1024)} MB memory safety limit."
        }
        pngBytes.inputStream().use { stream ->
            parseFromStream(stream, existingNames, maxFileSizeBytes).getOrThrow()
        }
    }

    fun parseFromStream(
        input: InputStream,
        existingNames: Set<String> = emptySet(),
        maxFileSizeBytes: Long = MAX_PNG_FILE_BYTES
    ): Result<ParsedCharacterCard> = runCatching {
        val chunks = extractCharacterMetadataChunks(input, maxFileSizeBytes).getOrThrow()
        if (chunks.isEmpty()) {
            error("No SillyTavern or HammerAI character metadata ('chara' or 'ccv3') found in this PNG.")
        }

        // Prefer V3 ('ccv3') if multiple metadata chunks exist, then fall back to V2/V1 ('chara')
        val ordered = chunks.sortedBy { if (it.keyword == "ccv3") 0 else 1 }
        var lastError: Throwable? = null
        for (chunk in ordered) {
            val decodedAttempt = runCatching {
                val jsonText = decodeBase64Utf8(chunk.rawText).getOrThrow()
                parseCharacterCardJson(
                    rawJson = jsonText,
                    sourceChunkType = chunk.chunkType,
                    sourceKeyword = chunk.keyword,
                    existingNames = existingNames
                ).getOrThrow()
            }
            if (decodedAttempt.isSuccess) {
                return@runCatching decodedAttempt.getOrThrow()
            }
            lastError = decodedAttempt.exceptionOrNull()
        }

        throw lastError ?: IllegalArgumentException("Failed to decode character metadata from PNG.")
    }

    fun extractCharacterMetadataChunks(
        input: InputStream,
        maxFileSizeBytes: Long = MAX_PNG_FILE_BYTES
    ): Result<List<ExtractedPngMetadataChunk>> = runCatching {
        val bis = if (input is BufferedInputStream) input else BufferedInputStream(input, 8192)
        var totalBytesRead = 0L

        fun readExact(target: ByteArray, offset: Int = 0, length: Int = target.size) {
            var remaining = length
            var pos = offset
            while (remaining > 0) {
                val n = bis.read(target, pos, remaining)
                if (n < 0) {
                    throw EOFException("Corrupted PNG: unexpected end of file.")
                }
                totalBytesRead += n.toLong()
                if (totalBytesRead > maxFileSizeBytes) {
                    throw IllegalArgumentException(
                        "PNG file exceeds maximum allowed size of ${maxFileSizeBytes / (1024 * 1024)} MB."
                    )
                }
                pos += n
                remaining -= n
            }
        }

        fun readInt32BigEndian(): Int {
            val b = ByteArray(4)
            readExact(b)
            return ((b[0].toInt() and 0xFF) shl 24) or
                ((b[1].toInt() and 0xFF) shl 16) or
                ((b[2].toInt() and 0xFF) shl 8) or
                (b[3].toInt() and 0xFF)
        }

        val sig = ByteArray(8)
        try {
            readExact(sig)
        } catch (_: EOFException) {
            error("Selected file is not a valid PNG image (file too small).")
        }
        if (!sig.contentEquals(PNG_SIGNATURE)) {
            error("Selected file is not a valid PNG image.")
        }

        val extracted = mutableListOf<ExtractedPngMetadataChunk>()
        val scratch = ByteArray(8192)
        var sawIhdr = false
        var sawIend = false
        var chunkIndex = 0

        while (!sawIend) {
            val lengthBytes = ByteArray(4)
            val firstByte = bis.read()
            if (firstByte < 0) {
                error("Corrupted PNG: missing IEND chunk.")
            }
            totalBytesRead += 1L
            if (totalBytesRead > maxFileSizeBytes) {
                error("PNG file exceeds maximum allowed size of ${maxFileSizeBytes / (1024 * 1024)} MB.")
            }
            lengthBytes[0] = firstByte.toByte()
            readExact(lengthBytes, offset = 1, length = 3)

            val chunkLengthUnsigned = ((lengthBytes[0].toLong() and 0xFFL) shl 24) or
                ((lengthBytes[1].toLong() and 0xFFL) shl 16) or
                ((lengthBytes[2].toLong() and 0xFFL) shl 8) or
                (lengthBytes[3].toLong() and 0xFFL)

            if (chunkLengthUnsigned > maxFileSizeBytes || chunkLengthUnsigned > Int.MAX_VALUE.toLong()) {
                error("Corrupted PNG: chunk length ($chunkLengthUnsigned) out of bounds.")
            }
            val chunkLength = chunkLengthUnsigned.toInt()

            val typeBytes = ByteArray(4)
            readExact(typeBytes)
            if (typeBytes.any { b ->
                    val c = b.toInt() and 0xFF
                    c !in 'A'.code..'Z'.code && c !in 'a'.code..'z'.code
                }
            ) {
                error("Corrupted PNG: invalid chunk type header.")
            }
            val chunkType = String(typeBytes, StandardCharsets.US_ASCII)

            if (chunkIndex == 0 && chunkType != "IHDR") {
                error("Corrupted PNG: expected IHDR as first chunk, found '$chunkType'.")
            }
            if (chunkType == "IHDR") {
                if (chunkLength != 13) {
                    error("Corrupted PNG: invalid IHDR length ($chunkLength).")
                }
                sawIhdr = true
            }

            val crc = CRC32()
            crc.update(typeBytes)

            val isTextChunk = chunkType == "tEXt" || chunkType == "iTXt" || chunkType == "zTXt"
            if (isTextChunk) {
                if (chunkLength > MAX_METADATA_CHUNK_BYTES) {
                    error("Metadata chunk '$chunkType' exceeds ${MAX_METADATA_CHUNK_BYTES / (1024 * 1024)} MB limit.")
                }
                val chunkData = ByteArray(chunkLength)
                readExact(chunkData)
                crc.update(chunkData)

                val expectedCrc = readInt32BigEndian()
                if (crc.value.toInt() != expectedCrc) {
                    error("Corrupted PNG: CRC32 check failed for '$chunkType' chunk.")
                }

                parseTextChunkPayload(chunkType, chunkData)?.let { parsed ->
                    if (parsed.keyword == "chara" || parsed.keyword == "ccv3") {
                        extracted.add(parsed)
                    }
                }
            } else {
                var remaining = chunkLength
                while (remaining > 0) {
                    val toRead = minOf(remaining, scratch.size)
                    readExact(scratch, offset = 0, length = toRead)
                    crc.update(scratch, 0, toRead)
                    remaining -= toRead
                }
                val expectedCrc = readInt32BigEndian()
                if (crc.value.toInt() != expectedCrc) {
                    error("Corrupted PNG: CRC32 check failed for '$chunkType' chunk.")
                }
                if (chunkType == "IEND") {
                    sawIend = true
                }
            }

            chunkIndex++
        }

        if (!sawIhdr) {
            error("Corrupted PNG: missing IHDR header chunk.")
        }
        extracted
    }

    private fun parseTextChunkPayload(
        chunkType: String,
        data: ByteArray
    ): ExtractedPngMetadataChunk? {
        val nulIdx = data.indexOf(0.toByte())
        if (nulIdx <= 0) return null
        val keyword = String(data, 0, nulIdx, StandardCharsets.ISO_8859_1).trim().lowercase()

        return when (chunkType) {
            "tEXt" -> {
                val textStart = nulIdx + 1
                val text = if (textStart <= data.size) {
                    String(data, textStart, data.size - textStart, StandardCharsets.ISO_8859_1)
                } else {
                    ""
                }
                ExtractedPngMetadataChunk(chunkType, keyword, text)
            }

            "zTXt" -> {
                if (nulIdx + 1 >= data.size) return null
                val compressionMethod = data[nulIdx + 1].toInt() and 0xFF
                if (compressionMethod != 0) {
                    error("Unsupported PNG zTXt compression method ($compressionMethod).")
                }
                val compressedStart = nulIdx + 2
                val decompressed = inflateBounded(data, compressedStart, data.size - compressedStart)
                val text = String(decompressed, StandardCharsets.UTF_8)
                ExtractedPngMetadataChunk(chunkType, keyword, text)
            }

            "iTXt" -> {
                // keyword \0 compressionFlag(1) compressionMethod(1) languageTag \0 translatedKeyword \0 text
                if (nulIdx + 2 >= data.size) return null
                val compressionFlag = data[nulIdx + 1].toInt() and 0xFF
                val compressionMethod = data[nulIdx + 2].toInt() and 0xFF

                var pos = nulIdx + 3
                val langEnd = indexOfZero(data, pos) ?: return null
                pos = langEnd + 1
                val transEnd = indexOfZero(data, pos) ?: return null
                pos = transEnd + 1

                val textBytes = if (compressionFlag == 1) {
                    if (compressionMethod != 0) {
                        error("Unsupported PNG iTXt compression method ($compressionMethod).")
                    }
                    inflateBounded(data, pos, data.size - pos)
                } else {
                    data.copyOfRange(pos, data.size)
                }
                val text = String(textBytes, StandardCharsets.UTF_8)
                ExtractedPngMetadataChunk(chunkType, keyword, text)
            }

            else -> null
        }
    }

    private fun indexOfZero(data: ByteArray, start: Int): Int? {
        for (i in start until data.size) {
            if (data[i] == 0.toByte()) return i
        }
        return null
    }

    private fun inflateBounded(data: ByteArray, offset: Int, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val inflater = Inflater()
        return try {
            inflater.setInput(data, offset, length)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var totalOut = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        error("Corrupted compressed PNG metadata stream.")
                    }
                    break
                }
                totalOut += count
                if (totalOut > MAX_DECOMPRESSED_TEXT_BYTES) {
                    error("Decompressed PNG metadata exceeds ${MAX_DECOMPRESSED_TEXT_BYTES / (1024 * 1024)} MB safety limit.")
                }
                out.write(buf, 0, count)
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /**
     * Pure RFC-4648 Base64 decoder supporting standard and URL-safe alphabets on API 24+ and JVM tests.
     */
    fun decodeBase64Utf8(encoded: String): Result<String> = runCatching {
        val compact = buildString(encoded.length) {
            for (ch in encoded) {
                if (!ch.isWhitespace()) append(ch)
            }
        }
        require(compact.isNotEmpty()) { "Invalid Base64 metadata: empty payload." }
        require(compact.length % 4 != 1) { "Invalid Base64 metadata: malformed length." }

        val out = ByteArrayOutputStream((compact.length * 3) / 4 + 4)
        var buffer = 0
        var bitsCollected = 0
        var paddingStarted = false
        var paddingCount = 0

        for (i in compact.indices) {
            val ch = compact[i]
            if (ch == '=') {
                paddingStarted = true
                paddingCount++
                require(paddingCount <= 2) { "Invalid Base64 metadata: excessive padding." }
                continue
            }
            require(!paddingStarted) { "Invalid Base64 metadata: data after padding." }

            val value = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> error("Invalid Base64 metadata: unexpected character '$ch'.")
            }

            buffer = (buffer shl 6) or value
            bitsCollected += 6
            if (bitsCollected >= 8) {
                bitsCollected -= 8
                out.write((buffer shr bitsCollected) and 0xFF)
            }
        }

        // Reject unpadded leftover bits that can't form a byte if padded improperly
        if (paddingCount > 0) {
            require((compact.length % 4) == 0) { "Invalid Base64 metadata: unaligned padding." }
        }

        val bytes = out.toByteArray()
        require(bytes.isNotEmpty()) { "Invalid Base64 metadata: decoded empty bytes." }
        String(bytes, StandardCharsets.UTF_8)
    }

    fun parseCharacterCardJson(
        rawJson: String,
        sourceChunkType: String = "tEXt",
        sourceKeyword: String = "chara",
        existingNames: Set<String> = emptySet()
    ): Result<ParsedCharacterCard> = runCatching {
        val trimmed = rawJson.trim().trimStart('\uFEFF')
        val rootObj = runCatching {
            CharacterJson.codec.parseToJsonElement(trimmed) as? JsonObject
        }.getOrElse { err ->
            error("Invalid character JSON metadata: ${err.message ?: "syntax error"}")
        } ?: error("Invalid character JSON metadata: root must be a JSON object.")

        val specRaw = (rootObj["spec"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val dataObj = rootObj["data"] as? JsonObject
        val payload = dataObj ?: rootObj

        val detectedSpec = when {
            specRaw.equals("chara_card_v3", ignoreCase = true) || sourceKeyword == "ccv3" ->
                CharacterCardFormatSpec.SILLYTAVERN_V3
            specRaw.equals("chara_card_v2", ignoreCase = true) || dataObj != null -> {
                if (hasHammerAiMarkers(rootObj, payload)) {
                    CharacterCardFormatSpec.HAMMER_AI
                } else {
                    CharacterCardFormatSpec.SILLYTAVERN_V2
                }
            }
            else -> CharacterCardFormatSpec.SILLYTAVERN_V1
        }

        fun JsonObject.str(vararg keys: String): String {
            for (k in keys) {
                val elem = this[k] ?: continue
                when (elem) {
                    is JsonPrimitive -> {
                        val v = elem.contentOrNull
                        if (!v.isNullOrBlank()) return v
                    }
                    is JsonArray -> {
                        val joined = elem.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            .joinToString("\n")
                        if (joined.isNotBlank()) return joined
                    }
                    else -> Unit
                }
            }
            return ""
        }

        val originalName = payload.str("name").ifBlank { rootObj.str("name") }.trim()
        require(originalName.isNotBlank()) {
            "Character card JSON is missing the required 'name' field."
        }

        val description = payload.str("description").ifBlank { rootObj.str("description") }.trim()
        val personality = payload.str("personality").ifBlank { rootObj.str("personality") }.trim()
        val scenario = payload.str("scenario").ifBlank { rootObj.str("scenario") }.trim()
        val firstMessage = payload.str("first_mes").ifBlank { rootObj.str("first_mes") }.trim()
        val mesExampleRaw = payload.str("mes_example").ifBlank { rootObj.str("mes_example") }
        val creatorsNote = payload.str("creator_notes", "creatorcomment")
            .ifBlank { rootObj.str("creator_notes", "creatorcomment") }
            .trim()
        val systemPrompt = payload.str("system_prompt").ifBlank { rootObj.str("system_prompt") }.trim()
        val postHistoryInstructions = payload.str("post_history_instructions")
            .ifBlank { rootObj.str("post_history_instructions") }
            .trim()

        val hasMeaningfulContent = description.isNotBlank() ||
            personality.isNotBlank() ||
            scenario.isNotBlank() ||
            firstMessage.isNotBlank() ||
            systemPrompt.isNotBlank()
        require(hasMeaningfulContent) {
            "Character card '$originalName' has no description, personality, scenario, or greeting."
        }

        val tags = extractStringList(payload["tags"] ?: rootObj["tags"])
        val alternateGreetings = extractStringList(
            payload["alternate_greetings"] ?: rootObj["alternate_greetings"]
        )
        val exampleDialogues = parseMesExample(mesExampleRaw)

        val lorebookElem = payload["character_book"] ?: rootObj["character_book"]
        val lorebook = if (lorebookElem != null) {
            LorebookImporter.parseJsonElement(lorebookElem)
        } else {
            emptyList()
        }

        val explicitIntro = payload.str("introduction").trim()
        val derivedIntro = deriveIntroduction(
            explicitIntro = explicitIntro,
            creatorsNote = creatorsNote,
            description = description,
            personality = personality
        )

        val extensionsObj = (payload["extensions"] as? JsonObject)
            ?: (rootObj["extensions"] as? JsonObject)

        val rating = detectRating(
            payload = payload,
            extensions = extensionsObj,
            tags = tags
        )
        val gender = payload.str("gender")
            .ifBlank { extensionsObj?.str("gender").orEmpty() }
            .ifBlank { "Non-binary" }

        val preservedExtensions = buildPreservedExtensionsJson(
            rootObj = rootObj,
            dataObj = dataObj,
            sourceChunkType = sourceChunkType,
            sourceKeyword = sourceKeyword
        )

        val uniqueDisplayName = resolveUniqueName(originalName, existingNames)
        val duplicateOf = if (!uniqueDisplayName.equals(originalName, ignoreCase = true)) {
            originalName
        } else {
            null
        }

        val draft = RoleplayCharacterDraft(
            id = 0L,
            displayName = uniqueDisplayName.take(RoleplayCharacterDraft.MAX_NAME_CHARS),
            introduction = derivedIntro.take(RoleplayCharacterDraft.MAX_INTRO_CHARS),
            description = description.take(RoleplayCharacterDraft.MAX_DESCRIPTION_CHARS),
            rating = rating,
            tags = tags,
            creatorsNote = creatorsNote.take(RoleplayCharacterDraft.MAX_CREATORS_NOTE_CHARS),
            realName = originalName.take(RoleplayCharacterDraft.MAX_NAME_CHARS),
            gender = gender.take(40),
            personality = personality.take(RoleplayCharacterDraft.MAX_PERSONALITY_STORAGE_CHARS),
            scenario = scenario.take(RoleplayCharacterDraft.MAX_SCENARIO_STORAGE_CHARS),
            exampleDialogues = exampleDialogues,
            firstMessage = firstMessage.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_STORAGE_CHARS),
            alternateFirstMessages = alternateGreetings.map {
                it.take(RoleplayCharacterDraft.MAX_FIRST_MESSAGE_STORAGE_CHARS)
            },
            lorebook = lorebook,
            systemPrompt = systemPrompt.ifBlank { RoleplayCharacterDraft.DEFAULT_ROLEPLAY_SYSTEM_PROMPT },
            postHistoryInstructions = postHistoryInstructions.take(RoleplayCharacterDraft.MAX_POST_HISTORY_CHARS),
            extensionsJson = preservedExtensions
        )

        ParsedCharacterCard(
            draft = draft,
            spec = detectedSpec,
            sourceChunkType = sourceChunkType,
            sourceKeyword = sourceKeyword,
            originalName = originalName,
            duplicateOfName = duplicateOf,
            rawJson = trimmed
        )
    }

    fun resolveUniqueName(desiredName: String, existingNames: Set<String>): String {
        val base = desiredName.trim().ifBlank { "Imported Character" }
        val normalizedExisting = existingNames.map { it.trim().lowercase() }.toSet()
        if (base.lowercase() !in normalizedExisting) return base

        var suffix = 2
        while (true) {
            val candidate = "$base ($suffix)"
            if (candidate.lowercase() !in normalizedExisting) return candidate
            suffix++
        }
    }

    fun parseMesExample(raw: String): List<ExampleDialogueTurn> {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return emptyList()

        // If our Studio hashtag format is present without <START>, delegate cleanly
        if (cleaned.contains("# {{user}}:", ignoreCase = true) && !cleaned.contains("<START>", ignoreCase = true)) {
            val hashtagTurns = RoleplayPromptEngine.parseExampleDialoguesRaw(cleaned)
            if (hashtagTurns.isNotEmpty()) return hashtagTurns
        }

        val blocks = cleaned.split(Regex("(?i)<\\s*START\\s*>"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val userPrefix = Regex("^(?:#\\s*)?(?:\\{\\{\\s*user\\s*\\}\\}|<USER>|You)\\s*:\\s*(.*)$", RegexOption.IGNORE_CASE)
        val charPrefix = Regex("^(?:#\\s*)?(?:\\{\\{\\s*char\\s*\\}\\}|<BOT>|<CHAR>)\\s*:\\s*(.*)$", RegexOption.IGNORE_CASE)

        val turns = mutableListOf<ExampleDialogueTurn>()
        for (block in blocks) {
            var activeRole: String? = null
            val currentUser = StringBuilder()
            val currentChar = StringBuilder()

            fun flushPair() {
                val u = currentUser.toString().trim()
                val c = currentChar.toString().trim()
                if (u.isNotEmpty() || c.isNotEmpty()) {
                    turns.add(ExampleDialogueTurn(user = u, character = c))
                }
                currentUser.clear()
                currentChar.clear()
                activeRole = null
            }

            for (line in block.lines()) {
                val trimmed = line.trim()
                val userMatch = userPrefix.matchEntire(trimmed)
                val charMatch = charPrefix.matchEntire(trimmed)
                when {
                    userMatch != null -> {
                        if (activeRole == "char" && (currentUser.isNotEmpty() || currentChar.isNotEmpty())) {
                            flushPair()
                        } else if (activeRole == "user" && currentUser.isNotEmpty()) {
                            currentUser.append("\n")
                        }
                        currentUser.append(userMatch.groupValues[1].trim())
                        activeRole = "user"
                    }
                    charMatch != null -> {
                        if (activeRole == "char" && currentChar.isNotEmpty()) {
                            currentChar.append("\n")
                        }
                        currentChar.append(charMatch.groupValues[1].trim())
                        activeRole = "char"
                    }
                    activeRole == "user" -> {
                        if (currentUser.isNotEmpty()) currentUser.append("\n")
                        currentUser.append(line)
                    }
                    activeRole == "char" -> {
                        if (currentChar.isNotEmpty()) currentChar.append("\n")
                        currentChar.append(line)
                    }
                    else -> {
                        if (currentChar.isNotEmpty()) currentChar.append("\n")
                        currentChar.append(line)
                        activeRole = "char"
                    }
                }
            }
            flushPair()
        }
        return turns
    }

    private fun hasHammerAiMarkers(rootObj: JsonObject, payload: JsonObject): Boolean {
        val ext = (payload["extensions"] as? JsonObject) ?: (rootObj["extensions"] as? JsonObject)
        if (ext?.containsKey("hammerai") == true || ext?.containsKey("hammerAi") == true) return true
        return payload.containsKey("introduction") || payload.containsKey("rating")
    }

    private fun extractStringList(elem: JsonElement?): List<String> {
        val arr = elem as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            (item as? JsonPrimitive)?.contentOrNull?.trim()
        }.filter { it.isNotBlank() }.distinct()
    }

    private fun deriveIntroduction(
        explicitIntro: String,
        creatorsNote: String,
        description: String,
        personality: String
    ): String {
        val candidate = explicitIntro
            .ifBlank { creatorsNote }
            .ifBlank { description }
            .ifBlank { personality }
            .replace(Regex("\\s+"), " ")
            .trim()
        if (candidate.length <= RoleplayCharacterDraft.MAX_INTRO_CHARS) return candidate
        return candidate.take(RoleplayCharacterDraft.MAX_INTRO_CHARS - 1).trimEnd() + "…"
    }

    private fun detectRating(
        payload: JsonObject,
        extensions: JsonObject?,
        tags: List<String>
    ): CharacterRating {
        val explicit = (payload["rating"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (explicit.equals("Mature", ignoreCase = true) || explicit.equals("NSFW", ignoreCase = true)) {
            return CharacterRating.MATURE
        }
        val nsfwFlag = ((payload["nsfw"] ?: extensions?.get("nsfw")) as? JsonPrimitive)
            ?.contentOrNull
            ?.toBooleanStrictOrNull()
        if (nsfwFlag == true) return CharacterRating.MATURE
        val matureTag = tags.any {
            it.equals("nsfw", ignoreCase = true) ||
                it.equals("mature", ignoreCase = true) ||
                it.equals("18+", ignoreCase = true)
        }
        return if (matureTag) CharacterRating.MATURE else CharacterRating.SAFE
    }

    private fun buildPreservedExtensionsJson(
        rootObj: JsonObject,
        dataObj: JsonObject?,
        sourceChunkType: String,
        sourceKeyword: String
    ): String {
        val merged = buildJsonObject {
            put("importedFromChunk", JsonPrimitive("$sourceChunkType:$sourceKeyword"))
            rootObj["spec"]?.let { put("spec", it) }
            rootObj["spec_version"]?.let { put("spec_version", it) }

            val payload = dataObj ?: rootObj
            payload["creator"]?.let { put("creator", it) }
            payload["character_version"]?.let { put("character_version", it) }
            payload["extensions"]?.let { put("extensions", it) }

            val unknownRoot = rootObj.filterKeys { it !in KNOWN_ROOT_KEYS }
            if (unknownRoot.isNotEmpty()) {
                put("unknownRootFields", JsonObject(unknownRoot))
            }
            if (dataObj != null) {
                val unknownData = dataObj.filterKeys { it !in KNOWN_DATA_KEYS }
                if (unknownData.isNotEmpty()) {
                    put("unknownDataFields", JsonObject(unknownData))
                }
            }
        }
        return CharacterJson.codec.encodeToString(JsonObject.serializer(), merged)
    }
}
