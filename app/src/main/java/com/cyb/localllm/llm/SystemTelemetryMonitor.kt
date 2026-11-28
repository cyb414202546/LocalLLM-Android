package com.cyb.localllm.llm

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TELEMETRY_TAG = "LocalLlmTelemetry"

enum class InferencePhase(val label: String) {
    IDLE("空闲"),
    ENGINE_INIT("GPU 编译/加载"),
    PREFILL("GPU Prefill"),
    DECODE("GPU Decode"),
}

data class TelemetrySample(
    val timestampMs: Long,
    val phase: InferencePhase,
    val systemUsedMb: Float,
    val systemTotalMb: Float,
    val systemDeltaMb: Float,
    val processRssMb: Float,
    val processPeakRssMb: Float,
    val processCpuPercent: Float,
    val decodeTokPerSec: Float,
    val powerWatts: Float?,
    val batteryTempC: Float?,
    val thermalHeadroom: Float?,
    val adbGpuMemMb: Float?,
    val adbGpuTempC: Float?,
)

private data class AdbTelemetryPayload(
    val timestampEpochMs: Long,
    val procGpuMemMb: Float?,
    val gpuTempC: Float?,
)

/**
 * Periodically samples real on-device memory, process CPU%, battery power, thermal headroom,
 * live GPU inference throughput (tok/s), and optional ADB-bridged exact GPU memory & GPU temp.
 */
class SystemTelemetryMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val maxSamples: Int = 120,
    private val intervalMs: Long = 500L,
) {
    private val batteryManager =
        context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val powerManager =
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val numCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val clockTicksPerSec = runCatching {
        Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0L } ?: 100L
    }.getOrDefault(100L)

    private val currentPhase = AtomicReference(InferencePhase.IDLE)
    private val tokenTimestamps = ArrayDeque<Long>()
    private val tokenLock = Any()

    private val baselineMem = DeviceMemoryMonitor.snapshot()
    private val baselineSystemUsedMb =
        (baselineMem.deviceTotalMb - baselineMem.deviceAvailableMb).coerceAtLeast(0L).toFloat()

    private var prevProcCpuTicks: Long? = null
    private var prevWallMs: Long? = null
    private var lastThermalPollMs: Long = 0L
    private var cachedThermalHeadroom: Float? = null
    private var lastValidAdbPayload: AdbTelemetryPayload? = null
    private var loggedRawBatteryOnce = false

    private val adbTelemetryFile: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "gpu_telemetry.txt")

    private val _samples = MutableStateFlow<List<TelemetrySample>>(emptyList())
    val samples: StateFlow<List<TelemetrySample>> = _samples.asStateFlow()

    private var pollingJob: Job? = null

    fun start() {
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val sample = collectOnce()
                val updated = (_samples.value + sample).takeLast(maxSamples)
                _samples.value = updated
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun setPhase(phase: InferencePhase) {
        currentPhase.set(phase)
        if (phase != InferencePhase.DECODE) {
            synchronized(tokenLock) { tokenTimestamps.clear() }
        }
    }

    /**
     * Records streamed chunks/tokens during GPU decode to compute a live 1.5s sliding-window tok/s.
     */
    fun recordStreamedTokens(estimatedTokenCount: Int = 1) {
        val now = SystemClock.elapsedRealtime()
        val count = estimatedTokenCount.coerceAtLeast(1)
        synchronized(tokenLock) {
            repeat(count) { tokenTimestamps.addLast(now) }
            trimOldTokensLocked(now)
        }
    }

    private fun currentLiveTokPerSec(nowMs: Long): Float {
        if (currentPhase.get() != InferencePhase.DECODE) return 0f
        synchronized(tokenLock) {
            trimOldTokensLocked(nowMs)
            if (tokenTimestamps.size < 2) return 0f
            val spanSec = ((nowMs - tokenTimestamps.first()).coerceAtLeast(250L)) / 1000f
            return tokenTimestamps.size / spanSec
        }
    }

    private fun trimOldTokensLocked(nowMs: Long) {
        val windowMs = 1500L
        while (tokenTimestamps.isNotEmpty() && nowMs - tokenTimestamps.first() > windowMs) {
            tokenTimestamps.removeFirst()
        }
    }

    private fun collectOnce(): TelemetrySample {
        val nowMs = SystemClock.elapsedRealtime()
        val mem = DeviceMemoryMonitor.snapshot()
        val systemUsedMb = (mem.deviceTotalMb - mem.deviceAvailableMb).coerceAtLeast(0L).toFloat()
        val systemDeltaMb = (systemUsedMb - baselineSystemUsedMb).coerceAtLeast(0f)

        val cpuPercent = sampleProcessCpuPercent(nowMs)
        val (powerWatts, batteryTempC) = sampleBatteryPowerAndTemp()
        val thermalHeadroom = sampleThermalHeadroom(nowMs)
        val adbPayload = readAdbTelemetryIfFresh()

        return TelemetrySample(
            timestampMs = nowMs,
            phase = currentPhase.get(),
            systemUsedMb = systemUsedMb,
            systemTotalMb = mem.deviceTotalMb.toFloat(),
            systemDeltaMb = systemDeltaMb,
            processRssMb = mem.processRssMb.toFloat(),
            processPeakRssMb = mem.processPeakRssMb.toFloat(),
            processCpuPercent = cpuPercent,
            decodeTokPerSec = currentLiveTokPerSec(nowMs),
            powerWatts = powerWatts,
            batteryTempC = batteryTempC,
            thermalHeadroom = thermalHeadroom,
            adbGpuMemMb = adbPayload?.procGpuMemMb,
            adbGpuTempC = adbPayload?.gpuTempC,
        )
    }

    private fun sampleProcessCpuPercent(nowMs: Long): Float {
        val ticks = readProcessCpuTicks() ?: return 0f
        val prevTicks = prevProcCpuTicks
        val prevMs = prevWallMs
        prevProcCpuTicks = ticks
        prevWallMs = nowMs
        if (prevTicks == null || prevMs == null || nowMs <= prevMs) return 0f

        val deltaCpuSec = (ticks - prevTicks).coerceAtLeast(0L).toFloat() / clockTicksPerSec.toFloat()
        val deltaWallSec = (nowMs - prevMs).toFloat() / 1000f
        // Normalize across all CPU cores (0% - 100% total device CPU)
        return ((deltaCpuSec / deltaWallSec) / numCores * 100f).coerceIn(0f, 100f)
    }

    private fun readProcessCpuTicks(): Long? {
        return runCatching {
            val content = File("/proc/self/stat").readText()
            val closeParen = content.lastIndexOf(')')
            if (closeParen < 0 || closeParen + 2 >= content.length) return null
            val fields = content.substring(closeParen + 2).trim().split(Regex("\\s+"))
            // After ") ", field[0] is state (field 3), so utime (14) is index 11, stime (15) is index 12
            val utime = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val stime = fields.getOrNull(12)?.toLongOrNull() ?: return null
            utime + stime
        }.getOrNull()
    }

    private fun sampleBatteryPowerAndTemp(): Pair<Float?, Float?> {
        return runCatching {
            val currentRaw =
                batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val batteryIntent =
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
            val tempTenthC = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
            val tempC = if (tempTenthC > 0) tempTenthC / 10f else null

            if (!loggedRawBatteryOnce) {
                loggedRawBatteryOnce = true
                Log.i(
                    TELEMETRY_TAG,
                    "Battery probe: currentRaw=$currentRaw, voltageMv=$voltageMv, tempC=$tempC"
                )
            }

            val powerW = if (currentRaw != null &&
                currentRaw != Int.MIN_VALUE &&
                currentRaw != 0 &&
                voltageMv > 0
            ) {
                val absRaw = abs(currentRaw).toFloat()
                // Android HALs report microamps (most common, e.g. 800000 uA) or milliamps (< 20000)
                val amps = if (absRaw > 20_000f) absRaw / 1_000_000f else absRaw / 1_000f
                val volts = voltageMv / 1000f
                (amps * volts).coerceIn(0f, 35f)
            } else {
                null
            }
            powerW to tempC
        }.getOrDefault(null to null)
    }

    private fun sampleThermalHeadroom(nowMs: Long): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (nowMs - lastThermalPollMs >= 2000L) {
            lastThermalPollMs = nowMs
            cachedThermalHeadroom = runCatching {
                val v = powerManager?.getThermalHeadroom(10)
                if (v != null && !v.isNaN() && v >= 0f) v else null
            }.getOrNull()
        }
        return cachedThermalHeadroom
    }

    /**
     * Reads optional ADB-bridged exact GPU memory & GPU temperature written by scripts/adb_gpu_telemetry.ps1.
     * Format: key=value lines (ts=<epochMs>, gpu_mem_mb=<float>, gpu_temp_c=<float>).
     * Ignored automatically if missing or older than 6 seconds.
     */
    private fun readAdbTelemetryIfFresh(): AdbTelemetryPayload? {
        val file = adbTelemetryFile
        val nowEpoch = System.currentTimeMillis()
        if (file.exists()) {
            val parsed = runCatching {
                val map = mutableMapOf<String, String>()
                file.readLines().forEach { line ->
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                    }
                }
                val ts = map["ts"]?.toLongOrNull() ?: return@runCatching null
                if (abs(nowEpoch - ts) > 6_000L) return@runCatching null
                AdbTelemetryPayload(
                    timestampEpochMs = ts,
                    procGpuMemMb = map["gpu_mem_mb"]?.toFloatOrNull(),
                    gpuTempC = map["gpu_temp_c"]?.toFloatOrNull(),
                )
            }.getOrNull()
            if (parsed != null) {
                lastValidAdbPayload = parsed
            }
        }
        val cached = lastValidAdbPayload
        return if (cached != null && abs(nowEpoch - cached.timestampEpochMs) <= 6_000L) {
            cached
        } else {
            null
        }
    }
}
