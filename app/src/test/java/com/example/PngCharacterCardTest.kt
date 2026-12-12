package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.character.CharacterCardFormatSpec
import com.example.character.CharacterRating
import com.example.character.PngCharacterCardImporter
import com.example.character.PngCharacterCardParser
import com.example.character.RoleplayPromptEngine
import com.example.character.toDraft
import com.example.data.local.LocalMindDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PngCharacterCardTest {

    private fun buildPngChunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        return ByteBuffer.allocate(4 + 4 + data.size + 4)
            .putInt(data.size)
            .put(typeBytes)
            .put(data)
            .putInt(crc.value.toInt())
            .array()
    }

    private fun deflateBytes(raw: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(raw)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun buildMinimalPng(extraChunks: List<Pair<String, ByteArray>> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        // 1x1 RGBA IHDR (13 bytes)
        val ihdr = ByteBuffer.allocate(13)
            .putInt(1)
            .putInt(1)
            .put(8) // bit depth
            .put(6) // RGBA
            .put(0) // compression
            .put(0) // filter
            .put(0) // interlace
            .array()
        out.write(buildPngChunk("IHDR", ihdr))

        // Minimal 1x1 transparent PNG IDAT
        val idat = deflateBytes(byteArrayOf(0, 0, 0, 0, 0))
        out.write(buildPngChunk("IDAT", idat))

        for ((type, payload) in extraChunks) {
            out.write(buildPngChunk(type, payload))
        }

        out.write(buildPngChunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun makeTextChunk(keyword: String, value: String): Pair<String, ByteArray> {
        val payload = keyword.toByteArray(StandardCharsets.ISO_8859_1) +
            byteArrayOf(0) +
            value.toByteArray(StandardCharsets.ISO_8859_1)
        return "tEXt" to payload
    }

    private fun makeZtxtChunk(keyword: String, value: String): Pair<String, ByteArray> {
        val compressed = deflateBytes(value.toByteArray(StandardCharsets.UTF_8))
        val payload = keyword.toByteArray(StandardCharsets.ISO_8859_1) +
            byteArrayOf(0, 0) +
            compressed
        return "zTXt" to payload
    }

    private fun makeItxtChunk(keyword: String, value: String, compressed: Boolean): Pair<String, ByteArray> {
        val rawBytes = value.toByteArray(StandardCharsets.UTF_8)
        val textBytes = if (compressed) deflateBytes(rawBytes) else rawBytes
        val payload = keyword.toByteArray(StandardCharsets.ISO_8859_1) +
            byteArrayOf(0, if (compressed) 1 else 0, 0, 0, 0) +
            textBytes
        return "iTXt" to payload
    }

    private fun encodeB64(json: String): String =
        Base64.getEncoder().encodeToString(json.toByteArray(StandardCharsets.UTF_8))

    @Test
    fun `parses valid SillyTavern V2 PNG tEXt chara card with all fields and unknown metadata`() {
        val v2Json = """
            {
              "spec": "chara_card_v2",
              "spec_version": "2.0",
              "custom_root_flag": "keep_me",
              "data": {
                "name": "CeeCee",
                "description": "CeeCee is a sunlit rooftop botanist who restores heirloom orchids.",
                "personality": "Warm, observant, witty, quietly protective of {{user}}.",
                "scenario": "Afternoon rain taps against the glass conservatory roof.",
                "first_mes": "*wipes mist from a glass terrarium* \"You're early today, {{user}}.\"",
                "mes_example": "<START>\n{{user}}: Need help repotting?\n{{char}}: *hands over terracotta pot* Only if you don't drop it.",
                "creator_notes": "Best played in relaxed slice-of-life tone.",
                "system_prompt": "Stay grounded as {{char}} inside the greenhouse.",
                "post_history_instructions": "Always include subtle sensory botanical details.",
                "alternate_greetings": ["*looks up from pruning shears* \"Oh! Didn't hear the latch.\""],
                "tags": ["Botanist", "Slice of Life", "Cozy"],
                "creator": "Roy",
                "character_version": "1.2",
                "character_book": {
                  "entries": [
                    {"keys": ["Moon Orchid"], "content": "Blooms only after twilight mist.", "enabled": true},
                    {"keys": ["Ignored"], "content": "Disabled entry", "enabled": false}
                  ]
                },
                "extensions": {
                  "talkativeness": 0.65,
                  "hammerai": {"featured": true}
                },
                "custom_data_field": 42
              }
            }
        """.trimIndent()

        val png = buildMinimalPng(listOf(makeTextChunk("chara", encodeB64(v2Json))))
        val parsed = PngCharacterCardParser.parseFromBytes(png).getOrThrow()

        assertEquals("CeeCee", parsed.draft.displayName)
        assertEquals("CeeCee", parsed.draft.realName)
        assertNull(parsed.duplicateOfName)
        assertTrue(parsed.draft.description.contains("sunlit rooftop botanist"))
        assertTrue(parsed.draft.personality.contains("Warm, observant"))
        assertTrue(parsed.draft.scenario.contains("conservatory roof"))
        assertTrue(parsed.draft.firstMessage.contains("terrarium"))
        assertEquals(1, parsed.draft.exampleDialogues.size)
        assertEquals("Need help repotting?", parsed.draft.exampleDialogues[0].user)
        assertEquals("Best played in relaxed slice-of-life tone.", parsed.draft.creatorsNote)
        assertEquals("Stay grounded as {{char}} inside the greenhouse.", parsed.draft.systemPrompt)
        assertEquals("Always include subtle sensory botanical details.", parsed.draft.postHistoryInstructions)
        assertEquals(1, parsed.draft.alternateFirstMessages.size)
        assertEquals(listOf("Botanist", "Slice of Life", "Cozy"), parsed.draft.tags)
        assertEquals(1, parsed.draft.lorebook.size)
        assertEquals("Moon Orchid", parsed.draft.lorebook[0].key)
        assertTrue(parsed.draft.extensionsJson.contains("custom_root_flag"))
        assertTrue(parsed.draft.extensionsJson.contains("custom_data_field"))
        assertEquals(CharacterCardFormatSpec.HAMMER_AI, parsed.spec)
    }

    @Test
    fun `parses SillyTavern V3 iTXt ccv3 card and prefers ccv3 over legacy chara`() {
        val oldV2 = encodeB64("""{"spec":"chara_card_v2","data":{"name":"OldName","description":"Old desc","first_mes":"Hi"}}""")
        val newV3 = encodeB64("""{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"Nova V3","description":"Upgraded orbital navigator.","personality":"Sharp and upbeat","scenario":"Bridge deck","first_mes":"Starboard sensors are clear, {{user}}."}}""")

        val png = buildMinimalPng(
            listOf(
                makeTextChunk("chara", oldV2),
                makeItxtChunk("ccv3", newV3, compressed = true)
            )
        )
        val parsed = PngCharacterCardParser.parseFromBytes(png).getOrThrow()
        assertEquals(CharacterCardFormatSpec.SILLYTAVERN_V3, parsed.spec)
        assertEquals("iTXt", parsed.sourceChunkType)
        assertEquals("ccv3", parsed.sourceKeyword)
        assertEquals("Nova V3", parsed.draft.displayName)
        assertTrue(parsed.draft.description.contains("orbital navigator"))
    }

    @Test
    fun `parses zTXt compressed chara chunk and V1 root-level format`() {
        val v1Json = """
            {
              "name": "Lyra V1",
              "description": "Ancient clockwork cartographer.",
              "personality": "Curious and methodical.",
              "scenario": "Mapping brass continents.",
              "first_mes": "Hold the lantern steady, {{user}}."
            }
        """.trimIndent()
        val png = buildMinimalPng(listOf(makeZtxtChunk("chara", encodeB64(v1Json))))
        val parsed = PngCharacterCardParser.parseFromBytes(png).getOrThrow()

        assertEquals(CharacterCardFormatSpec.SILLYTAVERN_V1, parsed.spec)
        assertEquals("zTXt", parsed.sourceChunkType)
        assertEquals("Lyra V1", parsed.draft.displayName)
    }

    @Test
    fun `rejects PNG without metadata, invalid Base64, invalid JSON, and corrupted PNGs`() {
        // 1. PNG without metadata
        val plainPng = buildMinimalPng()
        val noMeta = PngCharacterCardParser.parseFromBytes(plainPng)
        assertTrue(noMeta.isFailure)
        assertTrue(noMeta.exceptionOrNull()?.message?.contains("No SillyTavern", ignoreCase = true) == true)

        // 2. Invalid Base64
        val badB64Png = buildMinimalPng(listOf(makeTextChunk("chara", "%%%NOT_VALID_BASE64%%%")))
        val badB64Res = PngCharacterCardParser.parseFromBytes(badB64Png)
        assertTrue(badB64Res.isFailure)
        assertTrue(badB64Res.exceptionOrNull()?.message?.contains("Base64", ignoreCase = true) == true)

        // 3. Invalid JSON
        val badJsonPng = buildMinimalPng(listOf(makeTextChunk("chara", encodeB64("{not valid json"))))
        val badJsonRes = PngCharacterCardParser.parseFromBytes(badJsonPng)
        assertTrue(badJsonRes.isFailure)
        assertTrue(badJsonRes.exceptionOrNull()?.message?.contains("JSON", ignoreCase = true) == true)

        // 4. Corrupted signature
        val notPng = "JPEG_NOT_A_PNG".toByteArray()
        assertTrue(PngCharacterCardParser.parseFromBytes(notPng).isFailure)

        // 5. Corrupted CRC32 inside valid PNG bytes
        val validPng = buildMinimalPng(
            listOf(makeTextChunk("chara", encodeB64("""{"name":"Test","description":"Ok","first_mes":"Hi"}""")))
        )
        val crcCorrupted = validPng.copyOf()
        crcCorrupted[crcCorrupted.size - 15] = (crcCorrupted[crcCorrupted.size - 15].toInt() xor 0xFF).toByte()
        val crcRes = PngCharacterCardParser.parseFromBytes(crcCorrupted)
        assertTrue(crcRes.isFailure)
        assertTrue(crcRes.exceptionOrNull()?.message?.contains("CRC32", ignoreCase = true) == true)

        // 6. Truncated PNG missing IEND
        val truncated = validPng.copyOf(validPng.size - 10)
        assertTrue(PngCharacterCardParser.parseFromBytes(truncated).isFailure)
    }

    @Test
    fun `handles large character descriptions, unicode, and duplicate names safely`() {
        val longDesc = "Line of detailed lore & backstory. ".repeat(450) // ~15,750 chars
        val unicodeName = "桜・CeeCee ✨"
        val json = """
            {
              "spec": "chara_card_v2",
              "data": {
                "name": "$unicodeName",
                "description": "$longDesc Café naïve — 日本語テスト 🌸",
                "personality": "Calm and expressive 🌟",
                "scenario": "Rainy Kyoto courtyard.",
                "first_mes": "ようこそ、{{user}}。"
              }
            }
        """.trimIndent()

        val png = buildMinimalPng(listOf(makeItxtChunk("chara", encodeB64(json), compressed = false)))
        val parsed = PngCharacterCardParser.parseFromBytes(
            pngBytes = png,
            existingNames = setOf(unicodeName, "$unicodeName (2)")
        ).getOrThrow()

        assertEquals("$unicodeName (3)", parsed.draft.displayName)
        assertEquals(unicodeName, parsed.draft.realName)
        assertEquals(unicodeName, parsed.duplicateOfName)
        assertTrue(parsed.draft.description.length > 15_000)
        assertTrue(parsed.draft.description.contains("日本語テスト 🌸"))
        assertEquals("ようこそ、{{user}}。", parsed.draft.firstMessage)
    }

    @Test
    fun `importer preserves exact original PNG bytes offline, saves to Room, and injects fields into prompt`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val importer = PngCharacterCardImporter(context, db.characterDao())
            val cardJson = """
                {
                  "spec": "chara_card_v2",
                  "spec_version": "2.0",
                  "data": {
                    "name": "CeeCee",
                    "description": "Former glider pilot running a cliffside repair hangar.",
                    "personality": "Fearless, playful, always smells like cedar wood.",
                    "scenario": "{{user}} lands a damaged scout craft on {{char}}'s cliff strip.",
                    "first_mes": "*drops welding goggles* \"Nice landing, {{user}}. Almost missed the cliff!\"",
                    "system_prompt": "Roleplay strictly as {{char}}.",
                    "post_history_instructions": "Keep dialogue punchy and evocative.",
                    "tags": ["Aviation", "Adventure"],
                    "character_book": {
                      "entries": [
                        {"keys": ["Zephyr Hangar"], "content": "Carved into limestone cliffs above the sea.", "enabled": true}
                      ]
                    }
                  }
                }
            """.trimIndent()
            val originalPngBytes = buildMinimalPng(listOf(makeTextChunk("chara", encodeB64(cardJson))))

            val tempInputDir = Files.createTempDirectory("png_import_test").toFile()
            try {
                val srcPng = File(tempInputDir, "CeeCee.st.png")
                srcPng.writeBytes(originalPngBytes)

                // First import
                val staged1 = importer.stageAndParsePngCard(Uri.fromFile(srcPng)).getOrThrow()
                val saved1 = importer.confirmAndSaveImport(staged1).getOrThrow()
                assertEquals("CeeCee", saved1.displayName)
                assertNotNull(saved1.avatarPath)

                // Verify saved avatar PNG file was NEVER recompressed by Bitmap.compress() and preserves metadata identically
                val avatarFile = File(saved1.avatarPath!!)
                val savedBytes = avatarFile.readBytes()
                assertArrayEquals(originalPngBytes, savedBytes)
                assertTrue(PngCharacterCardParser.parseFromFile(avatarFile).isSuccess)

                // Second import of same card must NOT overwrite first; gets unique name "CeeCee (2)"
                val staged2 = importer.stageAndParsePngCard(Uri.fromFile(srcPng)).getOrThrow()
                assertEquals("CeeCee (2)", staged2.parsedCard.draft.displayName)
                val saved2 = importer.confirmAndSaveImport(staged2).getOrThrow()
                assertEquals("CeeCee (2)", saved2.displayName)

                val allStored = db.characterDao().getAllOnce()
                assertEquals(2, allStored.size)

                // Verify Room -> Draft -> PromptEngine delivers description, personality, scenario, system_prompt, post_history, lore
                val restoredDraft = saved1.toDraft()
                val compiledPrompt = RoleplayPromptEngine.buildEffectiveSystemPrompt(
                    character = restoredDraft,
                    userName = "Alex",
                    recentMessagesAndPrompt = listOf("Tell me about Zephyr Hangar.")
                )
                assertTrue(compiledPrompt.contains("Roleplay strictly as CeeCee."))
                assertTrue(compiledPrompt.contains("cliffside repair hangar"))
                assertTrue(compiledPrompt.contains("Fearless, playful"))
                assertTrue(compiledPrompt.contains("Alex lands a damaged scout craft on CeeCee's cliff strip."))
                assertTrue(compiledPrompt.contains("Carved into limestone cliffs"))
                assertTrue(compiledPrompt.contains("Keep dialogue punchy and evocative."))
            } finally {
                tempInputDir.deleteRecursively()
            }
        } finally {
            db.close()
        }
    }
}
