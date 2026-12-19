package com.daraza.app.domain

import com.daraza.app.domain.model.TextSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSizeTest {

    @Test fun storageValuesAreStable() {
        assertEquals("standard", TextSize.STANDARD.storageValue)
        assertEquals("large", TextSize.LARGE.storageValue)
        assertEquals("extra_large", TextSize.EXTRA_LARGE.storageValue)
    }

    @Test fun everySizeRoundTripsThroughStorage() {
        TextSize.entries.forEach { assertEquals(it, TextSize.fromStorageValue(it.storageValue)) }
    }

    @Test fun missingOrUnknownFallsBackToStandard() {
        assertEquals(TextSize.STANDARD, TextSize.fromStorageValue(null))
        assertEquals(TextSize.STANDARD, TextSize.fromStorageValue("huge"))
    }

    @Test fun sizesGetStrictlyBigger() {
        assertTrue(TextSize.STANDARD.multiplier < TextSize.LARGE.multiplier)
        assertTrue(TextSize.LARGE.multiplier < TextSize.EXTRA_LARGE.multiplier)
    }

    @Test fun standardLeavesTheSystemScaleUntouched() {
        assertEquals(1.0f, TextSize.STANDARD.effectiveFontScale(1.0f), 0.0001f)
        assertEquals(1.3f, TextSize.STANDARD.effectiveFontScale(1.3f), 0.0001f)
    }

    @Test fun largerSizesMultiplyTheSystemScale() {
        assertEquals(1.3f, TextSize.EXTRA_LARGE.effectiveFontScale(1.0f), 0.0001f)
        assertEquals(1.15f * 1.15f, TextSize.LARGE.effectiveFontScale(1.15f), 0.0001f)
    }

    @Test fun scaleIsCappedSoLayoutsDoNotBreak() {
        assertEquals(2.0f, TextSize.EXTRA_LARGE.effectiveFontScale(1.8f), 0.0001f)
        // If the device itself is already above the cap, we don't shrink it.
        assertEquals(2.3f, TextSize.EXTRA_LARGE.effectiveFontScale(2.3f), 0.0001f)
    }
}
