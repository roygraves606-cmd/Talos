package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.AgentTaskEntity
import com.example.documents.DocumentTemplateType
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.InferenceRuntimeState
import com.example.mcp.McpServerRuntimeStatus
import com.example.ui.components.HeroWorkstationBanner
import com.example.ui.components.MetricGaugeCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    hardware: DeviceHardwareSnapshot,
    inferenceState: InferenceRuntimeState,
    mcpStatuses: List<McpServerRuntimeStatus>,
    recentTasks: List<AgentTaskEntity>,
    offlineMode: Boolean,
    onNavigateToModels: () -> Unit,
    onNavigateToChat: () -> Unit,
    onNavigateToAgent: () -> Unit,
    onNavigateToMcp: () -> Unit,
    onNavigateToDevice: () -> Unit,
    onQuickCreateTemplate: (DocumentTemplateType) -> Unit
) {
    val usedRamRatio = if (hardware.totalPhysicalRamBytes > 0L) {
        1f - (hardware.availablePhysicalRamBytes.toFloat() / hardware.totalPhysicalRamBytes.toFloat())
    } else 0f
    val usedStorageRatio = if (hardware.totalStorageBytes > 0L) {
        1f - (hardware.freeStorageBytes.toFloat() / hardware.totalStorageBytes.toFloat())
    } else 0f
    val runningMcp = mcpStatuses.count { it.isRunning }

    val deviceMaxModelTier = when {
        hardware.totalPhysicalRamBytes >= 40L * 1024 * 1024 * 1024 -> "32B+ Eligible"
        hardware.totalPhysicalRamBytes >= 12L * 1024 * 1024 * 1024 -> "8B–14B Eligible"
        hardware.totalPhysicalRamBytes >= 6L * 1024 * 1024 * 1024 -> "Up to 4B"
        else -> "Up to 1B–2B"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            HeroWorkstationBanner(
                activeModelName = inferenceState.activeModel?.displayName,
                backendLabel = inferenceState.activeBackend?.label,
                offlineMode = offlineMode
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MetricGaugeCard(
                    title = "Physical RAM",
                    primaryValue = "${ModelCompatibilityManager.formatBytes(hardware.availablePhysicalRamBytes)} free",
                    subtitle = "of ${ModelCompatibilityManager.formatBytes(hardware.totalPhysicalRamBytes)} total",
                    progress = usedRamRatio,
                    icon = Icons.Default.Memory,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onNavigateToDevice() }
                )
                MetricGaugeCard(
                    title = "Storage",
                    primaryValue = "${ModelCompatibilityManager.formatBytes(hardware.freeStorageBytes)} free",
                    subtitle = "Models: ${ModelCompatibilityManager.formatBytes(hardware.downloadedModelsStorageBytes)}",
                    progress = usedStorageRatio,
                    icon = Icons.Default.Storage,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onNavigateToDevice() }
                )
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Hardware Profile", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${hardware.deviceName} · ${hardware.cpuArchitecture} · ${hardware.cpuCores} cores",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusDotPill(label = deviceMaxModelTier, active = true)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AssistChip(
                            onClick = onNavigateToModels,
                            label = { Text(if (inferenceState.activeModel != null) "Switch Model" else "Browse Models") },
                            leadingIcon = { Icon(Icons.Default.DeveloperBoard, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            onClick = onNavigateToChat,
                            label = { Text("AI Chat") },
                            leadingIcon = { Icon(Icons.Default.Bolt, null, Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            onClick = onNavigateToMcp,
                            label = { Text("$runningMcp/${mcpStatuses.size} MCP Ready") },
                            leadingIcon = { Icon(Icons.Default.Hub, null, Modifier.size(16.dp)) }
                        )
                    }
                }
            }
        }

        item {
            SectionHeader("Quick Documents")
            Text(
                "Deterministic Excel, Word, PDF & PowerPoint exports on-device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(DocumentTemplateType.entries) { tpl ->
                    FilterChip(
                        selected = false,
                        onClick = { onQuickCreateTemplate(tpl) },
                        label = { Text("${tpl.label} (.${tpl.defaultExtension})") },
                        leadingIcon = { Icon(Icons.Default.Description, null, Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("quick_template_${tpl.name.lowercase()}")
                    )
                }
            }
        }

        item {
            SectionHeader(
                title = "Local MCP Servers",
                actionLabel = "Manage",
                onAction = onNavigateToMcp
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(mcpStatuses, key = { it.serverId }) { srv ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .width(190.dp)
                            .clickable { onNavigateToMcp() }
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusDotPill(
                                label = if (srv.isRunning) "In-Process" else "Standby",
                                active = srv.isRunning
                            )
                            Text(srv.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${srv.tools.size} tools ready", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        item {
            SectionHeader(
                title = "Recent Agent Tasks",
                actionLabel = "Agent Mode",
                onAction = onNavigateToAgent
            )
            if (recentTasks.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("No agent tasks recorded yet.", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Run Agent Mode to chain local files, Excel, PDF, Python, and Gmail drafts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentTasks.take(4).forEach { task ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToAgent() }
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(task.status, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                                    task.activeTool?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(task.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeviceMonitorScreen(
    hardware: DeviceHardwareSnapshot,
    inferenceState: InferenceRuntimeState,
    onRefresh: () -> Unit
) {
    val usedRamRatio = if (hardware.totalPhysicalRamBytes > 0L) {
        1f - (hardware.availablePhysicalRamBytes.toFloat() / hardware.totalPhysicalRamBytes.toFloat())
    } else 0f
    val usedStorageRatio = if (hardware.totalStorageBytes > 0L) {
        1f - (hardware.freeStorageBytes.toFloat() / hardware.totalStorageBytes.toFloat())
    } else 0f

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("device_monitor_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hardware & Memory", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Physical RAM only (virtual/extended RAM excluded)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.testTag("refresh_hardware_button")) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Hardware Telemetry")
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricGaugeCard(
                    title = "Total Physical RAM",
                    primaryValue = ModelCompatibilityManager.formatBytes(hardware.totalPhysicalRamBytes),
                    subtitle = "Avail: ${ModelCompatibilityManager.formatBytes(hardware.availablePhysicalRamBytes)}",
                    progress = usedRamRatio,
                    icon = Icons.Default.Memory,
                    modifier = Modifier.weight(1f)
                )
                MetricGaugeCard(
                    title = "App RAM Usage",
                    primaryValue = ModelCompatibilityManager.formatBytes(hardware.appRamUsedBytes),
                    subtitle = if (hardware.isLowMemorySystemFlag) "LOW MEMORY FLAG" else "Healthy Headroom",
                    progress = if (hardware.totalPhysicalRamBytes > 0L) {
                        (hardware.appRamUsedBytes.toFloat() / hardware.totalPhysicalRamBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f,
                    icon = Icons.Default.DeveloperBoard,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricGaugeCard(
                    title = "Available Storage",
                    primaryValue = ModelCompatibilityManager.formatBytes(hardware.freeStorageBytes),
                    subtitle = "Capacity: ${ModelCompatibilityManager.formatBytes(hardware.totalStorageBytes)}",
                    progress = usedStorageRatio,
                    icon = Icons.Default.Storage,
                    modifier = Modifier.weight(1f)
                )
                MetricGaugeCard(
                    title = "Model Storage",
                    primaryValue = ModelCompatibilityManager.formatBytes(hardware.downloadedModelsStorageBytes),
                    subtitle = "Active Est: ${ModelCompatibilityManager.formatBytes(inferenceState.estimatedModelRamBytes)}",
                    progress = if (hardware.totalStorageBytes > 0L) {
                        (hardware.downloadedModelsStorageBytes.toFloat() / hardware.totalStorageBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f,
                    icon = Icons.Default.Hub,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Active Inference Runtime", style = MaterialTheme.typography.titleMedium)
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    TelemetryRow("Active Model", inferenceState.activeModel?.displayName ?: "None loaded")
                    TelemetryRow("Backend", inferenceState.activeBackend?.label ?: "Standby")
                    TelemetryRow("Est. Model RAM", ModelCompatibilityManager.formatBytes(inferenceState.estimatedModelRamBytes))
                    TelemetryRow("App Consumption", ModelCompatibilityManager.formatBytes(hardware.appRamUsedBytes))
                    TelemetryRow("State", when {
                        inferenceState.isLoading -> inferenceState.loadingStatusText ?: "Loading weights…"
                        inferenceState.isGenerating -> "Generating tokens…"
                        inferenceState.isReady -> "Ready (Offline)"
                        else -> "Unloaded"
                    })
                    if (inferenceState.metrics.lastLoadTimeMs > 0L) {
                        TelemetryRow("Last Load Time", "${inferenceState.metrics.lastLoadTimeMs} ms")
                    }
                    if (inferenceState.metrics.lastFirstTokenMs > 0L) {
                        TelemetryRow(
                            "Last Speed",
                            "TTFT ${inferenceState.metrics.lastFirstTokenMs} ms · ${"%.1f".format(inferenceState.metrics.lastTokensPerSec)} tok/s"
                        )
                    }
                    inferenceState.thermalWarning?.let { warn ->
                        Text(warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    inferenceState.memoryPressureWarning?.let { warn ->
                        Text(warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SoC, GPU & Acceleration", style = MaterialTheme.typography.titleMedium)
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    TelemetryRow("Device", "${hardware.manufacturer} ${hardware.model}")
                    TelemetryRow("Android OS", "Android ${hardware.androidVersion} (API ${hardware.apiLevel})")
                    TelemetryRow("CPU Arch", "${hardware.cpuArchitecture} (${hardware.supportedAbis.joinToString()})")
                    TelemetryRow("CPU Cores", "${hardware.cpuCores} logical cores")
                    TelemetryRow("GPU", "${hardware.gpuRenderer} (${hardware.gpuVendor})")
                    TelemetryRow("Acceleration", "Vulkan=${hardware.hasVulkanSupport} (lvl ${hardware.vulkanHardwareLevel}) · OpenCL=${hardware.hasOpenClHint}")
                    TelemetryRow("Backends", hardware.supportedBackends.joinToString { it.label })
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Thermostat,
                            contentDescription = "Thermal",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("Thermal", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(hardware.thermalStatus.label, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.BatteryChargingFull,
                            contentDescription = "Battery",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("Battery", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "${hardware.batteryLevelPercent}% · ${if (hardware.isCharging) "Charging" else "Battery"} · ${hardware.batteryTemperatureC}°C",
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                    }
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compatibility Policy Matrix", style = MaterialTheme.typography.titleMedium)
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    PolicyLine("<= 1B", "Allowed on compatible low-memory devices after RAM & storage check.")
                    PolicyLine("1B – 4B", "Allowed when weight + KV cache + overhead + margin fit physical RAM.")
                    PolicyLine("4B – 8B", "Requires memory fit plus core count, GPU, and thermal checks.")
                    PolicyLine("8B – 14B", "Requires >= 12 GB physical RAM and sufficient storage.")
                    PolicyLine("32B+", "Hard-blocked unless physical RAM >= 40 GB (virtual RAM excluded), storage fits, and runtime is .litertlm or .gguf.")
                }
            }
        }
    }
}

@Composable
private fun TelemetryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.40f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.60f)
        )
    }
}

@Composable
private fun PolicyLine(tier: String, desc: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            tier,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(64.dp)
        )
        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
