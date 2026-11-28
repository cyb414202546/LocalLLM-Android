package com.cyb.localllm.llm

import java.io.File

data class MemorySnapshot(
    val processRssMb: Long,
    val processPeakRssMb: Long,
    val deviceTotalMb: Long,
    val deviceAvailableMb: Long,
) {
    fun formatSummary(): String =
        "RSS=${processRssMb}MB (Peak=${processPeakRssMb}MB) | Free=${deviceAvailableMb}MB / ${deviceTotalMb}MB"
}

object DeviceMemoryMonitor {
    fun snapshot(): MemorySnapshot {
        val statusValues = parseProcKb("/proc/self/status", setOf("VmRSS:", "VmHWM:"))
        val memInfoValues = parseProcKb("/proc/meminfo", setOf("MemTotal:", "MemAvailable:"))
        return MemorySnapshot(
            processRssMb = (statusValues["VmRSS:"] ?: 0L) / 1024L,
            processPeakRssMb = (statusValues["VmHWM:"] ?: 0L) / 1024L,
            deviceTotalMb = (memInfoValues["MemTotal:"] ?: 0L) / 1024L,
            deviceAvailableMb = (memInfoValues["MemAvailable:"] ?: 0L) / 1024L,
        )
    }

    fun probeOpenClAvailable(): Pair<Boolean, String> {
        return try {
            System.loadLibrary("OpenCL")
            true to "libOpenCL.so loaded successfully"
        } catch (t: Throwable) {
            false to "libOpenCL.so load failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun parseProcKb(path: String, keys: Set<String>): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        runCatching {
            File(path).useLines { lines ->
                for (line in lines) {
                    val trimmed = line.trim()
                    val matchedKey = keys.firstOrNull { trimmed.startsWith(it) } ?: continue
                    val parts = trimmed.split(Regex("\\s+"))
                    if (parts.size >= 2) {
                        result[matchedKey] = parts[1].toLongOrNull() ?: 0L
                    }
                    if (result.size == keys.size) break
                }
            }
        }
        return result
    }
}
