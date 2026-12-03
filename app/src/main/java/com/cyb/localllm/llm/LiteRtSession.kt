package com.cyb.localllm.llm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val LITERT_TAG = "LocalLlmGpu"

@OptIn(ExperimentalApi::class)
internal class LiteRtSession(private val appContext: Context) {
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var modelPath: String? = null
    private var maxNumTokens: Int = 0

    fun ensureLoaded(path: String, maxNumTokens: Int, enableThinking: Boolean): Long {
        val reload = engine == null || modelPath != path || this.maxNumTokens != maxNumTokens
        var initMs = 0L
        if (reload) {
            close()
            Log.i(LITERT_TAG, "Initializing LiteRT-LM OpenCL GPU: $path n_ctx=$maxNumTokens")
            ExperimentalFlags.enableBenchmark = true
            val config = EngineConfig(
                modelPath = path,
                backend = Backend.GPU(),
                maxNumTokens = maxNumTokens,
                cacheDir = ModelLocator.liteRtCacheDir(appContext).absolutePath,
            )
            val started = SystemClock.elapsedRealtime()
            val created = Engine(config)
            created.initialize()
            initMs = SystemClock.elapsedRealtime() - started
            engine = created
            modelPath = path
            this.maxNumTokens = maxNumTokens
            Log.i(LITERT_TAG, "LiteRT GPU ready in ${initMs}ms")
        }
        if (reload || conversation == null) {
            reset(enableThinking)
        }
        return initMs
    }

    fun reset(enableThinking: Boolean) {
        runCatching { conversation?.cancelProcess() }
        runCatching { conversation?.close() }
        val current = checkNotNull(engine) { "LiteRT GPU 引擎尚未初始化" }
        conversation = current.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(
                    "你是一个运行在手机 OpenCL GPU 上的中文助手。回答应清晰、自然、简洁友好。",
                ),
                samplerConfig = SamplerConfig(topK = 20, topP = 0.8, temperature = 0.7),
                maxOutputToken = 512,
                thinkingConfig = ThinkingConfig(
                    enableThinking = enableThinking,
                    thinkingTokenBudget = if (enableThinking) 256 else 0,
                ),
            ),
        )
    }

    fun stream(prompt: String, enableThinking: Boolean, maxOutputTokens: Int): Flow<StreamEvent> = flow {
        val conv = checkNotNull(conversation) { "LiteRT GPU 引擎尚未初始化" }
        if (engine == null) {
            error("LiteRT GPU 引擎尚未初始化")
        }
        val started = SystemClock.elapsedRealtime()
        var firstTokenMs: Long? = null
        val answer = StringBuilder()
        val thought = StringBuilder()
        conv.sendMessageAsync(
            text = prompt,
            maxOutputToken = maxOutputTokens,
            thinkingConfig = ThinkingConfig(
                enableThinking = enableThinking,
                thinkingTokenBudget = if (enableThinking) 256 else 0,
            ),
        ).collect { chunk ->
            val textDelta = chunk.contents.toString()
            val thoughtDelta = chunk.channels["thought"].orEmpty()
            if (textDelta.isEmpty() && thoughtDelta.isEmpty()) {
                return@collect
            }
            if (firstTokenMs == null) {
                firstTokenMs = SystemClock.elapsedRealtime() - started
            }
            answer.append(textDelta)
            thought.append(thoughtDelta)
            emit(
                StreamEvent.Delta(
                    text = answer.toString(),
                    thought = thought.toString(),
                    wallTtftMs = firstTokenMs,
                ),
            )
        }
        val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
        val totalMs = SystemClock.elapsedRealtime() - started
        emit(
            StreamEvent.Completed(
                GenerationMetrics(
                    wallTtftMs = firstTokenMs ?: totalMs,
                    wallTotalMs = totalMs,
                    prefillTokens = bench?.lastPrefillTokenCount ?: 0,
                    prefillTokPerSec = bench?.lastPrefillTokensPerSecond ?: 0.0,
                    decodeTokens = bench?.lastDecodeTokenCount ?: 0,
                    decodeTokPerSec = bench?.lastDecodeTokensPerSecond ?: 0.0,
                    kvTokenCount = runCatching { conv.getTokenCount() }.getOrDefault(0),
                    memoryAfter = DeviceMemoryMonitor.snapshot(),
                ),
            ),
        )
    }

    fun cancel() {
        runCatching { conversation?.cancelProcess() }
    }

    fun close() {
        runCatching { conversation?.cancelProcess() }
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        modelPath = null
    }
}
