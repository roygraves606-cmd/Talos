package com.example.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import java.io.File

data class DeviceHardwareSnapshot(
    val manufacturer: String,
    val model: String,
    val deviceName: String,
    val androidVersion: String,
    val apiLevel: Int,
    val cpuArchitecture: String,
    val supportedAbis: List<String>,
    val cpuCores: Int,
    val totalPhysicalRamBytes: Long,
    val availablePhysicalRamBytes: Long,
    val appRamUsedBytes: Long,
    val totalStorageBytes: Long,
    val freeStorageBytes: Long,
    val downloadedModelsStorageBytes: Long,
    val gpuRenderer: String,
    val gpuVendor: String,
    val hasVulkanSupport: Boolean,
    val vulkanHardwareLevel: Int,
    val hasOpenClHint: Boolean,
    val supportedBackends: List<InferenceBackendCapability>,
    val thermalStatus: ThermalCondition,
    val batteryLevelPercent: Int,
    val isCharging: Boolean,
    val batteryTemperatureC: Float,
    val isLowMemorySystemFlag: Boolean,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val performanceCoreCount: Int = (cpuCores / 2).coerceIn(2, cpuCores.coerceAtLeast(2))
) {
    val totalPhysicalRamGb: Double get() = totalPhysicalRamBytes / BYTES_PER_GB
    val availablePhysicalRamGb: Double get() = availablePhysicalRamBytes / BYTES_PER_GB
    val appRamUsedMb: Double get() = appRamUsedBytes / BYTES_PER_MB
    val totalStorageGb: Double get() = totalStorageBytes / BYTES_PER_GB
    val freeStorageGb: Double get() = freeStorageBytes / BYTES_PER_GB
    val downloadedModelsStorageMb: Double get() = downloadedModelsStorageBytes / BYTES_PER_MB

    companion object {
        const val BYTES_PER_MB = 1024.0 * 1024.0
        const val BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0
    }
}

enum class InferenceBackendCapability(val label: String) {
    CPU("CPU (XNNPACK / ARM64)"),
    GPU("GPU (OpenCL / LiteRT)"),
    NPU_HINT("NPU / NNAPI Delegate"),
    LLAMA_CPP("llama.cpp (CPU Fallback / GGUF)")
}

enum class ThermalCondition(val label: String, val isThrottlingRisk: Boolean) {
    NONE("Nominal", false),
    LIGHT("Warm (Light)", false),
    MODERATE("Elevated (Moderate)", true),
    SEVERE("Hot (Throttling)", true),
    CRITICAL("Critical", true),
    EMERGENCY("Emergency", true),
    SHUTDOWN("Shutdown Imminent", true),
    UNKNOWN("Unavailable", false)
}

open class DeviceHardwareDetector(private val context: Context) {

    @Volatile
    private var cachedGpuInfo: Pair<String, String>? = null

    private val gpuLock = Any()

    /**
     * Fast, zero-disk-walk snapshot safe to call on Main Thread during ViewModel init.
     * Full telemetry (GPU/sysfs, storage walk, thermal/battery) is loaded on IO.
     */
    fun lightweightInitialSnapshot(): DeviceHardwareSnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val procMem = if (!isRobolectricEnvironment()) readProcMemInfo() else null
        val totalRam = maxOf(memInfo.totalMem.coerceAtLeast(0L), procMem?.memTotalBytes ?: 0L)
        val rawAvail = if (!memInfo.lowMemory && procMem != null && procMem.memAvailableBytes > 0L) {
            maxOf(memInfo.availMem.coerceAtLeast(0L), procMem.memAvailableBytes)
        } else {
            memInfo.availMem.coerceAtLeast(0L)
        }
        val availRam = if (totalRam > 0L) rawAvail.coerceIn(0L, totalRam) else rawAvail
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryArch = abis.firstOrNull() ?: System.getProperty("os.arch").orEmpty()
        val logicalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return DeviceHardwareSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
            model = Build.MODEL.orEmpty(),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            apiLevel = Build.VERSION.SDK_INT,
            cpuArchitecture = primaryArch,
            supportedAbis = abis,
            cpuCores = logicalCores,
            totalPhysicalRamBytes = totalRam,
            availablePhysicalRamBytes = availRam,
            appRamUsedBytes = 0L,
            totalStorageBytes = 0L,
            freeStorageBytes = 0L,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Detecting...",
            gpuVendor = Build.HARDWARE ?: "Android",
            hasVulkanSupport = false,
            vulkanHardwareLevel = 0,
            hasOpenClHint = false,
            supportedBackends = listOf(InferenceBackendCapability.CPU),
            thermalStatus = ThermalCondition.NONE,
            batteryLevelPercent = 100,
            isCharging = false,
            batteryTemperatureC = 25f,
            isLowMemorySystemFlag = memInfo.lowMemory,
            performanceCoreCount = (logicalCores / 2).coerceIn(2, logicalCores.coerceAtLeast(2))
        )
    }

    open fun collectSnapshot(modelsDirectory: File? = null): DeviceHardwareSnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }

        // Strictly use physical DRAM (ActivityManager.MemoryInfo + /proc/meminfo MemTotal/MemAvailable),
        // never OEM virtual/extended RAM or swap properties.
        val procMem = if (!isRobolectricEnvironment()) readProcMemInfo() else null
        val totalRam = maxOf(memInfo.totalMem.coerceAtLeast(0L), procMem?.memTotalBytes ?: 0L)
        val rawAvail = if (!memInfo.lowMemory && procMem != null && procMem.memAvailableBytes > 0L) {
            maxOf(memInfo.availMem.coerceAtLeast(0L), procMem.memAvailableBytes)
        } else {
            memInfo.availMem.coerceAtLeast(0L)
        }
        val availRam = if (totalRam > 0L) rawAvail.coerceIn(0L, totalRam) else rawAvail

        val appRamUsed = readAppMemoryUsageBytes(activityManager)

        val (totalStorage, freeStorage) = runCatching {
            val dataDir = context.filesDir ?: Environment.getDataDirectory()
            val statFs = StatFs(dataDir.absolutePath)
            statFs.totalBytes to statFs.availableBytes
        }.getOrDefault(0L to 0L)

        val modelsBytes = modelsDirectory?.let { calculateDirectorySize(it) } ?: 0L

        val (gpuRenderer, gpuVendor) = getGpuInfo()
        val pm = context.packageManager
        val hasVulkan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { pm?.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL) == true }.getOrDefault(false)
        } else false
        val vulkanLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                pm?.systemAvailableFeatures
                    ?.firstOrNull { it?.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
                    ?.version ?: 0
            }.getOrDefault(0)
        } else 0

        val hasOpenCl = detectOpenClSupport(gpuRenderer, gpuVendor)
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryArch = abis.firstOrNull() ?: System.getProperty("os.arch").orEmpty()

        val backends = buildList {
            add(InferenceBackendCapability.CPU)
            if (hasOpenCl || hasVulkan) {
                add(InferenceBackendCapability.GPU)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (primaryArch.contains("arm64") || primaryArch.contains("aarch64"))
            ) {
                add(InferenceBackendCapability.NPU_HINT)
            }
        }

        val thermal = readThermalStatus()
        val battery = readBatteryStatus()
        val logicalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val perfCores = if (!isRobolectricEnvironment()) {
            detectPerformanceCoreCount(logicalCores)
        } else {
            (logicalCores / 2).coerceIn(2, logicalCores.coerceAtLeast(2))
        }

        return DeviceHardwareSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
            model = Build.MODEL.orEmpty(),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            apiLevel = Build.VERSION.SDK_INT,
            cpuArchitecture = primaryArch,
            supportedAbis = abis,
            cpuCores = logicalCores,
            totalPhysicalRamBytes = totalRam,
            availablePhysicalRamBytes = availRam,
            appRamUsedBytes = appRamUsed,
            totalStorageBytes = totalStorage,
            freeStorageBytes = freeStorage,
            downloadedModelsStorageBytes = modelsBytes,
            gpuRenderer = gpuRenderer,
            gpuVendor = gpuVendor,
            hasVulkanSupport = hasVulkan,
            vulkanHardwareLevel = vulkanLevel,
            hasOpenClHint = hasOpenCl,
            supportedBackends = backends,
            thermalStatus = thermal,
            batteryLevelPercent = battery.level,
            isCharging = battery.isCharging,
            batteryTemperatureC = battery.temperatureC,
            isLowMemorySystemFlag = memInfo.lowMemory,
            performanceCoreCount = perfCores
        )
    }

    fun readAvailablePhysicalRamBytes(): Long {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val procMem = if (!isRobolectricEnvironment()) readProcMemInfo() else null
        val totalRam = maxOf(memInfo.totalMem.coerceAtLeast(0L), procMem?.memTotalBytes ?: 0L)
        val rawAvail = if (!memInfo.lowMemory && procMem != null && procMem.memAvailableBytes > 0L) {
            maxOf(memInfo.availMem.coerceAtLeast(0L), procMem.memAvailableBytes)
        } else {
            memInfo.availMem.coerceAtLeast(0L)
        }
        return if (totalRam > 0L) rawAvail.coerceIn(0L, totalRam) else rawAvail
    }

    open fun isMemoryCritical(): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val avail = readAvailablePhysicalRamBytes()
        return memInfo.lowMemory || avail < 128L * 1024L * 1024L
    }

    private fun readAppMemoryUsageBytes(activityManager: ActivityManager?): Long {
        val pssOrHeap = try {
            val pids = intArrayOf(android.os.Process.myPid())
            val procMem = activityManager?.getProcessMemoryInfo(pids)
            val totalPssKb = procMem?.firstOrNull()?.totalPss ?: 0
            if (totalPssKb > 0) {
                totalPssKb.toLong() * 1024L
            } else {
                val rt = Runtime.getRuntime()
                (rt.totalMemory() - rt.freeMemory()) + Debug.getNativeHeapAllocatedSize()
            }
        } catch (_: Throwable) {
            val rt = Runtime.getRuntime()
            (rt.totalMemory() - rt.freeMemory()) + Debug.getNativeHeapAllocatedSize()
        }
        val vmRss = if (!isRobolectricEnvironment()) readProcSelfVmRssBytes() else 0L
        return maxOf(pssOrHeap, vmRss)
    }

    private fun isRobolectricEnvironment(): Boolean {
        return Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
            Build.HARDWARE.equals("robolectric", ignoreCase = true)
    }

    private data class ProcMemInfoReading(
        val memTotalBytes: Long,
        val memAvailableBytes: Long
    )

    private fun readProcMemInfo(): ProcMemInfoReading? {
        return runCatching {
            val file = File("/proc/meminfo")
            if (!file.exists() || !file.canRead()) return@runCatching null
            var totalKb = 0L
            var availKb = 0L
            file.forEachLine { line ->
                when {
                    line.startsWith("MemTotal:") -> totalKb = parseProcMemKb(line)
                    line.startsWith("MemAvailable:") -> availKb = parseProcMemKb(line)
                }
            }
            if (totalKb > 0L || availKb > 0L) {
                ProcMemInfoReading(
                    memTotalBytes = totalKb * 1024L,
                    memAvailableBytes = availKb * 1024L
                )
            } else null
        }.getOrNull()
    }

    private fun readProcSelfVmRssBytes(): Long {
        return runCatching {
            val file = File("/proc/self/status")
            if (!file.exists() || !file.canRead()) return@runCatching 0L
            var rssKb = 0L
            file.forEachLine { line ->
                if (line.startsWith("VmRSS:")) {
                    rssKb = parseProcMemKb(line)
                    return@forEachLine
                }
            }
            rssKb * 1024L
        }.getOrDefault(0L)
    }

    private fun parseProcMemKb(line: String): Long {
        val digits = line.substringAfter(':').trim().takeWhile { it.isDigit() }
        return digits.toLongOrNull() ?: 0L
    }

    private fun readThermalStatus(): ThermalCondition {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ThermalCondition.UNKNOWN
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return ThermalCondition.UNKNOWN
        return runCatching {
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> ThermalCondition.NONE
                PowerManager.THERMAL_STATUS_LIGHT -> ThermalCondition.LIGHT
                PowerManager.THERMAL_STATUS_MODERATE -> ThermalCondition.MODERATE
                PowerManager.THERMAL_STATUS_SEVERE -> ThermalCondition.SEVERE
                PowerManager.THERMAL_STATUS_CRITICAL -> ThermalCondition.CRITICAL
                PowerManager.THERMAL_STATUS_EMERGENCY -> ThermalCondition.EMERGENCY
                PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalCondition.SHUTDOWN
                else -> ThermalCondition.UNKNOWN
            }
        }.getOrDefault(ThermalCondition.UNKNOWN)
    }

    private data class BatteryReading(val level: Int, val isCharging: Boolean, val temperatureC: Float)

    private fun readBatteryStatus(): BatteryReading {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return BatteryReading(100, false, 25f)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100) / scale else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250)
        return BatteryReading(pct, charging, tempTenths / 10f)
    }

    private fun detectOpenClSupport(renderer: String, vendor: String): Boolean {
        val openClLibPaths = listOf(
            "/system/vendor/lib64/libOpenCL.so",
            "/vendor/lib64/libOpenCL.so",
            "/system/lib64/libOpenCL.so",
            "/system/vendor/lib/libOpenCL.so"
        )
        if (openClLibPaths.any { File(it).exists() }) return true
        val lower = "$renderer $vendor".lowercase()
        return lower.contains("adreno") || lower.contains("mali") || lower.contains("immortalis") || lower.contains("xclipse")
    }

    private fun getGpuInfo(): Pair<String, String> {
        cachedGpuInfo?.let { return it }
        synchronized(gpuLock) {
            cachedGpuInfo?.let { return it }
            val result = queryGpuSafe()
            cachedGpuInfo = result
            return result
        }
    }

    private fun queryGpuSafe(): Pair<String, String> {
        // Check Qualcomm/Adreno sysfs GPU model first
        val kgslModel = runCatching {
            val file = File("/sys/class/kgsl/kgsl-3d0/gpu_model")
            if (file.exists() && file.canRead()) file.readText().trim().takeIf { it.isNotBlank() } else null
        }.getOrNull()
        if (!kgslModel.isNullOrBlank()) {
            val vendor = if (kgslModel.contains("Adreno", ignoreCase = true)) "Qualcomm" else readSocManufacturer()
            return kgslModel to vendor
        }

        // Check Mali / Immortalis sysfs / devfreq hints without touching EGL14 off RenderThread
        val maliHint = runCatching {
            listOf(
                "/sys/devices/platform/mali.0/gpuinfo",
                "/sys/kernel/gpu/gpu_model"
            ).firstNotNullOfOrNull { path ->
                val f = File(path)
                if (f.exists() && f.canRead()) f.readText().trim().takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
        if (!maliHint.isNullOrBlank()) {
            val vendor = when {
                maliHint.contains("Mali", ignoreCase = true) ||
                    maliHint.contains("Immortalis", ignoreCase = true) -> "ARM"
                maliHint.contains("Adreno", ignoreCase = true) -> "Qualcomm"
                maliHint.contains("Xclipse", ignoreCase = true) -> "Samsung"
                maliHint.contains("PowerVR", ignoreCase = true) -> "Imagination"
                else -> readSocManufacturer()
            }
            return maliHint to vendor
        }

        // Fall back safely to SoC hardware descriptors (never call EGL14 off HWUI RenderThread)
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
        } else null
        val socManuf = readSocManufacturer()
        val hwName = listOfNotNull(
            socModel,
            Build.HARDWARE?.takeIf { it.isNotBlank() && it != Build.UNKNOWN },
            Build.BOARD?.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
        ).firstOrNull() ?: "Mobile GPU"
        val inferredGpu = when {
            socManuf.contains("Qualcomm", ignoreCase = true) ||
                hwName.contains("qcom", ignoreCase = true) -> "Adreno ($hwName)"
            socManuf.contains("MediaTek", ignoreCase = true) ||
                hwName.startsWith("mt", ignoreCase = true) -> "Mali / Immortalis ($hwName)"
            socManuf.contains("Google", ignoreCase = true) ||
                socManuf.contains("Samsung", ignoreCase = true) -> "GPU ($hwName)"
            else -> "Hardware GPU ($hwName)"
        }
        return inferredGpu to socManuf
    }

    private fun readSocManufacturer(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manuf = Build.SOC_MANUFACTURER
            if (!manuf.isNullOrBlank() && manuf != Build.UNKNOWN) return manuf
        }
        return Build.MANUFACTURER.orEmpty().ifBlank { "Android" }
    }

    private fun calculateDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun detectPerformanceCoreCount(logicalCores: Int): Int {
        val safeTotal = logicalCores.coerceAtLeast(2)
        val freqs = (0 until safeTotal).mapNotNull { idx ->
            runCatching {
                val f = File("/sys/devices/system/cpu/cpu$idx/cpufreq/cpuinfo_max_freq")
                if (f.exists() && f.canRead()) f.readText().trim().toLongOrNull() else null
            }.getOrNull()
        }
        if (freqs.size < 2) {
            return (safeTotal / 2).coerceIn(2, safeTotal)
        }
        val minFreq = freqs.min()
        val maxFreq = freqs.max()
        if (maxFreq <= minFreq) {
            return (safeTotal / 2).coerceIn(2, minOf(safeTotal, 6))
        }
        val threshold = minFreq + ((maxFreq - minFreq) * 0.45).toLong()
        val fastCount = freqs.count { it >= threshold }
        return fastCount.coerceIn(2, safeTotal)
    }
}
