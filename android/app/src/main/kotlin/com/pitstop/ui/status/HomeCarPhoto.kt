package com.pitstop.ui.status

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pitstop.data.CarPhoto
import com.pitstop.domain.BatteryHealth
import com.pitstop.domain.CarView
import com.pitstop.domain.VehicleSignals
import com.pitstop.domain.VehicleSignals.Corner
import com.pitstop.http.CarPhotoWheelDto
import com.pitstop.ui.theme.ext
import com.pitstop.util.UnitFormat
import kotlin.math.roundToInt

/** Above this text size the battery gets its own row and the tires go two by two. */
private const val LARGE_TEXT = 1.3f

/** How far the car sits below the top of the battery's three lines, which fit over its hood. */
private val CAR_TOP = 36.dp

/**
 * The owner's photo of the car with the battery's voltage over the hood. A
 * tire that needs attention glows in place; the picture is mirrored when
 * that tire is on the side the photo doesn't show.
 */
@Composable
internal fun CarPhotoView(
    photo: CarPhoto,
    lit: Map<Corner, Color?>,
    side: CarView.Side,
    battery: CarView.Battery?,
    onOpenBattery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = photo.layout
    val native = if (layout.faces == "right") CarView.Side.Right else CarView.Side.Left
    val mirrored = side != native
    // The hood end of the picture, as shown.
    val hoodLeft = (native == CarView.Side.Left) != mirrored
    val near = if (side == CarView.Side.Left) Corner.FL to Corner.RL else Corner.FR to Corner.RR
    val farFront = if (side == CarView.Side.Left) Corner.FR else Corner.FL
    val batteryColor = when (battery?.status) {
        BatteryHealth.Status.Low -> MaterialTheme.ext.bad
        BatteryHealth.Status.Fair -> MaterialTheme.ext.warn
        else -> null
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val page = MaterialTheme.colorScheme.background
    // The light theme's warning colours are dark, for text on white. On a
    // black tire they would read as brown, so the glow uses the bright pair.
    val bad = MaterialTheme.ext.bad
    val onPhoto = { c: Color -> if (c == bad) GLOW_BAD else GLOW_WARN }
    val dark = page.luminance() < 0.5f
    val large = LocalDensity.current.fontScale > LARGE_TEXT
    var labelBottom by remember { mutableIntStateOf(0) }
    val aspect = photo.image.width.toFloat() / photo.image.height

    // The lead line runs from the label to the hood, across both children,
    // so it is drawn over the whole box; the car's own frame is worked out
    // from its height.
    Box(modifier.widthIn(max = 520.dp).fillMaxWidth()) {
        val gap = with(LocalDensity.current) { if (large) labelBottom.toDp() + 8.dp else CAR_TOP }
        Canvas(
            Modifier
                .fillMaxWidth()
                .padding(top = if (battery == null) 0.dp else gap)
                .aspectRatio(aspect),
        ) {
            scale(if (mirrored) -1f else 1f, 1f) {
                if (dark) floor()
                drawImage(
                    photo.image,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    filterQuality = FilterQuality.High,
                    colorFilter = if (dark) BRIGHTER else null,
                )
                lit[farFront]?.let { c -> farTire(layout.farFront, onPhoto(c)) }
                lit[near.first]?.let { c -> glow(layout.front, onPhoto(c)) }
                lit[near.second]?.let { c -> glow(layout.rear, onPhoto(c)) }
            }
            if (battery != null) {
                val at = Offset(size.width * (if (mirrored) 1 - layout.hood[0] else layout.hood[0]), size.height * layout.hood[1])
                val c = batteryColor ?: quiet
                val from = labelBottom + 3.dp.toPx() - gap.toPx()
                if (from < at.y - 6.dp.toPx()) drawLine(c, Offset(at.x, from), at, 1.5.dp.toPx())
                if (batteryColor != null) {
                    drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.65f), Color.Transparent), at, 20.dp.toPx()), 20.dp.toPx(), at)
                }
                val r = if (batteryColor != null) 5.5.dp.toPx() else 4.dp.toPx()
                drawCircle(page, r + 1.5.dp.toPx(), at)
                drawCircle(c, r, at)
            }
        }
        if (battery != null) {
            val align = if (hoodLeft) Alignment.Start else Alignment.End
            Column(
                Modifier
                    .align(if (hoodLeft) Alignment.TopStart else Alignment.TopEnd)
                    .onSizeChanged { labelBottom = it.height }
                    .clickable(onClickLabel = "Open battery insight", onClick = onOpenBattery)
                    .padding(horizontal = 6.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Battery ${battery.volts} volts, ${battery.note.lowercase()}"
                    },
                horizontalAlignment = align,
            ) {
                Text("Battery", style = MaterialTheme.typography.bodyMedium, color = quiet)
                Row {
                    Text(
                        battery.volts,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 30.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = batteryColor ?: MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Text(" V", style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = Modifier.alignByBaseline())
                }
                Text(battery.note, style = MaterialTheme.typography.bodySmall, color = batteryColor ?: quiet)
            }
        }
    }
}

private val GLOW_BAD = Color(0xFFFF3A2E)
private val GLOW_WARN = Color(0xFFFFB020)

/** The studio photo is dark grey; lifted a little so it stands off a near-black page. */
private val BRIGHTER = ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(1.12f, 1.12f, 1.12f, 1f) })

/** A faint pool of light on the ground, so dark tires don't vanish into the page. */
private fun DrawScope.floor() {
    val c = Offset(size.width * 0.5f, size.height * 0.88f)
    scale(1f, 0.24f, pivot = c) {
        val r = size.width * 0.54f
        drawCircle(
            Brush.radialGradient(0f to Color(0xB0484C53), 0.6f to Color(0x66292C31), 1f to Color.Transparent, center = c, radius = r),
            r, c,
        )
    }
}

private fun DrawScope.oval(e: List<Float>): Rect =
    Rect(Offset((e[0] - e[2]) * size.width, (e[1] - e[3]) * size.height), Size(2 * e[2] * size.width, 2 * e[3] * size.height))

/** The rubber takes the colour, the rim stays as photographed, and light spills around it. */
private fun DrawScope.glow(w: CarPhotoWheelDto, c: Color) {
    val tread = oval(w.tread)
    // Stacked strokes instead of a blur, which older phones can't do on a canvas.
    for (i in 7 downTo 1) {
        val spread = i * 2.2.dp.toPx()
        val o = tread.inflate(spread / 2)
        drawOval(c.copy(alpha = 0.07f), o.topLeft, o.size, style = Stroke(spread + 2.dp.toPx()))
    }
    val ring = Path().apply {
        fillType = PathFillType.EvenOdd
        addOval(tread)
        addOval(oval(w.rim))
    }
    drawPath(ring, c, alpha = 0.82f, blendMode = BlendMode.Hardlight)
    drawOval(c, tread.topLeft, tread.size, style = Stroke(1.75.dp.toPx()))
}

/** Only the strip under the bumper shows of the far front tire. */
private fun DrawScope.farTire(outline: List<List<Float>>, c: Color) {
    if (outline.size < 3) return
    val p = Path().apply {
        outline.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * size.width, y * size.height) else lineTo(x * size.width, y * size.height) }
    }
    drawPath(p, c, alpha = 0.75f, blendMode = BlendMode.Hardlight)
    // Left open at the top, where the bumper covers the tire.
    drawPath(p, c, style = Stroke(1.5.dp.toPx()))
}

/**
 * The four readings under the photo, always in the same order whichever
 * side shows. A low one keeps its colour even when it is an old reading,
 * like the tire in the picture; the other old ones go grey with their age.
 */
@Composable
internal fun TireRow(
    tires: HomeTires,
    lit: Map<Corner, Color?>,
    last: Map<Corner, Boolean>,
    placard: (Corner) -> Double?,
    nowMs: Long,
    system: String,
    modifier: Modifier = Modifier,
) {
    val by = tires.tires.associateBy { it.corner }
    val perRow = if (LocalDensity.current.fontScale > LARGE_TEXT) 2 else 4
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (row in listOf(Corner.FL, Corner.FR, Corner.RL, Corner.RR).chunked(perRow)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                row.forEachIndexed { i, c ->
                    if (i > 0) VerticalDivider(Modifier.fillMaxHeight(), color = MaterialTheme.colorScheme.outlineVariant)
                    TireReading(c, by[c], lit[c], last[c] == true, placard(c), nowMs, system, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TireReading(
    c: Corner,
    tire: VehicleSignals.Tire?,
    lit: Color?,
    isLast: Boolean,
    placardKpa: Double?,
    nowMs: Long,
    system: String,
    modifier: Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val pressure = VehicleSignals.tirePressure(tire?.pressureKpa)
    val unit = VehicleSignals.TIRE_PRESSURE_UNIT
    val age = if (isLast) VehicleSignals.ageLabel(tire!!.tsMs!!, nowMs) else null
    val under = if (lit != null) psiUnder(tire?.pressureKpa, placardKpa) else null
    val temp = UnitFormat.Quantity.TempC.format(tire?.tempC?.takeIf { VehicleSignals.validTireTempC(it) }, system, 0)
    Column(
        modifier.semantics(mergeDescendants = true) {
            contentDescription = buildString {
                append(CORNER_NAME.getValue(c)).append(' ')
                append(if (pressure == "—") "no reading" else "$pressure $unit")
                if (lit != null) append(", low")
                under?.let { append(", ").append(it) }
                age?.let { append(", last reading ").append(it) }
            }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(CORNER_NAME.getValue(c), style = MaterialTheme.typography.bodyMedium, color = muted, textAlign = TextAlign.Center)
        Row {
            Text(
                pressure,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 30.sp),
                fontWeight = FontWeight.SemiBold,
                color = lit ?: if (isLast) muted else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.alignByBaseline(),
            )
            if (pressure != "—") {
                Text(" $unit", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.alignByBaseline())
            }
        }
        Text(under ?: temp, style = MaterialTheme.typography.bodyMedium, color = if (under != null) lit!! else muted)
        age?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
    }
}

/** "4 psi under" the door sticker, from the whole numbers on screen; null when it isn't under. */
internal fun psiUnder(pressureKpa: Double?, placardKpa: Double?): String? {
    if (pressureKpa == null || placardKpa == null) return null
    val d = (placardKpa * VehicleSignals.PSI_PER_KPA).roundToInt() - (pressureKpa * VehicleSignals.PSI_PER_KPA).roundToInt()
    return if (d > 0) "$d psi under" else null
}
