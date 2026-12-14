package com.dacia.dokkeranalyse.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.dacia.dokkeranalyse.model.DriveEventRecord
import com.dacia.dokkeranalyse.model.DtcScanSnapshot
import com.dacia.dokkeranalyse.model.SavedDriveLog
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash-safe drive logger that streams live OBD2 telemetry rows straight to disk (flushed every row)
 * and finalizes an AI-ready CSV report in both app storage (for FileProvider sharing to Gemini)
 * and the phone's public Downloads/DokkerAnalyse folder.
 */
class DriveLogManager(private val context: Context) {

    private var activeRawFile: File? = null
    private var activeWriter: BufferedWriter? = null
    private var activeFileName: String = ""
    private var sessionStartMs: Long = 0L
    private var sessionStartIso: String = ""
    private var startDtcs: DtcScanSnapshot? = null
    private var rowCount: Int = 0
    private var minAcPress: Double? = null
    private var maxAcPress: Double? = null
    private var maxSpeedKmh: Double? = null
    private var acReqZeroCount: Int = 0
    private var acPermZeroCount: Int = 0
    private var acReqWasOn: Boolean = false
    private var acReqDropsAfterOn: Int = 0
    private var acPermWasOn: Boolean = false
    private var acPermDropsAfterOn: Int = 0
    private val recordedEvents = mutableListOf<DriveEventRecord>()

    private fun getLogsDir(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        val dir = File(base, "drive_logs")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @Synchronized
    fun startSession(startDtcSnapshot: DtcScanSnapshot?): String {
        closeWriterQuietly()

        sessionStartMs = System.currentTimeMillis()
        val fileTs = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date(sessionStartMs))
        sessionStartIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(Date(sessionStartMs))
        activeFileName = "dokker_ac_$fileTs.csv"
        startDtcs = startDtcSnapshot
        rowCount = 0
        minAcPress = null
        maxAcPress = null
        maxSpeedKmh = null
        acReqZeroCount = 0
        acPermZeroCount = 0
        acReqWasOn = false
        acReqDropsAfterOn = 0
        acPermWasOn = false
        acPermDropsAfterOn = 0
        recordedEvents.clear()

        val rawTempFile = File(getLogsDir(), "${activeFileName}.tmp")
        activeRawFile = rawTempFile
        activeWriter = BufferedWriter(FileWriter(rawTempFile, false)).apply {
            write(CSV_COLUMNS)
            newLine()
            flush()
        }
        return activeFileName
    }

    @Synchronized
    fun appendRow(
        acPressBar: Double?,
        acReq: Int?,
        acPerm: Int?,
        acStat2091Hex: String?,
        speedKmh: Double?,
        rpm: Double?,
        engineLoadPct: Double?,
        coolantC: Double?,
        intakeC: Double?,
        voltageV: Double?,
        eventMarker: String = ""
    ): Int {
        val writer = activeWriter ?: return rowCount
        val nowMs = System.currentTimeMillis()
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT).format(Date(nowMs))
        val elapsedSec = ((nowMs - sessionStartMs).coerceAtLeast(0L)) / 1000.0

        if (acPressBar != null) {
            minAcPress = minAcPress?.let { minOf(it, acPressBar) } ?: acPressBar
            maxAcPress = maxAcPress?.let { maxOf(it, acPressBar) } ?: acPressBar
        }
        if (speedKmh != null) {
            maxSpeedKmh = maxSpeedKmh?.let { maxOf(it, speedKmh) } ?: speedKmh
        }
        if (acReq == 1) {
            acReqWasOn = true
        } else if (acReq == 0) {
            acReqZeroCount++
            if (acReqWasOn) {
                acReqDropsAfterOn++
                acReqWasOn = false
            }
        }
        if (acPerm == 1) {
            acPermWasOn = true
        } else if (acPerm == 0) {
            acPermZeroCount++
            if (acPermWasOn) {
                acPermDropsAfterOn++
                acPermWasOn = false
            }
        }

        val line = listOf(
            iso,
            String.format(Locale.ROOT, "%.1f", elapsedSec),
            acPressBar?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "",
            acReq?.toString() ?: "",
            acPerm?.toString() ?: "",
            acStat2091Hex ?: "",
            speedKmh?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "",
            rpm?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "",
            engineLoadPct?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "",
            coolantC?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "",
            intakeC?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "",
            voltageV?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "",
            eventMarker.replace(",", ";")
        ).joinToString(",")

        writer.write(line)
        writer.newLine()
        writer.flush()
        rowCount++
        return rowCount
    }

    @Synchronized
    fun recordEvent(code: String, label: String): DriveEventRecord {
        val nowMs = System.currentTimeMillis()
        val iso = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(nowMs))
        val elapsedSec = ((nowMs - sessionStartMs).coerceAtLeast(0L)) / 1000L
        val record = DriveEventRecord(
            timestampIso = iso,
            elapsedSeconds = elapsedSec,
            code = code,
            label = label
        )
        recordedEvents.add(record)
        return record
    }

    @Synchronized
    fun finishSession(endDtcSnapshot: DtcScanSnapshot?): SavedDriveLog? {
        closeWriterQuietly()
        val rawFile = activeRawFile ?: return null
        if (!rawFile.exists()) return null

        val endMs = System.currentTimeMillis()
        val endIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(Date(endMs))
        val durationSec = ((endMs - sessionStartMs).coerceAtLeast(0L)) / 1000L

        val finalFile = File(getLogsDir(), activeFileName)
        val header = buildAiReadyHeader(
            startIso = sessionStartIso,
            endIso = endIso,
            durationSec = durationSec,
            startDtc = startDtcs,
            endDtc = endDtcSnapshot
        )

        BufferedWriter(FileWriter(finalFile, false)).use { out ->
            out.write(header)
            rawFile.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    out.write(line)
                    out.newLine()
                }
            }
            out.flush()
        }
        runCatching { rawFile.delete() }

        val publicPath = exportToPublicDownloads(finalFile, activeFileName)
        val dtcCombined = buildString {
            val startTxt = startDtcs?.toShortSummary() ?: "N/A"
            val endTxt = endDtcSnapshot?.toShortSummary() ?: "N/A"
            if (startTxt == endTxt) {
                append(startTxt)
            } else {
                append("Start: $startTxt | End: $endTxt")
            }
        }

        val sizeKb = ((finalFile.length() + 1023L) / 1024L).coerceAtLeast(1L)
        activeRawFile = null

        return SavedDriveLog(
            fileName = activeFileName,
            internalFilePath = finalFile.absolutePath,
            publicDisplayPath = publicPath,
            createdAtDisplay = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(Date(endMs)),
            durationSeconds = durationSec,
            sampleCount = rowCount,
            eventCount = recordedEvents.size,
            dtcSummary = dtcCombined,
            sizeKb = sizeKb
        )
    }

    fun listRecentLogs(): List<SavedDriveLog> {
        val dir = getLogsDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".csv") }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()

        return files.take(10).map { f ->
            val sizeKb = ((f.length() + 1023L) / 1024L).coerceAtLeast(1L)
            val createdStr = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(Date(f.lastModified()))
            var samples = 0
            var duration = 0L
            var events = 0
            var dtcSummary = "See file"
            runCatching {
                f.bufferedReader().useLines { lines ->
                    for (line in lines.take(45)) {
                        when {
                            line.startsWith("# Duration_Seconds:") ->
                                duration = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                            line.startsWith("# Total_Samples:") ->
                                samples = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            line.startsWith("# Driver_Events_Count:") ->
                                events = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            line.startsWith("# End_DTC_Summary:") ->
                                dtcSummary = line.substringAfter(":").trim()
                        }
                    }
                }
            }
            SavedDriveLog(
                fileName = f.name,
                internalFilePath = f.absolutePath,
                publicDisplayPath = "Downloads/DokkerAnalyse/${f.name}",
                createdAtDisplay = createdStr,
                durationSeconds = duration,
                sampleCount = samples,
                eventCount = events,
                dtcSummary = dtcSummary,
                sizeKb = sizeKb
            )
        }
    }

    fun buildGeminiAnalysisPrompt(log: SavedDriveLog): String = buildString {
        appendLine("Please analyze the attached OBD2 drive log CSV (${log.fileName}) from my 2014 Dacia Dokker 1.5 dCi 75 PS (HSN 8212 / TSN ABO000766, Engine K9K 612, Manual A/C).")
        appendLine()
        appendLine("Symptom: When I switch A/C ON, it cools normally for ~5 minutes and then stops cooling completely. Refrigerant was serviced 3 months ago with no leaks found.")
        appendLine()
        appendLine("Please perform a root-cause diagnosis using the logged telemetry, driver event markers (especially AIR_TURNED_WARM), and start/end DTC scan:")
        appendLine("1. Check whether `ac_req_evap` (DID 222229) dropped from 1 to 0 before cooling stopped (points to Evaporator Sensor 277230127R tripping early or cabin switch/fan issue).")
        appendLine("2. Check whether `ac_press_bar` (DID 22222A) spiked >23-27 bar (especially at low `speed_kmh`) causing `ac_perm_ecu` (DID 222092) to drop to 0 (points to dead radiator fan low-speed resistor or R134a overfill above 475g).")
        appendLine("3. Check whether BOTH `ac_req_evap=1` AND `ac_perm_ecu=1` stayed active while `ac_press_bar` dropped back to resting ~5-6 bar (points to compressor magnetic clutch air gap / warm coil or engine-bay A/C relay dropping out).")
        appendLine("4. Check `ac_stat_2091_hex`, `rpm`, `engine_load_pct`, `coolant_c`, `intake_c`, `voltage_v`, and any Start/End DTCs in the header for additional clues.")
        appendLine()
        append("Give me a clear timeline of what happened, the most likely root cause with confidence level, and concrete next repair steps.")
    }

    private fun buildAiReadyHeader(
        startIso: String,
        endIso: String,
        durationSec: Long,
        startDtc: DtcScanSnapshot?,
        endDtc: DtcScanSnapshot?
    ): String = buildString {
        appendLine("# === DACIA DOKKER A/C DIAGNOSTIC DRIVE LOG (DokkerAnalyse v2.0) ===")
        appendLine("# Vehicle: Dacia Dokker 1.5 dCi 75 PS (55 kW) | Year: 2014 | HSN: 8212 | TSN: ABO000766")
        appendLine("# Platform/ECUs: X67 / K9K 612 Engine ECU (7E0/7E8, KWP/UDS 10C0) + UCH T4_VS_BCM (745/765, UDS 1003)")
        appendLine("# Climate System: Manual A/C (Evaporator NTC thermistor 277230127R gates AC Req 222229)")
        appendLine("# Reported Symptom: A/C cools well for ~5 minutes, then stops cooling completely. Refrigerant serviced 3 months ago, no leaks.")
        appendLine("# Session_Start: $startIso")
        appendLine("# Session_End: $endIso")
        appendLine("# Duration_Seconds: $durationSec")
        appendLine("# Total_Samples: $rowCount")
        appendLine("# AC_Press_Min_Max_bar: ${minAcPress?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "N/A"} .. ${maxAcPress?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "N/A"}")
        appendLine("# Max_Speed_kmh: ${maxSpeedKmh?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "N/A"}")
        appendLine("# AC_Req_Drops_After_ON: $acReqDropsAfterOn (total 0 samples: $acReqZeroCount)")
        appendLine("# AC_Perm_Drops_After_ON: $acPermDropsAfterOn (total 0 samples: $acPermZeroCount)")
        appendLine("# Driver_Events_Count: ${recordedEvents.size}")
        if (recordedEvents.isNotEmpty()) {
            appendLine("# Driver_Events_Timeline: ${recordedEvents.joinToString(" | ") { "${it.elapsedSeconds}s (${it.timestampIso}): ${it.code}" }}")
        }
        appendLine("# --- Start-of-Drive DTC Scan ---")
        appendLine("# Start_DTC_Summary: ${startDtc?.toShortSummary() ?: "Not scanned"}")
        appendLine("# Start_7E0_Mode03_Stored: ${startDtc?.obdStoredCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"}")
        appendLine("# Start_7E0_Mode07_Pending: ${startDtc?.obdPendingCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"}")
        appendLine("# Start_7E0_UDS_1902FF: ${startDtc?.engineUdsCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"} | RAW=${startDtc?.engineUdsRaw?.replace("\n", " ") ?: ""}")
        appendLine("# Start_745_UCH_1902FF: ${startDtc?.uchUdsCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"} | RAW=${startDtc?.uchUdsRaw?.replace("\n", " ") ?: ""}")
        appendLine("# --- End-of-Drive DTC Scan ---")
        appendLine("# End_DTC_Summary: ${endDtc?.toShortSummary() ?: "Not scanned"}")
        appendLine("# End_7E0_Mode03_Stored: ${endDtc?.obdStoredCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"}")
        appendLine("# End_7E0_Mode07_Pending: ${endDtc?.obdPendingCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"}")
        appendLine("# End_7E0_UDS_1902FF: ${endDtc?.engineUdsCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"} | RAW=${endDtc?.engineUdsRaw?.replace("\n", " ") ?: ""}")
        appendLine("# End_745_UCH_1902FF: ${endDtc?.uchUdsCodes?.joinToString(";")?.ifEmpty { "NONE" } ?: "N/A"} | RAW=${endDtc?.uchUdsRaw?.replace("\n", " ") ?: ""}")
        appendLine("# --- Column Guide ---")
        appendLine("# ac_press_bar = 7E0 DID 22222A (PR037 High-Side Refrigerant Pressure, bar; resting ~5-6 bar, cooling 8-18 bar, cutoff >24-27 bar)")
        appendLine("# ac_req_evap  = 7E0 DID 222229 (ET018 Cabin A/C Switch & Evaporator Thermistor Request; 1=ON/OK, 0=OFF or Evap Cutoff)")
        appendLine("# ac_perm_ecu  = 7E0 DID 222092 (ET116 Engine ECU Compressor Clutch Permission; 1=Allowed, 0=Inhibited)")
        appendLine("# ac_stat_2091_hex = 7E0 DID 222091 (Raw A/C & Cooling Fan Status Bitmask Byte)")
        appendLine("# speed_kmh = 010D | rpm = 010C | engine_load_pct = 0104 | coolant_c = 0105 | intake_c = 010F | voltage_v = ELM327 ATRV")
        appendLine("# event_marker = Driver-tapped markers (AIR_IS_COLD, AIR_TURNED_WARM, TOGGLED_AC_BUTTON, BT_RECONNECTED)")
    }

    private fun exportToPublicDownloads(sourceFile: File, fileName: String): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DokkerAnalyse")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    "Downloads/DokkerAnalyse/$fileName"
                } else {
                    sourceFile.absolutePath
                }
            } else {
                @Suppress("DEPRECATION")
                val pubDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "DokkerAnalyse"
                )
                if (!pubDir.exists()) pubDir.mkdirs()
                val dest = File(pubDir, fileName)
                sourceFile.copyTo(dest, overwrite = true)
                "Downloads/DokkerAnalyse/$fileName"
            }
        } catch (_: Exception) {
            sourceFile.absolutePath
        }
    }

    private fun closeWriterQuietly() {
        runCatching { activeWriter?.flush() }
        runCatching { activeWriter?.close() }
        activeWriter = null
    }

    companion object {
        const val CSV_COLUMNS =
            "timestamp_iso,elapsed_s,ac_press_bar,ac_req_evap,ac_perm_ecu,ac_stat_2091_hex,speed_kmh,rpm,engine_load_pct,coolant_c,intake_c,voltage_v,event_marker"
    }
}
