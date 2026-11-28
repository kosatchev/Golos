package com.dimowner.audiorecorder.v2.editing

import org.junit.Assert.*
import org.junit.Test

class EncoderPrimingTest {
    @Test fun measuresSpeechProbeDelayDespiteGainAndNoise() {
        val rate = 8000
        val reference = EncoderPriming.probe(rate)
        val delay = 317
        val decoded = ShortArray(rate + delay) { index ->
            val value = reference.getOrNull(index - delay)?.toInt() ?: 0
            (value / 4 + ((index * 73) % 151) - 75).toShort()
        }
        assertEquals(delay.toLong(), EncoderPriming.delay(reference, decoded, rate))
    }

    @Test fun aDecoderThatAlreadyRemovesPrimingNeedsNoExtraTrim() {
        val reference = EncoderPriming.probe(8000)
        assertEquals(0L, EncoderPriming.delay(reference, reference, 8000))
    }

    @Test fun silentCalibrationIsRejectedInsteadOfInventingADelay() {
        assertThrows(IllegalArgumentException::class.java) {
            EncoderPriming.delay(EncoderPriming.probe(8000), ShortArray(8000), 8000)
        }
    }
}
