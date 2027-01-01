package com.nextsignal.transit

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.cos
import kotlin.math.sin

internal fun modeGlyphName(mode: VehicleMode?): String = when (mode) {
    VehicleMode.TRAIN -> "train"
    VehicleMode.METRO -> "metro"
    VehicleMode.BUS -> "bus"
    VehicleMode.FERRY -> "ferry"
    VehicleMode.LIGHT_RAIL -> "light_rail"
    null -> "pin"
}

internal fun modeContentDescription(mode: VehicleMode?): String = when (mode) {
    VehicleMode.TRAIN -> "Train station"
    VehicleMode.METRO -> "Metro station"
    VehicleMode.BUS -> "Bus stop"
    VehicleMode.FERRY -> "Ferry wharf"
    VehicleMode.LIGHT_RAIL -> "Light rail stop"
    null -> "Transit stop"
}

internal fun stopGlyphMode(stop: Stop): VehicleMode? =
    stop.mode ?: stop.modes.firstOrNull() ?: inferStopModeFromName(stop.name, stop.id)

@Composable
internal fun SignalGlyph(
    name: String,
    modifier: Modifier,
    tint: Color,
    contentDescription: String? = null,
) {
    val semanticModifier = if (contentDescription != null) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }
    Canvas(semanticModifier) {
        val unit = size.minDimension / 24f
        fun point(x: Number, y: Number) = Offset(x.toFloat() * unit, y.toFloat() * unit)
        val stroke = Stroke(1.85f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val thinStroke = Stroke(1.45f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun segments(points: List<Offset>, style: Stroke = stroke) {
            val path = Path().apply {
                moveTo(points.first().x, points.first().y)
                points.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, tint, style = style)
        }
        fun circle(x: Number, y: Number, radius: Float, filled: Boolean = false) {
            if (filled) {
                drawCircle(tint, radius * unit, point(x, y))
            } else {
                drawCircle(tint, radius * unit, point(x, y), style = stroke)
            }
        }

        when (name) {
            "back" -> segments(listOf(point(15, 5), point(8, 12), point(15, 19)))
            "signal" -> {
                segments(listOf(point(6, 18), point(18, 6)))
                segments(listOf(point(9, 6), point(18, 6), point(18, 15)))
            }
            "clock" -> {
                circle(12, 12, 8.5f)
                segments(listOf(point(12, 7), point(12, 12), point(16, 14)))
            }
            "settings" -> {
                circle(12, 12, 3f)
                circle(12, 12, 7f)
                repeat(8) { index ->
                    val a = index * Math.PI / 4
                    segments(listOf(point(12 + 7 * cos(a), 12 + 7 * sin(a)), point(12 + 9.5 * cos(a), 12 + 9.5 * sin(a))))
                }
            }
            "route" -> {
                circle(5, 6, 2f)
                circle(19, 18, 2f)
                segments(listOf(point(7, 6), point(16, 6), point(18, 8), point(16, 11), point(8, 11), point(5, 14), point(8, 18), point(17, 18)))
            }
            "pin" -> {
                val path = Path().apply {
                    moveTo(point(12, 21).x, point(12, 21).y)
                    cubicTo(8 * unit, 16 * unit, 5 * unit, 14 * unit, 5 * unit, 9 * unit)
                    cubicTo(5 * unit, 1 * unit, 19 * unit, 1 * unit, 19 * unit, 9 * unit)
                    cubicTo(19 * unit, 14 * unit, 16 * unit, 16 * unit, 12 * unit, 21 * unit)
                    close()
                }
                drawPath(path, tint, style = stroke)
                circle(12, 9, 2.2f)
            }
            "bookmark" -> segments(listOf(point(6, 4), point(18, 4), point(18, 20), point(12, 16), point(6, 20), point(6, 4)))
            "bell" -> {
                val path = Path().apply {
                    moveTo(4 * unit, 17 * unit)
                    lineTo(6.5f * unit, 14 * unit)
                    lineTo(6.5f * unit, 9 * unit)
                    cubicTo(6.5f * unit, 1.5f * unit, 17.5f * unit, 1.5f * unit, 17.5f * unit, 9 * unit)
                    lineTo(17.5f * unit, 14 * unit)
                    lineTo(20 * unit, 17 * unit)
                    close()
                }
                drawPath(path, tint, style = stroke)
                segments(listOf(point(10, 20), point(12, 21), point(14, 20)))
            }
            "home" -> {
                segments(listOf(point(3, 11), point(12, 3), point(21, 11)))
                segments(listOf(point(5.5f, 9.5f), point(5.5f, 20), point(18.5f, 20), point(18.5f, 9.5f)))
                segments(listOf(point(10, 20), point(10, 14.5f), point(14, 14.5f), point(14, 20)))
            }
            "plus" -> {
                segments(listOf(point(12, 5), point(12, 19)))
                segments(listOf(point(5, 12), point(19, 12)))
            }
            "search" -> {
                circle(11, 11, 6.5f)
                segments(listOf(point(16, 16), point(20, 20)))
            }
            "train" -> {
                // Overhead pantograph bar & mast
                segments(listOf(point(9, 2.5f), point(15, 2.5f)), thinStroke)
                segments(listOf(point(12, 2.5f), point(12, 5)), thinStroke)
                // Train cab body
                drawRoundRect(
                    color = tint,
                    topLeft = point(5.5f, 5f),
                    size = Size(13f * unit, 12.5f * unit),
                    cornerRadius = CornerRadius(3f * unit, 3f * unit),
                    style = stroke,
                )
                // Windshield divider
                segments(listOf(point(5.5f, 11.5f), point(18.5f, 11.5f)), thinStroke)
                // Twin headlights
                circle(8.8f, 14.5f, 1.15f, filled = true)
                circle(15.2f, 14.5f, 1.15f, filled = true)
                // Diverging rail tracks and tie
                segments(listOf(point(8f, 17.5f), point(5.5f, 21.5f)), stroke)
                segments(listOf(point(16f, 17.5f), point(18.5f, 21.5f)), stroke)
                segments(listOf(point(6.5f, 20f), point(17.5f, 20f)), thinStroke)
            }
            "metro" -> {
                // Outer tunnel arch framing the metro train front
                val arch = Path().apply {
                    moveTo(3.5f * unit, 18.5f * unit)
                    lineTo(3.5f * unit, 11.5f * unit)
                    cubicTo(3.5f * unit, 2.5f * unit, 20.5f * unit, 2.5f * unit, 20.5f * unit, 11.5f * unit)
                    lineTo(20.5f * unit, 18.5f * unit)
                }
                drawPath(arch, tint, style = stroke)
                // Sleek rounded bullet nose inside tunnel
                drawRoundRect(
                    color = tint,
                    topLeft = point(7f, 7f),
                    size = Size(10f * unit, 11.5f * unit),
                    cornerRadius = CornerRadius(4.2f * unit, 4.2f * unit),
                    style = stroke,
                )
                // Wraparound panoramic visor
                segments(listOf(point(7.3f, 11.5f), point(16.7f, 11.5f)), thinStroke)
                // Central metro light bar
                segments(listOf(point(10f, 15.2f), point(14f, 15.2f)), stroke)
                // Platform baseline
                segments(listOf(point(5f, 21f), point(19f, 21f)), thinStroke)
            }
            "bus" -> {
                // Side mirrors
                segments(listOf(point(4.5f, 7.5f), point(2.8f, 7.5f), point(2.8f, 10.5f)), thinStroke)
                segments(listOf(point(19.5f, 7.5f), point(21.2f, 7.5f), point(21.2f, 10.5f)), thinStroke)
                // Wide bus body
                drawRoundRect(
                    color = tint,
                    topLeft = point(4.5f, 4f),
                    size = Size(15f * unit, 14f * unit),
                    cornerRadius = CornerRadius(2.6f * unit, 2.6f * unit),
                    style = stroke,
                )
                // Route headsign & windshield bottom
                segments(listOf(point(4.5f, 7.2f), point(19.5f, 7.2f)), thinStroke)
                segments(listOf(point(4.5f, 13f), point(19.5f, 13f)), thinStroke)
                // Headlights
                circle(7.8f, 15.5f, 1.1f, filled = true)
                circle(16.2f, 15.5f, 1.1f, filled = true)
                // Wheels
                segments(listOf(point(7f, 18f), point(7f, 20.5f)), Stroke(2.4f * unit, cap = StrokeCap.Round))
                segments(listOf(point(17f, 18f), point(17f, 20.5f)), Stroke(2.4f * unit, cap = StrokeCap.Round))
            }
            "ferry" -> {
                // Mast & cabin
                segments(listOf(point(12f, 2.5f), point(12f, 4.5f)), thinStroke)
                drawRoundRect(
                    color = tint,
                    topLeft = point(7.5f, 4.5f),
                    size = Size(9f * unit, 4.8f * unit),
                    cornerRadius = CornerRadius(1.4f * unit, 1.4f * unit),
                    style = stroke,
                )
                // Ferry hull
                val hull = Path().apply {
                    moveTo(3.5f * unit, 11.2f * unit)
                    lineTo(5.2f * unit, 9.3f * unit)
                    lineTo(18.8f * unit, 9.3f * unit)
                    lineTo(20.5f * unit, 11.2f * unit)
                    lineTo(18.2f * unit, 15.8f * unit)
                    lineTo(5.8f * unit, 15.8f * unit)
                    close()
                }
                drawPath(hull, tint, style = stroke)
                // Water waves
                segments(
                    listOf(
                        point(3f, 18.5f),
                        point(6f, 17.5f),
                        point(9f, 19.3f),
                        point(12f, 17.5f),
                        point(15f, 19.3f),
                        point(18f, 17.5f),
                        point(21f, 18.5f),
                    ),
                    thinStroke,
                )
                segments(
                    listOf(
                        point(4.5f, 21.2f),
                        point(7.5f, 20.3f),
                        point(10.5f, 21.8f),
                        point(13.5f, 20.3f),
                        point(16.5f, 21.8f),
                        point(19.5f, 21f),
                    ),
                    thinStroke,
                )
            }
            "light_rail" -> {
                // Diamond pantograph
                segments(
                    listOf(
                        point(12f, 2.2f),
                        point(14.5f, 4.1f),
                        point(12f, 6f),
                        point(9.5f, 4.1f),
                        point(12f, 2.2f),
                    ),
                    thinStroke,
                )
                // Narrow tram body
                drawRoundRect(
                    color = tint,
                    topLeft = point(6.5f, 6f),
                    size = Size(11f * unit, 12.2f * unit),
                    cornerRadius = CornerRadius(3f * unit, 3f * unit),
                    style = stroke,
                )
                // Split front glass
                segments(listOf(point(6.5f, 12.2f), point(17.5f, 12.2f)), thinStroke)
                segments(listOf(point(12f, 6.2f), point(12f, 12.2f)), thinStroke)
                // Central headlight
                circle(12f, 15.2f, 1.25f, filled = true)
                // Street tram rails
                segments(listOf(point(8.5f, 18.2f), point(6.5f, 21.5f)), thinStroke)
                segments(listOf(point(15.5f, 18.2f), point(17.5f, 21.5f)), thinStroke)
            }
        }
    }
}
