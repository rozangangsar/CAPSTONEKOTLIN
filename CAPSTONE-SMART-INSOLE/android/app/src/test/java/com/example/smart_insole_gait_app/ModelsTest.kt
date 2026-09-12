package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelsTest {
    @Test
    fun calculatesPressureSummary() {
        val pressure = FootPressure(mapOf("p1" to 10.0, "p2" to 20.0), heel = 30.0, toe = 40.0)

        assertEquals(15.0, pressure.averagePressure, 0.0001)
        assertEquals(20.0, pressure.peakPressure, 0.0001)
    }
}
