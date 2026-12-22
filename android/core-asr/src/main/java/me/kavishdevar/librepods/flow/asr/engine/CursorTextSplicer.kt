package me.kavishdevar.librepods.flow.asr.engine

/**
 * Pure cursor-aware text splicer used by `BreathAccessService` to insert dictated text directly
 * into a focused editable node via `ACTION_SET_TEXT` + `ACTION_SET_SELECTION` without touching the clipboard.
 */
object CursorTextSplicer {
    data class SpliceResult(
        val text: String,
        val cursorOffset: Int,
    )

    /**
     * What to paste at the cursor of an editor that only accepts a paste: [insertText] with the same
     * boundary spaces [splice] would add. Unknown cursor: the text as it is.
     */
    fun forPaste(existing: String, selStart: Int, selEnd: Int, insertText: String): String {
        val result = splice(existing, selStart, selEnd, insertText) ?: return insertText
        val start = minOf(selStart, selEnd).coerceIn(0, existing.length)
        val keptAfter = existing.length - maxOf(selStart, selEnd).coerceIn(0, existing.length)
        return result.text.substring(start, result.text.length - keptAfter)
    }

    /**
     * Splices [insertText] at `(selStart, selEnd)` inside [existing], adding clean boundary spaces
     * when inserting next to adjacent words.
     *
     * Returns `null` if selection indices are invalid on a non-empty field so the caller can safely
     * fall back to `ACTION_PASTE` without risking erasing existing text.
     */
    fun splice(
        existing: String,
        selStart: Int,
        selEnd: Int,
        insertText: String,
    ): SpliceResult? {
        if (insertText.isEmpty()) {
            val safe = selEnd.coerceIn(0, existing.length)
            return SpliceResult(existing, safe)
        }
        if (existing.isEmpty()) {
            return SpliceResult(insertText, insertText.length)
        }
        if (selStart < 0 || selEnd < 0 || selStart > existing.length || selEnd > existing.length) {
            return null
        }

        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        val prefix = existing.substring(0, start)
        val suffix = existing.substring(end)

        val needLeadingSpace = prefix.isNotEmpty() &&
            !prefix.last().isWhitespace() &&
            prefix.last() !in setOf('(', '[', '{', '"', '\'', '\n') &&
            insertText.first().isLetterOrDigit()

        val needTrailingSpace = suffix.isNotEmpty() &&
            suffix.first().isLetterOrDigit() &&
            !insertText.last().isWhitespace()

        val middle = buildString {
            if (needLeadingSpace) append(' ')
            append(insertText)
            if (needTrailingSpace) append(' ')
        }

        val cursorAfterInsert = prefix.length + (if (needLeadingSpace) 1 else 0) + insertText.length
        return SpliceResult(
            text = prefix + middle + suffix,
            cursorOffset = cursorAfterInsert.coerceIn(0, prefix.length + middle.length + suffix.length),
        )
    }
}
