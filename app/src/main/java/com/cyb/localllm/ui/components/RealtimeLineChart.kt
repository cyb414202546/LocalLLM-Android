package com.cyb.localllm.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cyb.localllm.llm.InferencePhase
import com.cyb.localllm.llm.TelemetrySample
import java.util.Locale
import kotlin.math.max

data class ChartSeries(
    val label: String,
    val color: Color,
    val values: List<Float>,
    val currentText: String,
    val fillArea: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RealtimeTelemetryDashboard(
    samples: List<TelemetrySample>,
    isWideLayout: Boolean,
    modifier: Modifier = Modifier,
) {
    val latest = samples.lastOrNull()
    val hasAdbGpuMem = samples.any { it.adbGpuMemMb != null }
    val hasPower = samples.any { it.powerWatts != null }
    val hasAdbGpuTemp = samples.any { it.adbGpuTempC != null }

    // Memory Chart Series (in GB)
    val sysUsedGb = samples.map { it.systemUsedMb / 1024f }
    val rssGb = samples.map { it.processRssMb / 1024f }
    val adbGpuGb = samples.map { (it.adbGpuMemMb ?: 0f) / 1024f }
    val totalGb = (latest?.systemTotalMb ?: 11376f) / 1024f

    val memSeries = buildList {
        add(
            ChartSeries(
                label = "系统已用(含UMA显存)",
                color = Color(0xFF42A5F5),
                values = sysUsedGb,
                currentText = String.format(
                    Locale.US,
                    "%.2f/%.1f GB",
                    latest?.systemUsedMb?.div(1024f) ?: 0f,
                    totalGb,
                ),
                fillArea = true,
            )
        )
        if (hasAdbGpuMem) {
            add(
                ChartSeries(
                    label = "进程GPU显存(实测)",
                    color = Color(0xFFAB47BC),
                    values = adbGpuGb,
                    currentText = String.format(
                        Locale.US,
                        "%.2f GB",
                        (latest?.adbGpuMemMb ?: 0f) / 1024f,
                    ),
                    fillArea = true,
                )
            )
        }
        add(
            ChartSeries(
                label = "进程RSS",
                color = Color(0xFF66BB6A),
                values = rssGb,
                currentText = String.format(
                    Locale.US,
                    "%.0f MB",
                    latest?.processRssMb ?: 0f,
                ),
            )
        )
    }

    // GPU Inference & Compute Load Chart Series
    val tokSeriesValues = samples.map { it.decodeTokPerSec }
    val cpuSeriesValues = samples.map { it.processCpuPercent }
    val powerValues = samples.map { it.powerWatts ?: 0f }
    val gpuTempValues = samples.map { it.adbGpuTempC ?: 0f }

    val maxTok = max(25f, (tokSeriesValues.maxOrNull() ?: 0f) * 1.25f)
    val maxPower = max(10f, (powerValues.maxOrNull() ?: 0f) * 1.25f)

    // Normalize secondary curves onto 0..100 scale for clear visual overlay when mixed units exist
    val loadSeries = buildList {
        add(
            ChartSeries(
                label = "GPU吞吐",
                color = Color(0xFF26C6DA),
                values = tokSeriesValues.map { (it / maxTok * 100f).coerceIn(0f, 100f) },
                currentText = String.format(
                    Locale.US,
                    "%.1f tok/s",
                    latest?.decodeTokPerSec ?: 0f,
                ),
                fillArea = true,
            )
        )
        add(
            ChartSeries(
                label = "进程CPU%",
                color = Color(0xFFFFA726),
                values = cpuSeriesValues,
                currentText = String.format(
                    Locale.US,
                    "%.1f%%",
                    latest?.processCpuPercent ?: 0f,
                ),
            )
        )
        if (hasPower) {
            add(
                ChartSeries(
                    label = "整机功耗",
                    color = Color(0xFFEF5350),
                    values = powerValues.map { (it / maxPower * 100f).coerceIn(0f, 100f) },
                    currentText = String.format(
                        Locale.US,
                        "%.2f W",
                        latest?.powerWatts ?: 0f,
                    ),
                )
            )
        }
        if (hasAdbGpuTemp) {
            add(
                ChartSeries(
                    label = "GPU温度",
                    color = Color(0xFFEC407A),
                    values = gpuTempValues.map { it.coerceIn(0f, 100f) },
                    currentText = String.format(
                        Locale.US,
                        "%.1f°C",
                        latest?.adbGpuTempC ?: 0f,
                    ),
                )
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Live status strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "实时监控曲线（500ms 采样 · 60s 窗口）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            PhaseBadge(phase = latest?.phase ?: InferencePhase.IDLE)
        }

        if (isWideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RealtimeLineChartCard(
                    title = "内存 & UMA 显存占用 (GB)",
                    subtitle = if (hasAdbGpuMem) {
                        "已接入 ADB 精确 GPU 显存"
                    } else {
                        "系统总已用增量 Δ=${String.format(Locale.US, "+%.2f GB", (latest?.systemDeltaMb ?: 0f) / 1024f)}"
                    },
                    series = memSeries,
                    yMin = 0f,
                    yMax = totalGb.coerceAtLeast(12f),
                    yUnit = "GB",
                    modifier = Modifier.weight(1f),
                )
                RealtimeLineChartCard(
                    title = "GPU 推理负载 & CPU / 功耗",
                    subtitle = buildLoadSubtitle(latest, maxTok, maxPower, hasPower),
                    series = loadSeries,
                    yMin = 0f,
                    yMax = 100f,
                    yUnit = "%",
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            RealtimeLineChartCard(
                title = "内存 & UMA 显存占用 (GB)",
                subtitle = if (hasAdbGpuMem) {
                    "已接入 ADB 精确 GPU 显存"
                } else {
                    "系统总已用增量 Δ=${String.format(Locale.US, "+%.2f GB", (latest?.systemDeltaMb ?: 0f) / 1024f)}"
                },
                series = memSeries,
                yMin = 0f,
                yMax = totalGb.coerceAtLeast(12f),
                yUnit = "GB",
                modifier = Modifier.fillMaxWidth(),
            )
            RealtimeLineChartCard(
                title = "GPU 推理负载 & CPU / 功耗",
                subtitle = buildLoadSubtitle(latest, maxTok, maxPower, hasPower),
                series = loadSeries,
                yMin = 0f,
                yMax = 100f,
                yUnit = "%",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun buildLoadSubtitle(
    latest: TelemetrySample?,
    maxTok: Float,
    maxPower: Float,
    hasPower: Boolean,
): String {
    val parts = mutableListOf<String>()
    parts += "吞吐满格=${maxTok.toInt()} tok/s"
    if (hasPower) parts += "功耗满格=${maxPower.toInt()}W"
    latest?.batteryTempC?.let { parts += String.format(Locale.US, "电池=%.1f°C", it) }
    latest?.thermalHeadroom?.let { parts += String.format(Locale.US, "热负载=%.0f%%", it * 100f) }
    return parts.joinToString(" · ")
}

@Composable
private fun PhaseBadge(phase: InferencePhase) {
    val (bg, fg) = when (phase) {
        InferencePhase.IDLE -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
        InferencePhase.ENGINE_INIT -> Color(0x33FFA726) to Color(0xFFFFB74D)
        InferencePhase.PREFILL -> Color(0x33AB47BC) to Color(0xFFCE93D8)
        InferencePhase.DECODE -> Color(0x3326C6DA) to Color(0xFF4DD0E1)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = phase.label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RealtimeLineChartCard(
    title: String,
    subtitle: String,
    series: List<ChartSeries>,
    yMin: Float,
    yMax: Float,
    yUnit: String,
    modifier: Modifier = Modifier,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                fontFamily = FontFamily.Monospace,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                series.forEach { s ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(s.color, CircleShape)
                        )
                        Text(
                            text = "${s.label}: ${s.currentText}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Y-axis tick labels
                Column(
                    modifier = Modifier
                        .height(120.dp)
                        .padding(end = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        text = String.format(Locale.US, "%.0f%s", yMax, yUnit),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = labelColor,
                    )
                    Text(
                        text = String.format(Locale.US, "%.0f%s", (yMax + yMin) / 2f, yUnit),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = labelColor,
                    )
                    Text(
                        text = String.format(Locale.US, "%.0f%s", yMin, yUnit),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = labelColor,
                    )
                }

                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(120.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    val range = (yMax - yMin).coerceAtLeast(0.001f)

                    // Horizontal grid lines (top, mid, bottom)
                    for (i in 0..2) {
                        val y = h * (i / 2f)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    val maxPoints = 120
                    series.forEach { s ->
                        val pts = s.values
                        if (pts.isEmpty()) return@forEach

                        val stepX = w / (maxPoints - 1).coerceAtLeast(1)
                        val startOffset = (maxPoints - pts.size).coerceAtLeast(0)

                        val linePath = Path()
                        val fillPath = Path()
                        var firstX = 0f
                        var lastX = 0f

                        pts.forEachIndexed { idx, rawVal ->
                            val x = (startOffset + idx) * stepX
                            val norm = ((rawVal - yMin) / range).coerceIn(0f, 1f)
                            val y = h - norm * h
                            if (idx == 0) {
                                firstX = x
                                linePath.moveTo(x, y)
                                fillPath.moveTo(x, h)
                                fillPath.lineTo(x, y)
                            } else {
                                linePath.lineTo(x, y)
                                fillPath.lineTo(x, y)
                            }
                            lastX = x
                        }

                        if (s.fillArea && pts.size >= 2) {
                            fillPath.lineTo(lastX, h)
                            fillPath.close()
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        s.color.copy(alpha = 0.25f),
                                        s.color.copy(alpha = 0.02f),
                                    ),
                                    startY = 0f,
                                    endY = h,
                                ),
                            )
                        }

                        if (pts.size >= 2) {
                            drawPath(
                                path = linePath,
                                color = s.color,
                                style = Stroke(
                                    width = 2.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )
                        } else if (pts.size == 1) {
                            val norm = ((pts[0] - yMin) / range).coerceIn(0f, 1f)
                            drawCircle(
                                color = s.color,
                                radius = 3.dp.toPx(),
                                center = Offset(firstX, h - norm * h),
                            )
                        }

                        // Highlight latest point dot
                        val lastNorm = ((pts.last() - yMin) / range).coerceIn(0f, 1f)
                        drawCircle(
                            color = s.color,
                            radius = 3.5.dp.toPx(),
                            center = Offset(lastX, h - lastNorm * h),
                        )
                    }
                }
            }
        }
    }
}
