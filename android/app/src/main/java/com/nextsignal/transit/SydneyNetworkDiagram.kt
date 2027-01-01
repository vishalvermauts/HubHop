package com.nextsignal.transit

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot

/**
 * Official-topology octilinear Sydney Rail & Metro schematic diagram (1600 x 2000)
 * matching the Transport for NSW PDF network map:
 * - T1 North Shore & Western   (#F99D1C)
 * - T2 Leppington & Inner West (#0098CD) — via Granville/Cabramatta (NOT Parramatta)
 * - T3 Liverpool & Inner West  (#F37021) — via Sefton/Regents Park/Cabramatta
 * - T4 Eastern Suburbs & Ill.  (#005AA3) — via Martin Place/Sydenham/Hurstville
 * - T5 Cumberland              (#C4258F) — Leppington/Cabramatta/Parramatta/Richmond
 * - T6 Lidcombe & Bankstown    (#7C3E21) — Lidcombe/Regents Park/Sefton/Bankstown
 * - T7 Olympic Park            (#6F818E) — Lidcombe/Olympic Park
 * - T8 Airport & South         (#00954C) — Macarthur/Glenfield/Revesby/Wolli Creek/Airport
 * - T9 Northern                (#D11F2F) — Hornsby/Epping/Rhodes/Strathfield/Central/Gordon
 * - M1 Sydney Metro            (#168388) — Tallawong/Epping/Chatswood/Martin Place/Central/Sydenham/Bankstown
 */
private data class NetStation(
    val id: String,
    val name: String,
    val x: Float,
    val y: Float,
    val lat: Double,
    val lon: Double,
    val interchange: Boolean = false,
    val capsuleW: Float = 0f,
    val capsuleH: Float = 0f,
    val labelSide: Int = 0, // 0=right, 1=left, 2=top, 3=bottom
)

private data class NetLine(
    val code: String,
    val color: Color,
    val waypoints: List<Offset>,
)

private data class NetBadge(
    val code: String,
    val color: Color,
    val textColor: Color,
    val x: Float,
    val y: Float,
)

private const val NET_W = 1600f
private const val NET_H = 1960f

private val C_T1 = Color(0xFFF99D1C)
private val C_T2 = Color(0xFF0098CD)
private val C_T3 = Color(0xFFF37021)
private val C_T4 = Color(0xFF005AA3)
private val C_T5 = Color(0xFFC4258F)
private val C_T6 = Color(0xFF7C3E21)
private val C_T7 = Color(0xFF6F818E)
private val C_T8 = Color(0xFF00954C)
private val C_T9 = Color(0xFFD11F2F)
private val C_M1 = Color(0xFF168388)

private val NET_STATIONS = listOf(
    // North Shore & Northern Spine
    NetStation("berowra", "Berowra", 760f, 140f, -33.6226, 151.1538, labelSide = 0),
    NetStation("hornsby", "Hornsby", 760f, 290f, -33.7037, 151.0985, interchange = true, capsuleW = 34f, capsuleH = 22f, labelSide = 0),
    NetStation("gordon", "Gordon", 990f, 520f, -33.7564, 151.1544, labelSide = 0),
    NetStation("chatswood", "Chatswood", 1120f, 650f, -33.7970, 151.1810, interchange = true, capsuleW = 46f, capsuleH = 22f, labelSide = 0),
    NetStation("northsydney", "North Sydney", 1120f, 790f, -33.8414, 151.2074, labelSide = 1),
    NetStation("viccross", "Victoria Cross", 1220f, 760f, -33.8375, 151.2073, labelSide = 0),

    NetStation("epping", "Epping", 760f, 560f, -33.7726, 151.0819, interchange = true, capsuleW = 38f, capsuleH = 22f, labelSide = 1),
    NetStation("macquarie", "Macquarie", 940f, 600f, -33.7775, 151.1170, labelSide = 3),
    NetStation("rhodes", "Rhodes", 760f, 760f, -33.8307, 151.0867, labelSide = 0),

    // CBD Core (clearly separated!)
    NetStation("wynyard", "Wynyard", 1120f, 900f, -33.8657, 151.2059, interchange = true, capsuleW = 32f, capsuleH = 22f, labelSide = 1),
    NetStation("martinplace", "Martin Place", 1255f, 915f, -33.8678, 151.2116, interchange = true, capsuleW = 36f, capsuleH = 24f, labelSide = 2),
    NetStation("townhall", "Town Hall", 1120f, 1005f, -33.8732, 151.2071, interchange = true, capsuleW = 38f, capsuleH = 22f, labelSide = 1),
    NetStation("bondijunction", "Bondi Junction", 1480f, 845f, -33.8914, 151.2484, labelSide = 2),
    NetStation("central", "Central", 1120f, 1110f, -33.8830, 151.2068, interchange = true, capsuleW = 72f, capsuleH = 28f, labelSide = 0),
    NetStation("redfern", "Redfern", 1020f, 1165f, -33.8916, 151.1986, interchange = true, capsuleW = 40f, capsuleH = 22f, labelSide = 3),

    // Inner West
    NetStation("newtown", "Newtown", 880f, 1165f, -33.8979, 151.1799, labelSide = 3),
    NetStation("ashfield", "Ashfield", 815f, 1095f, -33.8876, 151.1256, labelSide = 3),
    NetStation("strathfield", "Strathfield", 745f, 1005f, -33.8716, 151.0938, interchange = true, capsuleW = 44f, capsuleH = 24f, labelSide = 2),
    NetStation("olympicpark", "Olympic Park", 625f, 875f, -33.8468, 151.0695, labelSide = 2),
    NetStation("lidcombe", "Lidcombe", 625f, 1005f, -33.8637, 151.0449, interchange = true, capsuleW = 44f, capsuleH = 24f, labelSide = 3),

    // West & North West
    NetStation("parramatta", "Parramatta", 460f, 830f, -33.8170, 151.0040, interchange = true, capsuleW = 42f, capsuleH = 24f, labelSide = 1),
    NetStation("blacktown", "Blacktown", 320f, 690f, -33.7686, 150.9082, interchange = true, capsuleW = 36f, capsuleH = 22f, labelSide = 0),
    NetStation("penrith", "Penrith", 135f, 690f, -33.7501, 150.6968, labelSide = 2),
    NetStation("richmond", "Richmond", 190f, 345f, -33.5994, 150.7511, labelSide = 2),
    NetStation("tallawong", "Tallawong", 400f, 465f, -33.6915, 150.9070, labelSide = 2),
    NetStation("castlehill", "Castle Hill", 615f, 465f, -33.7324, 151.0054, labelSide = 2),

    // T2 / T3 / T5 / T6 Junctions (Granville, Cabramatta, Sefton, Regents Park, Bankstown)
    NetStation("granville", "Granville", 500f, 945f, -33.8328, 151.0121, interchange = true, capsuleW = 32f, capsuleH = 20f, labelSide = 1),
    NetStation("berala", "Berala", 625f, 1085f, -33.8718, 151.0324, labelSide = 0),
    NetStation("regentspark", "Regents Park", 580f, 1135f, -33.8831, 151.0241, interchange = true, capsuleW = 32f, capsuleH = 20f, labelSide = 0),
    NetStation("sefton", "Sefton", 530f, 1185f, -33.8852, 151.0115, interchange = true, capsuleW = 32f, capsuleH = 20f, labelSide = 0),
    NetStation("villawood", "Villawood", 465f, 1250f, -33.8794, 150.9749, labelSide = 3),
    NetStation("cabramatta", "Cabramatta", 390f, 1295f, -33.8947, 150.9377, interchange = true, capsuleW = 36f, capsuleH = 22f, labelSide = 1),
    NetStation("birrong", "Birrong", 595f, 1260f, -33.8927, 151.0243, labelSide = 0),
    NetStation("bankstown", "Bankstown", 675f, 1340f, -33.9179, 151.0344, interchange = true, capsuleW = 42f, capsuleH = 24f, labelSide = 3),
    NetStation("campsie", "Campsie", 845f, 1340f, -33.9104, 151.1031, labelSide = 3),

    // South West
    NetStation("liverpool", "Liverpool", 390f, 1385f, -33.9242, 150.9288, interchange = true, capsuleW = 38f, capsuleH = 22f, labelSide = 1),
    NetStation("glenfield", "Glenfield", 390f, 1545f, -33.9721, 150.8923, interchange = true, capsuleW = 38f, capsuleH = 22f, labelSide = 1),
    NetStation("leppington", "Leppington", 155f, 1545f, -33.9548, 150.8087, labelSide = 2),
    NetStation("campbelltown", "Campbelltown", 390f, 1710f, -34.0642, 150.8142, interchange = true, capsuleW = 36f, capsuleH = 22f, labelSide = 1),
    NetStation("macarthur", "Macarthur", 390f, 1805f, -34.0725, 150.7995, labelSide = 0),

    // Sydenham / Airport / Illawarra
    NetStation("sydenham", "Sydenham", 1020f, 1280f, -33.9144, 151.1670, interchange = true, capsuleW = 42f, capsuleH = 24f, labelSide = 1),
    NetStation("airport", "Airport", 1155f, 1315f, -33.9333, 151.1818, labelSide = 0),
    NetStation("wollicreek", "Wolli Creek", 1090f, 1415f, -33.9288, 151.1541, interchange = true, capsuleW = 40f, capsuleH = 24f, labelSide = 0),
    NetStation("revesby", "Revesby", 750f, 1545f, -33.9516, 151.0160, labelSide = 3),
    NetStation("hurstville", "Hurstville", 1090f, 1560f, -33.9675, 151.1027, labelSide = 0),
    NetStation("sutherland", "Sutherland", 1090f, 1685f, -34.0315, 151.0574, interchange = true, capsuleW = 36f, capsuleH = 22f, labelSide = 0),
    NetStation("cronulla", "Cronulla", 1390f, 1685f, -34.0558, 151.1518, labelSide = 2),
    NetStation("waterfall", "Waterfall", 1090f, 1825f, -34.1338, 150.9949, labelSide = 0),
)

private val NET_LINES = listOf(
    // T1 North Shore & Western (#F99D1C)
    NetLine("T1", C_T1, listOf(
        Offset(755f, 140f), Offset(755f, 290f), Offset(985f, 520f), Offset(1110f, 650f),
        Offset(1110f, 1110f), Offset(1015f, 1165f), Offset(880f, 1165f), Offset(745f, 1005f),
        Offset(625f, 1005f), Offset(500f, 945f), Offset(460f, 830f), Offset(320f, 690f), Offset(135f, 690f),
    )),
    NetLine("T1", C_T1, listOf(
        Offset(320f, 690f), Offset(190f, 560f), Offset(190f, 345f),
    )),

    // T2 Leppington & Inner West (#0098CD) — via Cabramatta & Granville (NOT Parramatta)
    NetLine("T2", C_T2, listOf(
        Offset(155f, 1545f), Offset(390f, 1545f), Offset(390f, 1295f), Offset(500f, 1185f),
        Offset(500f, 945f), Offset(625f, 1005f), Offset(745f, 1005f), Offset(880f, 1152f),
        Offset(1015f, 1152f), Offset(1120f, 1102f), Offset(1120f, 900f),
    )),

    // T3 Liverpool & Inner West (#F37021) — via Cabramatta, Villawood, Sefton, Regents Park
    NetLine("T3", C_T3, listOf(
        Offset(390f, 1385f), Offset(390f, 1295f), Offset(465f, 1250f), Offset(530f, 1185f),
        Offset(580f, 1135f), Offset(625f, 1085f), Offset(625f, 1018f), Offset(745f, 1018f),
        Offset(880f, 1178f), Offset(1025f, 1178f), Offset(1125f, 1118f),
    )),

    // T4 Eastern Suburbs & Illawarra (#005AA3) — via Martin Place, Central, Sydenham, Wolli Creek
    NetLine("T4", C_T4, listOf(
        Offset(1480f, 845f), Offset(1380f, 845f), Offset(1255f, 915f), Offset(1120f, 1005f),
        Offset(1120f, 1110f), Offset(1020f, 1165f), Offset(1020f, 1280f), Offset(1090f, 1415f),
        Offset(1090f, 1825f),
    )),
    NetLine("T4", C_T4, listOf(Offset(1090f, 1685f), Offset(1390f, 1685f))),

    // T5 Cumberland (#C4258F) — Leppington, Cabramatta, Parramatta, Blacktown, Richmond
    NetLine("T5", C_T5, listOf(
        Offset(155f, 1558f), Offset(376f, 1558f), Offset(376f, 1295f), Offset(485f, 1185f),
        Offset(485f, 945f), Offset(448f, 830f), Offset(308f, 690f), Offset(178f, 560f), Offset(178f, 345f),
    )),

    // T6 Lidcombe & Bankstown (#7C3E21)
    NetLine("T6", C_T6, listOf(
        Offset(613f, 1005f), Offset(613f, 1085f), Offset(568f, 1135f), Offset(518f, 1185f),
        Offset(595f, 1260f), Offset(675f, 1340f),
    )),

    // T7 Olympic Park (#6F818E)
    NetLine("T7", C_T7, listOf(Offset(625f, 1005f), Offset(625f, 875f))),

    // T8 Airport & South (#00954C)
    NetLine("T8", C_T8, listOf(
        Offset(390f, 1805f), Offset(390f, 1545f), Offset(960f, 1545f),
        Offset(1090f, 1415f), Offset(1155f, 1315f), Offset(1130f, 1118f),
    )),

    // T9 Northern (#D11F2F) — Hornsby, Epping, Rhodes, Strathfield, Central, Gordon
    NetLine("T9", C_T9, listOf(
        Offset(768f, 290f), Offset(760f, 560f), Offset(760f, 760f), Offset(758f, 995f),
        Offset(880f, 1140f), Offset(1020f, 1140f), Offset(1132f, 1100f),
        Offset(1132f, 650f), Offset(1000f, 520f),
    )),

    // M1 Sydney Metro (#168388) — Tallawong, Epping, Chatswood, Martin Place, Central, Sydenham, Bankstown
    NetLine("M1", C_M1, listOf(
        Offset(400f, 465f), Offset(665f, 465f), Offset(760f, 560f), Offset(940f, 600f),
        Offset(1120f, 650f), Offset(1220f, 750f), Offset(1220f, 880f), Offset(1255f, 915f),
        Offset(1255f, 985f), Offset(1140f, 1110f), Offset(1020f, 1280f), Offset(960f, 1340f), Offset(675f, 1340f),
    )),
)

private val NET_BADGES = listOf(
    NetBadge("T1", C_T1, Color.Black, 760f, 72f),
    NetBadge("T1", C_T1, Color.Black, 190f, 265f),
    NetBadge("T1", C_T1, Color.Black, 135f, 765f),
    NetBadge("T2", C_T2, Color.White, 155f, 1620f),
    NetBadge("T3", C_T3, Color.White, 250f, 1385f),
    NetBadge("T4", C_T4, Color.White, 1480f, 770f),
    NetBadge("T4", C_T4, Color.White, 1390f, 1758f),
    NetBadge("T4", C_T4, Color.White, 975f, 1825f),
    NetBadge("T5", C_T5, Color.White, 110f, 265f),
    NetBadge("T6", C_T6, Color.White, 550f, 1340f),
    NetBadge("T7", C_T7, Color.White, 505f, 875f),
    NetBadge("T8", C_T8, Color.White, 275f, 1805f),
    NetBadge("T9", C_T9, Color.White, 645f, 290f),
    NetBadge("M1", C_M1, Color.White, 400f, 385f),
)

private val BADGE_LEGEND = listOf(
    "T1" to C_T1, "T2" to C_T2, "T3" to C_T3, "T4" to C_T4, "T5" to C_T5,
    "T6" to C_T6, "T7" to C_T7, "T8" to C_T8, "T9" to C_T9, "M1" to C_M1,
)

@Composable
internal fun SydneyNetworkDiagram(
    vehicles: List<Vehicle>,
    isDark: Boolean,
    trackedJourney: Journey? = null,
    modifier: Modifier = Modifier,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val pulse by rememberInfiniteTransition(label = "netPulse").animateFloat(
        initialValue = 0.7f,
        targetValue = 1.75f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulseVal",
    )

    val activeLineCode = remember(trackedJourney) {
        trackedJourney?.let { extractLineCode(it.line, it.mode.name).uppercase() }
    }

    val stationCounts = remember(vehicles) {
        val counts = mutableMapOf<String, Pair<Int, Color>>()
        vehicles
            .filter { it.mode == VehicleMode.TRAIN || it.mode == VehicleMode.METRO }
            .forEach { v ->
                val nearest = NET_STATIONS.minByOrNull { hypot(it.lat - v.lat, it.lon - v.lon) } ?: return@forEach
                if (hypot(nearest.lat - v.lat, nearest.lon - v.lon) > 0.03) return@forEach
                val color = if (v.mode == VehicleMode.METRO) C_M1 else officialLineColors(v.route.orEmpty(), "train").first
                val prev = counts[nearest.id]
                counts[nearest.id] = ((prev?.first ?: 0) + 1) to color
            }
        counts
    }

    val bg = if (isDark) Color(0xFF121417) else Color(0xFFEFEEE8)
    val ink = if (isDark) android.graphics.Color.rgb(235, 238, 242) else android.graphics.Color.rgb(24, 28, 34)
    val dotFill = if (isDark) Color(0xFF181B20) else Color.White
    val dotBorder = if (isDark) Color(0xFFE5E7EB) else Color(0xFF1A1D21)

    Column(modifier = modifier.background(bg).clip(RoundedCornerShape(12.dp))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFF1E9E5A)))
            Text(
                if (activeLineCode != null) "Highlighting $activeLineCode · ${stationCounts.values.sumOf { it.first }} live"
                else "${stationCounts.values.sumOf { it.first }} live trains & metros",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (scale > 1.05f || panOffset != Offset.Zero) {
                Text(
                    "Reset",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        scale = 1f
                        panOffset = Offset.Zero
                    },
                )
            } else {
                Text("Double-tap / pinch to zoom", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        scale = if (scale > 1.4f) 1f else 2.2f
                        if (scale == 1f) panOffset = Offset.Zero
                    })
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4.0f)
                        scale = nextScale
                        val maxPanX = (size.width * (nextScale - 1f)) / 2f + size.width * 0.2f
                        val maxPanY = (size.height * (nextScale - 1f)) / 2f + size.height * 0.2f
                        panOffset = Offset(
                            (panOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                            (panOffset.y + pan.y).coerceIn(-maxPanY, maxPanY),
                        )
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val fit = minOf(size.width / NET_W, size.height / NET_H) * scale
                val ox = (size.width - NET_W * fit) / 2f + panOffset.x
                val oy = (size.height - NET_H * fit) / 2f + panOffset.y
                fun pt(x: Float, y: Float) = Offset(ox + x * fit, oy + y * fit)

                val baseStroke = (10.5f * fit).coerceIn(3f, 22f)

                // 1. Octilinear lines (dim non-active lines when tracking a specific service)
                NET_LINES.forEach { line ->
                    val isHighlighted = activeLineCode == null || line.code == activeLineCode
                    val path = Path().apply {
                        val first = pt(line.waypoints.first().x, line.waypoints.first().y)
                        moveTo(first.x, first.y)
                        line.waypoints.drop(1).forEach { w ->
                            val p = pt(w.x, w.y)
                            lineTo(p.x, p.y)
                        }
                    }
                    drawPath(
                        path = path,
                        color = if (isHighlighted) line.color else line.color.copy(alpha = 0.22f),
                        style = Stroke(
                            width = if (activeLineCode != null && line.code == activeLineCode) baseStroke * 1.25f else baseStroke,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }

                // 2. Crisp terminal line badges
                val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = (22f * fit).coerceIn(9f, 36f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                NET_BADGES.forEach { b ->
                    val c = pt(b.x, b.y)
                    val bw = 60f * fit
                    val bh = 36f * fit
                    val dim = activeLineCode != null && b.code != activeLineCode
                    drawRoundRect(
                        color = if (dim) b.color.copy(alpha = 0.3f) else b.color,
                        topLeft = Offset(c.x - bw / 2f, c.y - bh / 2f),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(8f * fit, 8f * fit),
                    )
                    badgePaint.color = if (b.textColor == Color.Black) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    drawContext.canvas.nativeCanvas.drawText(b.code, c.x, c.y + badgePaint.textSize * 0.35f, badgePaint)
                }

                // 3. Stations & rounded interchange capsules (matching PDF style!)
                val showMinorLabels = fit >= 0.34f
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ink
                    textSize = (22f * fit).coerceIn(10f, 36f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                }
                val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ink
                    textSize = (24f * fit).coerceIn(11f, 40f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }

                NET_STATIONS.forEach { st ->
                    val c = pt(st.x, st.y)
                    val isMajorHub = st.id in setOf("central", "strathfield", "parramatta", "blacktown", "chatswood", "hornsby", "epping", "sydenham", "bankstown", "liverpool", "glenfield", "sutherland", "sefton", "cabramatta", "wollicreek")
                    if (st.interchange && st.capsuleW > 0f) {
                        val cw = st.capsuleW * fit
                        val ch = st.capsuleH * fit
                        drawRoundRect(
                            color = dotFill,
                            topLeft = Offset(c.x - cw / 2f, c.y - ch / 2f),
                            size = Size(cw, ch),
                            cornerRadius = CornerRadius(ch / 2f, ch / 2f),
                        )
                        drawRoundRect(
                            color = dotBorder,
                            topLeft = Offset(c.x - cw / 2f, c.y - ch / 2f),
                            size = Size(cw, ch),
                            cornerRadius = CornerRadius(ch / 2f, ch / 2f),
                            style = Stroke(width = (3.4f * fit).coerceIn(1.5f, 6f)),
                        )
                    } else {
                        val r = 8f * fit
                        drawCircle(color = dotBorder, radius = r + 2.8f * fit, center = c)
                        drawCircle(color = dotFill, radius = r, center = c)
                    }

                    // Keep compact Track-train card readable: show major hub labels cleanly when zoomed out
                    if (fit < 0.28f && !isMajorHub) return@forEach
                    if (!showMinorLabels && !st.interchange) return@forEach

                    val p = if (st.interchange) boldPaint else labelPaint
                    val rx = (if (st.interchange && st.capsuleW > 0f) st.capsuleW / 2f else 8f) * fit
                    val ry = (if (st.interchange && st.capsuleH > 0f) st.capsuleH / 2f else 8f) * fit
                    val pad = 10f * fit
                    val lx = when (st.labelSide) {
                        1 -> c.x - rx - pad - p.measureText(st.name)
                        2, 3 -> c.x - p.measureText(st.name) / 2f
                        else -> c.x + rx + pad
                    }
                    val ly = when (st.labelSide) {
                        2 -> c.y - ry - 10f * fit
                        3 -> c.y + ry + p.textSize + 4f * fit
                        else -> c.y + p.textSize * 0.35f
                    }
                    drawContext.canvas.nativeCanvas.drawText(st.name, lx, ly, p)
                }

                // 4. Live animated pulsing dots right ON TOP of each station
                stationCounts.forEach { (id, info) ->
                    val st = NET_STATIONS.firstOrNull { it.id == id } ?: return@forEach
                    val (count, color) = info
                    val c = pt(st.x, st.y)
                    val alpha = (1.75f - pulse).coerceIn(0f, 0.55f)
                    drawCircle(color = color.copy(alpha = alpha), radius = 17f * pulse * fit, center = c)
                    drawCircle(color = color, radius = 12f * fit, center = c)
                    drawCircle(color = Color.White, radius = 12f * fit, center = c, style = Stroke(width = 2.6f * fit))
                    if (count > 1 && fit > 0.25f) {
                        val cp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            this.color = android.graphics.Color.WHITE
                            textSize = (16f * fit).coerceIn(8.5f, 24f)
                            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                            textAlign = Paint.Align.CENTER
                        }
                        drawContext.canvas.nativeCanvas.drawText(count.toString(), c.x, c.y + cp.textSize * 0.36f, cp)
                    }
                }
            }
        }

        if (activeLineCode == null) {
            LazyRow(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(BADGE_LEGEND) { (code, color) ->
                    val textColor = if (code == "T1") Color.Black else Color.White
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(color)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(code, color = textColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Focused End-to-End Journey Corridor Diagram (ONLY the journey's stops & legs)
// -----------------------------------------------------------------------------

internal data class CorridorApproachStatus(
    val locationLabel: String,
    val badgeLabel: String,
    val footerLabel: String,
    val isLive: Boolean,
)

internal fun corridorApproachStatus(
    vehicle: Vehicle?,
    calls: List<Call>,
    activeIdx: Int?,
    fresh: Boolean,
): CorridorApproachStatus? {
    if (vehicle == null || activeIdx != null) return null
    val rawLoc = cleanVehicleLocation(vehicle, calls)
        .removePrefix("Near ")
        .trim()
    val locationLabel = sanitizeRiderText(rawLoc).ifBlank {
        if (fresh) "En route" else "Position unknown"
    }
    return if (fresh) {
        CorridorApproachStatus(
            locationLabel = locationLabel,
            badgeLabel = "Approaching",
            footerLabel = "Live",
            isLive = true,
        )
    } else {
        CorridorApproachStatus(
            locationLabel = locationLabel,
            badgeLabel = "Last seen",
            footerLabel = "Position stale",
            isLive = false,
        )
    }
}

@Composable
internal fun JourneyCorridorDiagram(
    journey: Journey,
    vehicle: Vehicle?,
    matchedStopIndex: Int?,
    reportedStopIndex: Int?,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    fresh: Boolean = true,
    segmentFraction: Float? = null,
) {
    val calls = journey.calls
    val bg = if (isDark) Color(0xFF14161A) else Color(0xFFF6F6F2)
    val ink = MaterialTheme.colorScheme.onSurface
    val mutedInk = MaterialTheme.colorScheme.onSurfaceVariant
    val dotFill = if (isDark) Color(0xFF1C1F24) else Color.White
    val twelve = LocalTwelveHourClock.current
    val activeIdx = (reportedStopIndex ?: matchedStopIndex)?.coerceIn(0, (calls.size - 1).coerceAtLeast(0))

    val smoothFrac by animateFloatAsState(
        targetValue = (segmentFraction ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
        label = "corridorTrainProgress",
    )

    val pulse by rememberInfiniteTransition(label = "corridorPulse").animateFloat(
        initialValue = 0.85f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "corridorPulseRadius",
    )

    if (calls.isEmpty()) {
        Box(
            modifier.clip(RoundedCornerShape(12.dp)).background(bg),
            contentAlignment = Alignment.Center,
        ) {
            Text("Stop sequence loading…", color = mutedInk, style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    val scrollState = androidx.compose.foundation.rememberScrollState()
    val trackColorDefault = resolveRouteLineColor(
        line = journey.line,
        mode = journey.mode.name,
        isDark = isDark,
        fallback = Color(0xFFF37021),
    )

    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.LaunchedEffect(activeIdx, calls.size, density) {
        if (activeIdx != null && calls.size > 3) {
            val targetPx = with(density) { (activeIdx - 1).coerceAtLeast(0) * 116.dp.toPx() }.toInt()
            scrollState.animateScrollTo(targetPx)
        }
    }

    val approachStatus = corridorApproachStatus(vehicle, calls, activeIdx, fresh)
    val showMovingPuck = activeIdx != null && activeIdx < calls.lastIndex && segmentFraction != null && vehicle != null && fresh

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // "Approaching" (live) or "Last seen" (stale) chip before the boarding stop when GPS is outside calls[0..n]
                if (approachStatus != null) {
                val statusColor = if (approachStatus.isLive) Color(0xFF1E9E5A) else Color(0xFFD97706)
                val dotColor = if (approachStatus.isLive) trackColorDefault else Color(0xFFD97706)
                Column(
                    modifier = Modifier.size(width = 112.dp, height = 148.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 42.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Text(
                            approachStatus.locationLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = dotColor,
                            maxLines = 2,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            approachStatus.badgeLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor,
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth().size(height = 24.dp, width = 112.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f).size(height = 4.dp, width = 1.dp).background(Color.Transparent))
                            Box(
                                Modifier
                                    .weight(1f)
                                    .size(height = 4.dp, width = 1.dp)
                                    .background(dotColor.copy(alpha = 0.55f), RoundedCornerShape(2.dp)),
                            )
                        }
                        if (approachStatus.isLive) {
                            Box(
                                Modifier
                                    .size((18f * pulse).dp)
                                    .clip(CircleShape)
                                    .background(dotColor.copy(alpha = (1.45f - pulse).coerceIn(0f, 0.45f))),
                            )
                        }
                        Box(
                            Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .padding(2.5.dp),
                        ) {
                            Box(Modifier.fillMaxSize().clip(CircleShape).background(dotColor))
                        }
                    }
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            approachStatus.footerLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (approachStatus.isLive) statusColor else mutedInk,
                            maxLines = 1,
                        )
                    }
                }
            }

            calls.forEachIndexed { idx, call ->
                val isFirst = idx == 0
                val isLast = idx == calls.lastIndex
                val isPassed = activeIdx != null && idx < activeIdx
                val isCurrent = activeIdx == idx && reportedStopIndex != null
                val segColor = resolveRouteLineColor(
                    line = call.line ?: journey.line,
                    mode = call.mode?.name ?: journey.mode.name,
                    isDark = isDark,
                    fallback = trackColorDefault,
                )
                val prevColor = if (idx > 0) {
                    resolveRouteLineColor(
                        line = calls[idx - 1].line ?: journey.line,
                        mode = calls[idx - 1].mode?.name ?: journey.mode.name,
                        isDark = isDark,
                        fallback = trackColorDefault,
                    )
                } else segColor
                val shortName = cleanRiderLabel(call.stop.name.substringBefore(','), "Stop")
                    .replace(Regex("\\s+Station$", RegexOption.IGNORE_CASE), "")
                    .ifBlank { "Stop" }
                val timeStr = call.time?.let { riderTime(it, twelve) }.orEmpty()
                val platLabel = formatPlatform(call.platform, call.mode?.name ?: journey.mode.name)

                Column(
                    modifier = Modifier.size(width = 112.dp, height = 148.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // Fixed-height top label slot so the track line is always perfectly straight
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 42.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Text(
                            shortName,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isFirst || isLast || isCurrent || call.isTransfer) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (isPassed) mutedInk else ink,
                            maxLines = 2,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Fixed-height tabular time slot
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (timeStr.isNotEmpty()) {
                            Text(
                                timeStr,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                color = if (isPassed) mutedInk.copy(alpha = 0.7f) else mutedInk,
                                maxLines = 1,
                            )
                        }
                    }
                    // Fixed-height track row so dots & lines NEVER shift vertically
                    Box(
                        modifier = Modifier.size(width = 112.dp, height = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .size(height = 6.dp, width = 1.dp)
                                    .background(
                                        color = if (isFirst && !(vehicle != null && activeIdx == null)) Color.Transparent
                                        else if (isPassed || isCurrent) prevColor.copy(alpha = 0.32f)
                                        else if (isFirst) prevColor.copy(alpha = 0.55f)
                                        else prevColor,
                                        shape = if (isFirst) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp),
                                    ),
                            )
                            Box(
                                Modifier
                                    .weight(1f)
                                    .size(height = 6.dp, width = 1.dp)
                                    .background(
                                        color = if (isLast) Color.Transparent
                                        else if (isPassed) segColor.copy(alpha = 0.32f)
                                        else segColor,
                                        shape = if (isLast) RoundedCornerShape(0.dp) else RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp),
                                    ),
                            )
                        }
                        if (isCurrent && vehicle != null && fresh) {
                            Box(
                                Modifier
                                    .size((18f * pulse).dp)
                                    .clip(CircleShape)
                                    .background(segColor.copy(alpha = (1.45f - pulse).coerceIn(0f, 0.45f))),
                            )
                        }
                        Box(
                            Modifier
                                .size(if (isCurrent || isFirst || isLast) 16.dp else 13.dp)
                                .clip(if (call.isTransfer) RoundedCornerShape(6.dp) else CircleShape)
                                .background(if (isCurrent && vehicle != null) segColor else dotFill)
                                .padding(2.dp),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .clip(if (call.isTransfer) RoundedCornerShape(4.dp) else CircleShape)
                                    .background(
                                        when {
                                            isCurrent && vehicle != null -> Color.White
                                            isPassed -> segColor.copy(alpha = 0.35f)
                                            else -> segColor
                                        },
                                    )
                                    .padding(2.5.dp),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(if (call.isTransfer) RoundedCornerShape(3.dp) else CircleShape)
                                        .background(if (isCurrent && vehicle != null) segColor else dotFill),
                                )
                            }
                        }
                    }
                    // Fixed-height bottom slot so Platform / Transfer pills never shift the track
                    Box(
                        modifier = Modifier.size(width = 104.dp, height = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (call.isTransfer && !call.transferToLine.isNullOrBlank()) {
                            val tc = officialLineColors(call.transferToLine, call.mode?.name ?: journey.mode.name)
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(tc.first)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    "→ ${extractLineCode(call.transferToLine, call.mode?.name ?: journey.mode.name)}",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = tc.second,
                                    maxLines = 1,
                                )
                            }
                        } else if (platLabel != null) {
                            Text(
                                platLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = mutedInk,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            }
            // Live gliding train puck centered on the 24.dp track line (y = +19.dp from 148.dp Column center)
            if (showMovingPuck && activeIdx != null) {
                val baseSlot = if (approachStatus != null) 1 else 0
                val centerDp = ((baseSlot + activeIdx + smoothFrac) * 112f + 56f).dp
                val puckColor = resolveRouteLineColor(
                    line = calls[activeIdx].line ?: journey.line,
                    mode = calls[activeIdx].mode?.name ?: journey.mode.name,
                    isDark = isDark,
                    fallback = trackColorDefault,
                )
                Box(
                    modifier = Modifier
                        .offset(x = centerDp - 14.dp, y = 19.dp)
                        .size(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size((18f * pulse).dp)
                            .clip(CircleShape)
                            .background(puckColor.copy(alpha = (1.45f - pulse).coerceIn(0f, 0.42f))),
                    )
                    Box(
                        Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .padding(2.5.dp),
                    ) {
                        Box(Modifier.fillMaxSize().clip(CircleShape).background(puckColor))
                    }
                }
            }
        }

        // Smooth right-edge fade scrim (never hard-clips the orange line!)
        if (calls.size > 3) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(width = 36.dp, height = 180.dp)
                    .background(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, bg),
                        ),
                    ),
            )
        }
    }
}
