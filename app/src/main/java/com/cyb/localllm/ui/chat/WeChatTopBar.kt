package com.cyb.localllm.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cyb.localllm.chat.EngineStatus
import com.cyb.localllm.ui.theme.LocalChatPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeChatTopBar(
    engineStatus: EngineStatus,
    useGpu: Boolean,
    isGenerating: Boolean,
    hasMessages: Boolean,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalChatPalette.current

    val titleText = when (engineStatus) {
        is EngineStatus.Ready -> engineStatus.modelName
        is EngineStatus.Loading -> engineStatus.modelName
        else -> "玄戒端侧助手"
    }

    val (dotColor, statusText) = when {
        isGenerating -> palette.accentGreen to if (useGpu) "OpenCL GPU 正在生成..." else "Hexagon NPU 正在生成..."
        engineStatus is EngineStatus.Ready -> palette.accentGreen to if (useGpu) "OpenCL GPU · 就绪" else "Hexagon HTP · 就绪"
        engineStatus is EngineStatus.Loading -> Color(0xFFE5A000) to if (useGpu) "正在把模型加载到 OpenCL GPU..." else "正在把 Q4_0 加载到 NPU..."
        engineStatus is EngineStatus.MissingModel -> MaterialTheme.colorScheme.error to "未检测到 Q4_0 GGUF"
        engineStatus is EngineStatus.Error -> MaterialTheme.colorScheme.error to "NPU 初始化失败"
        else -> MaterialTheme.colorScheme.outline to "等待初始化"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.topBarContainer)
    ) {
        TopAppBar(
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            actions = {
                if (hasMessages) {
                    IconButton(onClick = onNewChat) {
                        Icon(
                            imageVector = Icons.Rounded.AddComment,
                            contentDescription = "新对话",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "模型与硬件设置",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = palette.topBarContainer,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        )

        AnimatedVisibility(
            visible = engineStatus is EngineStatus.Loading,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.topBarContainer)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LinearWavyProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.accentGreen,
                    trackColor = palette.accentGreen.copy(alpha = 0.18f),
                )
                Text(
                    text = if (useGpu) {
                        "正在把模型加载到 OpenCL GPU..."
                    } else {
                        "正在把 Qwen3.5-4B Q4_0 加载到骁龙 Hexagon NPU..."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
    }
}
