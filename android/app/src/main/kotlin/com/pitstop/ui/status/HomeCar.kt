package com.pitstop.ui.status

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pitstop.data.CarPhoto
import com.pitstop.domain.CarArt
import com.pitstop.domain.CarView
import com.pitstop.domain.VehicleSignals
import com.pitstop.domain.VehicleSignals.Corner
import com.pitstop.domain.VehicleSignals.TireStatus
import com.pitstop.ui.theme.ext
import com.pitstop.util.UnitFormat
import kotlin.math.roundToInt

/**
 * Home's centrepiece: the owner's photo of the car when their server has
 * one ([CarPhotoView]), else the car from above with each tire's pressure and
 * temperature beside its wheel. Only a tire that needs attention is lit; the
 * line underneath names it, then gives the door-sticker pressure and the age
 * of the newest reading. The whole panel opens the Tires screen.
 *
 * A corner that has stopped reporting keeps its last value in grey with its
 * age, as in [com.pitstop.ui.components.TpmsGrid].
 */
@Composable
internal fun HomeCarPanel(
    tires: HomeTires,
    art: CarArt,
    nowMs: Long,
    system: String,
    onOpenTires: () -> Unit,
    modifier: Modifier = Modifier,
    /** The owner's photo, shown in place of the drawing. */
    photo: CarPhoto? = null,
    battery: CarView.Battery? = null,
    onOpenBattery: () -> Unit = {},
) {
    val by = tires.tires.associateBy { it.corner }
    val placard = { c: Corner -> VehicleSignals.placardFor(c, tires.placardFrontKpa, tires.placardRearKpa) }
    val status = Corner.entries.associateWith { VehicleSignals.tireStatus(by[it], placard(it)) }
    val last = Corner.entries.associateWith { VehicleSignals.tireIsLast(by[it]?.tsMs, nowMs) }
    // The tire itself stays lit on an old reading, so the warning under the
    // car always has a wheel to point at; only its numbers go grey.
    val tireColor = Corner.entries.associateWith { alarmColor(status.getValue(it)) }
    val lit = tireColor.mapValues { (c, color) -> color.takeUnless { last.getValue(c) } }

    Column(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open tire history", onClick = onOpenTires)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (photo != null) {
            val native = if (photo.layout.faces == "right") CarView.Side.Right else CarView.Side.Left
            val side = CarView.shownSide(status, by.mapValues { it.value.pressureKpa }, native)
            CarPhotoView(photo, tireColor, side, battery, onOpenBattery)
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                TireColumn(listOf(Corner.FL, Corner.RL), by, last, lit, nowMs, system, end = true, Modifier.weight(1f))
                CarTopView(art, tireColor, Modifier.padding(horizontal = 10.dp).size(150.dp, 276.dp))
                TireColumn(listOf(Corner.FR, Corner.RR), by, last, lit, nowMs, system, end = false, Modifier.weight(1f))
            }
        }
        val headline = VehicleSignals.tireHeadline(tires.tires, tires.placardFrontKpa, tires.placardRearKpa)
        if (headline != null && headline.first != TireStatus.GOOD) {
            val c = if (headline.first == TireStatus.UNDER_INFLATED) MaterialTheme.ext.bad else MaterialTheme.ext.warn
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = c, modifier = Modifier.size(18.dp))
                Text(
                    spelledOut(headline.second),
                    style = MaterialTheme.typography.titleSmall,
                    color = c,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        if (photo != null) {
            TireRow(tires, tireColor, last, placard, nowMs, system, Modifier.padding(top = 10.dp, bottom = 4.dp))
        }
        Row(
            Modifier.heightIn(min = 28.dp).padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val stale = tires.newestMs != null && nowMs - tires.newestMs > 24L * 3_600_000L
            Text(
                listOfNotNull(
                    "Tires OK".takeIf { headline?.first == TireStatus.GOOD },
                    stickerLine(tires.placardFrontKpa, tires.placardRearKpa),
                    tires.newestMs?.let {
                        val age = VehicleSignals.ageLabel(it, nowMs)
                        if (age == "live") "Live now" else "Updated $age"
                    } ?: "No tire readings yet",
                ).joinToString(". "),
                style = MaterialTheme.typography.bodyMedium,
                color = if (stale) MaterialTheme.ext.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The shared verdict names corners "FR"; here it matches the labels beside the wheels. */
internal fun spelledOut(headline: String): String {
    val words = Corner.entries.fold(headline) { t, c ->
        t.replace(Regex("\\b${c.label}\\b"), CORNER_NAME.getValue(c).lowercase())
    }
    return words.replaceFirstChar { it.uppercase() }
}

/** "Door sticker 35 psi cold", or both axles when they differ. */
private fun stickerLine(frontKpa: Double?, rearKpa: Double?): String? {
    val f = frontKpa?.let { (it * VehicleSignals.PSI_PER_KPA).roundToInt() }
    val r = rearKpa?.let { (it * VehicleSignals.PSI_PER_KPA).roundToInt() }
    return when {
        f == null && r == null -> null
        f == null -> "Door sticker $r psi cold (rear)"
        r == null || f == r -> "Door sticker $f psi cold"
        else -> "Door sticker $f front, $r rear psi cold"
    }
}

/** The colour a tire is lit in, or null when it needs nothing. */
@Composable
private fun alarmColor(s: TireStatus): Color? = when (s) {
    TireStatus.UNDER_INFLATED -> MaterialTheme.ext.bad
    TireStatus.LOW -> MaterialTheme.ext.warn
    else -> null
}

/** The front and rear readouts of one side, spread so each sits by its wheel. */
@Composable
private fun TireColumn(
    corners: List<Corner>,
    by: Map<Corner, VehicleSignals.Tire>,
    last: Map<Corner, Boolean>,
    lit: Map<Corner, Color?>,
    nowMs: Long,
    system: String,
    end: Boolean,
    modifier: Modifier,
) {
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly) {
        for (c in corners) {
            val tire = by[c]
            val isLast = last.getValue(c)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val pressure = VehicleSignals.tirePressure(tire?.pressureKpa)
            val unit = VehicleSignals.TIRE_PRESSURE_UNIT
            val age = if (isLast) VehicleSignals.ageLabel(tire!!.tsMs!!, nowMs) else null
            val temp = UnitFormat.Quantity.TempC.format(tire?.tempC?.takeIf { VehicleSignals.validTireTempC(it) }, system, 0)
            Column(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                    contentDescription = buildString {
                        append(CORNER_NAME.getValue(c)).append(' ')
                        append(if (pressure == "—") "no reading" else "$pressure $unit")
                        if (lit.getValue(c) != null) append(", low")
                        age?.let { append(", last reading ").append(it) }
                    }
                },
                horizontalAlignment = if (end) Alignment.End else Alignment.Start,
            ) {
                Text(
                    CORNER_NAME.getValue(c),
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    textAlign = if (end) TextAlign.End else TextAlign.Start,
                )
                Row {
                    Text(
                        pressure,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 36.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = lit.getValue(c) ?: if (isLast) muted else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.alignByBaseline(),
                    )
                    if (pressure != "—") {
                        Text(" $unit", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.alignByBaseline())
                    }
                }
                Text(temp, style = MaterialTheme.typography.bodyMedium, color = muted)
                age?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            }
        }
    }
}

internal val CORNER_NAME = mapOf(
    Corner.FL to "Front left", Corner.FR to "Front right",
    Corner.RL to "Rear left", Corner.RR to "Rear right",
)

// ── The drawing ────────────────────────────────────────────────────────

/** Drawing units: 160 × 294, about 0.7 in per unit of the real Pilot. */
private const val VIEW_W = 160f
private const val VIEW_H = 294f

/**
 * The car from above, front up. Drawn from published dimensions (196.5 in
 * long, 78.6 in wide, 111 in wheelbase), not traced from any artwork.
 * [lit] tires take their colour, the rest are plain rubber.
 */
@Composable
internal fun CarTopView(art: CarArt, lit: Map<Corner, Color?>, modifier: Modifier = Modifier) {
    val shapes = remember { CarShapes() }
    Canvas(modifier) {
        val s = minOf(size.width / VIEW_W, size.height / VIEW_H)
        scale(s, s, pivot = Offset.Zero) {
            fun tire(x: Float, y: Float, c: Corner) =
                drawRoundRect(lit[c] ?: RUBBER, Offset(x, y), Size(15f, 42f), CornerRadius(5f))
            tire(17f, 42f, Corner.FL)
            tire(128f, 42f, Corner.FR)
            tire(17f, 197f, Corner.RL)
            tire(128f, 197f, Corner.RR)
            when (art) {
                CarArt.Pilot2016 -> pilot(shapes)
                CarArt.Generic -> plainCar(shapes)
            }
        }
    }
}

private val RUBBER = Color(0xFF4B515B)
private val EDGE = Color(0xFF3F454E)
private val SEAM = Color(0xFF5B626C)
private val CHROME = Color(0xFFE9EDF2)
private val PAINT = Brush.horizontalGradient(
    0f to Color(0xFF5E656F), 0.12f to Color(0xFF8B929C), 0.5f to Color(0xFFA3A9B2),
    0.88f to Color(0xFF8B929C), 1f to Color(0xFF5E656F),
    startX = 25.5f, endX = 134.5f,
)

private fun glass(top: Float, bottom: Float) = Brush.linearGradient(
    0f to Color(0xFF303A46), 0.5f to Color(0xFF11151B), 1f to Color(0xFF1C232C),
    start = Offset(33f, top), end = Offset(127f, bottom),
)

/** Parsed once per screen; the coordinates are in [VIEW_W] × [VIEW_H] units. */
private class CarShapes {
    private fun p(d: String): Path = PathParser().parsePathString(d).toPath()
    val body = p("M34 20 Q40 11 58 9 Q80 6 102 9 Q120 11 126 20 Q132 30 133 48 L134 100 L134.5 235 Q134.5 262 131 276 Q129 284 116 285.5 Q80 289 44 285.5 Q31 284 29 276 Q25.5 262 25.5 235 L26 100 L27 48 Q28 30 34 20Z")
    val grille = p("M56 9.5 Q80 6.5 104 9.5 L102 15 Q80 12 58 15Z")
    val grilleBar = p("M50 13.5 Q80 8.5 110 13.5")
    val hoodEdge = p("M36 33 Q80 19 124 33")
    val windshield = p("M33 98 Q80 78 127 98 L116 126 Q80 116 44 126Z")
    val roof = p("M44 127 Q80 117 116 127 L117 246 Q80 252 43 246Z")
    val antenna = p("M80 228 L77.5 240 L82.5 240Z")
    val spoiler = p("M44 247 Q80 253 116 247 L121 258 Q80 265 39 258Z")
    val rearGlass = p("M41 260 Q80 267 119 260 L117 271 Q80 277 43 271Z")
    val rearChrome = p("M62 280 Q80 281.5 98 280")
    // One side; the other is mirrored.
    val sideGlass = p("M32 104 L43 128 L43 246 L34 254 Q31 200 32 104Z")
    val pillars = p("M31.5 143 L43 145 M31.5 186 L43 186 M32.5 224 L43 221")
    val rail = p("M46.5 126 L46 244")
    val mirror = p("M27 97 L15 100 Q11 102 12 107 L13 112 L27 109Z")
    val headlight = p("M29 27 Q31 17 47 13 L58 12 L56 17 Q41 19 34 32Z")
    val tailLight = p("M27 262 L27 276 Q29 282 38 283 L48 284 L48 279 L36 277 Q33 275 33 262Z")
    val crease = p("M53 32 Q47 60 46 88")
}

private inline fun DrawScope.bothSides(draw: DrawScope.() -> Unit) {
    draw()
    scale(-1f, 1f, pivot = Offset(VIEW_W / 2, 0f)) { draw() }
}

/** 2016 to 2022 Honda Pilot, grey: roof rails, moonroof and rear roof glass, L-shaped tail lights. */
private fun DrawScope.pilot(s: CarShapes) {
    drawPath(s.body, PAINT)
    drawPath(s.body, EDGE, style = Stroke(1.5f))
    drawPath(s.grille, Color(0xFF15191F))
    drawPath(s.grilleBar, CHROME, style = Stroke(2.2f, cap = StrokeCap.Round))
    drawPath(s.hoodEdge, SEAM, style = Stroke(1.2f))
    drawPath(s.windshield, glass(78f, 126f))
    drawPath(s.roof, Color(0xFF969DA7))
    for ((top, w, h) in listOf(Triple(131f, 48f, 29f), Triple(170f, 52f, 48f))) {
        val at = Offset(80f - w / 2, top)
        drawRoundRect(glass(top, top + h), at, Size(w, h), CornerRadius(5f))
        drawRoundRect(Color(0xFF6B727D), at, Size(w, h), CornerRadius(5f), style = Stroke(1f))
    }
    drawPath(s.antenna, Color(0xFF2A2F37))
    drawPath(s.spoiler, Color(0xFF7B828C))
    drawPath(s.spoiler, SEAM, style = Stroke(1f))
    drawPath(s.rearGlass, glass(260f, 277f))
    drawPath(s.rearChrome, CHROME, style = Stroke(1.5f))
    bothSides {
        drawPath(s.sideGlass, Color(0xFF12161C))
        drawPath(s.pillars, Color(0xFF8B929C), style = Stroke(3f))
        drawPath(s.rail, Color(0xFF0D1014), style = Stroke(4f, cap = StrokeCap.Round))
        drawPath(s.rail, Color(0xFFC9CED6), style = Stroke(1.2f, cap = StrokeCap.Round))
        drawPath(s.mirror, Color(0xFF7C838E))
        drawPath(s.mirror, SEAM, style = Stroke(1f))
        drawPath(s.headlight, Color(0xFFF2F6FA))
        drawPath(s.tailLight, Color(0xFFE5372B))
        drawPath(s.crease, SEAM, style = Stroke(1.5f))
    }
}

/** Any other vehicle: a plain dark outline with glass, no model's details. */
private fun DrawScope.plainCar(s: CarShapes) {
    drawPath(s.body, Color(0xFF1A1E26))
    drawPath(s.body, Color(0xFF5B626C), style = Stroke(2f))
    drawPath(s.windshield, Color(0xFF39404C))
    drawPath(s.rearGlass, Color(0xFF39404C))
}
