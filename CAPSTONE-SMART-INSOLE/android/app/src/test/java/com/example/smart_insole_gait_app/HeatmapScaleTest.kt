package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Test

class HeatmapScaleTest {
    @Test fun smallSignalsUseFullColorRange() {
        val maximum = heatmapMaximum(listOf(null, 10.0, 40.0, 20.0))
        assertEquals(40.0, maximum, 0.0)
        assertEquals(1f, heatmapStrength(40.0, maximum), 0f)
        assertEquals(.25f, heatmapStrength(10.0, maximum), 0f)
    }

    @Test fun sharedScaleTracksCurrentMaximumOnEitherFoot() {
        val left = listOf(10.0, 20.0)
        assertEquals(.1f, heatmapStrength(20.0, heatmapMaximum(left + listOf(200.0))), 0f)
        assertEquals(1f, heatmapStrength(20.0, heatmapMaximum(left + listOf(0.0))), 0f)
    }

    @Test fun absentZeroNegativeAndNonFiniteValuesHaveNoPressureColor() {
        val values = listOf(null, 0.0, -10.0, Double.NaN, Double.POSITIVE_INFINITY)
        assertEquals(0.0, heatmapMaximum(values), 0.0)
        values.forEach { assertEquals(0f, heatmapStrength(it, 0.0), 0f) }
        assertEquals(0f, heatmapStrength(-10.0, 20.0), 0f)
        assertEquals(0f, heatmapStrength(Double.NaN, 20.0), 0f)
    }
}
