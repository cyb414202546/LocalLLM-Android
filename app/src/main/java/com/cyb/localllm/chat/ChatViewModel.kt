package com.cyb.localllm.chat

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
            _uiState.update {
                it.copy(
                    selectedModel = target,
                    engineStatus = EngineStatus.Loading(target.displayName),
                )
            }
            try {
                val res = sessionManager.ensureInitialized(
                    modelPath = target.file.absolutePath,
                    maxNumTokens = maxTokens,
                    enableThinking = thinking,
                    useShaderCache = true,
                )
                _uiState.update {
                    it.copy(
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
            } catch (t: Throwable) {
                Log.e(TAG, "GPU engine init failed", t)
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
            val contentBuilder = StringBuilder()
            val thoughtBuilder = StringBuilder()
            try {
                sessionManager.streamMessage(
                    prompt = prompt,
                    enableThinking = enableThinking,
                    maxOutputTokens = 512,
                ).collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> {
                            if (event.text.isNotEmpty()) contentBuilder.append(event.text)
                            if (event.thought.isNotEmpty()) thoughtBuilder.append(event.thought)
                            val updatedText = contentBuilder.toString()
                            val updatedThought = thoughtBuilder.toString()
                            _uiState.update { current ->
                                current.copy(
                                    messages = current.messages.map { msg ->
                                        if (msg.id == assistantMsgId) {
                                            msg.copy(
                                                content = updatedText,
                                                thought = updatedThought,
                                                isWaitingFirstToken = false,
                                                // Auto-collapse thought once main answer starts streaming
                                                thinkingExpanded = if (updatedText.isNotEmpty()) {
                                                    false
                                                } else {
                                                    msg.thinkingExpanded
                                                },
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
                                                thinkingExpanded = false,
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
                    snackbarMessage = "已开启新对话，GPU KV 缓存已清空",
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
            val count = sessionManager.clearShaderCache()
            _uiState.update {
                it.copy(
                    snackbarMessage = "已清理 $count 个 GPU Shader 缓存文件",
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
                )
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        lastBenchmark = summary,
                        memory = DeviceMemoryMonitor.snapshot(),
                        kvTokenCount = 0,
                        snackbarMessage = String.format(
                            "GPU 测速完成：PP %.1f / TG %.1f tok/s",
                            summary.prefillTokPerSec,
                            summary.decodeTokPerSec,
                        ),
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isRunningBenchmark = false,
                        snackbarMessage = "GPU 测速失败：${t.message}",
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
