package com.dacia.dokkeranalyse.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dacia.dokkeranalyse.bluetooth.Elm327BluetoothManager
import com.dacia.dokkeranalyse.data.DefaultPids
import com.dacia.dokkeranalyse.data.DriveLogManager
import com.dacia.dokkeranalyse.data.PidRepository
import com.dacia.dokkeranalyse.domain.FormulaEvaluator
import com.dacia.dokkeranalyse.model.BluetoothDeviceItem
import com.dacia.dokkeranalyse.model.ConnectionState
import com.dacia.dokkeranalyse.model.DriveLoggingState
import com.dacia.dokkeranalyse.model.DtcScanSnapshot
import com.dacia.dokkeranalyse.model.ObdPid
import com.dacia.dokkeranalyse.model.PidReading
import com.dacia.dokkeranalyse.model.ProbeCandidateResult
import com.dacia.dokkeranalyse.model.SavedDriveLog
import com.dacia.dokkeranalyse.model.TerminalLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sin

class ObdViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = PidRepository(application.applicationContext)
    private val btManager = Elm327BluetoothManager(application.applicationContext)
    private val driveLogManager = DriveLogManager(application.applicationContext)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Disconnected — Select Bluetooth OBD2 adapter")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName: StateFlow<String?> = _connectedDeviceName.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<BluetoothDeviceItem>>(emptyList())
    val pairedDevices: StateFlow<List<BluetoothDeviceItem>> = _pairedDevices.asStateFlow()

    private val _pids = MutableStateFlow<List<ObdPid>>(emptyList())
    val pids: StateFlow<List<ObdPid>> = _pids.asStateFlow()

    private val _readings = MutableStateFlow<Map<String, PidReading>>(emptyMap())
    val readings: StateFlow<Map<String, PidReading>> = _readings.asStateFlow()

    private val _terminalLogs = MutableStateFlow<List<TerminalLogEntry>>(emptyList())
    val terminalLogs: StateFlow<List<TerminalLogEntry>> = _terminalLogs.asStateFlow()

    private val _probeResults = MutableStateFlow<List<ProbeCandidateResult>>(
        DefaultPids.getEvaporatorProbeCandidates()
    )
    val probeResults: StateFlow<List<ProbeCandidateResult>> = _probeResults.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _driveLogState = MutableStateFlow(DriveLoggingState())
    val driveLogState: StateFlow<DriveLoggingState> = _driveLogState.asStateFlow()

    private val _recentDriveLogs = MutableStateFlow<List<SavedDriveLog>>(emptyList())
    val recentDriveLogs: StateFlow<List<SavedDriveLog>> = _recentDriveLogs.asStateFlow()

    private var pollingJob: Job? = null
    private var timerJob: Job? = null
    private var lastConnectedDevice: BluetoothDeviceItem? = null
    private var logCounter = 0L
    private var demoTick = 0.0

    init {
        _pids.value = repository.loadPids()
        refreshPairedDevices()
        refreshRecentDriveLogs()
    }

    fun refreshPairedDevices() {
        _pairedDevices.value = btManager.getPairedDevices()
    }

    fun refreshRecentDriveLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            val logs = driveLogManager.listRecentLogs()
            _recentDriveLogs.value = logs
        }
    }

    fun getLastSavedDeviceAddress(): String? = repository.getLastDeviceAddress()

    fun connectToDevice(device: BluetoothDeviceItem) {
        pollingJob?.cancel()
        lastConnectedDevice = device
        viewModelScope.launch {
            _connectionState.value = ConnectionState.CONNECTING
            _connectedDeviceName.value = device.name
            _statusMessage.value = "Connecting to ${device.name} (${device.address})..."

            val result = btManager.connectAndInitialize(
                address = device.address,
                onLog = { cmd, resp, isErr -> appendLog(cmd, resp, isErr) }
            )

            result.fold(
                onSuccess = { adapterVer ->
                    repository.saveLastDeviceAddress(device.address)
                    _connectionState.value = ConnectionState.CONNECTED
                    _statusMessage.value = "Connected ($adapterVer) — Ready to Log"
                    if (!_driveLogState.value.isLogging) {
                        _driveLogState.update {
                            it.copy(statusNote = "Connected — Tap START LOGGING before driving")
                        }
                    }
                    startPollingLoop()
                },
                onFailure = { err ->
                    _connectionState.value = ConnectionState.ERROR
                    _statusMessage.value = err.message ?: "Connection failed"
                    appendLog("CONNECT", err.message ?: "Connection failed", true)
                }
            )
        }
    }

    fun startDemoMode() {
        pollingJob?.cancel()
        viewModelScope.launch {
            btManager.disconnect()
            demoTick = 0.0
            _connectionState.value = ConnectionState.DEMO_MODE
            _connectedDeviceName.value = "Simulated Dokker 1.5 dCi (8212/ABO)"
            _statusMessage.value = "Demo Mode Active — Simulating 5-min A/C cycle"
            if (!_driveLogState.value.isLogging) {
                _driveLogState.update {
                    it.copy(statusNote = "Demo Mode — Tap START LOGGING to test CSV export & Gemini Share")
                }
            }
            appendLog("DEMO", "Started Dacia Dokker 1.5 dCi (8212/ABO) A/C simulation", false)
            startDemoLoop()
        }
    }

    fun disconnect() {
        if (_driveLogState.value.isLogging) {
            stopDriveLogging()
        }
        pollingJob?.cancel()
        viewModelScope.launch {
            btManager.disconnect()
            _connectionState.value = ConnectionState.DISCONNECTED
            _connectedDeviceName.value = null
            _statusMessage.value = "Disconnected"
            _driveLogState.update {
                it.copy(
                    isReconnecting = false,
                    statusNote = "Disconnected — Connect OBD2 adapter to start a drive log"
                )
            }
        }
    }

    // --- Drive Session Logging ---

    fun startDriveLogging() {
        val conn = _connectionState.value
        if (conn != ConnectionState.CONNECTED && conn != ConnectionState.DEMO_MODE) return
        if (_driveLogState.value.isLogging || _driveLogState.value.isScanningDtcs) return

        viewModelScope.launch {
            _driveLogState.update {
                it.copy(
                    isScanningDtcs = true,
                    statusNote = "Scanning Engine (7E0) & UCH (745) fault codes before drive...",
                    endDtcSnapshot = null,
                    eventHistory = emptyList(),
                    lastEventLabel = null
                )
            }

            val startDtc = withContext(Dispatchers.IO) {
                if (conn == ConnectionState.CONNECTED) {
                    runCatching {
                        btManager.scanAllDtcs("START") { c, r, err -> appendLog(c, r, err) }
                    }.getOrNull()
                } else {
                    delay(400L)
                    DtcScanSnapshot(
                        phase = "START",
                        timestampIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(Date()),
                        engineUdsRaw = "5902FF (DEMO)",
                        uchUdsRaw = "5902FF (DEMO)"
                    )
                }
            }

            val fileName = withContext(Dispatchers.IO) {
                driveLogManager.startSession(startDtc)
            }

            val nowMs = System.currentTimeMillis()
            _driveLogState.update {
                it.copy(
                    isLogging = true,
                    isScanningDtcs = false,
                    activeFileName = fileName,
                    startedAtMs = nowMs,
                    elapsedSeconds = 0L,
                    sampleCount = 0,
                    startDtcSnapshot = startDtc,
                    statusNote = "Recording live data (~1 Hz) — Drive safely and tap markers when A/C changes"
                )
            }

            // Start 1-second elapsed timer
            timerJob?.cancel()
            timerJob = viewModelScope.launch {
                while (isActive && _driveLogState.value.isLogging) {
                    val elapsed = ((System.currentTimeMillis() - nowMs).coerceAtLeast(0L)) / 1000L
                    _driveLogState.update { it.copy(elapsedSeconds = elapsed) }
                    delay(1000L)
                }
            }

            appendLog("LOGGER", "Started drive log: $fileName (Start DTCs: ${startDtc?.toShortSummary() ?: "N/A"})", false)
        }
    }

    fun markDriveEvent(eventCode: String, displayLabel: String) {
        if (!_driveLogState.value.isLogging) return
        viewModelScope.launch(Dispatchers.IO) {
            val rec = driveLogManager.recordEvent(eventCode, displayLabel)
            val newCount = appendSnapshotToLog(eventMarker = eventCode)
            _driveLogState.update {
                it.copy(
                    sampleCount = newCount,
                    lastEventLabel = "$displayLabel (${formatDuration(rec.elapsedSeconds)})",
                    eventHistory = it.eventHistory + rec
                )
            }
            appendLog("EVENT", "$eventCode @ ${rec.elapsedSeconds}s", false)
        }
    }

    fun stopDriveLogging() {
        if (!_driveLogState.value.isLogging) return
        timerJob?.cancel()

        viewModelScope.launch {
            _driveLogState.update {
                it.copy(
                    isLogging = false,
                    isScanningDtcs = true,
                    isReconnecting = false,
                    statusNote = "Scanning Engine (7E0) & UCH (745) fault codes after drive & saving CSV..."
                )
            }

            val conn = _connectionState.value
            val endDtc = withContext(Dispatchers.IO) {
                if (conn == ConnectionState.CONNECTED) {
                    runCatching {
                        btManager.scanAllDtcs("END") { c, r, err -> appendLog(c, r, err) }
                    }.getOrNull()
                } else {
                    delay(350L)
                    DtcScanSnapshot(
                        phase = "END",
                        timestampIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(Date()),
                        engineUdsRaw = "5902FF (DEMO)",
                        uchUdsRaw = "5902FF (DEMO)"
                    )
                }
            }

            val saved = withContext(Dispatchers.IO) {
                driveLogManager.finishSession(endDtc)
            }

            val recent = withContext(Dispatchers.IO) {
                driveLogManager.listRecentLogs()
            }
            _recentDriveLogs.value = recent

            _driveLogState.update {
                it.copy(
                    isLogging = false,
                    isScanningDtcs = false,
                    endDtcSnapshot = endDtc,
                    lastSavedLog = saved,
                    statusNote = if (saved != null) {
                        "Saved ${saved.sampleCount} samples to ${saved.publicDisplayPath}"
                    } else {
                        "Logging stopped"
                    }
                )
            }

            if (saved != null) {
                appendLog("LOGGER", "Saved ${saved.fileName} (${saved.sampleCount} rows, ${saved.sizeKb} KB)", false)
            }
        }
    }

    fun buildGeminiPromptForLog(log: SavedDriveLog): String = driveLogManager.buildGeminiAnalysisPrompt(log)

    private fun appendSnapshotToLog(eventMarker: String = ""): Int {
        val r = _readings.value
        val statBytes = r["ac_status_2091"]?.dataBytes
        val statHex = statBytes?.firstOrNull()?.let { String.format(Locale.ROOT, "0x%02X", it) }
            ?: r["ac_status_2091"]?.value?.toInt()?.let { String.format(Locale.ROOT, "0x%02X", it) }

        return driveLogManager.appendRow(
            acPressBar = r["ac_pressure_k9k"]?.value,
            acReq = r["ac_request_k9k"]?.value?.toInt(),
            acPerm = r["ac_permission_k9k"]?.value?.toInt(),
            acStat2091Hex = statHex,
            speedKmh = r["vehicle_speed"]?.value,
            rpm = r["engine_rpm"]?.value,
            engineLoadPct = r["engine_load"]?.value,
            coolantC = r["coolant_temp"]?.value,
            intakeC = r["intake_temp"]?.value,
            voltageV = r["battery_voltage"]?.value,
            eventMarker = eventMarker
        )
    }

    // --- Live Polling Loops ---

    private fun startPollingLoop() {
        pollingJob?.cancel()
        pollingJob = viewModelScope.launch {
            while (isActive && _connectionState.value == ConnectionState.CONNECTED) {
                if (_isProbing.value || _driveLogState.value.isScanningDtcs) {
                    delay(200L)
                    continue
                }

                val enabledPids = _pids.value
                    .filter { it.enabled }
                    .sortedWith(
                        compareBy<ObdPid> {
                            when {
                                it.modeAndPid == "ATRV" -> 0
                                it.txHeader == "7E0" && it.initCommand.isEmpty() -> 1
                                it.txHeader == "7E0" -> 2
                                else -> 3
                            }
                        }.thenBy { it.txHeader }
                    )

                if (enabledPids.isEmpty()) {
                    delay(500L)
                    continue
                }

                var cycleHadSuccess = false
                var socketDropped = false

                for (pid in enabledPids) {
                    if (!isActive ||
                        _connectionState.value != ConnectionState.CONNECTED ||
                        _isProbing.value ||
                        _driveLogState.value.isScanningDtcs
                    ) {
                        break
                    }
                    try {
                        val rawResp = btManager.queryPid(
                            txHeader = pid.txHeader,
                            rxHeader = pid.rxHeader,
                            initCommand = pid.initCommand,
                            modeAndPid = pid.modeAndPid,
                            onLog = { c, r, isErr ->
                                if (isErr) {
                                    appendLog("${pid.txHeader}>$c", r, true)
                                }
                            }
                        )

                        val bytes = FormulaEvaluator.extractPayloadBytes(rawResp, pid.modeAndPid)
                        val evaluated = if (bytes != null) {
                            FormulaEvaluator.evaluate(pid.formula, bytes)
                        } else {
                            null
                        }

                        if (evaluated != null) {
                            cycleHadSuccess = true
                        }

                        updatePidReading(
                            pidId = pid.id,
                            value = evaluated,
                            rawHex = rawResp,
                            bytes = bytes ?: emptyList(),
                            error = if (evaluated == null) rawResp.replace("\n", " ").take(28) else null
                        )
                    } catch (e: Exception) {
                        updatePidReading(
                            pidId = pid.id,
                            value = null,
                            rawHex = "",
                            bytes = emptyList(),
                            error = e.message ?: "Read error"
                        )
                        if (e is IOException) {
                            socketDropped = true
                            break
                        }
                    }
                    delay(25L)
                }

                if (socketDropped) {
                    val device = lastConnectedDevice
                    if (_driveLogState.value.isLogging && device != null) {
                        _driveLogState.update {
                            it.copy(
                                isReconnecting = true,
                                statusNote = "Bluetooth hiccup — Auto-reconnecting to ${device.name}..."
                            )
                        }
                        appendLog("BT", "Connection dropped during drive log — attempting auto-reconnect...", true)
                        var reconnected = false
                        for (attempt in 1..6) {
                            if (!isActive || !_driveLogState.value.isLogging) break
                            delay(2500L)
                            val reconn = btManager.connectAndInitialize(
                                address = device.address,
                                onLog = { c, r, err -> appendLog(c, r, err) }
                            )
                            if (reconn.isSuccess) {
                                reconnected = true
                                withContext(Dispatchers.IO) {
                                    driveLogManager.recordEvent("BT_RECONNECTED", "Bluetooth Reconnected")
                                    appendSnapshotToLog("BT_RECONNECTED")
                                }
                                _driveLogState.update {
                                    it.copy(
                                        isReconnecting = false,
                                        statusNote = "Reconnected — Recording resumed seamlessly"
                                    )
                                }
                                break
                            }
                        }
                        if (!reconnected) {
                            _connectionState.value = ConnectionState.ERROR
                            _statusMessage.value = "Bluetooth lost during drive — saving collected data..."
                            stopDriveLogging()
                            break
                        }
                    } else {
                        _connectionState.value = ConnectionState.ERROR
                        _statusMessage.value = "Connection lost — Tap Connect OBD2 to reconnect"
                        break
                    }
                } else if (cycleHadSuccess && _driveLogState.value.isLogging && !_driveLogState.value.isScanningDtcs) {
                    val count = withContext(Dispatchers.IO) { appendSnapshotToLog() }
                    _driveLogState.update { it.copy(sampleCount = count) }
                }
            }
        }
    }

    private fun startDemoLoop() {
        pollingJob?.cancel()
        pollingJob = viewModelScope.launch {
            while (isActive && _connectionState.value == ConnectionState.DEMO_MODE) {
                if (_driveLogState.value.isScanningDtcs) {
                    delay(200L)
                    continue
                }
                demoTick += 1.0
                // Simulate 5-minute cooling followed by a drop-off at tick ~35 for quick demo preview
                val simCutoff = demoTick > 35.0
                val enabledPids = _pids.value.filter { it.enabled }
                for (pid in enabledPids) {
                    val simulatedVal: Double = when (pid.id) {
                        "ac_pressure_k9k" -> if (simCutoff) 5.8 else 13.2 + 2.4 * sin(demoTick * 0.2)
                        "ac_request_k9k" -> if (simCutoff) 0.0 else 1.0
                        "ac_permission_k9k" -> if (simCutoff) 0.0 else 1.0
                        "ac_status_2091" -> if (simCutoff) 15.0 else 31.0
                        "vehicle_speed" -> 52.0 + 18.0 * sin(demoTick * 0.15)
                        "engine_load" -> 32.0 + 12.0 * abs(sin(demoTick * 0.25))
                        "coolant_temp" -> (72.0 + demoTick * 0.2).coerceAtMost(88.0)
                        "intake_temp" -> 28.0 + 1.5 * sin(demoTick * 0.1)
                        "engine_rpm" -> 1850.0 + 250.0 * sin(demoTick * 0.3)
                        "battery_voltage" -> 14.22 + 0.04 * sin(demoTick * 0.5)
                        else -> ((pid.minValue + pid.maxValue) / 2.0) + 5.0 * sin(demoTick * 0.4)
                    }

                    val rawByte = simulatedVal.toInt().coerceIn(0, 255)
                    val hexByte = String.format(Locale.ROOT, "%02X", rawByte)
                    val rawStr = when {
                        pid.modeAndPid == "ATRV" -> "${String.format(Locale.ROOT, "%.2f", simulatedVal)}V"
                        pid.modeAndPid.startsWith("22") -> "62" + pid.modeAndPid.drop(2) + hexByte
                        else -> "41" + pid.modeAndPid.drop(2) + hexByte
                    }

                    updatePidReading(
                        pidId = pid.id,
                        value = simulatedVal,
                        rawHex = rawStr,
                        bytes = listOf(rawByte),
                        error = null
                    )
                }

                if (_driveLogState.value.isLogging) {
                    val count = withContext(Dispatchers.IO) { appendSnapshotToLog() }
                    _driveLogState.update { it.copy(sampleCount = count) }
                }
                delay(1000L)
            }
        }
    }

    private fun updatePidReading(
        pidId: String,
        value: Double?,
        rawHex: String,
        bytes: List<Int>,
        error: String?
    ) {
        _readings.update { currentMap ->
            val prev = currentMap[pidId]
            val newMin = when {
                value == null -> prev?.minRecorded
                prev?.minRecorded == null -> value
                else -> minOf(prev.minRecorded, value)
            }
            val newMax = when {
                value == null -> prev?.maxRecorded
                prev?.maxRecorded == null -> value
                else -> maxOf(prev.maxRecorded, value)
            }
            val prevHistory = prev?.history ?: emptyList()
            val newHistory = if (value != null) {
                (prevHistory + value).takeLast(60)
            } else {
                prevHistory
            }

            currentMap + (
                pidId to PidReading(
                    pidId = pidId,
                    value = value ?: prev?.value,
                    rawHex = rawHex,
                    dataBytes = bytes,
                    timestampMs = System.currentTimeMillis(),
                    minRecorded = newMin,
                    maxRecorded = newMax,
                    history = newHistory,
                    error = error
                )
            )
        }
    }

    fun resetMinMaxHistory() {
        _readings.value = emptyMap()
    }

    // --- PID Management ---

    fun togglePidEnabled(pidId: String) {
        val updated = _pids.value.map {
            if (it.id == pidId) it.copy(enabled = !it.enabled) else it
        }
        _pids.value = updated
        repository.savePids(updated)
    }

    fun setPrimaryEvaporatorPid(pidId: String) {
        val updated = _pids.value.map {
            if (it.id == pidId) {
                it.copy(isPrimaryEvaporator = true, enabled = true)
            } else {
                it.copy(isPrimaryEvaporator = false)
            }
        }
        _pids.value = updated
        repository.savePids(updated)
    }

    fun saveOrUpdatePid(pid: ObdPid) {
        val existingIndex = _pids.value.indexOfFirst { it.id == pid.id }
        val baseList = if (pid.isPrimaryEvaporator) {
            _pids.value.map { it.copy(isPrimaryEvaporator = false) }
        } else {
            _pids.value
        }

        val updated = if (existingIndex >= 0) {
            baseList.toMutableList().apply { set(existingIndex, pid) }
        } else {
            val newId = if (pid.id.isBlank()) "custom_${UUID.randomUUID().toString().take(8)}" else pid.id
            baseList + pid.copy(id = newId)
        }
        _pids.value = updated
        repository.savePids(updated)
    }

    fun deletePid(pidId: String) {
        val updated = _pids.value.filterNot { it.id == pidId }
        _pids.value = updated
        repository.savePids(updated)
    }

    fun resetPidsToDefault() {
        _pids.value = repository.resetToDefaults()
        _readings.value = emptyMap()
    }

    // --- Diagnostics & ECU Scanner ---

    fun probeEvaporatorCandidates() {
        if (_isProbing.value) return
        viewModelScope.launch {
            _isProbing.value = true
            val candidates = DefaultPids.getEvaporatorProbeCandidates()
            val updatedResults = mutableListOf<ProbeCandidateResult>()

            for (cand in candidates) {
                if (_connectionState.value == ConnectionState.DEMO_MODE) {
                    delay(180L)
                    val isPrimarySim = cand.modeAndPid == "22222A"
                    val simRaw = if (isPrimarySim) "62222A007E" else "NO DATA"
                    val simVal = if (isPrimarySim) 12.6 else null
                    updatedResults.add(
                        cand.copy(
                            rawResponse = simRaw,
                            decodedTempC = simVal,
                            isSuccess = isPrimarySim
                        )
                    )
                    _probeResults.value = updatedResults + candidates.drop(updatedResults.size)
                    continue
                }

                if (_connectionState.value != ConnectionState.CONNECTED) {
                    updatedResults.add(
                        cand.copy(
                            rawResponse = "NOT CONNECTED",
                            decodedTempC = null,
                            isSuccess = false
                        )
                    )
                    continue
                }

                val raw = try {
                    btManager.queryPid(
                        txHeader = cand.txHeader,
                        rxHeader = cand.rxHeader,
                        initCommand = cand.initCommand,
                        modeAndPid = cand.modeAndPid,
                        onLog = { c, r, err -> appendLog("${cand.txHeader}>$c", r, err) }
                    )
                } catch (e: Exception) {
                    "ERROR: ${e.message}"
                }

                val bytes = FormulaEvaluator.extractPayloadBytes(raw, cand.modeAndPid)
                val decoded = if (bytes != null) FormulaEvaluator.evaluate(cand.formula, bytes) else null
                val plausible = decoded != null

                updatedResults.add(
                    cand.copy(
                        rawResponse = raw,
                        decodedTempC = decoded,
                        isSuccess = plausible
                    )
                )
                _probeResults.value = updatedResults + candidates.drop(updatedResults.size)
            }
            _isProbing.value = false
        }
    }

    fun runDeepDidScan() {
        if (_isProbing.value) return
        viewModelScope.launch {
            _isProbing.value = true
            val deepList = DefaultPids.getDeepScanList()
            val discovered = mutableListOf<ProbeCandidateResult>()

            appendLog("DEEP-SCAN", "Scanning ${deepList.size} UDS DIDs on K9K (7E0) & UCH (745)...", false)

            for ((tx, rx, pid) in deepList) {
                if (_connectionState.value == ConnectionState.DEMO_MODE) {
                    delay(80L)
                    if (pid == "22222A" || pid == "222229") {
                        discovered.add(
                            ProbeCandidateResult(
                                label = "FOUND: ECU $tx/$rx DID $pid",
                                txHeader = tx,
                                rxHeader = rx,
                                initCommand = if (tx == "7E0") "10C0" else "1003",
                                modeAndPid = pid,
                                formula = "A",
                                rawResponse = "62${pid.drop(2)}01",
                                decodedTempC = 1.0,
                                isSuccess = true
                            )
                        )
                        _probeResults.value = discovered.toList()
                    }
                    continue
                }

                if (_connectionState.value != ConnectionState.CONNECTED) {
                    appendLog("DEEP-SCAN", "Aborted: Not connected to OBD2 adapter", true)
                    break
                }

                val initCmd = if (tx == "7E0") "10C0" else "1003"
                val raw = try {
                    btManager.queryPid(
                        txHeader = tx,
                        rxHeader = rx,
                        initCommand = initCmd,
                        modeAndPid = pid,
                        onLog = { c, r, err -> appendLog("$tx>$c", r, err) }
                    )
                } catch (e: Exception) {
                    "ERROR: ${e.message}"
                }

                val bytes = FormulaEvaluator.extractPayloadBytes(raw, pid)
                if (bytes != null && bytes.isNotEmpty()) {
                    discovered.add(
                        ProbeCandidateResult(
                            label = "HIT! ECU $tx/$rx DID $pid (Bytes: ${bytes.joinToString(",")})",
                            txHeader = tx,
                            rxHeader = rx,
                            initCommand = initCmd,
                            modeAndPid = pid,
                            formula = "A",
                            rawResponse = raw.replace("\n", " "),
                            decodedTempC = bytes.first().toDouble(),
                            isSuccess = true
                        )
                    )
                    _probeResults.value = discovered.toList()
                }
            }
            _isProbing.value = false
        }
    }

    fun applyProbeCandidateAsPrimary(candidate: ProbeCandidateResult) {
        val currentPrimary = _pids.value.firstOrNull { it.isPrimaryEvaporator }
            ?: _pids.value.firstOrNull()

        if (currentPrimary != null) {
            saveOrUpdatePid(
                currentPrimary.copy(
                    name = "A/C Monitor (${candidate.txHeader}/${candidate.modeAndPid})",
                    txHeader = candidate.txHeader,
                    rxHeader = candidate.rxHeader,
                    initCommand = candidate.initCommand,
                    modeAndPid = candidate.modeAndPid,
                    formula = candidate.formula,
                    enabled = true,
                    isPrimaryEvaporator = true
                )
            )
        }
    }

    fun buildDiagnosticReportText(): String {
        val sb = StringBuilder()
        sb.appendLine("=== Dokker 8212/ABO (K9K 612) OBD2 Diagnostic Report ===")
        sb.appendLine("Status: ${_statusMessage.value}")
        sb.appendLine("--- Probe Results ---")
        for (p in _probeResults.value) {
            if (p.rawResponse.isNotBlank()) {
                sb.appendLine("${p.txHeader}/${p.rxHeader} [${p.initCommand}] ${p.modeAndPid} -> ${p.rawResponse.replace("\n", " ")}")
            }
        }
        sb.appendLine("--- Recent Terminal Logs ---")
        for (l in _terminalLogs.value.takeLast(50)) {
            sb.appendLine("[${l.timestamp}] ${l.command} -> ${l.response.replace("\n", " ")}")
        }
        return sb.toString()
    }

    fun sendManualCommand(cmd: String) {
        if (cmd.isBlank()) return
        viewModelScope.launch {
            if (_connectionState.value == ConnectionState.DEMO_MODE) {
                appendLog(cmd.uppercase(Locale.ROOT), "OK (DEMO MODE)", false)
                return@launch
            }
            if (_connectionState.value != ConnectionState.CONNECTED) {
                appendLog(cmd.uppercase(Locale.ROOT), "NOT CONNECTED", true)
                return@launch
            }
            try {
                btManager.sendRawCommand(cmd) { c, r, isErr ->
                    appendLog(c, r, isErr)
                }
            } catch (e: Exception) {
                appendLog(cmd, "ERROR: ${e.message}", true)
            }
        }
    }

    fun clearLogs() {
        _terminalLogs.value = emptyList()
    }

    private fun appendLog(cmd: String, resp: String, isError: Boolean) {
        val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date())
        val entry = TerminalLogEntry(
            id = ++logCounter,
            timestamp = timeFmt,
            command = cmd,
            response = resp,
            isError = isError
        )
        _terminalLogs.update { (it + entry).takeLast(160) }
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        pollingJob?.cancel()
        if (_driveLogState.value.isLogging) {
            runCatching { driveLogManager.finishSession(null) }
        }
        viewModelScope.launch {
            btManager.disconnect()
        }
    }

    companion object {
        fun formatDuration(seconds: Long): String {
            val mins = seconds / 60L
            val secs = seconds % 60L
            return String.format(Locale.ROOT, "%02d:%02d", mins, secs)
        }
    }
}
