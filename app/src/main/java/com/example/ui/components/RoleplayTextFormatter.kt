package com.example.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Formats roleplay messages containing `*actions*` and `**actions**` into an [AnnotatedString]
 * where action segments are highlighted with [actionColor].
 *
 * Also handles unclosed streaming `*action...` / `**action...` spans cleanly without
 * mis-highlighting arithmetic (`2 * 3`) or markdown bullet lists (`* item`).
 */
object RoleplayTextFormatter {

    fun format(
        text: String,
        actionColor: Color,
        allowUnclosedStreamingSpan: Boolean = true
    ): AnnotatedString {
        if (text.isEmpty()) return AnnotatedString("")
        val singleStyle = SpanStyle(
            color = actionColor,
            fontStyle = FontStyle.Italic
        )
        val doubleStyle = SpanStyle(
            color = actionColor,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.SemiBold
        )

        return buildAnnotatedString {
            append(text)
            var i = 0
            val n = text.length
            while (i < n) {
                if (text[i] != '*') {
                    i++
                    continue
                }

                // Double-asterisk **action**
                if (i + 1 < n && text[i + 1] == '*') {
                    val contentStart = i + 2
                    if (contentStart >= n || text[contentStart].isWhitespace()) {
                        i += 2
                        continue
                    }
                    val closeIdx = findClosingDoubleAsterisk(text, contentStart)
                    if (closeIdx > contentStart && !text[closeIdx - 1].isWhitespace()) {
                        addStyle(doubleStyle, i, closeIdx + 2)
                        i = closeIdx + 2
                        continue
                    } else if (allowUnclosedStreamingSpan) {
                        val lineEnd = findLineEnd(text, contentStart)
                        if (lineEnd > contentStart) {
                            addStyle(doubleStyle, i, lineEnd)
                            i = lineEnd
                            continue
                        }
                    }
                    i += 2
                    continue
                }

                // Single-asterisk *action*
                val contentStart = i + 1
                if (contentStart >= n || text[contentStart].isWhitespace()) {
                    i++
                    continue
                }
                val closeIdx = findClosingSingleAsterisk(text, contentStart)
                if (closeIdx > contentStart && !text[closeIdx - 1].isWhitespace()) {
                    addStyle(singleStyle, i, closeIdx + 1)
                    i = closeIdx + 1
                    continue
                } else if (allowUnclosedStreamingSpan) {
                    val lineEnd = findLineEnd(text, contentStart)
                    if (lineEnd > contentStart) {
                        addStyle(singleStyle, i, lineEnd)
                        i = lineEnd
                        continue
                    }
                }
                i++
            }
        }
    }

    private fun findClosingDoubleAsterisk(text: String, start: Int): Int {
        var idx = start
        while (idx + 1 < text.length) {
            if (text[idx] == '\n') return -1
            if (text[idx] == '*' && text[idx + 1] == '*') {
                return idx
            }
            idx++
        }
        return -1
    }

    private fun findClosingSingleAsterisk(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length) {
            if (text[idx] == '\n') return -1
            if (text[idx] == '*') {
                // Skip ** so *foo** doesn't mis-pair with double marker unless preceded by single
                if (idx + 1 < text.length && text[idx + 1] == '*') {
                    return -1
                }
                return idx
            }
            idx++
        }
        return -1
    }

    private fun findLineEnd(text: String, start: Int): Int {
        val nl = text.indexOf('\n', start)
        return if (nl >= 0) nl else text.length
    }
}
