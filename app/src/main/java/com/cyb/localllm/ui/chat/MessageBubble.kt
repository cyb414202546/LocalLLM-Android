package com.cyb.localllm.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyb.localllm.chat.ChatMessage
import com.cyb.localllm.chat.ChatRole
import com.cyb.localllm.ui.theme.LocalChatPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun TimestampDivider(timestampMs: Long) {
    val palette = LocalChatPalette.current
    val formatted = remember(timestampMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(palette.timeChipBg)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        ) {
            Text(
                text = formatted,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun WeChatMessageRow(
    message: ChatMessage,
    onCopyText: (String) -> Unit,
    onToggleThinking: (Long) -> Unit,
) {
    val isUser = message.role == ChatRole.USER
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        val bubbleMaxWidth = (maxWidth * 0.78f).coerceAtMost(540.dp)

        if (isUser) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.Top,
            ) {
                UserSpeechBubble(
                    text = message.content,
                    maxWidth = bubbleMaxWidth,
                    onCopy = { onCopyText(message.content) },
                )
                Spacer(modifier = Modifier.width(6.dp))
                WeChatAvatar(isUser = true)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.Top,
            ) {
                WeChatAvatar(isUser = false)
                Spacer(modifier = Modifier.width(6.dp))
                AssistantSpeechBubble(
                    message = message,
                    maxWidth = bubbleMaxWidth,
                    onCopy = { onCopyText(message.content) },
                    onCopyText = onCopyText,
                    onToggleThinking = { onToggleThinking(message.id) },
                )
            }
        }
    }
}

@Composable
private fun WeChatAvatar(isUser: Boolean) {
    val palette = LocalChatPalette.current
    val bgColor = if (isUser) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        palette.accentGreen.copy(alpha = 0.16f)
    }
    val iconTint = if (isUser) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        palette.accentGreen
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isUser) Icons.Rounded.Person else Icons.Rounded.AutoAwesome,
            contentDescription = if (isUser) "用户" else "AI助手",
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun UserSpeechBubble(
    text: String,
    maxWidth: androidx.compose.ui.unit.Dp,
    onCopy: () -> Unit,
) {
    val palette = LocalChatPalette.current
    Row(verticalAlignment = Alignment.Top) {
        Surface(
            modifier = Modifier.widthIn(max = maxWidth),
            shape = RoundedCornerShape(
                topStart = 12.dp,
                topEnd = 4.dp,
                bottomEnd = 12.dp,
                bottomStart = 12.dp,
            ),
            color = palette.userBubble,
            contentColor = palette.onUserBubble,
        ) {
            SelectionContainer {
                Text(
                    text = text,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.onUserBubble,
                )
            }
        }
        // Subtle WeChat-style right speech triangle
        BubbleTail(
            color = palette.userBubble,
            pointRight = true,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AssistantSpeechBubble(
    message: ChatMessage,
    maxWidth: androidx.compose.ui.unit.Dp,
    onCopy: () -> Unit,
    onCopyText: (String) -> Unit,
    onToggleThinking: () -> Unit,
) {
    val palette = LocalChatPalette.current

    Column(horizontalAlignment = Alignment.Start) {
        if (message.thought.isNotBlank()) {
            ThoughtSection(
                thought = message.thought,
                expanded = message.thinkingExpanded,
                isStreamingThought = message.isStreaming && message.content.isBlank(),
                onToggle = onToggleThinking,
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .padding(bottom = 6.dp),
            )
        }
        val showBubble = message.content.isNotEmpty() ||
            message.errorText != null ||
            (message.isWaitingFirstToken && message.thought.isBlank())
        if (showBubble) Row(verticalAlignment = Alignment.Top) {
            BubbleTail(
                color = palette.assistantBubble,
                pointRight = false,
                modifier = Modifier.padding(top = 12.dp),
            )
            Surface(
                modifier = Modifier.widthIn(max = maxWidth),
                shape = RoundedCornerShape(
                    topStart = 4.dp,
                    topEnd = 12.dp,
                    bottomEnd = 12.dp,
                    bottomStart = 12.dp,
                ),
                color = palette.assistantBubble,
                contentColor = palette.onAssistantBubble,
                border = BorderStroke(0.5.dp, palette.hairline),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (message.isWaitingFirstToken && message.thought.isBlank()) {
                        PrefillWaitingIndicator(startedAtMs = message.timestampMs)
                    }

                    if (message.content.isNotEmpty()) {
                        // SelectionContainer asks the parent list to bring the text into view
                        // whenever the layout changes, which yanks a streaming bubble back to its top.
                        val body: @Composable () -> Unit = {
                            MarkdownBubbleContent(
                                markdown = message.content,
                                textColor = palette.onAssistantBubble,
                                codeSurface = palette.codeSurface,
                                accentColor = palette.accentGreen,
                                onCopyCode = onCopyText,
                            )
                        }
                        if (message.isStreaming) {
                            body()
                        } else {
                            SelectionContainer { body() }
                        }
                    }

                    message.errorText?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                text = "NPU 推理异常：$err",
                                modifier = Modifier.padding(8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
        }

        // Discreet footer below completed AI bubble: speed telemetry + copy action
        if (!message.isStreaming && message.content.isNotBlank()) {
            Row(
                modifier = Modifier.padding(start = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                message.metrics?.let { m ->
                    val summary = if (m.decodeTokPerSec > 0.0) {
                        String.format(
                            Locale.US,
                            "NPU · %.1f tok/s · TTFT %.1fs",
                            m.decodeTokPerSec,
                            m.wallTtftMs / 1000.0,
                        )
                    } else {
                        String.format(Locale.US, "NPU · %.1fs", m.wallTotalMs / 1000.0)
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "复制",
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "复制",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PrefillWaitingIndicator(startedAtMs: Long) {
    val palette = LocalChatPalette.current
    var elapsedMs by remember(startedAtMs) { mutableLongStateOf(0L) }

    LaunchedEffect(startedAtMs) {
        while (true) {
            elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
            delay(100L)
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LoadingIndicator(
            modifier = Modifier.size(26.dp),
            color = palette.accentGreen,
        )
        Column {
            Text(
                text = "NPU 正在思考...",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = String.format(Locale.US, "Hexagon Prefill · %.1fs", elapsedMs / 1000.0),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ThoughtSection(
    thought: String,
    expanded: Boolean,
    isStreamingThought: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = if (expanded) "收起思考" else "展开思考",
                modifier = Modifier
                    .size(16.dp)
                    .rotate(if (expanded) 90f else 0f),
                tint = muted,
            )
            Text(
                text = if (isStreamingThought) "正在思考" else "思考",
                style = MaterialTheme.typography.labelMedium,
                color = muted,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 6.dp, top = 2.dp, bottom = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .padding(vertical = 2.dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(muted.copy(alpha = 0.45f)),
                )
                Text(
                    text = thought.trim(),
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .weight(1f),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    ),
                    color = muted,
                )
            }
        }
    }
}

@Composable
private fun BubbleTail(
    color: Color,
    pointRight: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(width = 6.dp, height = 10.dp)) {
        val path = Path().apply {
            if (pointRight) {
                moveTo(0f, 0f)
                lineTo(size.width, size.height * 0.45f)
                lineTo(0f, size.height)
                close()
            } else {
                moveTo(size.width, 0f)
                lineTo(0f, size.height * 0.45f)
                lineTo(size.width, size.height)
                close()
            }
        }
        drawPath(path = path, color = color)
    }
}

private sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
}

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val result = mutableListOf<MarkdownBlock>()
    val lines = raw.replace("\r\n", "\n").split("\n")
    val paragraphBuffer = StringBuilder()
    var inCode = false
    var codeLang = ""
    val codeBuffer = StringBuilder()

    fun flushParagraph() {
        val text = paragraphBuffer.toString().trimEnd()
        if (text.isNotEmpty()) {
            result.add(MarkdownBlock.Paragraph(text))
        }
        paragraphBuffer.clear()
    }

    for (line in lines) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            if (!inCode) {
                flushParagraph()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim()
                codeBuffer.clear()
            } else {
                result.add(MarkdownBlock.CodeBlock(codeLang, codeBuffer.toString().trimEnd()))
                inCode = false
                codeLang = ""
                codeBuffer.clear()
            }
        } else if (inCode) {
            codeBuffer.append(line).append('\n')
        } else {
            if (paragraphBuffer.isNotEmpty()) paragraphBuffer.append('\n')
            paragraphBuffer.append(line)
        }
    }

    if (inCode) {
        // Streaming incomplete code fence: still render cleanly as a code card
        result.add(MarkdownBlock.CodeBlock(codeLang, codeBuffer.toString().trimEnd()))
    } else {
        flushParagraph()
    }
    return result
}

@Composable
private fun MarkdownBubbleContent(
    markdown: String,
    textColor: Color,
    codeSurface: Color,
    accentColor: Color,
    onCopyCode: (String) -> Unit,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Paragraph -> {
                    val annotated = remember(block.text, textColor, codeSurface, accentColor) {
                        renderInlineMarkdown(
                            text = block.text,
                            codeBg = codeSurface,
                            accentColor = accentColor,
                        )
                    }
                    Text(
                        text = annotated,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor,
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = codeSurface,
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accentColor,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    text = "复制代码",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { onCopyCode(block.code) }
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = block.code,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                softWrap = false,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 18.sp,
                                ),
                                color = textColor,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun renderInlineMarkdown(
    text: String,
    codeBg: Color,
    accentColor: Color,
): AnnotatedString = buildAnnotatedString {
    val lines = text.split("\n")
    lines.forEachIndexed { lineIdx, rawLine ->
        if (lineIdx > 0) append('\n')

        val headingMatch = Regex("^(#{1,3})\\s+(.*)$").find(rawLine)
        val bulletLine = when {
            headingMatch != null -> null
            rawLine.trimStart().startsWith("- ") -> "• " + rawLine.trimStart().removePrefix("- ")
            rawLine.trimStart().startsWith("* ") -> "• " + rawLine.trimStart().removePrefix("* ")
            else -> rawLine
        }

        if (headingMatch != null) {
            withStyle(
                SpanStyle(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.5.sp,
                    color = accentColor,
                )
            ) {
                appendStyledInline(headingMatch.groupValues[2], codeBg)
            }
        } else {
            appendStyledInline(bulletLine ?: rawLine, codeBg)
        }
    }
}

private fun AnnotatedString.Builder.appendStyledInline(line: String, codeBg: Color) {
    val tokenRegex = Regex("(\\*\\*(.+?)\\*\\*|`([^`]+)`)")
    var cursor = 0
    for (match in tokenRegex.findAll(line)) {
        if (match.range.first > cursor) {
            append(line.substring(cursor, match.range.first))
        }
        val boldGroup = match.groups[2]?.value
        val codeGroup = match.groups[3]?.value
        when {
            boldGroup != null -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    append(boldGroup)
                }
            }
            codeGroup != null -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        fontSize = 13.5.sp,
                    )
                ) {
                    append(" $codeGroup ")
                }
            }
        }
        cursor = match.range.last + 1
    }
    if (cursor < line.length) {
        append(line.substring(cursor))
    }
}
