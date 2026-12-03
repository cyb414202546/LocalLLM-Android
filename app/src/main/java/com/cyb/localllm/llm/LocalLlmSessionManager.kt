package com.cyb.localllm.llm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "LocalLlmNpu"

const val ACCEL_HTP = 0
const val ACCEL_GPU = 1
const val ACCEL_LITERT = 2

private fun splitThink(raw: String, thinkingPrefill: Boolean): Pair<String, String> {
    // Thinking mode already opened <think> in the prompt, so the generated
    // stream starts inside the tag and does not repeat it.
    val source = if (thinkingPrefill && !raw.contains("<think>")) "<think>$raw" else raw
    val start = source.indexOf("<think>")
    if (start < 0) {
        return "" to source
    }
    val end = source.indexOf("</think>", start + 7)
    if (end < 0) {
        return source.substring(start + 7) to source.substring(0, start)
    }
    val thought = source.substring(start + 7, end).trim()
    val answer = (source.substring(0, start) + source.substring(end + 8)).trimStart()
    return thought to answer
}

data class EngineLoadResult(
    val modelPath: String,
    val initTimeMs: Long,
    val maxNumTokens: Int,
    val accelerator: Int,
    val memoryAfter: MemorySnapshot,
)

data class GenerationMetrics(
    val wallTtftMs: Long,
    val wallTotalMs: Long,
    val prefillTokens: Int,
    val prefillTokPerSec: Double,
    val decodeTokens: Int,
    val decodeTokPerSec: Double,
    val kvTokenCount: Int,
    val memoryAfter: MemorySnapshot,
)

sealed interface StreamEvent {
    data class Delta(
        val text: String,
        val thought: String,
        val wallTtftMs: Long?,
    ) : StreamEvent

    data class Completed(val metrics: GenerationMetrics) : StreamEvent
}

data class NativeBenchmarkSummary(
    val prefillTokens: Int,
    val prefillTokPerSec: Double,
    val decodeTokens: Int,
    val decodeTokPerSec: Double,
    val initTimeSec: Double,
    val ttftSec: Double,
    val maxNumTokens: Int,
    val memoryAfter: MemorySnapshot,
)

/**
 * Qwen3.5-4B Q4_0 on the Qualcomm Hexagon HTP via llama.cpp.
 * The device list passed to llama.cpp contains only HTP. If the NPU is missing, load fails.
 */
class LocalLlmSessionManager(private val appContext: Context) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HexagonNpuThread").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val mutex = Mutex()

    private var handle: Long = 0
    private var activeModelPath: String? = null
    private var activeMaxNumTokens: Int = 2048
    private var activeEnableThinking: Boolean = false
    private var activeAccelerator: Int = ACCEL_HTP
    private val liteRt = LiteRtSession(appContext)

    suspend fun resolveAccelerator(preferred: Int = ACCEL_HTP): Int = withContext(dispatcher) {
        mutex.withLock { chooseAccelerator(preferred, allowFallback = true) }
    }

    suspend fun ensureInitialized(
        modelPath: String,
        maxNumTokens: Int = 2048,
        enableThinking: Boolean = false,
        accelerator: Int = ACCEL_HTP,
    ): EngineLoadResult = withContext(dispatcher) {
        mutex.withLock { loadLocked(modelPath, maxNumTokens, enableThinking, accelerator, allowFallback = true) }
    }

    private fun chooseAccelerator(preferred: Int, allowFallback: Boolean): Int {
        LlamaNative.prepare(appContext)
        val probe = LlamaNative.nativeProbe()
        Log.i(TAG, "Accelerators:\n$probe")
        val htp = probe.lineValue("htp")
        val gpu = probe.lineValue("gpu")
        if (preferred == ACCEL_HTP && htp.isNotEmpty()) {
            return ACCEL_HTP
        }
        if (preferred == ACCEL_GPU && gpu.isNotEmpty()) {
            return ACCEL_GPU
        }
        if (preferred == ACCEL_LITERT && ModelLocator.liteRtModel(appContext) != null) {
            return ACCEL_LITERT
        }
        if (allowFallback && preferred == ACCEL_HTP && gpu.isNotEmpty()) {
            Log.w(TAG, "Hexagon HTP unavailable, using llama.cpp OpenCL GPU")
            return ACCEL_GPU
        }
        val requestedMissing = (preferred == ACCEL_HTP && htp.isEmpty()) || (preferred == ACCEL_GPU && gpu.isEmpty())
        if (allowFallback && requestedMissing && gpu.isEmpty() && ModelLocator.liteRtModel(appContext) != null) {
            Log.w(TAG, "Hexagon HTP and llama.cpp OpenCL are unavailable, using LiteRT GPU")
            return ACCEL_LITERT
        }
        error("没有可用的 Hexagon NPU 或 OpenCL GPU，不会回退到 CPU。\n$probe")
    }

    private fun loadLocked(
        modelPath: String,
        maxNumTokens: Int,
        enableThinking: Boolean,
        accelerator: Int,
        allowFallback: Boolean,
    ): EngineLoadResult {
        val selected = chooseAccelerator(accelerator, allowFallback)
        if (selected == ACCEL_LITERT) {
            return loadLiteRtLocked(maxNumTokens, enableThinking)
        }
        liteRt.close()

        var initMs = 0L
        val reload = handle == 0L || activeModelPath != modelPath || activeMaxNumTokens != maxNumTokens ||
            activeAccelerator != selected
        if (reload) {
            releaseLocked()
            val backend = if (selected == ACCEL_GPU) "OpenCL GPU" else "Hexagon HTP"
            Log.i(TAG, "Loading Q4_0 GGUF on $backend: $modelPath n_ctx=$maxNumTokens")
            val started = SystemClock.elapsedRealtime()
            handle = LlamaNative.nativeLoad(modelPath, maxNumTokens, selected)
            initMs = SystemClock.elapsedRealtime() - started
            if (handle == 0L) {
                error("$backend model load returned an empty session")
            }
            activeModelPath = modelPath
            activeMaxNumTokens = maxNumTokens
            activeAccelerator = selected
            Log.i(TAG, "$backend session ready in ${initMs}ms | ${DeviceMemoryMonitor.snapshot().formatSummary()}")
        }
        if (reload || activeEnableThinking != enableThinking) {
            LlamaNative.nativeReset(handle, enableThinking)
            activeEnableThinking = enableThinking
        }
        return EngineLoadResult(modelPath, initMs, maxNumTokens, selected, DeviceMemoryMonitor.snapshot())
    }

    private fun loadLiteRtLocked(maxNumTokens: Int, enableThinking: Boolean): EngineLoadResult {
        val model = ModelLocator.liteRtModel(appContext)
            ?: error("没有可用的 .litertlm GPU 模型")
        if (handle != 0L) {
            runCatching { LlamaNative.nativeCancel(handle) }
            runCatching { LlamaNative.nativeFree(handle) }
            handle = 0
        }
        val initMs = liteRt.ensureLoaded(model.absolutePath, maxNumTokens, enableThinking)
        activeModelPath = model.absolutePath
        activeMaxNumTokens = maxNumTokens
        activeEnableThinking = enableThinking
        activeAccelerator = ACCEL_LITERT
        return EngineLoadResult(model.absolutePath, initMs, maxNumTokens, ACCEL_LITERT, DeviceMemoryMonitor.snapshot())
    }

    suspend fun resetConversation(enableThinking: Boolean) = withContext(dispatcher) {
        mutex.withLock {
            if (activeAccelerator == ACCEL_LITERT) {
                liteRt.reset(enableThinking)
                activeEnableThinking = enableThinking
            } else if (handle != 0L) {
                LlamaNative.nativeReset(handle, enableThinking)
                activeEnableThinking = enableThinking
            }
        }
    }

    fun streamMessage(
        prompt: String,
        enableThinking: Boolean,
        maxOutputTokens: Int = 512,
    ): Flow<StreamEvent> {
        if (activeAccelerator == ACCEL_LITERT) {
            return liteRt.stream(prompt, enableThinking, maxOutputTokens).flowOn(dispatcher)
        }
        return callbackFlow {
        val started = SystemClock.elapsedRealtime()
        var firstTokenMs: Long? = null
        val answer = StringBuilder()
        val thought = StringBuilder()
        val raw = StringBuilder()

        mutex.withLock {
            check(handle != 0L) { "Hexagon session is not loaded" }
            if (activeEnableThinking != enableThinking) {
                LlamaNative.nativeReset(handle, enableThinking)
                activeEnableThinking = enableThinking
            }
            // A thinking trace on Qwen3.5 often spends several hundred tokens before
            // the closing tag. The old 512 cap ended inside the trace, so the answer never appeared.
            val outputBudget = maxOutputTokens.coerceAtLeast(
                (activeMaxNumTokens - 640).coerceIn(768, 1536)
            )
            LlamaNative.nativeGenerate(
                handle,
                prompt,
                outputBudget,
                enableThinking,
                object : PieceCallback {
                    override fun onPiece(text: String) {
                        if (text.isEmpty()) {
                            return
                        }
                        if (firstTokenMs == null) {
                            firstTokenMs = SystemClock.elapsedRealtime() - started
                        }
                        raw.append(text)
                        val (thoughtNow, answerNow) = splitThink(raw.toString(), enableThinking)
                        if (thoughtNow != thought.toString() || answerNow != answer.toString()) {
                            thought.clear()
                            thought.append(thoughtNow)
                            answer.clear()
                            answer.append(answerNow)
                            trySend(
                                StreamEvent.Delta(
                                    text = answerNow,
                                    thought = thoughtNow,
                                    wallTtftMs = firstTokenMs,
                                )
                            )
                        }
                    }
                },
            )
        }

        val metrics = LlamaNative.nativeLastMetrics(handle)
        val totalMs = SystemClock.elapsedRealtime() - started
        trySend(
            StreamEvent.Completed(
                GenerationMetrics(
                    wallTtftMs = firstTokenMs ?: totalMs,
                    wallTotalMs = totalMs,
                    prefillTokens = metrics.getOrElse(0) { 0f }.toInt(),
                    prefillTokPerSec = metrics.getOrElse(1) { 0f }.toDouble(),
                    decodeTokens = metrics.getOrElse(2) { 0f }.toInt(),
                    decodeTokPerSec = metrics.getOrElse(3) { 0f }.toDouble(),
                    kvTokenCount = LlamaNative.nativeKvTokens(handle),
                    memoryAfter = DeviceMemoryMonitor.snapshot(),
                )
            )
        )
        close()
        }.flowOn(dispatcher)
    }

    fun cancelActiveGeneration() {
        if (activeAccelerator == ACCEL_LITERT) {
            liteRt.cancel()
            return
        }
        if (handle != 0L) {
            runCatching { LlamaNative.nativeCancel(handle) }
        }
    }

    suspend fun runNativeGpuBenchmark(
        modelPath: String,
        prefillTokens: Int = 256,
        decodeTokens: Int = 128,
        maxNumTokens: Int = 2048,
        accelerator: Int = ACCEL_HTP,
    ): NativeBenchmarkSummary = withContext(dispatcher) {
        mutex.withLock { benchmarkLocked(modelPath, prefillTokens, decodeTokens, maxNumTokens, accelerator) }
    }

    private fun benchmarkLocked(
        modelPath: String,
        prefillTokens: Int,
        decodeTokens: Int,
        maxNumTokens: Int,
        accelerator: Int,
    ): NativeBenchmarkSummary {
        loadLocked(modelPath, maxNumTokens, activeEnableThinking, accelerator, allowFallback = false)
        val started = SystemClock.elapsedRealtime()
        val values = LlamaNative.nativeBenchmark(handle, prefillTokens, decodeTokens)
        val elapsed = SystemClock.elapsedRealtime() - started
        LlamaNative.nativeReset(handle, activeEnableThinking)
        return NativeBenchmarkSummary(
            prefillTokens = values.getOrElse(0) { 0f }.toInt(),
            prefillTokPerSec = values.getOrElse(1) { 0f }.toDouble(),
            decodeTokens = values.getOrElse(2) { 0f }.toInt(),
            decodeTokPerSec = values.getOrElse(3) { 0f }.toDouble(),
            initTimeSec = elapsed / 1000.0,
            ttftSec = if (values.getOrElse(1) { 0f } > 0f) {
                values[0] / values[1].toDouble()
            } else {
                0.0
            },
            maxNumTokens = maxNumTokens,
            memoryAfter = DeviceMemoryMonitor.snapshot(),
        )
    }

    suspend fun closeAll() = withContext(dispatcher) {
        mutex.withLock { releaseLocked() }
        executor.shutdown()
    }

    private fun releaseLocked() {
        if (handle != 0L) {
            runCatching { LlamaNative.nativeCancel(handle) }
            runCatching { LlamaNative.nativeFree(handle) }
        }
        handle = 0
        liteRt.close()
        activeModelPath = null
    }

    suspend fun compareAccelerators(
        modelPath: String,
        prefillTokens: Int = 256,
        decodeTokens: Int = 128,
        maxNumTokens: Int = 2048,
    ): Pair<NativeBenchmarkSummary, NativeBenchmarkSummary> = withContext(dispatcher) {
        mutex.withLock {
            val htp = benchmarkLocked(modelPath, prefillTokens, decodeTokens, maxNumTokens, ACCEL_HTP)
            Log.i(
                TAG,
                "COMPARE HTP pp${htp.prefillTokens}=${"%.2f".format(htp.prefillTokPerSec)} tg${htp.decodeTokens}=${"%.2f".format(htp.decodeTokPerSec)}",
            )
            val gpu = benchmarkLocked(modelPath, prefillTokens, decodeTokens, maxNumTokens, ACCEL_GPU)
            Log.i(
                TAG,
                "COMPARE GPU pp${gpu.prefillTokens}=${"%.2f".format(gpu.prefillTokPerSec)} tg${gpu.decodeTokens}=${"%.2f".format(gpu.decodeTokPerSec)}",
            )
            htp to gpu
        }
    }
}

private fun String.lineValue(key: String): String {
    val prefix = "$key="
    return lineSequence().firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim().orEmpty()
}
