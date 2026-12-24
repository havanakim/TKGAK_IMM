package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class MachineNoTest {
    @Test
    fun readsMachineNumberFromStoredJson() {
        assertEquals("CPS05", CaptureSaveRepository.machineNo("""{"SCREEN":"CP14호기","MACHINE":"CPS05","FIELDS":{}}"""))
        assertEquals("CPS16", CaptureSaveRepository.machineNo("""{"MACHINE" : "CPS16"}"""))
        // A draft saved before the picker existed has none and is stored with the menu code in MACHINE_CODE.
        assertEquals(null, CaptureSaveRepository.machineNo("""{"SCREEN":"CP3호기","MACHINE":"CP3","FIELDS":{}}"""))
        // Outside CPS01~CPS16 is never written to the column.
        assertEquals(null, CaptureSaveRepository.machineNo("""{"MACHINE":"CPS17"}"""))
        assertEquals(null, CaptureSaveRepository.machineNo("""{"MACHINE":"CPS00"}"""))
        assertEquals((1..16).map { "CPS%02d".format(it) }, MachineNoPicker.numbers)
    }
}
