package com.cyb.localllm.chat

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cyb.localllm.llm.ACCEL_GPU
import com.cyb.localllm.llm.ACCEL_HTP
import com.cyb.localllm.llm.ACCEL_LITERT
import com.cyb.localllm.llm.DeviceMemoryMonitor
import com.cyb.localllm.llm.LocalLlmSessionManager
import com.cyb.localllm.llm.LocalModelFile
import com.cyb.localllm.llm.ModelLocator
import com.cyb.localllm.llm.StreamEvent
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "LocalLlmChatVM"

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val sessionManager = LocalLlmSessionManager(application.applicationContext)
    private val idGenerator = AtomicLong(1L)
    private var generationJob: Job? = null
    private var pendingDemoPrompt: String? = null
    private var pendingComparison = false

    private val _uiState = MutableStateFlow(buildInitialState(application))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    init {
        scanModelsAndPreload()
    }

    private fun buildInitialState(app: Application): ChatUiState {
        val (clOk, _) = DeviceMemoryMonitor.probeOpenClAvailable()
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
        } else {
            Build.HARDWARE
        }
        return ChatUiState(
            deviceTitle = "${Build.MANUFACTURER} ${Build.MODEL}",
            socInfo = "$soc · Android ${Build.VERSION.RELEASE}",
            openClReady = clOk,
            memory = DeviceMemoryMonitor.snapshot(),
        )
    }

    fun scanModelsAndPreload() {
        val app = getApplication<Application>()
        val models = ModelLocator.discoverModels(app)
        val current = _uiState.value.selectedModel
        val chosen = models.firstOrNull { it.file.absolutePath == current?.file?.absolutePath }
            ?: models.firstOrNull()

        if (chosen == null) {
            _uiState.update {
                it.copy(
                    availableModels = emptyList(),
                    selectedModel = null,
                    engineStatus = EngineStatus.MissingModel(ModelLocator.expectedPushPath(app)),
                    memory = DeviceMemoryMonitor.snapshot(),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                availableModels = models,
                selectedModel = chosen,
            )
        }
        initializeEngine(chosen)
    }

    fun initializeEngine(model: LocalModelFile? = _uiState.value.selectedModel) {
        val target = model ?: return
        val maxTokens = _uiState.value.maxNumTokens
        val thinking = _uiState.value.enableThinking

        viewModelScope.launch {
            val preferred = if (_uiState.value.useGpu) ACCEL_GPU else ACCEL_HTP
            try {
                val selected = sessionManager.resolveAccelerator(preferred)
                _uiState.update {
                    it.copy(
                        selectedModel = target,
                        useGpu = selected != ACCEL_HTP,
                        engineStatus = EngineStatus.Loading(target.displayName),
                        snackbarMessage = when {
                            preferred == ACCEL_HTP && selected == ACCEL_GPU ->
                                "未检测到 Hexagon NPU，已改用 OpenCL GPU"
                            selected == ACCEL_LITERT ->
                                "未检测到 Hexagon NPU，已改用 LiteRT OpenCL GPU"
                            else -> it.snackbarMessage
                        },
                    )
                }
                val res = sessionManager.ensureInitialized(
                    modelPath = target.file.absolutePath,
                    maxNumTokens = maxTokens,
                    enableThinking = thinking,
                    accelerator = selected,
                )
                _uiState.update {
                    it.copy(
                        useGpu = res.accelerator != ACCEL_HTP,
                        engineStatus = EngineStatus.Ready(
                            modelName = target.displayName,
                            initTimeMs = res.initTimeMs,
                        ),
                        memory = res.memoryAfter,
                        kvTokenCount = 0,
                    )
                }
                pendingDemoPrompt?.let { demo ->
                    pendingDemoPrompt = null
                    sendMessage(demo)
                }
                if (pendingComparison) {
                    pendingComparison = false
                    runAcceleratorComparison()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Hexagon engine init failed", t)
                _uiState.update {
                    it.copy(
                        engineStatus = EngineStatus.Error(
                            t.message ?: t.javaClass.simpleName
                        ),
                        memory = DeviceMemoryMonitor.snapshot(),
                    )
                }
            }
        }
    }

    fun onInputChanged(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun enqueueComparison() {
        if (_uiState.value.engineStatus is EngineStatus.Ready && !_uiState.value.isRunningBenchmark) {
            runAcceleratorComparison()
        } else {
            pendingComparison = true
        }
    }

    fun enqueueDemoPrompt(prompt: String) {
        if (prompt.isBlank()) return
        if (_uiState.value.engineStatus is EngineStatus.Ready && !_uiState.value.isGenerating) {
            sendMessage(prompt)
        } else {
            pendingDemoPrompt = prompt
        }
    }

    fun sendMessage(rawPrompt: String = _uiState.value.inputText) {
        val prompt = rawPrompt.trim()
        val state = _uiState.value
        if (prompt.isEmpty() || state.isGenerating || state.engineStatus !is EngineStatus.Ready) {
            return
        }

        val now = System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = idGenerator.getAndIncrement(),
            role = ChatRole.USER,
            content = prompt,
            timestampMs = now,
        )
        val assistantMsgId = idGenerator.getAndIncrement()
        val assistantPlaceholder = ChatMessage(
            id = assistantMsgId,
            role = ChatRole.ASSISTANT,
            content = "",
            thought = "",
            timestampMs = now + 1L,
            isStreaming = true,
            isWaitingFirstToken = true,
            thinkingExpanded = state.enableThinking,
        )

        _uiState.update {
            it.copy(
                inputText = "",
                isGenerating = true,
                messages = it.messages + userMsg + assistantPlaceholder,
            )
        }

        val enableThinking = state.enableThinking
        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            try {
                sessionManager.streamMessage(
                    prompt = prompt,
                    enableThinking = enableThinking,
                    maxOutputTokens = 512,
                ).collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> {
                            val finalAnswer = event.text
                            val updatedThought = event.thought
                            val closed = finalAnswer.isNotEmpty()
                            // Qwen3.5 often spends the whole budget inside <think> and only
                            // drafts the reply there. Show that draft as the bubble until
                            // the real text after </think> arrives.
                            val shown = if (closed) finalAnswer else provisionalAnswer(updatedThought)
                            _uiState.update { current ->
                                current.copy(
                                    messages = current.messages.map { msg ->
                                        if (msg.id == assistantMsgId) {
                                            val justClosed = closed && !msg.hasFinalAnswer
                                            msg.copy(
                                                content = shown,
                                                thought = updatedThought,
                                                isWaitingFirstToken = false,
                                                hasFinalAnswer = msg.hasFinalAnswer || closed,
                                                thinkingExpanded = if (justClosed) false else msg.thinkingExpanded,
                                            )
                                        } else {
                                            msg
                                        }
                                    }
                                )
                            }
                        }

                        is StreamEvent.Completed -> {
                            val m = event.metrics
                            _uiState.update { current ->
                                current.copy(
                                    isGenerating = false,
                                    kvTokenCount = m.kvTokenCount,
                                    memory = m.memoryAfter,
                                    messages = current.messages.map { msg ->
                                        if (msg.id == assistantMsgId) {
                                            msg.copy(
                                                isStreaming = false,
                                                isWaitingFirstToken = false,
                                                metrics = MessageMetrics(
                                                    wallTtftMs = m.wallTtftMs,
                                                    wallTotalMs = m.wallTotalMs,
                                                    prefillTokens = m.prefillTokens,
                                                    prefillTokPerSec = m.prefillTokPerSec,
                                                    decodeTokens = m.decodeTokens,
                                                    decodeTokPerSec = m.decodeTokPerSec,
                                                    kvTokenCount = m.kvTokenCount,
                                                ),
                                            )
                                        } else {
                                            msg
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update { current ->
                    current.copy(
                        isGenerating = false,
                        memory = DeviceMemoryMonitor.snapshot(),
                        messages = current.messages.map { msg ->
                            if (msg.id == assistantMsgId) {
                                msg.copy(
                                    content = msg.content.ifBlank { "（已停止生成）" },
                                    isStreaming = false,
                                    isWaitingFirstToken = false,
                                )
                            } else {
                                msg
                            }
                        },
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Streaming generation failed", t)
                val errText = t.message ?: t.javaClass.simpleName
                _uiState.update { current ->
                    current.copy(
                        isGenerating = false,
                        memory = DeviceMemoryMonitor.snapshot(),
                        messages = current.messages.map { msg ->
                            if (msg.id == assistantMsgId) {
                                msg.copy(
                                    isStreaming = false,
                                    isWaitingFirstToken = false,
                                    errorText = errText,
                                )
                            } else {
                                msg
                            }
                        },
                    )
                }
                // If context overflowed or session failed, recreate conversation cleanly
                viewModelScope.launch {
                    runCatching { sessionManager.resetConversation(_uiState.value.enableThinking) }
                }
            }
        }
    }

    fun stopGeneration() {
        sessionManager.cancelActiveGeneration()
        generationJob?.cancel()
    }

    fun toggleThinkingExpanded(messageId: Long) {
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { msg ->
                    if (msg.id == messageId) {
                        msg.copy(thinkingExpanded = !msg.thinkingExpanded)
                    } else {
                        msg
                    }
                }
            )
        }
    }

    fun startNewChat() {
        if (_uiState.value.isGenerating) {
            stopGeneration()
        }
        viewModelScope.launch {
            runCatching { sessionManager.resetConversation(_uiState.value.enableThinking) }
            _uiState.update {
                it.copy(
                    messages = emptyList(),
                    kvTokenCount = 0,
                    memory = DeviceMemoryMonitor.snapshot(),
                    snackbarMessage = "已开启新对话，Hexagon KV 已清空",
                )
            }
        }
    }

    fun setEnableThinking(enabled: Boolean) {
        _uiState.update {
            it.copy(
                enableThinking = enabled,
                snackbarMessage = if (enabled) "已开启深度思考模式" else "已关闭深度思考（更快响应）",
            )
        }
    }

    fun setUseGpu(useGpu: Boolean) {
        if (useGpu == _uiState.value.useGpu) return
        _uiState.update { it.copy(useGpu = useGpu, messages = emptyList(), kvTokenCount = 0) }
        initializeEngine(_uiState.value.selectedModel)
    }

    fun setMaxNumTokens(tokens: Int) {
        if (tokens == _uiState.value.maxNumTokens) return
        _uiState.update { it.copy(maxNumTokens = tokens, messages = emptyList(), kvTokenCount = 0) }
        initializeEngine(_uiState.value.selectedModel)
    }

    fun selectModel(model: LocalModelFile) {
        if (model.file.absolutePath == _uiState.value.selectedModel?.file?.absolutePath &&
            _uiState.value.engineStatus is EngineStatus.Ready
        ) {
            return
        }
        _uiState.update { it.copy(messages = emptyList(), kvTokenCount = 0) }
        initializeEngine(model)
    }

    fun clearShaderCache() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    snackbarMessage = "Hexagon 不使用 GPU Shader 缓存",
                    memory = DeviceMemoryMonitor.snapshot(),
                )
            }
        }
    }

    fun runQuickGpuBenchmark() {
        val model = _uiState.value.selectedModel ?: return
        if (_uiState.value.isGenerating || _uiState.value.isRunningBenchmark) return

        viewModelScope.launch {
            _uiState.update { it.copy(isRunningBenchmark = true) }
            try {
                val summary = sessionManager.runNativeGpuBenchmark(
                    modelPath = model.file.absolutePath,
                    prefillTokens = 256,
                    decodeTokens = 128,
                    maxNumTokens = _uiState.value.maxNumTokens,
                    accelerator = if (_uiState.value.useGpu) ACCEL_GPU else ACCEL_HTP,
                )
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        lastBenchmark = summary,
                        memory = DeviceMemoryMonitor.snapshot(),
                        kvTokenCount = 0,
                        snackbarMessage = String.format(
                            "Hexagon 测速完成：PP %.1f / TG %.1f tok/s",
                            summary.prefillTokPerSec,
                            summary.decodeTokPerSec,
                        ),
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        snackbarMessage = "Hexagon 测速失败：${t.message}",
                    )
                }
            }
        }
    }

    fun runAcceleratorComparison() {
        val model = _uiState.value.selectedModel ?: return
        if (_uiState.value.isGenerating || _uiState.value.isRunningBenchmark) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningBenchmark = true, comparisonText = "正在依次测 Hexagon 和 OpenCL（pp256 / tg128）...") }
            try {
                val (htp, gpu) = sessionManager.compareAccelerators(
                    modelPath = model.file.absolutePath,
                    maxNumTokens = _uiState.value.maxNumTokens,
                )
                val text = String.format(
                    java.util.Locale.US,
                    "同一份 Q4_0，pp%d / tg%d\nHexagon  Prefill %.1f  Decode %.1f tok/s\nOpenCL   Prefill %.1f  Decode %.1f tok/s",
                    htp.prefillTokens,
                    htp.decodeTokens,
                    htp.prefillTokPerSec,
                    htp.decodeTokPerSec,
                    gpu.prefillTokPerSec,
                    gpu.decodeTokPerSec,
                )
                Log.i("LocalLlmNpu", text)
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        useGpu = true,
                        comparisonText = text,
                        lastBenchmark = gpu,
                        memory = DeviceMemoryMonitor.snapshot(),
                        kvTokenCount = 0,
                        snackbarMessage = "NPU / GPU 对比完成",
                    )
                }
            } catch (t: Throwable) {
                Log.e("LocalLlmNpu", "accelerator comparison failed", t)
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        comparisonText = "对比失败：${t.message}",
                        snackbarMessage = "对比失败：${t.message}",
                    )
                }
            }
        }
    }

    fun refreshMemory() {
        _uiState.update { it.copy(memory = DeviceMemoryMonitor.snapshot()) }
    }

    fun showSnackbar(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        sessionManager.cancelActiveGeneration()
        kotlinx.coroutines.runBlocking {
            runCatching { sessionManager.closeAll() }
        }
    }
}

private fun provisionalAnswer(thought: String): String {
    val lines = thought.lineSequence()
        .map { it.trim().trim('*', ' ', '\t') }
        .filter { it.isNotEmpty() }
        .toList()
    val labeled = Regex("""^(?:\d+\.\s*)?([A-Za-z][^:：]{0,48})[:：]\s*(.+)$""")
    for (raw in lines.asReversed()) {
        val match = labeled.find(raw)
        val candidate = (if (match != null) match.groupValues[2] else raw)
            .substringBefore(" (")
            .substringBefore("（")
            .trim()
            .trim('"', '“', '”', '\'', '*', ' ')
        if (candidate.length !in 1..80 || candidate.endsWith(':') || candidate.endsWith('：')) continue
        val lower = candidate.lowercase()
        if (lower.startsWith("wait") || lower.startsWith("let's") || lower.startsWith("okay") ||
            lower.startsWith("actually") || lower.startsWith("however")
        ) {
            continue
        }
        val cjk = candidate.count { it.code > 0x2E80 }
        val isAnswer = candidate.contains('=') ||
            candidate.contains("等于") ||
            Regex("""(?i)equals\s+\d""").containsMatchIn(candidate) ||
            cjk * 2 >= candidate.length
        if (isAnswer) return candidate
    }
    return ""
}
