package com.example

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.character.toDraft
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.LocalMindDatabase
import com.example.data.local.RoleplayCharacterEntity
import com.example.huggingface.ModelDownloadManager
import com.example.huggingface.ModelDownloadWorker
import com.example.ui.WorkstationViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HistoryManagementTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun createInMemoryDb(context: Context): LocalMindDatabase {
        return Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @Test
    fun `migration 5 to 6 adds isHidden columns idempotently`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val callback = object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE `conversations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `modelRepoId` TEXT NOT NULL,
                        `systemPrompt` TEXT NOT NULL,
                        `characterId` INTEGER DEFAULT NULL,
                        `userPersonaName` TEXT NOT NULL DEFAULT 'User',
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE `chat_messages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `conversationId` INTEGER NOT NULL,
                        `role` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `tokenCount` INTEGER NOT NULL,
                        `inferenceMs` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "INSERT INTO `conversations` (`title`, `modelRepoId`, `systemPrompt`, `createdAtMs`, `updatedAtMs`) VALUES ('Legacy', 'repo', 'sys', 1, 1)"
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(callback)
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            LocalMindDatabase.MIGRATION_5_6.migrate(db)
            LocalMindDatabase.MIGRATION_5_6.migrate(db)

            db.query("SELECT isHidden FROM conversations WHERE title = 'Legacy'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
            db.query("PRAGMA table_info(`chat_messages`)").use { c ->
                val cols = buildList {
                    val idx = c.getColumnIndex("name")
                    while (c.moveToNext()) add(c.getString(idx))
                }
                assertTrue(cols.contains("isHidden"))
            }
        }
    }

    @Test
    fun `hide history removes messages and thread from UI queries while feeding hidden character memory to model`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            val convDao = db.conversationDao()
            val charId = db.characterDao().upsert(
                RoleplayCharacterEntity(
                    displayName = "Aria",
                    introduction = "Archive keeper",
                    realName = "Aria",
                    personality = "Observant",
                    scenario = "Ancient library",
                    firstMessage = "Welcome back.",
                    systemPrompt = "You are {{char}}."
                )
            )
            val characterDraft = db.characterDao().getById(charId)!!.toDraft()

            val conv1 = convDao.insert(
                ConversationEntity(
                    title = "Aria Session 1",
                    modelRepoId = "test/model",
                    systemPrompt = "You are Aria.",
                    characterId = charId
                )
            )
            convDao.insertMessage(ChatMessageEntity(conversationId = conv1, role = "user", content = "My secret passcode is Obsidian.", createdAtMs = 100L))
            convDao.insertMessage(ChatMessageEntity(conversationId = conv1, role = "assistant", content = "I have memorized Obsidian.", createdAtMs = 200L))

            // Hide messages inside conv1
            convDao.hideMessagesInConversation(conv1)

            // Visible UI message list is empty
            assertEquals(0, convDao.observeVisibleMessages(conv1).first().size)
            assertEquals(2, convDao.observeHiddenMessageCount(conv1).first())
            // Model replay inside conv1 still receives all hidden messages
            val conv1All = convDao.getMessagesOnce(conv1)
            assertEquals(2, conv1All.size)

            val sameThreadPrompt = WorkstationViewModel.buildModelPromptWithHistory(
                userText = "What was the passcode?",
                characterDraft = characterDraft,
                userName = "User",
                priorMessages = conv1All,
                hiddenCharacterMessages = emptyList(),
                needsHistoryReplay = true
            )
            assertTrue(sameThreadPrompt.contains("Obsidian"))

            // Hide the whole thread and start a fresh thread for Aria
            convDao.hideConversation(conv1, System.currentTimeMillis())
            assertEquals(0, convDao.observeVisible().first().size)
            assertEquals(1, convDao.observeTotalHiddenThreadCount().first())

            val conv2 = convDao.insert(
                ConversationEntity(
                    title = "Aria Session 2",
                    modelRepoId = "test/model",
                    systemPrompt = "You are Aria.",
                    characterId = charId
                )
            )
            val hiddenCharMemory = convDao.getHiddenCharacterMessages(charId).filter { it.conversationId != conv2 }
            assertEquals(2, hiddenCharMemory.size)

            val freshThreadPrompt = WorkstationViewModel.buildModelPromptWithHistory(
                userText = "Do you still remember our earlier secret?",
                characterDraft = characterDraft,
                userName = "User",
                priorMessages = listOf(ChatMessageEntity(conversationId = conv2, role = "assistant", content = "Welcome back.")),
                hiddenCharacterMessages = hiddenCharMemory,
                needsHistoryReplay = false
            )
            assertTrue(freshThreadPrompt.contains("Past Character Memory (hidden from UI)"))
            assertTrue(freshThreadPrompt.contains("My secret passcode is Obsidian."))
            assertTrue(freshThreadPrompt.contains("I have memorized Obsidian."))
        } finally {
            db.close()
        }
    }

    @Test
    fun `clear all chats respects hidden preservation and delete hidden history removes hidden records`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            val convDao = db.conversationDao()
            val charId = db.characterDao().upsert(
                RoleplayCharacterEntity(
                    displayName = "Nova",
                    introduction = "Navigator",
                    realName = "Nova",
                    personality = "Calm",
                    scenario = "Bridge",
                    firstMessage = "Ready.",
                    systemPrompt = "You are Nova."
                )
            )
            val cHidden = convDao.insert(
                ConversationEntity(title = "Nova Secret", modelRepoId = "m", systemPrompt = "s", characterId = charId)
            )
            convDao.insertMessage(ChatMessageEntity(conversationId = cHidden, role = "user", content = "Hidden clue", isHidden = true, createdAtMs = 1L))
            convDao.insertMessage(ChatMessageEntity(conversationId = cHidden, role = "user", content = "Visible chat", isHidden = false, createdAtMs = 2L))

            val cPlain = convDao.insert(
                ConversationEntity(title = "Plain Chat", modelRepoId = "m", systemPrompt = "s")
            )
            convDao.insertMessage(ChatMessageEntity(conversationId = cPlain, role = "user", content = "Hello", isHidden = false, createdAtMs = 3L))

            // 1. Clear all visible chats & threads WITHOUT deleting hidden history
            convDao.deleteAllVisibleMessages()
            convDao.markConversationsWithHiddenMessagesAsHidden(10L)
            convDao.deleteAllVisibleConversations()

            assertEquals(0, convDao.observeVisible().first().size)
            assertEquals(1, convDao.observeTotalHiddenThreadCount().first())
            assertEquals(1, convDao.observeTotalHiddenMessageCount().first())
            assertEquals(1, convDao.getHiddenCharacterMessages(charId).size)

            // 2. Delete hidden history in Clear History
            convDao.deleteAllHiddenMessages()
            convDao.deleteAllHiddenConversations()

            assertEquals(0, convDao.observeTotalHiddenThreadCount().first())
            assertEquals(0, convDao.observeTotalHiddenMessageCount().first())
            assertEquals(0, convDao.getHiddenCharacterMessages(charId).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `delete and clear download history removes history rows and partial files without deleting installed model`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as LocalMindApplication
        val db = createInMemoryDb(context)
        val manager = ModelDownloadManager(
            context = context,
            database = db,
            hardwareDetector = app.hardwareDetector,
            compatibilityManager = app.compatibilityManager,
            hfApi = app.hfApiClient,
            filter = app.hfFilter,
            crypto = app.cryptoManager
        )
        try {
            val completedFile = File(context.cacheDir, "installed_test.gguf").apply { writeText("GGUF_DUMMY") }
            val failedPartFile = File(context.cacheDir, "failed_test.gguf.part").apply { writeText("PARTIAL") }
            val pausedPartFile = File(context.cacheDir, "paused_test.gguf.part").apply { writeText("PARTIAL2") }

            db.downloadedModelDao().upsert(
                DownloadedModelEntity(
                    repoId = "org/completed",
                    displayName = "Completed Model",
                    architecture = "Qwen",
                    parameterBillions = 1.5,
                    quantization = "Q4_K_M",
                    fileName = completedFile.name,
                    localPath = completedFile.absolutePath,
                    fileSizeBytes = completedFile.length(),
                    sha256Expected = null,
                    sha256Verified = false,
                    license = "Apache-2.0",
                    contextLength = 2048,
                    supportsGpu = false,
                    downloadedAtMs = 1L
                )
            )

            val completedHist = DownloadHistoryEntity(
                id = "org/completed::installed_test.gguf",
                repoId = "org/completed",
                fileName = completedFile.name,
                downloadUrl = "https://example.com/a",
                localPath = completedFile.absolutePath,
                totalBytes = 100L,
                downloadedBytes = 100L,
                status = ModelDownloadWorker.STATUS_COMPLETED
            )
            val failedHist = DownloadHistoryEntity(
                id = "org/failed::failed_test.gguf",
                repoId = "org/failed",
                fileName = "failed_test.gguf",
                downloadUrl = "https://example.com/b",
                localPath = failedPartFile.absolutePath.removeSuffix(".part"),
                totalBytes = 100L,
                downloadedBytes = 10L,
                status = ModelDownloadWorker.STATUS_FAILED
            )
            val pausedHist = DownloadHistoryEntity(
                id = "org/paused::paused_test.gguf",
                repoId = "org/paused",
                fileName = "paused_test.gguf",
                downloadUrl = "https://example.com/c",
                localPath = pausedPartFile.absolutePath.removeSuffix(".part"),
                totalBytes = 100L,
                downloadedBytes = 50L,
                status = ModelDownloadWorker.STATUS_PAUSED
            )
            val activeHist = DownloadHistoryEntity(
                id = "org/active::active.gguf",
                repoId = "org/active",
                fileName = "active.gguf",
                downloadUrl = "https://example.com/d",
                localPath = File(context.cacheDir, "active.gguf").absolutePath,
                totalBytes = 100L,
                downloadedBytes = 20L,
                status = ModelDownloadWorker.STATUS_DOWNLOADING
            )

            val histDao = db.downloadHistoryDao()
            histDao.upsert(completedHist)
            histDao.upsert(failedHist)
            histDao.upsert(pausedHist)
            histDao.upsert(activeHist)

            // Single entry delete cleans .part file and row
            manager.deleteDownloadHistoryEntry(failedHist)
            assertFalse(failedPartFile.exists())
            assertEquals(3, histDao.observeAll().first().size)

            // Clear download history removes completed & paused history + paused .part, preserves active & installed model
            val removed = manager.clearDownloadHistory()
            assertEquals(2, removed)
            assertFalse(pausedPartFile.exists())
            assertTrue(completedFile.exists())
            assertEquals(1, db.downloadedModelDao().getAllOnce().size)
            val remaining = histDao.observeAll().first()
            assertEquals(1, remaining.size)
            assertEquals(activeHist.id, remaining.first().id)
        } finally {
            File(context.cacheDir, "installed_test.gguf").delete()
            File(context.cacheDir, "failed_test.gguf.part").delete()
            File(context.cacheDir, "paused_test.gguf.part").delete()
            db.close()
        }
    }

    @Test
    fun `chat history dialog exposes hide history, clear all threads, and delete hidden history controls`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_chat").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_chat_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("chat_history_menu_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Chat History & Memory").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_hide_chat_messages").assertExists()
        composeRule.onNodeWithTag("btn_hide_chat_thread").assertExists()
        composeRule.onNodeWithTag("checkbox_delete_hidden_history").assertExists()
        composeRule.onNodeWithTag("btn_clear_current_chat").assertExists()
        composeRule.onNodeWithTag("btn_clear_all_chats").assertExists()

        // Confirm Clear All flow
        composeRule.onNodeWithTag("btn_clear_all_chats")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_confirm_clear_all_chats")
            .performScrollTo()
            .assertExists()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("btn_confirm_clear_all_chats").fetchSemanticsNodes().size)
    }

    @Test
    fun `models screen renders download history delete and clear buttons and dispatches callbacks`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = LocalMindDatabase.getInstance(context)
        val testHist = DownloadHistoryEntity(
            id = "test/org::tiny.gguf",
            repoId = "test/org",
            fileName = "tiny.gguf",
            downloadUrl = "https://example.com/tiny.gguf",
            localPath = File(context.cacheDir, "tiny.gguf").absolutePath,
            totalBytes = 1024L,
            downloadedBytes = 1024L,
            status = ModelDownloadWorker.STATUS_COMPLETED
        )
        db.downloadHistoryDao().upsert(testHist)
        try {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nav_models").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("clear_download_history_btn").assertExists()
            composeRule.onNodeWithTag("delete_download_history_${testHist.id}")
                .performScrollTo()
                .assertExists()
                .performClick()
            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule.onAllNodesWithTag("delete_download_history_${testHist.id}")
                    .fetchSemanticsNodes().isEmpty()
            }
        } finally {
            db.downloadHistoryDao().deleteById(testHist.id)
        }
    }
}
