package com.example

import com.example.character.CharacterRating
import com.example.character.ExampleDialogueTurn
import com.example.character.LorebookEntry
import com.example.character.LorebookImporter
import com.example.character.RoleplayCharacterDraft
import com.example.character.RoleplayPromptEngine
import com.example.character.toDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterEngineTest {

    @Test
    fun `replaceMacros substitutes char and user case-insensitively`() {
        val raw = "Hello {{user}}, I am {{ char }}. Watch {{CHAR}} greet {{ USER }}."
        val resolved = RoleplayPromptEngine.replaceMacros(raw, charName = "Lyra Vance", userName = "Alex")
        assertEquals("Hello Alex, I am Lyra Vance. Watch Lyra Vance greet Alex.", resolved)
    }

    @Test
    fun `example dialogues roundtrip preserves hashtag raw syntax`() {
        val turns = listOf(
            ExampleDialogueTurn(user = "Where is the key?", character = "*taps desk* Right under the astrolabe, {{user}}."),
            ExampleDialogueTurn(user = "Lead the way.", character = "*opens the lantern* Stay close, {{char}} knows these tunnels.")
        )
        val raw = RoleplayPromptEngine.formatExampleDialoguesRaw(turns)
        assertTrue(raw.contains("# {{user}}: Where is the key?"))
        assertTrue(raw.contains("# {{char}}: *taps desk* Right under the astrolabe, {{user}}."))

        val parsed = RoleplayPromptEngine.parseExampleDialoguesRaw(raw)
        assertEquals(2, parsed.size)
        assertEquals(turns[0].user, parsed[0].user)
        assertEquals(turns[0].character, parsed[0].character)
        assertEquals(turns[1].user, parsed[1].user)
        assertEquals(turns[1].character, parsed[1].character)
    }

    @Test
    fun `lorebook matching is case-insensitive and builds effective system prompt`() {
        val draft = RoleplayCharacterDraft(
            displayName = "Kael",
            realName = "Kael Thorn",
            introduction = "Archivist of the Brass Vault.",
            rating = CharacterRating.SAFE,
            personality = "{{char}} speaks quietly and remembers every ledger.",
            scenario = "{{user}} visits {{char}} inside the subterranean archive.",
            exampleDialogues = listOf(
                ExampleDialogueTurn("Show me the vault.", "*adjusts brass spectacles* Follow me, {{user}}.")
            ),
            firstMessage = "Welcome to the Brass Vault, {{user}}.",
            lorebook = listOf(
                LorebookEntry(key = "Chronos, timepiece", value = "The Chronos Relic rewinds 60 seconds when wound by {{char}}."),
                LorebookEntry(key = "skyship, airship", value = "Docked on Spire Four.")
            )
        )

        val compiledWithChronos = RoleplayPromptEngine.buildEffectiveSystemPrompt(
            character = draft,
            userName = "Maya",
            recentMessagesAndPrompt = listOf("Tell me about the chronos device.")
        )
        assertTrue(compiledWithChronos.contains("You are Kael Thorn"))
        assertTrue(compiledWithChronos.contains("Kael Thorn speaks quietly"))
        assertTrue(compiledWithChronos.contains("Maya visits Kael Thorn"))
        assertTrue(compiledWithChronos.contains("Chronos Relic"))
        assertFalse(compiledWithChronos.contains("Spire Four"))
    }

    @Test
    fun `sillytavern lorebook json importer parses V2 object and skips disabled entries`() {
        val sillyTavernV2 = """
            {
              "entries": {
                "0": {
                  "key": ["Aethelgard", "Citadel"],
                  "content": "Floating silver fortress above the storm cloud layer.",
                  "disable": false
                },
                "1": {
                  "key": ["DisabledKey"],
                  "content": "Should not import.",
                  "disable": true
                },
                "2": {
                  "keys": ["Obsidian Gate"],
                  "value": "Sealed since the Third Eclipse.",
                  "enabled": true
                }
              }
            }
        """.trimIndent()

        val result = LorebookImporter.parseSillyTavernJson(sillyTavernV2)
        assertTrue(result.isSuccess)
        val entries = result.getOrThrow()
        assertEquals(2, entries.size)
        assertEquals("Aethelgard, Citadel", entries[0].key)
        assertEquals("Obsidian Gate", entries[1].key)
    }

    @Test
    fun `draft entity roundtrip preserves character fields and lists`() {
        val draft = RoleplayCharacterDraft(
            id = 42L,
            displayName = "Nyx",
            realName = "Nyx Halcyon",
            introduction = "Orbital traffic controller on Station Nine.",
            rating = CharacterRating.MATURE,
            tags = listOf("Sci-Fi", "Noir"),
            creatorsNote = "Keep replies crisp.",
            gender = "Female",
            personality = "{{char}} stays calm under solar flare alerts.",
            scenario = "Midnight shift in Docking Bay 4.",
            exampleDialogues = listOf(ExampleDialogueTurn("Status?", "*checks radar* Clear skies, {{user}}.")),
            firstMessage = "Bay 4 is open, {{user}}.",
            alternateFirstMessages = listOf("Docking clamps locked, {{user}}."),
            lorebook = listOf(LorebookEntry("Station Nine", "Orbits Ganymede."))
        )
        val restored = draft.toEntity().toDraft()
        assertEquals(42L, restored.id)
        assertEquals("Nyx", restored.displayName)
        assertEquals(CharacterRating.MATURE, restored.rating)
        assertEquals(listOf("Sci-Fi", "Noir"), restored.tags)
        assertEquals(1, restored.exampleDialogues.size)
        assertEquals(1, restored.alternateFirstMessages.size)
        assertEquals(1, restored.lorebook.size)
    }
}
