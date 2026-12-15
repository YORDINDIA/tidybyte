package com.sakshammittal.tidybyte.feature.storage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Degrees left open between two segments, so each arc ends in a clean edge. */
private const val GAP_DEGREES = 1.5f

/**
 * A donut of [segments] (a value and its colour), drawn from the top clockwise. Flat ends, no shadow. A zero total draws
 * the track only. [center] sits in the hole, centred on both axes.
 */
@Composable
fun DonutChart(segments: List<Pair<Long, Color>>, modifier: Modifier = Modifier, center: @Composable () -> Unit) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = size.minDimension * 0.135f
            val inset = stroke / 2
            val arc = Size(size.width - stroke, size.height - stroke)
            val total = segments.sumOf { it.first }.toFloat()
            if (total <= 0f) {
                drawArc(track, startAngle = 0f, sweepAngle = 360f, useCenter = false, topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke))
                return@Canvas
            }
            var start = -90f
            segments.filter { it.first > 0 }.forEach { (value, color) ->
                val sweep = 360f * value / total
                val drawn = if (sweep > GAP_DEGREES) sweep - GAP_DEGREES else sweep
                drawArc(color, startAngle = start, sweepAngle = drawn, useCenter = false, topLeft = Offset(inset, inset), size = arc, style = Stroke(stroke))
                start += sweep
            }
        }
        center()
    }
}

/**
 * A line of [values] (oldest first) on a baseline. The line is inset by half its width, so the stroke never meets the
 * edge of the canvas. One value, or none, draws nothing: the caller shows the empty text.
 */
@Composable
fun TrendChart(values: List<Long>, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val baseline = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val stroke = 2.dp.toPx()
        val top = stroke
        val height = size.height - 2 * stroke
        val min = values.min()
        val max = values.max()
        val range = (max - min).coerceAtLeast(1L).toFloat()
        val step = (size.width - 2 * stroke) / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, value ->
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - stroke - i * step else stroke + i * step
            val y = if (max == min) top + height / 2 else top + height - (value - min) / range * height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
        drawPath(path, line, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val start = if (layoutDirection == LayoutDirection.Rtl) size.width - stroke else stroke
        path.lineTo(size.width - start, size.height)
        path.lineTo(start, size.height)
        path.close()
        drawPath(path, Brush.verticalGradient(listOf(line.copy(alpha = 0.18f), line.copy(alpha = 0f))))
    }
}
