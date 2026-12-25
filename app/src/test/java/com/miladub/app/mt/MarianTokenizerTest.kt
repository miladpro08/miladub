package com.miladub.app.mt

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MarianTokenizerTest {

    private fun syntheticTokenizer(): MarianTokenizer {
        val json = JSONObject(
            """
            {
              "model": {
                "type": "BPE",
                "vocab": {
                  "<pad>": 0, "<unk>": 1, "</s>": 2,
                  "▁": 3, "h": 4, "e": 5, "l": 6, "o": 7,
                  "he": 8, "▁he": 9, "llo": 10, "▁hello": 11
                },
                "merges": [["h","e"],["l","l"],["ll","o"],["▁","he"],["▁he","llo"]]
              }
            }
            """.trimIndent()
        )
        val f = File.createTempFile("tokenizer", ".json")
        f.deleteOnExit()
        f.writeText(json.toString())
        return MarianTokenizer.load(f)
    }

    @Test
    fun encodesAndDecodesSyntheticBpe() {
        val tok = syntheticTokenizer()
        assertArrayEquals(intArrayOf(11), tok.encode("hello"))
        // Extra spaces and line breaks must normalize to one word boundary.
        assertArrayEquals(intArrayOf(11, 11), tok.encode("  hello   hello\n"))
        assertArrayEquals(intArrayOf(11), tok.encode("hello"))
        assertEquals("hello hello", tok.decode(intArrayOf(11, 11)))
        assertEquals("hello", tok.decode(intArrayOf(0, 11, 2)))
    }

    @Test
    fun matchesReferenceTokenizerOnRealModel() {
        val dir = System.getProperty("marian.dir").orEmpty()
        val file = File(dir, "tokenizer_source.json")
        assumeTrue("Real tokenizer not available (set -Dmarian.dir=...)", file.isFile)
        val tok = MarianTokenizer.load(file)

        val cases = listOf(
            "Hello, how are you?" to intArrayOf(2562, 31917, 631, 240, 26, 31933),
            "The meeting has been postponed until tomorrow." to
                intArrayOf(172, 3804, 625, 559, 5876, 31922, 12235, 2164, 2409, 31897),
            "The model is running directly on the device." to
                intArrayOf(172, 11007, 137, 3231, 10181, 124, 27, 9658, 31897),
            "I don't think that's a good idea." to
                intArrayOf(16, 237, 31920, 31886, 382, 119, 31920, 31898, 10, 565, 1836, 31897),
            "There's no reason to worry about it." to
                intArrayOf(666, 31920, 31898, 384, 2482, 43, 2418, 327, 103, 31897),
            "God, as a direct consequence of the sin which man thus punished, had given her a lovely child." to
                intArrayOf(
                    975, 31917, 293, 10, 5488, 30795, 102, 27, 8755, 1797, 455, 22837, 16901, 31917,
                    582, 4099, 353, 10, 6151, 1671, 31897
                )
        )
        for ((text, expected) in cases) {
            assertArrayEquals("encode mismatch for: $text", expected, tok.encode(text))
        }
        assertEquals("سلام، حالت چطوره؟", tok.decode(intArrayOf(948, 31931, 2305, 2261, 31935)))
        assertEquals("جلسه تا فردا تعويق افتاده", tok.decode(intArrayOf(4669, 247, 2166, 31815, 2252)))
        assertEquals(
            "مدل داره مستقیما روی دستگاه کار میکنه",
            tok.decode(intArrayOf(6450, 374, 28158, 163, 1999, 4019, 202, 1879))
        )
    }
}
