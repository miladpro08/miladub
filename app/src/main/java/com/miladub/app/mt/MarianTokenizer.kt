package com.miladub.app.mt

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * Runs the Hugging Face tokenizer JSON shipped with the Marian en-fa model.
 *
 * The tokenizer is SentencePiece BPE: NFKC normalization, a metaspace marker
 * (U+2581) before words, then BPE merges ranked by the merges list. This is a
 * small reimplementation that needs no native tokenizer library.
 */
class MarianTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val idToToken: Array<String?>,
    private val pairRanks: Map<String, Int>,
    private val unkId: Int
) {
    fun encode(text: String): IntArray {
        val flat = buildString(text.length) {
            for (ch in text) append(if (ch.isWhitespace()) ' ' else ch)
        }.trim()
        if (flat.isEmpty()) return IntArray(0)

        var t = Normalizer.normalize(flat, Normalizer.Form.NFKC).trimEnd()
        t = t.replace(MULTI_SPACE, "▁")
        t = t.replace(' ', '▁')
        if (!t.startsWith("▁")) t = "▁$t"

        val ids = ArrayList<Int>(t.length + 4)
        for (word in splitMetaspace(t)) {
            for (symbol in bpe(word)) {
                ids.add(vocab[symbol] ?: unkId)
            }
        }
        return ids.toIntArray()
    }

    fun decode(ids: IntArray): String {
        val sb = StringBuilder()
        for (id in ids) {
            if (id == 0 || id == 1 || id == 2) continue // <pad>, <unk>, </s>
            val tok = idToToken.getOrNull(id) ?: continue
            sb.append(tok)
        }
        return sb.toString().replace('▁', ' ').replace(MULTI_SPACE, " ").trim()
    }

    private fun splitMetaspace(s: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 1
        while (i < s.length) {
            if (s[i] == '▁') {
                out.add(s.substring(start, i))
                start = i
            }
            i++
        }
        out.add(s.substring(start))
        return out
    }

    private fun bpe(word: String): List<String> {
        val symbols = ArrayList<String>(word.length)
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            val len = Character.charCount(cp)
            symbols.add(word.substring(i, i + len))
            i += len
        }
        while (symbols.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (k in 0 until symbols.size - 1) {
                val rank = pairRanks[symbols[k] + SEP + symbols[k + 1]]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestIdx = k
                }
            }
            if (bestIdx < 0) break
            symbols[bestIdx] = symbols[bestIdx] + symbols[bestIdx + 1]
            symbols.removeAt(bestIdx + 1)
        }
        return symbols
    }

    companion object {
        private const val SEP = "\u0000"
        private val MULTI_SPACE = Regex(" {2,}")

        fun load(file: File): MarianTokenizer {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val model = root.getJSONObject("model")

            val vocabJson = model.getJSONObject("vocab")
            val vocab = HashMap<String, Int>(vocabJson.length() * 2)
            var maxId = 0
            val keys = vocabJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = vocabJson.getInt(key)
                vocab[key] = id
                if (id > maxId) maxId = id
            }
            val idToToken = arrayOfNulls<String>(maxId + 1)
            for ((token, id) in vocab) {
                if (id in idToToken.indices) idToToken[id] = token
            }

            val ranks = HashMap<String, Int>(64 * 1024)
            val merges: JSONArray? = model.optJSONArray("merges")
            if (merges != null) {
                for (i in 0 until merges.length()) {
                    val pair: String? = when (val m = merges.get(i)) {
                        is JSONArray ->
                            if (m.length() >= 2) m.getString(0) + SEP + m.getString(1) else null
                        is String -> {
                            val parts = m.split(" ", limit = 2)
                            if (parts.size == 2) parts[0] + SEP + parts[1] else null
                        }
                        else -> null
                    }
                    if (pair != null && !ranks.containsKey(pair)) ranks[pair] = i
                }
            }
            return MarianTokenizer(vocab, idToToken, ranks, vocab["<unk>"] ?: 1)
        }
    }
}
