package com.cyb.localllm.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cyb.localllm.chat.ChatUiState
import com.cyb.localllm.chat.EngineStatus
import com.cyb.localllm.llm.LocalModelFile
import com.cyb.localllm.ui.theme.LocalChatPalette
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsBottomSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onRefreshMemory: () -> Unit,
    onSelectModel: (LocalModelFile) -> Unit,
    onToggleThinking: (Boolean) -> Unit,
    onSelectMaxTokens: (Int) -> Unit,
    onRescanModels: () -> Unit,
    onClearCache: () -> Unit,
    onRunBenchmark: () -> Unit,
    onSelectAccelerator: (Boolean) -> Unit,
    onCompareAccelerators: () -> Unit,
) {
    val palette = LocalChatPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) {
        onRefreshMemory()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "端侧 Hexagon NPU 与模型",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            // Hardware & Memory Telemetry Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = palette.accentGreen,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "${state.deviceTitle} · ${state.socInfo}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Text(
                        text = if (state.useGpu) {
                            "加速后端：OpenCL GPU。优先 Hexagon；没有 NPU 时用 llama.cpp OpenCL，再没有则用 LiteRT"
                        } else {
                            "加速后端：llama.cpp ggml-hexagon · 仅 HTP（Q4_0，不回退 CPU）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentGreen,
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = !state.useGpu,
                            onClick = { onSelectAccelerator(false) },
                            enabled = !state.isGenerating && !state.isRunningBenchmark,
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        ) { Text("Hexagon NPU") }
                        SegmentedButton(
                            selected = state.useGpu,
                            onClick = { onSelectAccelerator(true) },
                            enabled = !state.isGenerating && !state.isRunningBenchmark,
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        ) { Text("OpenCL GPU") }
                    }

                    Text(
                        text = "内存：RSS ${state.memory.processRssMb} MB（峰值 ${state.memory.processPeakRssMb} MB）· 可用 ${state.memory.deviceAvailableMb} / ${state.memory.deviceTotalMb} MB",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    // KV Cache usage bar
                    val kvRatio = (state.kvTokenCount.toFloat() / state.maxNumTokens.coerceAtLeast(1)).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "当前上下文 KV 占用",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${state.kvTokenCount} / ${state.maxNumTokens} tokens",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { kvRatio },
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accentGreen,
                            trackColor = palette.accentGreen.copy(alpha = 0.16f),
                        )
                    }

                    (state.engineStatus as? EngineStatus.Ready)?.let { ready ->
                        if (ready.initTimeMs > 0L) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "本次 Hexagon 加载耗时：%.2f s",
                                    ready.initTimeMs / 1000.0,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Local Model Selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "本地模型（只要 Q4_0 GGUF）",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (state.availableModels.isEmpty()) {
                    Text(
                        text = "未找到 Q4_0 GGUF。请把 Qwen3.5-4B-Q4_0.gguf 放到应用 models 目录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.availableModels.forEach { model ->
                            val isSelected = state.selectedModel?.file?.absolutePath == model.file.absolutePath
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectModel(model) },
                                enabled = !state.isGenerating && !state.isRunningBenchmark,
                                label = {
                                    Text(
                                        String.format(
                                            Locale.US,
                                            "%s · %.2f GB",
                                            model.displayName,
                                            model.sizeGb,
                                        )
                                    )
                                },
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)

            // Thinking Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "深度思考模式（Thinking）",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "开启后会输出可折叠推理过程；关闭时回复更接近微信即时响应",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = state.enableThinking,
                    onCheckedChange = onToggleThinking,
                    enabled = !state.isGenerating,
                )
            }

            // Context Length Segmented Control
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "最大上下文窗口（切换将重载引擎）",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                val tokenOptions = listOf(2048, 4096)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    tokenOptions.forEachIndexed { idx, tokens ->
                        SegmentedButton(
                            selected = state.maxNumTokens == tokens,
                            onClick = { onSelectMaxTokens(tokens) },
                            enabled = !state.isGenerating && !state.isRunningBenchmark,
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = tokenOptions.size,
                            ),
                        ) {
                            Text("$tokens tokens")
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)

            // Diagnostics & Benchmark Actions
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Hexagon 测速",
                    style = MaterialTheme.typography.titleSmall,
                )

                if (state.isRunningBenchmark) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearWavyProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accentGreen,
                        )
                        Text(
                            text = "正在用 Hexagon HTP 测速 (pp256 / tg128)...",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accentGreen,
                        )
                    }
                }

                state.comparisonText?.let { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                state.lastBenchmark?.let { b ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "最近一次 Hexagon Benchmark (pp${b.prefillTokens} / tg${b.decodeTokens})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Prefill: %.1f tok/s | Decode: %.1f tok/s | TTFT: %.2fs | Init: %.2fs",
                                    b.prefillTokPerSec,
                                    b.decodeTokPerSec,
                                    b.ttftSec,
                                    b.initTimeSec,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onRunBenchmark,
                        enabled = state.selectedModel != null && !state.isGenerating && !state.isRunningBenchmark,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentGreen),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (state.useGpu) "GPU 测速" else "NPU 测速")
                    }
                    OutlinedButton(
                        onClick = onCompareAccelerators,
                        enabled = state.selectedModel != null && !state.isGenerating && !state.isRunningBenchmark,
                    ) {
                        Text("对比")
                    }

                    OutlinedButton(
                        onClick = onRescanModels,
                        enabled = !state.isGenerating && !state.isRunningBenchmark,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("重载")
                    }

                    OutlinedButton(
                        onClick = onClearCache,
                        enabled = !state.isGenerating && !state.isRunningBenchmark,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CleaningServices,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("清缓存")
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
