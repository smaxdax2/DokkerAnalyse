package com.dacia.dokkeranalyse.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.dacia.dokkeranalyse.model.BluetoothDeviceItem
import com.dacia.dokkeranalyse.model.ConnectionState
import com.dacia.dokkeranalyse.model.DriveLoggingState
import com.dacia.dokkeranalyse.model.PidReading
import com.dacia.dokkeranalyse.model.SavedDriveLog
import com.dacia.dokkeranalyse.ui.theme.DokkerAmber
import com.dacia.dokkeranalyse.ui.theme.DokkerBlue
import com.dacia.dokkeranalyse.ui.theme.DokkerGreen
import com.dacia.dokkeranalyse.ui.theme.DokkerRed
import com.dacia.dokkeranalyse.viewmodel.ObdViewModel
import java.io.File
import java.util.Locale

@Composable
fun DriveLoggerScreen(
    connectionState: ConnectionState,
    statusMessage: String,
    connectedDeviceName: String?,
    pairedDevices: List<BluetoothDeviceItem>,
    lastDeviceAddress: String?,
    readings: Map<String, PidReading>,
    driveLogState: DriveLoggingState,
    recentDriveLogs: List<SavedDriveLog>,
    onRequestPermissionsAndRefreshDevices: () -> Unit,
    onConnectDevice: (BluetoothDeviceItem) -> Unit,
    onStartDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onStartLogging: () -> Unit,
    onStopLogging: () -> Unit,
    onMarkEvent: (code: String, label: String) -> Unit,
    onBuildGeminiPrompt: (SavedDriveLog) -> String
) {
    var showBluetoothDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val isConnectedOrDemo = connectionState == ConnectionState.CONNECTED ||
        connectionState == ConnectionState.DEMO_MODE

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Connection Card
        item {
            LoggerConnectionCard(
                connectionState = connectionState,
                statusMessage = statusMessage,
                connectedDeviceName = connectedDeviceName,
                onSelectAdapterClick = {
                    onRequestPermissionsAndRefreshDevices()
                    showBluetoothDialog = true
                },
                onStartDemoClick = onStartDemo,
                onDisconnectClick = onDisconnect
            )
        }

        // 2. Compact Live Telemetry Strip (confirms data is flowing before/during drive)
        item {
            LiveTelemetryStripCard(readings = readings)
        }

        // 3. Main Start / Stop Drive Logging Card
        item {
            DriveRecordingCard(
                isConnectedOrDemo = isConnectedOrDemo,
                state = driveLogState,
                onStartLogging = onStartLogging,
                onStopLogging = onStopLogging
            )
        }

        // 4. Big Thumb-Friendly Driver Event Markers
        item {
            DriverEventMarkersCard(
                isLogging = driveLogState.isLogging,
                lastEventLabel = driveLogState.lastEventLabel,
                eventCount = driveLogState.eventHistory.size,
                onMarkEvent = onMarkEvent
            )
        }

        // 5. Latest Saved Log Card (immediate Share to Gemini / Copy Prompt)
        val latestLog = driveLogState.lastSavedLog ?: recentDriveLogs.firstOrNull()
        if (latestLog != null) {
            item {
                SavedLogShareCard(
                    title = if (driveLogState.lastSavedLog != null) {
                        "Drive Log Ready for Analysis"
                    } else {
                        "Latest Saved Drive Log"
                    },
                    log = latestLog,
                    onShareToGemini = { shareDriveLogFile(context, latestLog, onBuildGeminiPrompt(latestLog)) },
                    onCopyPrompt = { copyPromptToClipboard(context, latestLog, onBuildGeminiPrompt(latestLog)) }
                )
            }
        }

        // 6. Earlier Saved Logs (if more than 1 exist)
        val olderLogs = if (latestLog != null) {
            recentDriveLogs.filterNot { it.fileName == latestLog.fileName }
        } else {
            emptyList()
        }
        if (olderLogs.isNotEmpty()) {
            item {
                Text(
                    text = "Previous Drive Logs (${olderLogs.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(olderLogs, key = { it.fileName }) { oldLog ->
                CompactLogHistoryRow(
                    log = oldLog,
                    onShare = { shareDriveLogFile(context, oldLog, onBuildGeminiPrompt(oldLog)) }
                )
            }
        }
    }

    if (showBluetoothDialog) {
        LoggerBluetoothPickerDialog(
            devices = pairedDevices,
            lastAddress = lastDeviceAddress,
            onRefresh = onRequestPermissionsAndRefreshDevices,
            onSelect = { device ->
                showBluetoothDialog = false
                onConnectDevice(device)
            },
            onDismiss = { showBluetoothDialog = false }
        )
    }
}

@Composable
private fun LoggerConnectionCard(
    connectionState: ConnectionState,
    statusMessage: String,
    connectedDeviceName: String?,
    onSelectAdapterClick: () -> Unit,
    onStartDemoClick: () -> Unit,
    onDisconnectClick: () -> Unit
) {
    val dotColor = when (connectionState) {
        ConnectionState.CONNECTED -> DokkerGreen
        ConnectionState.DEMO_MODE -> DokkerBlue
        ConnectionState.CONNECTING, ConnectionState.INITIALIZING -> DokkerAmber
        ConnectionState.ERROR -> DokkerRed
        ConnectionState.DISCONNECTED -> Color.Gray
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = connectedDeviceName ?: "Dacia Dokker 1.5 dCi (8212/ABO)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (connectionState == ConnectionState.CONNECTED ||
                    connectionState == ConnectionState.DEMO_MODE ||
                    connectionState == ConnectionState.CONNECTING
                ) {
                    Button(
                        onClick = onDisconnectClick,
                        colors = ButtonDefaults.buttonColors(containerColor = DokkerRed),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Disconnect")
                    }
                } else {
                    Button(
                        onClick = onSelectAdapterClick,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Bluetooth, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Connect OBD2")
                    }
                    FilledTonalButton(onClick = onStartDemoClick) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Demo")
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTelemetryStripCard(readings: Map<String, PidReading>) {
    val acPress = readings["ac_pressure_k9k"]?.value
    val acReq = readings["ac_request_k9k"]?.value?.toInt()
    val acPerm = readings["ac_permission_k9k"]?.value?.toInt()
    val speed = readings["vehicle_speed"]?.value
    val rpm = readings["engine_rpm"]?.value
    val coolant = readings["coolant_temp"]?.value
    val voltage = readings["battery_voltage"]?.value

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryPill(
                    label = "AC Press",
                    value = acPress?.let { String.format(Locale.ROOT, "%.1f bar", it) } ?: "-- bar",
                    accentColor = when {
                        acPress == null -> Color.Gray
                        acPress > 23.5 -> DokkerRed
                        acPress >= 7.0 -> DokkerGreen
                        else -> DokkerBlue
                    },
                    modifier = Modifier.weight(1.2f)
                )
                TelemetryPill(
                    label = "Evap / Req",
                    value = when (acReq) {
                        1 -> "ON (1)"
                        0 -> "OFF (0)"
                        else -> "--"
                    },
                    accentColor = when (acReq) {
                        1 -> DokkerGreen
                        0 -> DokkerAmber
                        else -> Color.Gray
                    },
                    modifier = Modifier.weight(1f)
                )
                TelemetryPill(
                    label = "ECU Perm",
                    value = when (acPerm) {
                        1 -> "OK (1)"
                        0 -> "OFF (0)"
                        else -> "--"
                    },
                    accentColor = when (acPerm) {
                        1 -> DokkerGreen
                        0 -> DokkerRed
                        else -> Color.Gray
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MiniMetric("Speed", speed?.let { "${it.toInt()} km/h" } ?: "--")
                MiniMetric("RPM", rpm?.let { "${it.toInt()}" } ?: "--")
                MiniMetric("Coolant", coolant?.let { "${it.toInt()}°C" } ?: "--")
                MiniMetric("Volt", voltage?.let { String.format(Locale.ROOT, "%.1fV", it) } ?: "--")
            }
        }
    }
}

@Composable
private fun TelemetryPill(
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accentColor.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = accentColor
        )
    }
}

@Composable
private fun MiniMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun DriveRecordingCard(
    isConnectedOrDemo: Boolean,
    state: DriveLoggingState,
    onStartLogging: () -> Unit,
    onStopLogging: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (state.isLogging) {
                DokkerRed.copy(alpha = 0.12f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        tint = when {
                            state.isLogging -> DokkerRed
                            state.isScanningDtcs -> DokkerAmber
                            else -> Color.Gray
                        },
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            state.isScanningDtcs -> "SCANNING FAULT CODES..."
                            state.isReconnecting -> "RECONNECTING..."
                            state.isLogging -> "RECORDING DRIVE LOG"
                            else -> "A/C DIAGNOSTIC LOGGER"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (state.isLogging || state.sampleCount > 0) {
                    Text(
                        text = ObdViewModel.formatDuration(state.elapsedSeconds),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        color = if (state.isLogging) DokkerRed else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = state.statusNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.isLogging || state.startDtcSnapshot != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Samples: ${state.sampleCount}",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = DokkerBlue,
                        fontWeight = FontWeight.Bold
                    )
                    val dtcTxt = state.startDtcSnapshot?.toShortSummary() ?: "Pending"
                    Text(
                        text = "Start DTCs: $dtcTxt",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.startDtcSnapshot?.totalUniqueCodes ?: 0 > 0) DokkerAmber else DokkerGreen,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (state.isScanningDtcs) {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Scanning 7E0 & 745 DTCs...", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            } else if (state.isLogging) {
                Button(
                    onClick = onStopLogging,
                    colors = ButtonDefaults.buttonColors(containerColor = DokkerRed),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("STOP LOGGING & SAVE CSV", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                }
            } else {
                Button(
                    onClick = onStartLogging,
                    enabled = isConnectedOrDemo,
                    colors = ButtonDefaults.buttonColors(containerColor = DokkerGreen),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isConnectedOrDemo) "START LOGGING" else "CONNECT OBD2 FIRST",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        color = if (isConnectedOrDemo) Color(0xFF052E16) else Color.LightGray
                    )
                }
            }
        }
    }
}

@Composable
private fun DriverEventMarkersCard(
    isLogging: Boolean,
    lastEventLabel: String?,
    eventCount: Int,
    onMarkEvent: (code: String, label: String) -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Driver Event Markers",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isLogging) "$eventCount marked" else "Active during logging",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Most important button: big full-width tap when cooling stops!
            Button(
                onClick = { onMarkEvent("AIR_TURNED_WARM", "Stopped Cooling / Warm") },
                enabled = isLogging,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEA580C)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Whatshot, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "STOPPED COOLING / WARM AIR",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onMarkEvent("AIR_IS_COLD", "Air is Cold") },
                    enabled = isLogging,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.AcUnit, contentDescription = null, tint = DokkerBlue)
                    Spacer(Modifier.width(6.dp))
                    Text("Air is COLD", fontWeight = FontWeight.Bold)
                }

                FilledTonalButton(
                    onClick = { onMarkEvent("TOGGLED_AC_BUTTON", "Pressed A/C Button") },
                    enabled = isLogging,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null, tint = DokkerAmber)
                    Spacer(Modifier.width(6.dp))
                    Text("Pressed A/C", fontWeight = FontWeight.Bold)
                }
            }

            if (!lastEventLabel.isNullOrBlank()) {
                Text(
                    text = "Last marker: $lastEventLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = DokkerGreen,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun SavedLogShareCard(
    title: String,
    log: SavedDriveLog,
    onShareToGemini: () -> Unit,
    onCopyPrompt: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DokkerBlue.copy(alpha = 0.14f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = DokkerBlue
            )
            Text(
                text = log.publicDisplayPath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${ObdViewModel.formatDuration(log.durationSeconds)} • ${log.sampleCount} rows • ${log.eventCount} markers • ${log.sizeKb} KB",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "DTCs: ${log.dtcSummary}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onShareToGemini,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Share Log to Gemini / Apps", fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onCopyPrompt,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Copy AI Analysis Prompt")
            }
        }
    }
}

@Composable
private fun CompactLogHistoryRow(
    log: SavedDriveLog,
    onShare: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = log.fileName,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${log.createdAtDisplay} • ${ObdViewModel.formatDuration(log.durationSeconds)} • ${log.sampleCount} rows",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onShare) {
            Icon(Icons.Default.Share, contentDescription = "Share log", tint = DokkerBlue)
        }
    }
}

private fun shareDriveLogFile(context: Context, log: SavedDriveLog, prompt: String) {
    val file = File(log.internalFilePath)
    if (!file.exists()) {
        Toast.makeText(context, "Log file not found on device", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        // Also put the ready-made diagnostic prompt in clipboard so the user can paste it immediately in Gemini if needed
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Dokker A/C Analysis Prompt", prompt))

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Dacia Dokker A/C Drive Log (${log.fileName})")
            putExtra(Intent.EXTRA_TEXT, prompt)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share Drive Log to Gemini / Apps"))
    } catch (e: Exception) {
        Toast.makeText(context, "Share error: ${e.message}", Toast.LENGTH_LONG).show()
    }
}

private fun copyPromptToClipboard(context: Context, log: SavedDriveLog, prompt: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Dokker A/C Analysis Prompt", prompt))
    Toast.makeText(
        context,
        "Prompt copied! Attach ${log.publicDisplayPath} in Gemini and paste.",
        Toast.LENGTH_LONG
    ).show()
}

@Composable
private fun LoggerBluetoothPickerDialog(
    devices: List<BluetoothDeviceItem>,
    lastAddress: String?,
    onRefresh: () -> Unit,
    onSelect: (BluetoothDeviceItem) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Select Bluetooth OBD2")
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh paired devices")
                }
            }
        },
        text = {
            if (devices.isEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No paired Bluetooth devices found.", fontWeight = FontWeight.SemiBold)
                    Text(
                        "1. Plug your ELM327 adapter into the Dokker OBD2 port (glovebox fuse area).\n" +
                            "2. Pair it once in Android Settings -> Bluetooth.\n" +
                            "3. Tap Refresh above.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(devices) { dev ->
                        val isLast = dev.address == lastAddress
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (dev.isLikelyObdAdapter || isLast) {
                                        DokkerBlue.copy(alpha = 0.14f)
                                    } else {
                                        Color.Transparent
                                    }
                                )
                                .clickable { onSelect(dev) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (dev.isLikelyObdAdapter) {
                                    Icons.Default.BluetoothConnected
                                } else {
                                    Icons.Default.Bluetooth
                                },
                                contentDescription = null,
                                tint = if (dev.isLikelyObdAdapter) DokkerBlue else Color.Gray
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = dev.name, fontWeight = FontWeight.Bold)
                                Text(
                                    text = buildString {
                                        append(dev.address)
                                        if (dev.isLikelyObdAdapter) append(" • OBD Adapter")
                                        if (isLast) append(" • Last Used")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Divider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
