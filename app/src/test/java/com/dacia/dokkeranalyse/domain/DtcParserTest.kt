package com.dacia.dokkeranalyse.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DtcParserTest {

    @Test
    fun `parses ISO-TP CAN Mode 03 stored DTC with count byte`() {
        // 43 01 05 30 -> 1 DTC: 0530 = P0530 (A/C Refrigerant Pressure Sensor Circuit)
        val dtcs = DtcParser.parseStandardObdDtcs("43 01 05 30", "43")
        assertEquals(listOf("P0530"), dtcs)
    }

    @Test
    fun `parses zero DTCs cleanly`() {
        val dtcs = DtcParser.parseStandardObdDtcs("43 00", "43")
        assertTrue(dtcs.isEmpty())
    }

    @Test
    fun `parses UDS 1902FF multi-frame response`() {
        val raw = "00A\n0:5902FF0530162F\n1:90121560"
        val dtcs = DtcParser.parseUds1902Dtcs(raw)
        assertEquals(listOf("P0530-16(st:2F)", "B1012-15(st:60)"), dtcs)
    }

    @Test
    fun `parses KWP 17FF00 response`() {
        val raw = "57 01 05 30 60"
        val dtcs = DtcParser.parseKwp17Dtcs(raw)
        assertEquals(listOf("P0530(st:60)"), dtcs)
    }
}
