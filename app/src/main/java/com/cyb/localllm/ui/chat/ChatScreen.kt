package com.cyb.localllm.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cyb.localllm.chat.ChatUiState
import com.cyb.localllm.chat.EngineStatus
import com.cyb.localllm.chat.QuickPrompt
import com.cyb.localllm.llm.LocalModelFile
import com.cyb.localllm.ui.theme.LocalChatPalette
import kotlinx.coroutines.launch

private const val TIMESTAMP_GAP_MS = 5L * 60L * 1000L
private const val TAIL_SLOP_PX = 72

private fun LazyListState.isTailVisible(): Boolean {
    val info = layoutInfo
    if (info.totalItemsCount == 0) return true
    val last = info.visibleItemsInfo.lastOrNull() ?: return false
    if (last.index < info.totalItemsCount - 1) return false
    return last.offset + last.size <= info.viewportEndOffset + TAIL_SLOP_PX
}

/**
 * Keep the end of the last bubble on screen. [scrollToItem] alone aligns the item start,
 * so a reply taller than the viewport snaps back to its first line.
 */
private suspend fun LazyListState.revealTail() {
    val lastIndex = layoutInfo.totalItemsCount - 1
    if (lastIndex < 0) return
    val visibleLast = layoutInfo.visibleItemsInfo.lastOrNull()
    if (visibleLast == null || visibleLast.index != lastIndex) {
        scrollToItem(lastIndex)
    }
    val item = layoutInfo.visibleItemsInfo.lastOrNull() ?: return
    if (item.index != lastIndex) return
    val delta = item.offset + item.size - layoutInfo.viewportEndOffset
    if (delta > 1) {
        scroll { scrollBy(delta.toFloat()) }
    }
}

@Composable
fun ChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onQuickPromptClick: (String) -> Unit,
    onStop: () -> Unit,
    onNewChat: () -> Unit,
    onToggleThinking: (Boolean) -> Unit,
    onToggleMessageThinking: (Long) -> Unit,
    onSelectModel: (LocalModelFile) -> Unit,
    onSelectMaxTokens: (Int) -> Unit,
    onRescanModels: () -> Unit,
    onClearCache: () -> Unit,
    onRunBenchmark: () -> Unit,
    onSelectAccelerator: (Boolean) -> Unit,
    onCompareAccelerators: () -> Unit,
    onRefreshMemory: () -> Unit,
    onCopyFeedback: (String) -> Unit,
    onConsumeSnackbar: () -> Unit,
) {
    val palette = LocalChatPalette.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        onConsumeSnackbar()
    }

    // True only when the end of the last bubble is on screen. A streaming reply is one
    // tall item, so "last index is visible" is also true while the user is reading its top.
    val tailVisible by remember {
        derivedStateOf { listState.isTailVisible() }
    }
    var followTail by remember { mutableStateOf(true) }
    val scrollingProgrammatically = remember { mutableStateOf(false) }

    suspend fun keepTailInView() {
        if (state.messages.isEmpty()) return
        scrollingProgrammatically.value = true
        try {
            listState.revealTail()
            // Item height changes in the layout pass after the new tokens are composed.
            withFrameNanos { }
            listState.revealTail()
        } finally {
            scrollingProgrammatically.value = false
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to tailVisible }
            .collect { (scrolling, atTail) ->
                if (scrollingProgrammatically.value) return@collect
                if (!scrolling) {
                    followTail = atTail
                } else if (!atTail) {
                    followTail = false
                }
            }
    }

    // A new bubble should show its tail. Streaming updates must not, or a user who
    // scrolled up gets pulled back.
    val lastContentLength = state.messages.lastOrNull()?.let { it.content.length + it.thought.length } ?: 0
    var seenMessageCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.messages.size, lastContentLength) {
        val newMessage = state.messages.size != seenMessageCount
        seenMessageCount = state.messages.size
        if (state.messages.isEmpty()) return@LaunchedEffect
        if (newMessage) followTail = true
        if (!followTail) return@LaunchedEffect
        if (!newMessage && listState.isScrollInProgress && !scrollingProgrammatically.value) return@LaunchedEffect
        keepTailInView()
    }

    val copyToClipboard: (String) -> Unit = { text ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("LocalLLM", text))
        onCopyFeedback("已复制到剪贴板")
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = palette.chatCanvas,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            WeChatTopBar(
                engineStatus = state.engineStatus,
                useGpu = state.useGpu,
                isGenerating = state.isGenerating,
                hasMessages = state.messages.isNotEmpty(),
                onNewChat = onNewChat,
                onOpenSettings = { showSettings = true },
            )
        },
        bottomBar = {
            WeChatInputBar(
                inputText = state.inputText,
                isEngineReady = state.engineStatus is EngineStatus.Ready,
                isGenerating = state.isGenerating,
                enableThinking = state.enableThinking,
                onInputChange = onInputChange,
                onToggleThinking = onToggleThinking,
                onSend = onSend,
                onStop = onStop,
            )
        },
    ) { innerPadding ->
        // Centered max-width container so unfolded Xiaomi 18 Fold wide screens look balanced & refined
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 780.dp)
            ) {
                when {
                    state.engineStatus is EngineStatus.MissingModel -> {
                        MissingModelView(
                            expectedPath = state.engineStatus.expectedPath,
                            onRetry = onRescanModels,
                        )
                    }

                    state.engineStatus is EngineStatus.Error && state.messages.isEmpty() -> {
                        EngineErrorView(
                            error = state.engineStatus.message,
                            onRetry = onRescanModels,
                        )
                    }

                    state.messages.isEmpty() -> {
                        WelcomeEmptyState(
                            state = state,
                            onPromptClick = onQuickPromptClick,
                        )
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 18.dp),
                        ) {
                            itemsIndexed(
                                items = state.messages,
                                key = { _, msg -> msg.id },
                            ) { index, msg ->
                                val prevTs = state.messages.getOrNull(index - 1)?.timestampMs
                                val showTimestamp = prevTs == null || (msg.timestampMs - prevTs) > TIMESTAMP_GAP_MS
                                if (showTimestamp) {
                                    TimestampDivider(timestampMs = msg.timestampMs)
                                }
                                WeChatMessageRow(
                                    message = msg,
                                    onCopyText = copyToClipboard,
                                    onToggleThinking = onToggleMessageThinking,
                                )
                            }
                        }

                        // Jump-to-bottom button when user scrolls up
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !tailVisible && state.messages.isNotEmpty(),
                            enter = fadeIn() + scaleIn(initialScale = 0.85f),
                            exit = fadeOut() + scaleOut(targetScale = 0.85f),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(14.dp),
                        ) {
                            SmallFloatingActionButton(
                                onClick = {
                                    followTail = true
                                    scope.launch { keepTailInView() }
                                },
                                shape = CircleShape,
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = palette.accentGreen,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "回到底部",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsBottomSheet(
            state = state,
            onDismiss = { showSettings = false },
            onRefreshMemory = onRefreshMemory,
            onSelectModel = onSelectModel,
            onToggleThinking = onToggleThinking,
            onSelectMaxTokens = onSelectMaxTokens,
            onRescanModels = onRescanModels,
            onClearCache = onClearCache,
            onRunBenchmark = onRunBenchmark,
            onSelectAccelerator = onSelectAccelerator,
            onCompareAccelerators = onCompareAccelerators,
        )
    }
}

private fun offlineChipLabel(useGpu: Boolean): String {
    val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE
    val name = when (soc.uppercase()) {
        "SM8850", "SM8850P" -> "骁龙 8 Elite Gen 5"
        "SM8750", "SM8750P" -> "骁龙 8 Elite"
        "SM8650", "SM8650P" -> "骁龙 8 Gen 3"
        "SM8550", "SM8550P" -> "骁龙 8 Gen 2"
        "SM8475" -> "骁龙 8+ Gen 1"
        "SM8450" -> "骁龙 8 Gen 1"
        else -> soc.ifBlank { "骁龙" }
    }
    val backend = if (useGpu) "OpenCL GPU" else "Hexagon NPU"
    return "纯端侧离线运行 · $name $backend"
}

@Composable
private fun WelcomeEmptyState(
    state: ChatUiState,
    onPromptClick: (String) -> Unit,
) {
    val palette = LocalChatPalette.current
    val ready = state.engineStatus is EngineStatus.Ready

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.accentGreen.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = palette.accentGreen,
                modifier = Modifier.size(34.dp),
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = state.selectedModel?.displayName ?: "玄戒本地大模型",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        Spacer(modifier = Modifier.height(6.dp))

        AssistChip(
            onClick = {},
            label = {
                Text(
                    text = offlineChipLabel(state.useGpu),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
        )

        Spacer(modifier = Modifier.height(22.dp))

        // 2x2 WeChat-clean Material 3 quick suggestion cards
        val pairs = state.quickPrompts.chunked(2)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            pairs.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowItems.forEach { item ->
                        QuickPromptCard(
                            item = item,
                            enabled = ready && !state.isGenerating,
                            onClick = { onPromptClick(item.prompt) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPromptCard(
    item: QuickPrompt,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalChatPalette.current
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = palette.assistantBubble.copy(alpha = if (enabled) 1f else 0.65f),
        border = BorderStroke(0.5.dp, palette.hairline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) palette.accentGreen else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun MissingModelView(
    expectedPath: String,
    onRetry: () -> Unit,
) {
    val palette = LocalChatPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "未检测到 Qwen3.5-4B Q4_0 GGUF",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = palette.assistantBubble),
        ) {
            Text(
                text = "请通过 adb push 将模型放入：\n$expectedPath",
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onRetry,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("重新扫描目录")
        }
    }
}

@Composable
private fun EngineErrorView(
    error: String,
    onRetry: () -> Unit,
) {
    val palette = LocalChatPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "NPU 和 GPU 都不可用（不会回退到 CPU）",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onRetry,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("重试初始化")
        }
    }
}
