package me.kavishdevar.librepods.flow.asr.engine

import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import kotlin.math.min

/**
 * Pure-Kotlin, 100% offline (<2 ms) dictation cleaner that NEVER rewrites, summarizes,
 * reorders, or reformats what the speaker said.
 *
 * Only:
 * 1. Cuts standalone spoken filler words (`um`, `uh`, lowercase `er`/`err`, `ah`, `hmm`, etc.)
 *    and comma-wrapped verbal tics while preserving all-caps acronyms like `ER`.
 * 2. Collapses immediate single-word stutters (preserving legitimate repeats like `had had`).
 * 3. Conservatively resolves unmistakable inline self-correction pivots (`wait no,`, `scratch that,`)
 *    using anchor-aware matching inside the same sentence — leaving ambiguous phrases untouched.
 * 4. Restores exact casing/spelling from the user's [customVocabulary].
 * 5. Cleans duplicate spaces, punctuation spacing, standalone `i` -> `I`, and sentence-start caps.
 */
object LocalTranscriptCleaner {

    // Sounds that carry no meaning. Matched only as whole words, so "uh-oh", "uh-huh" (a yes),
    // "ah-ha" and the verb "err" ("to err is human") are never touched.
    private const val FILLER = """(?<![\w'-])(?:um+|uh+m*|uhm+|erm|ah+|hmm+|hm+)(?![\w'-])"""

    private val LEADING_FILLER_REGEX = Regex("""^(?:$FILLER[\s,.]*)+""", RegexOption.IGNORE_CASE)

    // "er" is removed in lowercase only so all-caps names like "Gemini Robotics ER 2" survive.
    private val LEADING_ER_REGEX = Regex("""^(?:Er,\s*|er(?![\w'-])[\s,]*)""")

    private val COMMA_WRAPPED_TIC_REGEX = Regex(
        """,\s*(?:like|you know|um+|uh+|(?-i:er)|erm|hmm+|hm+)\s*,""",
        RegexOption.IGNORE_CASE,
    )

    // Matches aborted prefix false starts like "I- I think", "th- the", "we- we're" without touching real hyphens.
    private val FALSE_START_REGEX = Regex(
        """\b([A-Za-z']+)-\s+(?=\1[A-Za-z']*\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val STANDALONE_FILLER_REGEX = Regex("""$FILLER[,\s]*""", RegexOption.IGNORE_CASE)

    private val STANDALONE_LOWER_ER_REGEX = Regex("""(?<![\w'-])er(?![\w'-])[,\s]*""")

    private val IMMEDIATE_STUTTER_REGEX = Regex(
        """\b([A-Za-z']+)\s+\1(?![\w'-])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Only these small words are treated as a stutter when said twice. Everything else said twice
     * ("five five", "very very", "bye bye", "had had", names) is kept exactly.
     */
    private val STUTTER_WORDS = setOf(
        "i", "i'm", "i'll", "i've", "i'd", "the", "a", "an", "to", "and", "but", "of", "in", "on", "it", "it's",
        "is", "we", "you", "he", "she", "they", "this", "my", "your", "if", "or", "for", "with", "can", "was",
        "what", "when", "how", "at", "be", "are",
    )

    private val SENTENCE_SPLIT_REGEX = Regex("""([.!?\n]+\s*)""")

    // A correction is only recognised after a comma or dash. Without that, ordinary sentences such as
    // "there is actually no problem" or "don't scratch that paint" must be left exactly as spoken.
    private val PIVOT_REGEX = Regex(
        """\s*[,—–;:]\s*(?:wait,?\s+no|no,?\s+wait|actually,?\s+no|scratch\s+that)(\s*[,—–;:.]\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val CLAUSE_BOUNDARY_WORDS = setOf("and", "but", "because", "so", "then", "also", "or", "if", "when", "which")

    // Prevent Strategy 3 from dropping a preceding noun/verb when the speaker continues with a new phrase.
    private val CONTINUATION_WORDS = setOf(
        "keep", "also", "both", "still", "just", "leave", "add",
        "dont", "don't", "do", "make", "i", "we", "that", "it",
    )

    // Without closing punctuation after the pivot, ultra-common words must not trigger clause deletion.
    private val UNCLOSED_PIVOT_SKIP_ANCHORS = setOf(
        "i", "it", "the", "a", "an", "to", "and", "or", "but", "so",
        "we", "you", "he", "she", "they", "that", "this", "is", "are",
        "was", "were", "in", "on", "of", "for", "at", "be", "have", "do",
    )

    fun clean(
        raw: String,
        customVocabulary: List<String> = emptyList(),
        fromChunkedStream: Boolean = false,
    ): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""

        // 1. Optional chunk-seam punctuation smoothing when stitched from rolling chunks.
        if (fromChunkedStream) {
            text = text.replace(Regex("""\s+([,.!?;:])"""), "$1")
        }

        // 2. Conservatively resolve unmistakable inline self-correction pivots before stripping fillers.
        text = resolveInlineSelfCorrections(text)

        // 3. Remove unmistakable comma-wrapped/leading/standalone filler words (preserving all-caps ER).
        text = COMMA_WRAPPED_TIC_REGEX.replace(text, " ")
        text = LEADING_FILLER_REGEX.replace(text, "")
        text = LEADING_ER_REGEX.replace(text, "")
        text = STANDALONE_FILLER_REGEX.replace(text, " ")
        text = STANDALONE_LOWER_ER_REGEX.replace(text, " ")

        // 4. Remove hyphenated false starts ("I- I think" -> "I think") and collapse immediate stutters.
        text = FALSE_START_REGEX.replace(text, "")
        var previous: String
        var guard = 0
        do {
            previous = text
            text = IMMEDIATE_STUTTER_REGEX.replace(text) { m ->
                val word = m.groupValues[1]
                if (word.lowercase() in STUTTER_WORDS) word else m.value
            }
            guard++
        } while (text != previous && guard < 3)

        // 5. Clean punctuation spacing & collapse whitespace.
        text = text
            // A sentence that was only a filler ("Um.") leaves its period behind.
            .replace(Regex("""([.!?])(\s+\.)+(?=\s|$)"""), "$1")
            .replace(Regex("""\s+([,.!?;:])"""), "$1")
            .replace(Regex(""",\s*,+"""), ",")
            .replace(Regex("""^[,;\s]+"""), "")
            .replace(Regex("""([.!?])\s*,+"""), "$1")
            .replace(Regex("""[ \t]{2,}"""), " ")
            .trim()

        // 6. Capitalize standalone "i" and sentence starts without altering other user casing.
        text = text.replace(Regex("""(?<![\w.'-])i(?![\w-])(?!\.[A-Za-z])"""), "I")
        text = capitalizeSentenceStarts(text)

        // 7. Apply preferred spelling/casing from custom vocabulary (longest-first exact whole-word match).
        text = applyCustomVocabularyCasing(text, customVocabulary)

        // A message made only of sounds ("Hmm.") is kept rather than turned into nothing.
        return text.trim().takeIf { out -> out.any { it.isLetterOrDigit() } } ?: raw.trim()
    }

    /**
     * Resolves explicit inline retraction pivots strictly within each sentence using 3 conservative strategies:
     * 1. Shared leading anchor ("use Tuesday, wait no, use Wednesday" -> "use Wednesday").
     * 2. Shared trailing noun ("5 minutes, scratch that, 10 minutes" -> "10 minutes").
     * 3. Single-token replacement ("make it blue, wait no, green" -> "make it green").
     * Ambiguous phrases are left completely untouched.
     */
    private fun resolveInlineSelfCorrections(input: String): String {
        val sb = StringBuilder(input.length)
        var cursor = 0
        for (delim in SENTENCE_SPLIT_REGEX.findAll(input)) {
            val sentence = input.substring(cursor, delim.range.first)
            sb.append(resolveSentencePivots(sentence))
            sb.append(delim.value)
            cursor = delim.range.last + 1
        }
        if (cursor < input.length) {
            sb.append(resolveSentencePivots(input.substring(cursor)))
        }
        return sb.toString()
    }

    private fun resolveSentencePivots(sentence: String): String {
        var current = sentence
        var attempts = 0
        while (attempts < 3) {
            attempts++
            val match = PIVOT_REGEX.find(current) ?: break
            // With punctuation on both sides the correction is unmistakable; without it only the
            // "speaker repeats the same word" rule below is safe enough to use.
            val closedPivot = match.groupValues[1].isNotBlank()
            val beforeRaw = current.substring(0, match.range.first).trimEnd(',', ' ', '-', '—')
            val afterRaw = current.substring(match.range.last + 1).trimStart(',', ' ', '-', '—')
            if (beforeRaw.isEmpty() || afterRaw.isEmpty()) break

            val beforeTokens = Regex("""\S+""").findAll(beforeRaw).toList()
            val afterTokens = Regex("""\S+""").findAll(afterRaw).toList()
            if (beforeTokens.isEmpty() || afterTokens.isEmpty()) break

            val firstAfterNorm = normToken(afterTokens[0].value)
            if (firstAfterNorm.isEmpty()) break

            // Strategy 1: Shared leading anchor within the last 8 tokens before the pivot.
            if (!closedPivot && firstAfterNorm in UNCLOSED_PIVOT_SKIP_ANCHORS) break
            val searchStart = (beforeTokens.size - 8).coerceAtLeast(0)
            var anchorIdx = -1
            for (i in beforeTokens.lastIndex downTo searchStart) {
                if (normToken(beforeTokens[i].value) == firstAfterNorm) {
                    anchorIdx = i
                    break
                }
            }
            if (anchorIdx >= 0) {
                val keptBefore = beforeRaw.substring(0, beforeTokens[anchorIdx].range.first)
                current = keptBefore + afterRaw
                continue
            }

            if (!closedPivot) break

            // Strategy 2: Shared trailing noun ("5 minutes, scratch that, 10 minutes").
            if (afterTokens.size >= 2 && beforeTokens.size >= 2) {
                val secondAfterNorm = normToken(afterTokens[1].value)
                val lastBeforeNorm = normToken(beforeTokens.last().value)
                if (secondAfterNorm.isNotEmpty() && secondAfterNorm == lastBeforeNorm) {
                    val keptBefore = beforeRaw.substring(0, beforeTokens[beforeTokens.size - 2].range.first)
                    current = keptBefore + afterRaw
                    continue
                }
            }

            // Strategy 3: Single-token replacement before end/comma/conjunction ("blue, wait no, green").
            val firstClauseEnd = afterTokens.indexOfFirst { tok ->
                tok.value.endsWith(",") || tok.value.endsWith(";") || tok.value.endsWith(":") ||
                    normToken(tok.value) in CLAUSE_BOUNDARY_WORDS
            }
            val replacementClauseCount = when {
                firstClauseEnd == -1 -> afterTokens.size
                afterTokens[firstClauseEnd].value.endsWith(",") ||
                    afterTokens[firstClauseEnd].value.endsWith(";") ||
                    afterTokens[firstClauseEnd].value.endsWith(":") -> firstClauseEnd + 1
                else -> firstClauseEnd
            }
            if (replacementClauseCount == 1 && firstAfterNorm !in CONTINUATION_WORDS) {
                val keptBefore = beforeRaw.substring(0, beforeTokens.last().range.first)
                current = keptBefore + afterRaw
                continue
            }

            // Strategy 4: Ambiguous pivot — leave untouched to never delete real context.
            break
        }
        return current
    }

    private fun normToken(token: String): String =
        token.lowercase().replace(Regex("""[^a-z0-9']"""), "")

    /** Words ending in a period that do not end a sentence. */
    private val ABBREVIATIONS = setOf("e.g.", "i.e.", "vs.", "a.m.", "p.m.", "mr.", "mrs.", "ms.", "dr.")

    private fun capitalizeSentenceStarts(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input)
        var capNext = true
        var terminated = false
        var wordStart = 0
        for (index in input.indices) {
            val ch = input[index]
            if (ch.isWhitespace()) {
                // A period only ends a sentence when a space follows ("google.com" stays lowercase).
                if (terminated) capNext = true
                if (ch == '\n') capNext = true
                terminated = false
                wordStart = index + 1
                continue
            }
            if (capNext && ch.isLetterOrDigit()) {
                // Leave names like "iPhone" and "eBay" alone.
                val word = input.substring(index).takeWhile { !it.isWhitespace() }
                if (ch.isLetter() && word.drop(1).none { it.isUpperCase() }) sb.setCharAt(index, ch.uppercaseChar())
                capNext = false
            }
            if (ch == '.' || ch == '!' || ch == '?') {
                val soFar = input.substring(wordStart, index + 1).lowercase()
                terminated = soFar !in ABBREVIATIONS
            } else if (ch != '"' && ch != '\'' && ch != ')') {
                terminated = false
            }
        }
        return sb.toString()
    }

    private fun applyCustomVocabularyCasing(input: String, vocab: List<String>): String {
        if (vocab.isEmpty() || input.isEmpty()) return input
        var text = input
        val ordered = vocab
            .map { it.trim() }
            .filter { it.length >= 2 && it.lowercase() !in VocabularyPacks.EVERYDAY_WORDS }
            .distinct()
            .sortedByDescending { it.length }
        for (term in ordered) {
            val pattern = Regex("""(?<![A-Za-z0-9.])${Regex.escape(term)}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
            text = pattern.replace(text, Regex.escapeReplacement(term))
        }
        return text
    }
}

/**
 * Hard fidelity guard wrapping every optional cloud LLM cleanup output.
 *
 * Ensures the AI NEVER rewrites, summarizes, paraphrases, reorders sentences/clauses,
 * drops details, hallucinates extra prose, adds conversational preamble, or injects
 * unrequested markdown formatting. Any suspicious output falls back automatically to
 * [LocalTranscriptCleaner.clean].
 */
object PolishFidelityGuard {

    private val FILLER_AND_STOP_WORDS = setOf(
        "um", "umm", "uh", "uhh", "er", "err", "ah", "ahh", "hmm", "hm",
        "like", "you", "know", "mean", "well", "basically", "actually",
        "literally", "right", "okay", "ok", "so", "wait", "no", "scratch", "that", "never", "mind",
    )

    private val PREAMBLE_PREFIXES = listOf(
        "here is ",
        "here's ",
        "sure, here",
        "sure! here",
        "certainly,",
        "cleaned text:",
        "polished text:",
        "revised text:",
        "edited transcript:",
        "final transcript:",
    )

    private val MARKDOWN_HEADING_REGEX = Regex("""(?m)^#{1,3}\s+""")
    private val MARKDOWN_LIST_LINE_REGEX = Regex("""(?m)^(?:\s*[-*•]\s+|\s*\d+[.)]\s+)""")
    private val SENTENCE_BOUNDARY_REGEX = Regex("""[.!?]+\s+""")

    fun validate(
        raw: String,
        polished: String,
        persona: DictationPersona,
        customVocabulary: List<String> = emptyList(),
    ): String {
        val rawClean = raw.trim()
        if (rawClean.isEmpty()) return ""
        val fallback = LocalTranscriptCleaner.clean(rawClean, customVocabulary)

        var candidate = polished.trim()
        if (candidate.isEmpty()) return fallback

        // Reject conversational AI preambles outright.
        val lowerCandidate = candidate.lowercase()
        if (PREAMBLE_PREFIXES.any { lowerCandidate.startsWith(it) }) {
            return fallback
        }

        // Strip accidental single pair of wrapping quotes if raw didn't start with a quote.
        if (!rawClean.startsWith("\"") && candidate.length >= 2 &&
            candidate.startsWith("\"") && candidate.endsWith("\"")
        ) {
            candidate = candidate.substring(1, candidate.length - 1).trim()
        }
        if (candidate.isEmpty()) return fallback

        // Check unrequested markdown headings / lists for non-structured personas.
        val allowFormatting = persona == DictationPersona.EMAIL || persona == DictationPersona.STRUCTURED_NOTES
        if (!allowFormatting) {
            val rawHadHeading = MARKDOWN_HEADING_REGEX.containsMatchIn(rawClean)
            val candHasHeading = MARKDOWN_HEADING_REGEX.containsMatchIn(candidate)
            if (!rawHadHeading && candHasHeading) return fallback

            val rawListCount = MARKDOWN_LIST_LINE_REGEX.findAll(rawClean).count()
            val candListCount = MARKDOWN_LIST_LINE_REGEX.findAll(candidate).count()
            if (rawListCount == 0 && candListCount >= 2) return fallback
        }

        val rawWords = tokenizeAll(rawClean)
        val candWords = tokenizeAll(candidate)

        // Tight expansion guard: reject hallucinated elaboration/bloat.
        if (rawWords.size >= 5 && candWords.size > rawWords.size * 1.18) {
            return fallback
        }

        val rawContent = rawWords.filterNot { it in FILLER_AND_STOP_WORDS }
        val candContent = candWords.filterNot { it in FILLER_AND_STOP_WORDS }
        val rawUnique = rawContent.toSet()
        val candUnique = candContent.toSet()

        // Content preservation guard: reject summaries or dropped details.
        val minSurvivingRatio = if (allowFormatting) 0.72 else 0.78
        val maxNovelRatio = if (allowFormatting) 0.28 else 0.22
        if (rawContent.size >= 4) {
            if (candContent.size < rawContent.size * 0.68) {
                return fallback
            }
            val surviving = rawUnique.count { it in candUnique }
            if (rawUnique.isNotEmpty() && surviving.toDouble() / rawUnique.size.toDouble() < minSurvivingRatio) {
                return fallback
            }
        }

        // Novel-word paraphrase guard: reject synonym swaps or injected phrasing.
        if (candContent.size >= 5) {
            val vocabTokens = customVocabulary.flatMap { tokenizeAll(it) }.toSet()
            val novelCount = candContent.count { it !in rawUnique && it !in vocabTokens }
            if (novelCount.toDouble() / candContent.size.toDouble() > maxNovelRatio) {
                return fallback
            }
        }

        // Strict monotonic word-order guard (LCS) so clauses/sentences can never be reordered.
        val survivingInCand = candContent.count { it in rawUnique }
        if (survivingInCand >= 4) {
            val rawAnchor = downsample(rawContent, 240)
            val candAnchor = downsample(candContent, 240)
            val anchorRawSet = rawAnchor.toSet()
            val anchorSurviving = candAnchor.count { it in anchorRawSet }
            if (anchorSurviving >= 4) {
                val lcs = lcsLength(rawAnchor, candAnchor)
                if (lcs.toDouble() / anchorSurviving.toDouble() < 0.80) {
                    return fallback
                }
            }
        }

        // Multi-sentence order guard: verify median positions of original sentences remain monotonic.
        if (hasReorderedSentences(rawClean, candContent)) {
            return fallback
        }

        return candidate
    }

    private fun hasReorderedSentences(rawClean: String, candContent: List<String>): Boolean {
        val sentences = rawClean.split(SENTENCE_BOUNDARY_REGEX)
            .map { seg -> tokenizeAll(seg).filterNot { it in FILLER_AND_STOP_WORDS } }
            .filter { it.size >= 2 }
        if (sentences.size < 2) return false

        val candPositions = mutableMapOf<String, MutableList<Int>>()
        candContent.forEachIndexed { idx, word ->
            candPositions.getOrPut(word) { mutableListOf() }.add(idx)
        }
        val medians = mutableListOf<Int>()
        for (sent in sentences) {
            val indices = sent.mapNotNull { w -> candPositions[w]?.firstOrNull() }.sorted()
            if (indices.isEmpty()) continue
            val median = indices[indices.size / 2]
            medians.add(median)
        }
        for (i in 1 until medians.size) {
            if (medians[i] < medians[i - 1]) return true
        }
        return false
    }

    private fun downsample(words: List<String>, maxCount: Int): List<String> {
        if (words.size <= maxCount) return words
        val step = words.size.toDouble() / maxCount.toDouble()
        return List(maxCount) { i -> words[min(words.lastIndex, (i * step).toInt())] }
    }

    private fun lcsLength(a: List<String>, b: List<String>): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var prev = IntArray(b.size + 1)
        var curr = IntArray(b.size + 1)
        for (i in 1..a.size) {
            val ai = a[i - 1]
            for (j in 1..b.size) {
                curr[j] = if (ai == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], curr[j - 1])
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.size]
    }

    private fun tokenizeAll(text: String): List<String> =
        text.lowercase()
            .replace(Regex("""[^a-z0-9']+"""), " ")
            .split(' ')
            .filter { it.isNotBlank() }
}
