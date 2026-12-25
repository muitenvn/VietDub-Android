package com.example

import com.example.data.media.LiveDubTimelineHelper
import com.example.domain.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDubTimelineHelperTest {

    private val sampleCues = listOf(
        SubtitleCue(index = 0, startMs = 1_000L, endMs = 3_000L, originalText = "Hello", translatedText = "Xin chào"),
        SubtitleCue(index = 1, startMs = 2_500L, endMs = 5_000L, originalText = "Wait", translatedText = "Khoan đã"),
        SubtitleCue(index = 2, startMs = 8_000L, endMs = 10_000L, originalText = "Let's go", translatedText = "Đi thôi"),
    )

    @Test
    fun findActiveCue_handlesEmptyNegativeGapsAndOverlap() {
        assertNull(LiveDubTimelineHelper.findActiveCue(1_500L, emptyList()))
        assertNull(LiveDubTimelineHelper.findActiveCue(-100L, sampleCues))
        assertNull(LiveDubTimelineHelper.findActiveCue(500L, sampleCues))
        assertNull(LiveDubTimelineHelper.findActiveCue(6_000L, sampleCues))

        assertEquals(0, LiveDubTimelineHelper.findActiveCue(1_500L, sampleCues)?.index)
        // Overlapping range prefers latest cue
        assertEquals(1, LiveDubTimelineHelper.findActiveCue(2_700L, sampleCues)?.index)
        assertEquals(2, LiveDubTimelineHelper.findActiveCue(8_000L, sampleCues)?.index)
        assertEquals(2, LiveDubTimelineHelper.findActiveCue(10_000L, sampleCues)?.index)
    }

    @Test
    fun computeOriginalVolume_ducksWhileSpeakingAndRampsSmoothlyOnRelease() {
        val duck = 0.2f
        val releaseMs = 500L

        assertEquals(
            duck,
            LiveDubTimelineHelper.computeOriginalVolume(duck, isDubSpeaking = true, lastDubEndMs = 1_000L, currentPosMs = 2_000L, releaseMs = releaseMs),
            0.0001f,
        )
        assertEquals(
            1.0f,
            LiveDubTimelineHelper.computeOriginalVolume(duck, isDubSpeaking = false, lastDubEndMs = null, currentPosMs = 2_000L, releaseMs = releaseMs),
            0.0001f,
        )
        // Seek backward before lastDubEndMs resets cleanly to full original volume
        assertEquals(
            1.0f,
            LiveDubTimelineHelper.computeOriginalVolume(duck, isDubSpeaking = false, lastDubEndMs = 5_000L, currentPosMs = 2_000L, releaseMs = releaseMs),
            0.0001f,
        )
        // Halfway through release window
        assertEquals(
            0.6f,
            LiveDubTimelineHelper.computeOriginalVolume(duck, isDubSpeaking = false, lastDubEndMs = 3_000L, currentPosMs = 3_250L, releaseMs = releaseMs),
            0.0001f,
        )
        // After release window
        assertEquals(
            1.0f,
            LiveDubTimelineHelper.computeOriginalVolume(duck, isDubSpeaking = false, lastDubEndMs = 3_000L, currentPosMs = 3_500L, releaseMs = releaseMs),
            0.0001f,
        )
        // Clamps out-of-range duck volume and tiny release window
        assertEquals(
            0.0f,
            LiveDubTimelineHelper.computeOriginalVolume(-0.5f, isDubSpeaking = true, lastDubEndMs = null, currentPosMs = 0L, releaseMs = 10L),
            0.0001f,
        )
        assertEquals(
            0.5f,
            LiveDubTimelineHelper.computeOriginalVolume(0.0f, isDubSpeaking = false, lastDubEndMs = 1_000L, currentPosMs = 1_050L, releaseMs = 10L),
            0.0001f,
        )
    }

    @Test
    fun shouldAutoPauseAtCueEnd_triggersOnNormalCrossingAndIgnoresLargeSeek() {
        val cue = sampleCues.first() // 1000..3000
        assertFalse(LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(2_900L, 3_050L, cue, autoPauseEnabled = false))
        assertTrue(LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(2_900L, 3_000L, cue, autoPauseEnabled = true))
        assertFalse(LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(3_000L, 3_100L, cue, autoPauseEnabled = true))
        // Rewind or unchanged position
        assertFalse(LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(3_100L, 2_900L, cue, autoPauseEnabled = true))
        // Large forward seek should not pause
        assertFalse(LiveDubTimelineHelper.shouldAutoPauseAtCueEnd(1_000L, 3_500L, cue, autoPauseEnabled = true))
    }

    @Test
    fun findNextAndPreviousCueStartMs_navigatesProperly() {
        assertEquals(1_000L, LiveDubTimelineHelper.findNextCueStartMs(0L, sampleCues))
        assertEquals(2_500L, LiveDubTimelineHelper.findNextCueStartMs(1_000L, sampleCues))
        assertEquals(8_000L, LiveDubTimelineHelper.findNextCueStartMs(3_000L, sampleCues))
        assertNull(LiveDubTimelineHelper.findNextCueStartMs(8_000L, sampleCues))

        // Inside cue after 1.2s jumps back to start of active cue
        assertEquals(8_000L, LiveDubTimelineHelper.findPreviousCueStartMs(9_500L, sampleCues))
        // Right at start of cue jumps to previous cue
        assertEquals(2_500L, LiveDubTimelineHelper.findPreviousCueStartMs(8_100L, sampleCues))
        // Near start of first cue stays at first cue
        assertEquals(1_000L, LiveDubTimelineHelper.findPreviousCueStartMs(1_100L, sampleCues))
        assertNull(LiveDubTimelineHelper.findPreviousCueStartMs(1_000L, emptyList()))
    }
}
