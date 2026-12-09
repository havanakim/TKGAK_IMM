package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class JournalMeasurementKeysTest {
    @Test
    fun storedHmiNamesResolveToTheRegistrationCells() {
        val examples = mapOf(
            "INJECT_5_PRESSURE" to "IP5",
            "METER_4_SPEED" to "RV4",
            "HOLD_1_PRESSURE" to "HP1",
            "HOLD_1_TIME" to "HT1",
            "MBP2" to "BP2",
            "MR3" to "RV3",
            "MS5" to "S5",
            "MS0" to "S0",
            "MS6" to "MS6",
            "ip5" to "IP5",
            "metering_RV5" to "metering_RV5",
            "SUCKBACK_1_SPEED" to "SUCKBACK_1_SPEED"
        )
        examples.forEach { (raw, expected) -> assertEquals(raw, expected, JournalMeasurementKeys.formKey(raw)) }
    }
}
