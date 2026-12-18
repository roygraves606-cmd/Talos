package com.example.speech.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.UUID

/**
 * Ordered utterance item stored inside [SpeechQueue].
 */
data class SpeechQueueItem(
    val utteranceId: String = UUID.randomUUID().toString(),
    val text: String,
    val chunks: List<String> = SentenceChunker.chunk(text),
    val sourceTag: String = SOURCE_GENERAL,
    val messageId: Long? = null,
    val voiceId: String? = null,
    val languageTag: String? = null,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val styleHint: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val SOURCE_GENERAL = "general"
        const val SOURCE_CHAT = "chat"
        const val SOURCE_VOICE_CHAT = "voice_chat"
        const val SOURCE_PREVIEW = "preview"
    }
}

/**
 * Immutable snapshot of [SpeechQueue] state for UI badges and lifecycle checks.
 */
data class SpeechQueueSnapshot(
    val activeItem: SpeechQueueItem? = null,
    val activeChunkIndex: Int = 0,
    val pendingCount: Int = 0,
    val pendingMessageIds: Set<Long> = emptySet()
)

/**
 * Thread-safe ordered speech queue supporting:
 * - FIFO appending
 * - Preemption/replacement when the user switches messages or starts a new voice turn
 * - Cancellation by messageId or sourceTag
 */
class SpeechQueue {
    private val lock = Any()
    private val queue = ArrayDeque<SpeechQueueItem>()
    private var activeItem: SpeechQueueItem? = null
    private var activeChunkIndex: Int = 0

    private val _snapshot = MutableStateFlow(SpeechQueueSnapshot())
    val snapshot: StateFlow<SpeechQueueSnapshot> = _snapshot.asStateFlow()

    fun enqueue(item: SpeechQueueItem) {
        if (item.chunks.isEmpty()) return
        synchronized(lock) {
            queue.addLast(item)
            publishLocked()
        }
    }

    /**
     * Clears pending items (and marks replacement) so the new item plays next.
     * Caller is responsible for stopping any currently active synthesis/audio job.
     */
    fun replaceAll(item: SpeechQueueItem) {
        synchronized(lock) {
            queue.clear()
            activeItem = null
            activeChunkIndex = 0
            if (item.chunks.isNotEmpty()) {
                queue.addLast(item)
            }
            publishLocked()
        }
    }

    fun pollNext(): SpeechQueueItem? {
        synchronized(lock) {
            val next = queue.pollFirst()
            activeItem = next
            activeChunkIndex = 0
            publishLocked()
            return next
        }
    }

    fun updateActiveChunk(utteranceId: String, chunkIndex: Int) {
        synchronized(lock) {
            if (activeItem?.utteranceId == utteranceId) {
                activeChunkIndex = chunkIndex
                publishLocked()
            }
        }
    }

    fun markActiveComplete(utteranceId: String) {
        synchronized(lock) {
            if (activeItem?.utteranceId == utteranceId) {
                activeItem = null
                activeChunkIndex = 0
                publishLocked()
            }
        }
    }

    /**
     * Removes pending items matching [sourceTag]. Returns true if the active item also matched
     * so [TTSManager] can interrupt it immediately.
     */
    fun cancelBySource(sourceTag: String): Boolean {
        synchronized(lock) {
            val iterator = queue.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().sourceTag == sourceTag) {
                    iterator.remove()
                }
            }
            val activeMatched = activeItem?.sourceTag == sourceTag
            if (activeMatched) {
                activeItem = null
                activeChunkIndex = 0
            }
            publishLocked()
            return activeMatched
        }
    }

    /**
     * Removes pending items matching [messageId]. Returns true if the active item also matched.
     */
    fun cancelByMessageId(messageId: Long): Boolean {
        synchronized(lock) {
            val iterator = queue.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().messageId == messageId) {
                    iterator.remove()
                }
            }
            val activeMatched = activeItem?.messageId == messageId
            if (activeMatched) {
                activeItem = null
                activeChunkIndex = 0
            }
            publishLocked()
            return activeMatched
        }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
            activeItem = null
            activeChunkIndex = 0
            publishLocked()
        }
    }

    fun size(): Int = synchronized(lock) { queue.size }

    private fun publishLocked() {
        _snapshot.value = SpeechQueueSnapshot(
            activeItem = activeItem,
            activeChunkIndex = activeChunkIndex,
            pendingCount = queue.size,
            pendingMessageIds = queue.mapNotNull { it.messageId }.toSet()
        )
    }
}

/**
 * Deterministic sentence-level text chunker for low-latency CPU TTS playback.
 * Does NOT mutate displayed chat text; only prepares speakable segments.
 */
object SentenceChunker {
    const val DEFAULT_MAX_CHUNK_CHARS = 220

    private val THINK_BLOCK_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val UNCLOSED_THINK_REGEX = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)
    private val CODE_FENCE_REGEX = Regex("""```[\s\S]*?```""")
    private val MARKDOWN_LINK_REGEX = Regex("""\[([^\]]+)]\([^)]+\)""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val ABBREVIATIONS = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "vs.", "etc.", "e.g.", "i.e.", "st.", "ave.", "no."
    )

    /**
     * Strips reasoning blocks (<think>...</think>), code fences, and light markdown syntax
     * strictly for speech synthesis — never modifying UI message content.
     */
    fun sanitizeForSpeech(rawText: String): String {
        if (rawText.isBlank()) return ""
        return rawText
            .replace(THINK_BLOCK_REGEX, " ")
            .replace(UNCLOSED_THINK_REGEX, " ")
            .replace(CODE_FENCE_REGEX, " Code snippet omitted. ")
            .replace(MARKDOWN_LINK_REGEX, "$1")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(Regex("""(?m)^\s*#{1,6}\s+"""), "")
            .replace(Regex("""(?m)^\s*[-*•]\s+"""), "")
            .replace("*", "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Splits text into ordered sentence chunks bounded by [maxChunkChars].
     * Preserves common abbreviations and decimal numbers without erroneous mid-sentence breaks.
     */
    fun chunk(rawText: String, maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS): List<String> {
        val safeMax = maxChunkChars.coerceAtLeast(40)
        val cleaned = sanitizeForSpeech(rawText)
        if (cleaned.isBlank()) return emptyList()

        val rawSentences = splitSentences(cleaned)
        val result = mutableListOf<String>()
        for (sentence in rawSentences) {
            val trimmed = sentence.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.length <= safeMax) {
                result += trimmed
            } else {
                result += splitLongSentence(trimmed, safeMax)
            }
        }
        return result
    }

    private fun splitSentences(text: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            current.append(ch)
            val isSentenceEnd = ch == '.' || ch == '!' || ch == '?' || ch == '\n'
            if (isSentenceEnd) {
                val shouldSplit = when (ch) {
                    '\n' -> true
                    '!', '?' -> i + 1 >= text.length || text[i + 1].isWhitespace() || text[i + 1] == '"' || text[i + 1] == '\''
                    '.' -> {
                        val nextChar = text.getOrNull(i + 1)
                        val prevChar = text.getOrNull(i - 1)
                        val isDecimal = prevChar?.isDigit() == true && nextChar?.isDigit() == true
                        val isEllipsis = nextChar == '.'
                        val atBoundary = nextChar == null || nextChar.isWhitespace() || nextChar == '"' || nextChar == '\''
                        val trailingWord = current.toString().substringAfterLast(' ').lowercase()
                        val isAbbrev = trailingWord in ABBREVIATIONS
                        atBoundary && !isDecimal && !isEllipsis && !isAbbrev
                    }
                    else -> false
                }
                if (shouldSplit) {
                    val segment = current.toString().trim()
                    if (segment.isNotEmpty()) out += segment
                    current.setLength(0)
                }
            }
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) out += tail
        return out
    }

    private fun splitLongSentence(sentence: String, maxChunkChars: Int): List<String> {
        val parts = mutableListOf<String>()
        var remaining = sentence.trim()
        while (remaining.length > maxChunkChars) {
            val window = remaining.substring(0, maxChunkChars)
            val breakAt = listOf(
                window.lastIndexOf(';'),
                window.lastIndexOf(','),
                window.lastIndexOf(':'),
                window.lastIndexOf(' ')
            ).firstOrNull { it >= maxChunkChars / 3 } ?: maxChunkChars
            val head = remaining.substring(0, if (breakAt < remaining.length && remaining[breakAt] in ";,:") breakAt + 1 else breakAt).trim()
            if (head.isNotEmpty()) parts += head
            remaining = remaining.substring(if (breakAt < remaining.length && remaining[breakAt] in ";,:") breakAt + 1 else breakAt).trim()
        }
        if (remaining.isNotEmpty()) parts += remaining
        return parts
    }
}
