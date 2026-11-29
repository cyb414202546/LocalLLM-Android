package com.cyb.localllm

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.cyb.localllm.chat.ChatViewModel
import com.cyb.localllm.ui.chat.ChatScreen
import com.cyb.localllm.ui.theme.LocalLLMTheme

class MainActivity : ComponentActivity() {
    private val chatViewModel: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LocalLLMTheme {
                val state by chatViewModel.uiState.collectAsState()
                ChatScreen(
                    state = state,
                    onInputChange = chatViewModel::onInputChanged,
                    onSend = { chatViewModel.sendMessage() },
                    onQuickPromptClick = { prompt -> chatViewModel.sendMessage(prompt) },
                    onStop = chatViewModel::stopGeneration,
                    onNewChat = chatViewModel::startNewChat,
                    onToggleThinking = chatViewModel::setEnableThinking,
                    onToggleMessageThinking = chatViewModel::toggleThinkingExpanded,
                    onSelectModel = chatViewModel::selectModel,
                    onSelectMaxTokens = chatViewModel::setMaxNumTokens,
                    onRescanModels = chatViewModel::scanModelsAndPreload,
                    onClearCache = chatViewModel::clearShaderCache,
                    onRunBenchmark = chatViewModel::runQuickGpuBenchmark,
                    onSelectAccelerator = chatViewModel::setUseGpu,
                    onCompareAccelerators = chatViewModel::runAcceleratorComparison,
                    onRefreshMemory = chatViewModel::refreshMemory,
                    onCopyFeedback = chatViewModel::showSnackbar,
                    onConsumeSnackbar = chatViewModel::consumeSnackbar,
                )
            }
        }
        handleIntentExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        val demoPrompt = intent?.getStringExtra("demo_prompt")
        if (!demoPrompt.isNullOrBlank()) {
            chatViewModel.enqueueDemoPrompt(demoPrompt)
        }
        if (intent?.getBooleanExtra("compare_bench", false) == true) {
            chatViewModel.enqueueComparison()
        }
    }
}
