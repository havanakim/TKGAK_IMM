package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class MachineCodeTest {
    @Test
    fun renamesOnlyOldCodes() {
        assertEquals("CPS01", MachineCode.current("C01"))
        assertEquals("CPS16", MachineCode.current("C16"))
        assertEquals("PBS01", MachineCode.current("P01"))
        assertEquals("PBS12", MachineCode.current("P12"))
        for (same in listOf("", "C00", "C17", "CP3", "CP14", "P13", "CPS05", "PBS06")) assertEquals(same, MachineCode.current(same))
    }

    @Test
    fun renamesOnlyTheMachineInsideJson() {
        assertEquals("""{"HMI":"C","MACHINE":"CPS05","ROUND":2,"NOTE":"C05","FIELDS":{"C05":"1"}}""",
            MachineCode.currentJson("""{"HMI":"C","MACHINE":"C05","ROUND":2,"NOTE":"C05","FIELDS":{"C05":"1"}}"""))
        assertEquals("""{"machine" : "CPS12"}""", MachineCode.currentJson("""{"machine" : "C12"}"""))
        assertEquals("""{"HMI":"P","MACHINE":"PBS06"}""", MachineCode.currentJson("""{"HMI":"P","MACHINE":"P06"}"""))
        val new = """{"MACHINE":"CPS05"}"""
        assertEquals(new, MachineCode.currentJson(new))
    }
}
