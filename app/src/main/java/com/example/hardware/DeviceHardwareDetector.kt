package com.example.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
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
    val capturedAtMs: Long = System.currentTimeMillis()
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

class DeviceHardwareDetector(private val context: Context) {

    @Volatile
    private var cachedGpuInfo: Pair<String, String>? = null

    private val eglLock = Any()

    /**
     * Fast, zero-EGL, zero-disk-walk snapshot safe to call on Main Thread during ViewModel init.
     * Full telemetry (EGL renderer, storage walk, thermal/battery) is loaded immediately on IO.
     */
    fun lightweightInitialSnapshot(): DeviceHardwareSnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val totalRam = memInfo.totalMem.coerceAtLeast(0L)
        val availRam = memInfo.availMem.coerceAtLeast(0L)
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryArch = abis.firstOrNull() ?: System.getProperty("os.arch").orEmpty()
        return DeviceHardwareSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
            model = Build.MODEL.orEmpty(),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            apiLevel = Build.VERSION.SDK_INT,
            cpuArchitecture = primaryArch,
            supportedAbis = abis,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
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
            isLowMemorySystemFlag = memInfo.lowMemory
        )
    }

    fun collectSnapshot(modelsDirectory: File? = null): DeviceHardwareSnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }

        // Strictly use ActivityManager.MemoryInfo.totalMem (physical RAM reported by Linux kernel),
        // never OEM virtual/extended RAM or swap properties.
        val totalRam = memInfo.totalMem.coerceAtLeast(0L)
        val availRam = memInfo.availMem.coerceAtLeast(0L)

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

        return DeviceHardwareSnapshot(
            manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
            model = Build.MODEL.orEmpty(),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            apiLevel = Build.VERSION.SDK_INT,
            cpuArchitecture = primaryArch,
            supportedAbis = abis,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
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
            isLowMemorySystemFlag = memInfo.lowMemory
        )
    }

    fun readAvailablePhysicalRamBytes(): Long {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        return memInfo.availMem.coerceAtLeast(0L)
    }

    fun isMemoryCritical(): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        return memInfo.lowMemory || memInfo.availMem < 128L * 1024L * 1024L
    }

    private fun readAppMemoryUsageBytes(activityManager: ActivityManager?): Long {
        return try {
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
        synchronized(eglLock) {
            cachedGpuInfo?.let { return it }
            val result = queryGpuSafe()
            cachedGpuInfo = result
            return result
        }
    }

    private fun queryGpuSafe(): Pair<String, String> {
        // Check sysfs GPU model first (zero EGL side effects) on Qualcomm/Adreno devices
        val sysfsModel = runCatching {
            val file = File("/sys/class/kgsl/kgsl-3d0/gpu_model")
            if (file.exists() && file.canRead()) file.readText().trim().takeIf { it.isNotBlank() } else null
        }.getOrNull()
        if (!sysfsModel.isNullOrBlank()) {
            return sysfsModel to (if (sysfsModel.contains("Adreno", ignoreCase = true)) "Qualcomm" else (Build.SOC_MANUFACTURER.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.isNotBlank() } ?: "Android"))
        }

        var display: EGLDisplay? = null
        var context: EGLContext? = null
        var surface: EGLSurface? = null
        return try {
            val noDisplay: EGLDisplay? = EGL14.EGL_NO_DISPLAY
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == null || display == noDisplay) return "Unknown GPU" to "Unknown"
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return "Unknown GPU" to "Unknown"
            }
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            val config = configs[0] ?: return "Unknown GPU" to "Unknown"
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(display, config, surfAttribs, 0)
            EGL14.eglMakeCurrent(display, surface, surface, context)
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "Unknown GPU"
            val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "Unknown"
            renderer to vendor
        } catch (_: Throwable) {
            "Software / Restricted" to "Android"
        } finally {
            try {
                val noDisplay: EGLDisplay? = EGL14.EGL_NO_DISPLAY
                val noSurface: EGLSurface? = EGL14.EGL_NO_SURFACE
                val noContext: EGLContext? = EGL14.EGL_NO_CONTEXT
                if (display != null && display != noDisplay) {
                    EGL14.eglMakeCurrent(display, noSurface, noSurface, noContext)
                    if (surface != null && surface != noSurface) EGL14.eglDestroySurface(display, surface)
                    if (context != null && context != noContext) EGL14.eglDestroyContext(display, context)
                    // Do NOT call EGL14.eglTerminate(EGL_DEFAULT_DISPLAY): Android HWUI/RenderThread
                    // shares the process-wide default EGL display.
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun calculateDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
