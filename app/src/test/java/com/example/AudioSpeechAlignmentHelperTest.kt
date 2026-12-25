package com.example

import com.example.data.media.AudioSpeechAlignmentHelper
import com.example.data.media.CueTimingWindow
import com.example.data.media.LiveDubTimelineHelper
import com.example.domain.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSpeechAlignmentHelperTest {

    @Test
    fun computeExactCompressionFactor_hasNoUpperCapAndSkipsShortAudio() {
        assertEquals(1.0f, AudioSpeechAlignmentHelper.computeExactCompressionFactor(900L, 1_000L), 0.001f)
        assertEquals(1.0f, AudioSpeechAlignmentHelper.computeExactCompressionFactor(1_030L, 1_000L), 0.001f)
        assertEquals(2.0f, AudioSpeechAlignmentHelper.computeExactCompressionFactor(2_000L, 1_000L), 0.001f)
        // Đảm bảo không giới hạn trần tốc độ 2x/3x/4x
        assertEquals(5.0f, AudioSpeechAlignmentHelper.computeExactCompressionFactor(5_000L, 1_000L), 0.001f)
    }

    @Test
    fun findSpeechBoundsFromRmsEnvelope_trimsLeadingAndTrailingSilence() {
        // 150 frames * 20ms = 3000ms
        val rms = FloatArray(150) { 0.005f } // nền yên tĩnh
        // Tiếng nói thật chỉ nằm từ 1000ms (frame 50) đến 2200ms (frame 110)
        for (i in 50 until 110) {
            rms[i] = 0.28f
        }
        val refined = AudioSpeechAlignmentHelper.findSpeechBoundsFromRmsEnvelope(
            rmsByFrame = rms,
            frameMs = 20L,
            windowStartMs = 600L,
            windowEndMs = 2_600L,
        )
        assertTrue(refined.refinedByAudio)
        assertTrue(refined.startMs in 900L..1_020L)
        assertTrue(refined.endMs in 2_180L..2_300L)
    }

    @Test
    fun findSpeechBoundsFromRmsEnvelope_fallsBackWhenAudioIsFlat() {
        val flat = FloatArray(120) { 0.008f }
        val res = AudioSpeechAlignmentHelper.findSpeechBoundsFromRmsEnvelope(
            rmsByFrame = flat,
            frameMs = 20L,
            windowStartMs = 500L,
            windowEndMs = 2_000L,
        )
        assertFalse(res.refinedByAudio)
        assertEquals(500L, res.startMs)
        assertEquals(2_000L, res.endMs)
    }

    @Test
    fun findActiveCueWithWindows_usesAudioRefinedBounds() {
        val cues = listOf(
            SubtitleCue(index = 0, startMs = 500L, endMs = 2_500L, originalText = "Hi", translatedText = "Chào"),
        )
        val windows = mapOf(
            0 to CueTimingWindow(startMs = 1_100L, endMs = 2_200L, refinedByAudio = true)
        )
        // Lúc 700ms chưa tới đoạn có tiếng nói thật -> trả về null
        assertEquals(null, LiveDubTimelineHelper.findActiveCueWithWindows(700L, cues, windows))
        // Lúc 1200ms đúng đoạn có tiếng nói thật -> trả về cue 0
        assertEquals(0, LiveDubTimelineHelper.findActiveCueWithWindows(1_200L, cues, windows)?.index)
    }
}
