package com.example.smart_insole_gait_app

import org.junit.Assert.assertEquals
import org.junit.Test

class GaitFsmTest {
    private val config = GaitFsmConfig(minimumStableSamples = 2, minimumStateDurationNs = 0, eventRefractoryPeriodNs = 0)

    @Test fun normalContactSequenceProducesProposalEvents() {
        val fsm = GaitFsm(config)
        val events = mutableListOf<GaitEvent>()
        var timestamp = 0L
        listOf(ContactState.AIR, ContactState.HEEL_ONLY, ContactState.HEEL_MID, ContactState.FOOT_FLAT, ContactState.MID_FRONT, ContactState.FOREFOOT_ONLY, ContactState.TOE_ONLY, ContactState.AIR)
            .forEach { state -> repeat(2) { fsm.update(state, timestamp)?.let(events::add); timestamp += 10_000_000 } }
        assertEquals(listOf(GaitEvent.HES, GaitEvent.FOF, GaitEvent.HER, GaitEvent.TOF), events)
    }

    @Test fun footFlatToAirIsPreservedAsAbnormalTransition() {
        assertEquals(GaitEvent.TOF_WITHOUT_PUSH_OFF, transition(ContactState.FOOT_FLAT, ContactState.AIR))
    }

    @Test fun footFlatToHeelOnlyIsStanceShiftBack() {
        assertEquals(GaitEvent.STANCE_SHIFT_BACK, transition(ContactState.FOOT_FLAT, ContactState.HEEL_ONLY))
    }

    private fun transition(from: ContactState, to: ContactState): GaitEvent? {
        val fsm = GaitFsm(config)
        var timestamp = 0L
        repeat(2) { fsm.update(from, timestamp); timestamp += 10_000_000 }
        var result: GaitEvent? = null
        repeat(2) { result = fsm.update(to, timestamp) ?: result; timestamp += 10_000_000 }
        return result
    }
}
