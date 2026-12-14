package com.dacia.dokkeranalyse.domain

import java.util.Locale

/**
 * Parses standard OBD-II (Mode 03 / Mode 07) and UDS (Service 19 02 / KWP 17)
 * Diagnostic Trouble Code (DTC) responses from ELM327 adapters.
 */
object DtcParser {

    /**
     * Parses standard OBD-II Mode 03 ("43...") or Mode 07 ("47...") hex response.
     * Supports both ISO 15765 CAN format (with leading DTC count byte) and raw 2-byte pairs.
     */
    fun parseStandardObdDtcs(rawResponse: String, expectedModeHex: String): List<String> {
        val hex = cleanHexPayload(rawResponse)
        if (hex.isEmpty()) return emptyList()

        val idx = hex.indexOf(expectedModeHex.uppercase(Locale.ROOT))
        if (idx == -1) return emptyList()

        var data = hex.substring(idx + 2)
        if (data.length < 4) return emptyList()

        // On ISO 15765-4 CAN (Dacia Dokker 11-bit 500kbps), byte 0 after 43/47 is the DTC count
        // when total remaining bytes is odd (e.g. 43 01 05 30 -> count=1, DTC=0530 -> P0530)
        // or when the first byte matches (remainingBytes - 1) / 2.
        val byteCount = data.length / 2
        if (byteCount >= 1) {
            val firstByte = data.substring(0, 2).toIntOrNull(16) ?: 0
            if (byteCount % 2 == 1 && firstByte * 2 == byteCount - 1) {
                data = data.substring(2)
            } else if (byteCount == 1 && firstByte == 0) {
                return emptyList()
            }
        }

        val codes = mutableListOf<String>()
        var i = 0
        while (i + 3 < data.length) {
            val word = data.substring(i, i + 4)
            if (word != "0000") {
                decodeTwoByteDtc(word)?.let { codes.add(it) }
            }
            i += 4
        }
        return codes.distinct()
    }

    /**
     * Parses UDS ReadDTCInformation response (59 02 <availabilityMask> <DTC_hi> <DTC_mid> <DTC_lo> <status> ...).
     * Formats each 3-byte UDS DTC as standard 2-byte code + FTB subtype (e.g. "P0530-16" or "9012-15") + status hex.
     */
    fun parseUds1902Dtcs(rawResponse: String): List<String> {
        val hex = cleanHexPayload(rawResponse)
        if (hex.isEmpty()) return emptyList()

        val idx = hex.indexOf("5902")
        if (idx == -1) return emptyList()

        // Skip "5902" + 1-byte statusAvailabilityMask (6 hex chars total)
        if (hex.length <= idx + 6) return emptyList()
        val recordsHex = hex.substring(idx + 6)

        val codes = mutableListOf<String>()
        var i = 0
        while (i + 7 < recordsHex.length) {
            val dtcHiMid = recordsHex.substring(i, i + 4)
            val dtcFtb = recordsHex.substring(i + 4, i + 6)
            val statusByte = recordsHex.substring(i + 6, i + 8)
            if (dtcHiMid != "0000" || dtcFtb != "00") {
                val base = decodeTwoByteDtc(dtcHiMid) ?: dtcHiMid
                codes.add("$base-$dtcFtb(st:$statusByte)")
            }
            i += 8
        }
        return codes.distinct()
    }

    /**
     * Parses KWP2000 ReadDTCByStatus response (57 <count> <DTC_hi> <DTC_lo> <status> ...).
     */
    fun parseKwp17Dtcs(rawResponse: String): List<String> {
        val hex = cleanHexPayload(rawResponse)
        if (hex.isEmpty()) return emptyList()

        val idx = hex.indexOf("57")
        if (idx == -1 || hex.length <= idx + 4) return emptyList()

        val count = hex.substring(idx + 2, idx + 4).toIntOrNull(16) ?: return emptyList()
        if (count == 0) return emptyList()

        val recordsHex = hex.substring(idx + 4)
        val codes = mutableListOf<String>()
        var i = 0
        var parsed = 0
        while (i + 5 < recordsHex.length && parsed < count) {
            val dtcWord = recordsHex.substring(i, i + 4)
            val status = recordsHex.substring(i + 4, i + 6)
            if (dtcWord != "0000") {
                val base = decodeTwoByteDtc(dtcWord) ?: dtcWord
                codes.add("$base(st:$status)")
            }
            i += 6
            parsed++
        }
        return codes.distinct()
    }

    fun decodeTwoByteDtc(fourHexChars: String): String? {
        if (fourHexChars.length != 4) return null
        val firstNibble = fourHexChars[0].digitToIntOrNull(16) ?: return null
        val prefix = when ((firstNibble shr 2) and 0x03) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            3 -> 'U'
            else -> 'P'
        }
        val secondChar = (firstNibble and 0x03).toString()
        return "$prefix$secondChar${fourHexChars.substring(1).uppercase(Locale.ROOT)}"
    }

    private fun cleanHexPayload(rawResponse: String): String {
        val lines = rawResponse
            .replace("\r", "\n")
            .split("\n")
            .map { it.trim().uppercase(Locale.ROOT) }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("AT") &&
                    !line.startsWith("SEARCHING") &&
                    !line.startsWith("STOPPED") &&
                    !line.startsWith("NO DATA") &&
                    !line.startsWith("UNABLE") &&
                    !line.startsWith("ERROR") &&
                    !line.startsWith("TIMEOUT") &&
                    !line.startsWith("?") &&
                    line != "OK" &&
                    line != ">"
            }

        val sb = StringBuilder()
        for (line in lines) {
            // Strip ISO-TP multi-frame indices like "0:", "1:", "2:" and length line (e.g. "00E" on first line)
            val withoutIdx = line.replace(Regex("^[0-9A-F]:"), "").trim()
            val noSpaces = withoutIdx.replace(" ", "")
            if (noSpaces.startsWith("7F")) return ""
            // Skip standalone 3-char ISO-TP total byte length header lines (e.g. "00A", "012")
            if (noSpaces.length == 3 && !line.contains(":")) continue
            if (noSpaces.all { it in '0'..'9' || it in 'A'..'F' }) {
                sb.append(noSpaces)
            }
        }
        return sb.toString()
    }
}
