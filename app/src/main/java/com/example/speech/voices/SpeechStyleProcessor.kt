package com.example.speech.voices

import com.example.speech.core.SentenceChunker
import com.example.speech.core.TtsCapabilities
import com.example.speech.settings.SpeechPreferences
import com.example.speech.settings.SpeechStyle

/**
 * Explicitly distinguishes native engine emotion controls from honest text/prosody fallbacks.
 */
enum class StyleProcessingMode(val label: String) {
    NATIVE("Native Engine Style"),
    TEXT_PROSODY_FALLBACK("Text / Prosody Fallback"),
    NONE("No Style Adjustment")
}

/**
 * Output of [SpeechStyleProcessor] passed strictly into [com.example.speech.core.TTSManager]
 * without ever mutating displayed chat text.
 */
data class ProcessedSpeechOutput(
    val textForSpeech: String,
    val effectiveRate: Float,
    val effectivePitch: Float,
    val nativeStyleHint: String?,
    val mode: StyleProcessingMode,
    val modeExplanation: String
)

/**
 * Prepares plain text and prosody parameters according to user [SpeechPreferences] and the
 * active engine's real [TtsCapabilities].
 *
 * Guarantees:
 * - Never fakes native emotion synthesis.
 * - Never mutates displayed chat messages.
 * - Explicitly labels text/prosody fallback mode whenever `supportsNativeEmotion` is false.
 */
object SpeechStyleProcessor {

    private val SLANG_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        Regex("\\btbh\\b", RegexOption.IGNORE_CASE) to "to be honest",
        Regex("\\bngl\\b", RegexOption.IGNORE_CASE) to "not gonna lie",
        Regex("\\bimho\\b", RegexOption.IGNORE_CASE) to "in my humble opinion",
        Regex("\\bimo\\b", RegexOption.IGNORE_CASE) to "in my opinion",
        Regex("\\bidk\\b", RegexOption.IGNORE_CASE) to "I don't know",
        Regex("\\bbrb\\b", RegexOption.IGNORE_CASE) to "be right back",
        Regex("\\bbtw\\b", RegexOption.IGNORE_CASE) to "by the way",
        Regex("\\bfyi\\b", RegexOption.IGNORE_CASE) to "for your information",
        Regex("\\brn\\b", RegexOption.IGNORE_CASE) to "right now",
        Regex("\\bpls\\b|\\bplz\\b", RegexOption.IGNORE_CASE) to "please",
        Regex("\\bthx\\b|\\bty\\b", RegexOption.IGNORE_CASE) to "thanks",
        Regex("\\bur\\b", RegexOption.IGNORE_CASE) to "your",
        Regex("\\bw/o\\b", RegexOption.IGNORE_CASE) to "without",
        Regex("\\bw/", RegexOption.IGNORE_CASE) to "with ",
        Regex("\\bgonna\\b", RegexOption.IGNORE_CASE) to "going to",
        Regex("\\bwanna\\b", RegexOption.IGNORE_CASE) to "want to",
        Regex("\\bkinda\\b", RegexOption.IGNORE_CASE) to "kind of",
        Regex("\\bgotta\\b", RegexOption.IGNORE_CASE) to "got to",
        Regex("\\blmk\\b", RegexOption.IGNORE_CASE) to "let me know"
    )

    fun process(
        rawText: String,
        preferences: SpeechPreferences,
        capabilities: TtsCapabilities
    ): ProcessedSpeechOutput {
        val sanitized = SentenceChunker.sanitizeForSpeech(rawText)
        val trimmedByLength = if (!preferences.readEntireResponse && sanitized.length > SpeechPreferences.MAX_PREVIEW_SENTENCE_CHARS) {
            SentenceChunker.chunk(sanitized, maxChunkChars = SpeechPreferences.MAX_PREVIEW_SENTENCE_CHARS)
                .firstOrNull()
                .orEmpty()
        } else {
            sanitized
        }

        val slangApplied = if (preferences.slangPreprocessingEnabled) {
            expandSlang(trimmedByLength)
        } else {
            trimmedByLength
        }

        val style = preferences.speechStyle
        if (style == SpeechStyle.NORMAL) {
            return ProcessedSpeechOutput(
                textForSpeech = slangApplied,
                effectiveRate = preferences.speechRate.coerceIn(SpeechPreferences.MIN_RATE, SpeechPreferences.MAX_RATE),
                effectivePitch = if (capabilities.supportsPitch) {
                    preferences.pitch.coerceIn(SpeechPreferences.MIN_PITCH, SpeechPreferences.MAX_PITCH)
                } else 1.0f,
                nativeStyleHint = null,
                mode = StyleProcessingMode.NONE,
                modeExplanation = "Normal neutral speech (no style transform applied)."
            )
        }

        if (capabilities.supportsNativeEmotion) {
            return ProcessedSpeechOutput(
                textForSpeech = slangApplied,
                effectiveRate = preferences.speechRate.coerceIn(SpeechPreferences.MIN_RATE, SpeechPreferences.MAX_RATE),
                effectivePitch = if (capabilities.supportsPitch) {
                    preferences.pitch.coerceIn(SpeechPreferences.MIN_PITCH, SpeechPreferences.MAX_PITCH)
                } else 1.0f,
                nativeStyleHint = style.name.lowercase(),
                mode = StyleProcessingMode.NATIVE,
                modeExplanation = "Using native engine emotion/style parameter: ${style.label}."
            )
        }

        // Honest text/prosody fallback when engine does NOT support native emotion synthesis
        val (rateDelta, pitchDelta) = prosodyOffsetsFor(style)
        val effectiveRate = (preferences.speechRate * rateDelta)
            .coerceIn(SpeechPreferences.MIN_RATE, SpeechPreferences.MAX_RATE)
        val effectivePitch = if (capabilities.supportsPitch) {
            (preferences.pitch * pitchDelta).coerceIn(SpeechPreferences.MIN_PITCH, SpeechPreferences.MAX_PITCH)
        } else {
            1.0f
        }
        val textAdjusted = adjustTextCadenceForStyle(slangApplied, style)
        val explanation = if (capabilities.supportsPitch) {
            "Text/prosody fallback (${style.label}): adjusted rate/pitch because the active engine has no native emotion control."
        } else {
            "Text/prosody fallback (${style.label}): adjusted rate/punctuation only (engine has no native emotion or pitch control)."
        }

        return ProcessedSpeechOutput(
            textForSpeech = textAdjusted,
            effectiveRate = effectiveRate,
            effectivePitch = effectivePitch,
            nativeStyleHint = null,
            mode = StyleProcessingMode.TEXT_PROSODY_FALLBACK,
            modeExplanation = explanation
        )
    }

    fun expandSlang(text: String): String {
        var out = text
        for ((regex, replacement) in SLANG_REPLACEMENTS) {
            out = regex.replace(out, replacement)
        }
        return out.replace(Regex("\\s+"), " ").trim()
    }

    private fun prosodyOffsetsFor(style: SpeechStyle): Pair<Float, Float> = when (style) {
        SpeechStyle.NORMAL -> 1.0f to 1.0f
        SpeechStyle.CASUAL -> 1.04f to 1.02f
        SpeechStyle.PROFESSIONAL -> 0.96f to 0.98f
        SpeechStyle.FRIENDLY -> 1.02f to 1.08f
        SpeechStyle.EXCITED -> 1.15f to 1.14f
        SpeechStyle.SERIOUS -> 0.90f to 0.92f
    }

    private fun adjustTextCadenceForStyle(text: String, style: SpeechStyle): String {
        if (text.isBlank()) return text
        return when (style) {
            SpeechStyle.SERIOUS -> text.replace("!", ".")
            SpeechStyle.PROFESSIONAL -> text.replace(Regex("!{2,}"), ".")
            else -> text
        }
    }
}
