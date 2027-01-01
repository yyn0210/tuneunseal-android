package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DspLogicTest {

    @Test
    fun presets_matchDesktopGainTables() {
        assertEquals(7, EQ_PRESETS.size)
        assertEquals(listOf("flat", "pop", "rock", "jazz", "classical", "bass_boost", "vocal"), EQ_PRESETS.map { it.id })
        assertEquals(listOf(1.5, 3.0, 4.0, 3.0, 1.0, -0.5, -1.0, 1.0, 2.5, 2.0), eqPreset("pop")!!.gainsDb)
        assertEquals(listOf(4.0, 3.5, 2.5, 0.5, -1.5, -1.0, 1.5, 3.0, 4.0, 4.0), eqPreset("rock")!!.gainsDb)
        assertEquals(listOf(7.0, 6.0, 4.0, 5.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0), eqPreset("bass_boost")!!.gainsDb)
    }

    @Test
    fun selectingPreset_updatesGainsAndId() {
        val pop = DspSettings().withEqPreset("pop")
        assertEquals("pop", pop.eqPreset)
        assertEquals(eqPreset("pop")!!.gainsDb, pop.eqGainsDb)
        // Unknown preset id is ignored (state stays valid/flat).
        val unknown = pop.withEqPreset("nope")
        assertEquals("pop", unknown.eqPreset)
        assertEquals(pop.eqGainsDb, unknown.eqGainsDb)
    }

    @Test
    fun manualBandChange_marksCustomUnlessMatchingPreset() {
        val custom = DspSettings().withEqBandGain(0, 3.0)
        assertEquals(CUSTOM_EQ_PRESET, custom.eqPreset)
        assertTrue(custom.isCustomPreset())
        assertEquals(3.0, custom.eqGainsDb[0], 0.0)

        // Second band change keeps custom.
        val custom2 = custom.withEqBandGain(1, -2.5)
        assertEquals(CUSTOM_EQ_PRESET, custom2.eqPreset)

        // Moving the band back to match a built-in preset selects that preset.
        val bass = DspSettings().withEqPreset("bass_boost")
        val tweaked = bass.withEqBandGain(0, 7.0)
        // No change -> still bass_boost.
        assertEquals("bass_boost", tweaked.eqPreset)
        val backToPop = DspSettings().withEqPreset("pop").withEqBandGain(0, 1.5)
        assertEquals("pop", backToPop.eqPreset)
    }

    @Test
    fun bandGain_isClampedAndIndexedSafely() {
        val high = DspSettings().withEqBandGain(4, 99.0)
        assertEquals(EQ_GAIN_MAX_DB, high.eqGainsDb[4], 0.0)
        val low = high.withEqBandGain(4, -99.0)
        assertEquals(EQ_GAIN_MIN_DB, low.eqGainsDb[4], 0.0)
        // Invalid index returns unchanged state.
        assertEquals(low, low.withEqBandGain(10, 1.0))
        assertEquals(low, low.withEqBandGain(-1, 1.0))
    }

    @Test
    fun loudnessAndReset_transforms() {
        val base = DspSettings().withEqPreset("rock").withLoudnessEnabled(true)
        assertTrue(base.loudnessEnabled)
        assertFalse(base.withEqEnabled(false).eqEnabled)
        val reset = base.resetToDefaults()
        assertEquals(defaultDspSettings(), reset)
        assertEquals("flat", reset.eqPreset)
        assertEquals(List(EQ_BAND_COUNT) { 0.0 }, reset.eqGainsDb)
        assertTrue(reset.eqEnabled)
        assertFalse(reset.loudnessEnabled)
        // Defaults bypass processing bit-exactly.
        assertFalse(reset.eqEffective())
    }

    @Test
    fun eqEffective_requiresEnabledAndNonZeroGain() {
        assertFalse(DspSettings().eqEffective())
        assertFalse(DspSettings().withEqBandGain(0, 3.0).withEqEnabled(false).eqEffective())
        assertTrue(DspSettings().withEqBandGain(0, 0.5).eqEffective())
    }

    @Test
    fun labels_formatFrequencyAndGain() {
        assertEquals(
            listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"),
            EQ_FREQUENCIES_HZ.map { eqFrequencyLabel(it) },
        )
        assertEquals("+3.0", formatEqGainDb(3.0))
        assertEquals("-1.5", formatEqGainDb(-1.5))
        assertEquals("0.0", formatEqGainDb(0.0))
        assertEquals("+12.0", formatEqGainDb(40.0))
        assertEquals("-12.0", formatEqGainDb(-40.0))
    }
}
