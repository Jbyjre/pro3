package me.kavishdevar.librepods.flow.asr.local

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pure-Kotlin SentencePiece BPE decoder supporting HuggingFace `tokenizer.json` files
 * used by Cohere Transcribe 2.0 Nano (`Replace("▁" -> " ")`, `ByteFallback <0xNN>`, `Fuse`,
 * `Strip(leading=1)`, and `skip_special_tokens=true`).
 */
class SentencePieceBpeDecoder(
    private val idToToken: Map<Int, String>,
    private val specialIds: Set<Int>,
) {
    fun decode(tokenIds: IntArray, skipSpecialTokens: Boolean = true): String {
        val bytes = ByteArrayOutputStream()
        for (id in tokenIds) {
            if (skipSpecialTokens && id in specialIds) continue
            val tok = idToToken[id] ?: continue
            if (skipSpecialTokens && tok.startsWith("<|") && tok.endsWith("|>")) continue
            val byteVal = parseByteToken(tok)
            if (byteVal >= 0) {
                bytes.write(byteVal)
            } else {
                val replaced = tok.replace('▁', ' ')
                bytes.write(replaced.toByteArray(Charsets.UTF_8))
            }
        }
        val decoded = bytes.toString(Charsets.UTF_8.name())
        val stripped = if (decoded.startsWith(" ")) decoded.substring(1) else decoded
        return stripped.trim()
    }

    private fun parseByteToken(tok: String): Int {
        if (tok.length == 6 && tok.startsWith("<0x") && tok.endsWith(">")) {
            val hex = tok.substring(3, 5)
            return hex.toIntOrNull(16) ?: -1
        }
        return -1
    }

    companion object {
        fun fromFile(tokenizerJson: File): SentencePieceBpeDecoder =
            fromJson(tokenizerJson.readText(Charsets.UTF_8))

        fun fromJson(rawJson: String): SentencePieceBpeDecoder {
            val root = JSONObject(rawJson)
            val idToToken = HashMap<Int, String>(16_500)
            val specialIds = HashSet<Int>(300)

            val vocabObj = root.optJSONObject("model")?.optJSONObject("vocab")
            if (vocabObj != null) {
                val keys = vocabObj.keys()
                while (keys.hasNext()) {
                    val token = keys.next()
                    val id = vocabObj.optInt(token, -1)
                    if (id >= 0) idToToken[id] = token
                }
            }

            val addedArr = root.optJSONArray("added_tokens")
            if (addedArr != null) {
                for (i in 0 until addedArr.length()) {
                    val item = addedArr.optJSONObject(i) ?: continue
                    val id = item.optInt("id", -1)
                    val content = item.optString("content")
                    if (id >= 0) {
                        if (content.isNotEmpty() && !idToToken.containsKey(id)) {
                            idToToken[id] = content
                        }
                        if (item.optBoolean("special", false) ||
                            (content.startsWith("<|") && content.endsWith("|>"))
                        ) {
                            specialIds.add(id)
                        }
                    }
                }
            }
            // Always treat core control IDs (<unk>, <|nospeech|>, <pad>, <|endoftext|>, etc.) as special.
            for (id in 0..7) specialIds.add(id)
            return SentencePieceBpeDecoder(idToToken, specialIds)
        }
    }
}
