package com.cyb.localllm.chat

import com.cyb.localllm.llm.DeviceMemoryMonitor
import com.cyb.localllm.llm.LocalModelFile
import com.cyb.localllm.llm.MemorySnapshot
import com.cyb.localllm.llm.NativeBenchmarkSummary

enum class ChatRole {
    USER,
    ASSISTANT,
}

data class MessageMetrics(
    val wallTtftMs: Long,
    val wallTotalMs: Long,
    val prefillTokens: Int,
    val prefillTokPerSec: Double,
    val decodeTokens: Int,
    val decodeTokPerSec: Double,
    val kvTokenCount: Int,
)

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val content: String,
    val thought: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false,
    val isWaitingFirstToken: Boolean = false,
    val thinkingExpanded: Boolean = false,
    val hasFinalAnswer: Boolean = false,
    val errorText: String? = null,
    val metrics: MessageMetrics? = null,
)

sealed interface EngineStatus {
    data object Idle : EngineStatus
    data class Loading(val modelName: String) : EngineStatus
    data class Ready(
        val modelName: String,
        val initTimeMs: Long,
    ) : EngineStatus
    data class MissingModel(val expectedPath: String) : EngineStatus
    data class Error(val message: String) : EngineStatus
}

data class QuickPrompt(
    val title: String,
    val subtitle: String,
    val prompt: String,
)

data class ChatUiState(
    val deviceTitle: String = "",
    val socInfo: String = "",
    val openClReady: Boolean = false,
    val availableModels: List<LocalModelFile> = emptyList(),
    val selectedModel: LocalModelFile? = null,
    val engineStatus: EngineStatus = EngineStatus.Idle,
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
    val isGenerating: Boolean = false,
    val enableThinking: Boolean = false,
    val maxNumTokens: Int = 2048,
    val useGpu: Boolean = false,
    val comparisonText: String? = null,
    val kvTokenCount: Int = 0,
    val memory: MemorySnapshot = DeviceMemoryMonitor.snapshot(),
    val isRunningBenchmark: Boolean = false,
    val lastBenchmark: NativeBenchmarkSummary? = null,
    val snackbarMessage: String? = null,
) {
    val canSend: Boolean
        get() = engineStatus is EngineStatus.Ready && !isGenerating && !isRunningBenchmark && inputText.isNotBlank()

    val quickPrompts: List<QuickPrompt>
        get() = DEFAULT_QUICK_PROMPTS

    companion object {
        val DEFAULT_QUICK_PROMPTS = listOf(
            QuickPrompt(
                title = "通俗科普",
                subtitle = "用生活例子讲清量子纠缠",
                prompt = "请用最通俗的生活例子，在150字内解释什么是量子纠缠。",
            ),
            QuickPrompt(
                title = "Kotlin 实战",
                subtitle = "写一段 Compose 协程防抖工具",
                prompt = "请用 Kotlin 写一个简洁的 Flow / 协程搜索防抖示例代码，并附简短说明。",
            ),
            QuickPrompt(
                title = "数学推理",
                subtitle = "验证端侧 4B 模型分步计算",
                prompt = "请计算 17 乘以 23 等于多少？简要写出心算拆分步骤和最终答案。",
            ),
            QuickPrompt(
                title = "出行灵感",
                subtitle = "周末 2 天成都慢生活路线",
                prompt = "帮我规划一份 2 天成都周末慢生活美食与Citywalk路线，按上午/下午/晚上简洁列出。",
            ),
        )
    }
}
