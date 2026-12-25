package com.miladub.app.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersianTtsTextTest {

    @Test
    fun refusesTextWithoutPersianLetters() {
        assertEquals("", sanitize("Hello world, this is English."))
        assertEquals("", sanitize("   "))
        assertTrue(sanitize("سلام دنیا").isNotEmpty())
    }

    @Test
    fun splitsLongPersianTextIntoShortChunks() {
        val sentence = "این یک جمله فارسی طولانی برای آزمایش تقسیم متن است و باید به بخش‌های کوتاه تقسیم شود. "
        val chunks = splitForTts(sentence.repeat(6))
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 180 })
        assertTrue(chunks.none { it.isBlank() })
    }

    @Test
    fun keepsShortSentenceWhole() {
        val chunks = splitForTts("سلام، حالت چطوره؟")
        assertEquals(listOf("سلام، حالت چطوره؟"), chunks)
        assertFalse(chunks.isEmpty())
    }
}
