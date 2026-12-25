package com.miladub.app.pipeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DubProcessorTest {

    @Test
    fun filtersWhisperArtifactsOnSilenceAndNoise() {
        assertTrue(DubProcessor.looksLikeHallucination("H-h-h-h-h-h-h-h-", "nn"))
        assertTrue(DubProcessor.looksLikeHallucination("H-h-h-h-h-h-h-h-", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("[Music]", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("Thank you for watching!", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("Please subscribe to my channel", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("♪ ♪", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("you you you you you", "en"))
        assertTrue(DubProcessor.looksLikeHallucination("...", "en"))
    }

    @Test
    fun keepsRealSpeech() {
        assertFalse(DubProcessor.looksLikeHallucination("Hello, how are you?", "en"))
        assertFalse(DubProcessor.looksLikeHallucination("The meeting has been postponed until tomorrow.", "en"))
        assertFalse(DubProcessor.looksLikeHallucination("سلام، حالت چطوره؟", "fa"))
        assertFalse(DubProcessor.looksLikeHallucination("امروز هوا خیلی خوب است", "fa"))
        assertFalse(DubProcessor.looksLikeHallucination("Bonjour, comment allez-vous ?", "fr"))
    }
}
