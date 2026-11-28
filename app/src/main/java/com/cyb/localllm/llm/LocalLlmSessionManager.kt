package com.cyb.localllm.llm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.benchmark
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "LocalLlmGpu"

data class EngineLoadResult(
    val modelPath: String,
    val initTimeMs: Long,
    val maxNumTokens: Int,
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
 * Strictly GPU-only (OpenCL) LiteRT-LM 0.20.0 session manager.
 * All native Engine / Conversation operations are serialized on a dedicated single thread.
 */
class LocalLlmSessionManager(private val appContext: Context) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LiteRtGpuEngineThread").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var activeModelPath: String? = null
    private var activeMaxNumTokens: Int = 2048
    private var activeEnableThinking: Boolean = false

    init {
        Engine.setNativeMinLogSeverity(LogSeverity.INFO)
    }

    @OptIn(ExperimentalApi::class)
    suspend fun ensureInitialized(
        modelPath: String,
        maxNumTokens: Int = 2048,
        enableThinking: Boolean = false,
        useShaderCache: Boolean = true,
    ): EngineLoadResult = withContext(dispatcher) {
        mutex.withLock {
            val needReloadEngine = engine == null ||
                activeModelPath != modelPath ||
                activeMaxNumTokens != maxNumTokens

            var initMs = 0L
            if (needReloadEngine) {
                releaseLocked()

                val cacheArg = if (useShaderCache) {
                    ModelLocator.cacheDir(appContext).absolutePath
                } else {
                    ":nocache"
                }

                Log.i(TAG, "Initializing LiteRT-LM GPU Engine (OpenCL ONLY): model=$modelPath, maxNumTokens=$maxNumTokens")
                ExperimentalFlags.enableBenchmark = true
                val config = EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.GPU(), // Strictly GPU, never CPU fallback
                    maxNumTokens = maxNumTokens,
                    cacheDir = cacheArg,
                )

                val startMs = SystemClock.elapsedRealtime()
                val createdEngine = Engine(config)
                createdEngine.initialize()
                initMs = SystemClock.elapsedRealtime() - startMs

                engine = createdEngine
                activeModelPath = modelPath
                activeMaxNumTokens = maxNumTokens
                Log.i(TAG, "GPU Engine ready in ${initMs}ms | ${DeviceMemoryMonitor.snapshot().formatSummary()}")
            }

            if (conversation == null || activeEnableThinking != enableThinking) {
                recreateConversationLocked(enableThinking)
            }

            EngineLoadResult(
                modelPath = modelPath,
                initTimeMs = initMs,
                maxNumTokens = maxNumTokens,
                memoryAfter = DeviceMemoryMonitor.snapshot(),
            )
        }
    }

    suspend fun resetConversation(enableThinking: Boolean) = withContext(dispatcher) {
        mutex.withLock {
            if (engine != null) {
                recreateConversationLocked(enableThinking)
            } else {
                activeEnableThinking = enableThinking
            }
        }
    }

    @OptIn(ExperimentalApi::class)
    fun streamMessage(
        prompt: String,
        enableThinking: Boolean,
        maxOutputTokens: Int = 512,
    ): Flow<StreamEvent> = flow {
        val conv = mutex.withLock {
            checkNotNull(engine) { "GPU 引擎尚未初始化" }
            if (conversation == null) {
                recreateConversationLocked(enableThinking)
            }
            checkNotNull(conversation)
        }

        val startMs = SystemClock.elapsedRealtime()
        var firstTokenMs: Long? = null

        val thinkingCfg = ThinkingConfig(
            enableThinking = enableThinking,
            thinkingTokenBudget = if (enableThinking) 256 else 0,
        )

        conv.sendMessageAsync(
            text = prompt,
            maxOutputToken = maxOutputTokens,
            thinkingConfig = thinkingCfg,
        ).collect { chunk ->
            val textDelta = chunk.contents.toString()
            val thoughtDelta = chunk.channels["thought"].orEmpty()
            if (textDelta.isNotEmpty() || thoughtDelta.isNotEmpty()) {
                if (firstTokenMs == null) {
                    firstTokenMs = SystemClock.elapsedRealtime() - startMs
                }
                emit(
                    StreamEvent.Delta(
                        text = textDelta,
                        thought = thoughtDelta,
                        wallTtftMs = firstTokenMs,
                    )
                )
            }
        }

        val totalMs = SystemClock.elapsedRealtime() - startMs
        val benchInfo = runCatching { conv.getBenchmarkInfo() }.getOrNull()
        val kvTokens = runCatching { conv.getTokenCount() }.getOrDefault(0)
        val memAfter = DeviceMemoryMonitor.snapshot()

        emit(
            StreamEvent.Completed(
                GenerationMetrics(
                    wallTtftMs = firstTokenMs ?: totalMs,
                    wallTotalMs = totalMs,
                    prefillTokens = benchInfo?.lastPrefillTokenCount ?: 0,
                    prefillTokPerSec = benchInfo?.lastPrefillTokensPerSecond ?: 0.0,
                    decodeTokens = benchInfo?.lastDecodeTokenCount ?: 0,
                    decodeTokPerSec = benchInfo?.lastDecodeTokensPerSecond ?: 0.0,
                    kvTokenCount = kvTokens,
                    memoryAfter = memAfter,
                )
            )
        )
    }.flowOn(dispatcher)

    fun cancelActiveGeneration() {
        runCatching {
            conversation?.cancelProcess()
        }
    }

    suspend fun clearShaderCache(): Int = withContext(dispatcher) {
        mutex.withLock {
            val dir = ModelLocator.cacheDir(appContext)
            dir.listFiles()?.count { it.deleteRecursively() } ?: 0
        }
    }

    @OptIn(ExperimentalApi::class)
    suspend fun runNativeGpuBenchmark(
        modelPath: String,
        prefillTokens: Int = 256,
        decodeTokens: Int = 128,
        maxNumTokens: Int = 2048,
    ): NativeBenchmarkSummary = withContext(dispatcher) {
        mutex.withLock {
            // Release live conversation/engine so benchmark has full GPU memory headroom
            val prevModel = activeModelPath
            val prevMaxTokens = activeMaxNumTokens
            val prevThinking = activeEnableThinking
            releaseLocked()

            ExperimentalFlags.enableBenchmark = true
            val info: BenchmarkInfo = benchmark(
                modelPath = modelPath,
                backend = Backend.GPU(),
                prefillTokens = prefillTokens,
                decodeTokens = decodeTokens,
                cacheDir = ModelLocator.cacheDir(appContext).absolutePath,
                contents = Contents.of("请简述移动端 GPU 运行大语言模型的优势与带宽瓶颈。"),
                maxNumTokens = maxNumTokens,
            )
            val memAfter = DeviceMemoryMonitor.snapshot()

            // Restore the previous engine so user can immediately continue chatting
            if (prevModel != null) {
                runCatching {
                    val config = EngineConfig(
                        modelPath = prevModel,
                        backend = Backend.GPU(),
                        maxNumTokens = prevMaxTokens,
                        cacheDir = ModelLocator.cacheDir(appContext).absolutePath,
                    )
                    val restored = Engine(config)
                    restored.initialize()
                    engine = restored
                    activeModelPath = prevModel
                    activeMaxNumTokens = prevMaxTokens
                    recreateConversationLocked(prevThinking)
                }
            }

            NativeBenchmarkSummary(
                prefillTokens = info.lastPrefillTokenCount,
                prefillTokPerSec = info.lastPrefillTokensPerSecond,
                decodeTokens = info.lastDecodeTokenCount,
                decodeTokPerSec = info.lastDecodeTokensPerSecond,
                initTimeSec = info.initTimeInSecond,
                ttftSec = info.timeToFirstTokenInSecond,
                maxNumTokens = info.maxNumTokens,
                memoryAfter = memAfter,
            )
        }
    }

    suspend fun closeAll() = withContext(dispatcher) {
        mutex.withLock {
            releaseLocked()
        }
        executor.shutdown()
    }

    private fun recreateConversationLocked(enableThinking: Boolean) {
        runCatching { conversation?.cancelProcess() }
        runCatching { conversation?.close() }
        val currentEngine = checkNotNull(engine)
        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(
                "你是一个运行在用户手机本地 GPU 上的智能中文助手。回答应清晰、自然、简洁友好，善用条理与要点表达。"
            ),
            samplerConfig = SamplerConfig(
                topK = 20,
                topP = 0.8,
                temperature = 0.7,
            ),
            maxOutputToken = 512,
            thinkingConfig = ThinkingConfig(
                enableThinking = enableThinking,
                thinkingTokenBudget = if (enableThinking) 256 else 0,
            ),
        )
        conversation = currentEngine.createConversation(convConfig)
        activeEnableThinking = enableThinking
    }

    private fun releaseLocked() {
        runCatching { conversation?.cancelProcess() }
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        activeModelPath = null
    }
}
