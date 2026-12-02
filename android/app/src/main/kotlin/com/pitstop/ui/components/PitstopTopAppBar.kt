package com.pitstop.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compose mirror of the web Sidebar's brand chrome — small arc-ticks-redline
 * mark + "pitstop" wordmark — used as a TopAppBar title across primary
 * destinations. The mark is drawn directly with Canvas (no SVG load) so
 * startup cost is zero and the tint follows the theme's onSurface.
 *
 * Uses Material 3 CenterAlignedTopAppBar so the brand sits visually
 * balanced between the (optional) navigationIcon and the actions slot,
 * matching how Material You system apps frame their headers on Pixel.
 */
/** Height of the brand bar. Below Material's 64 dp default because the
 *  bar holds no per-screen title — see the expandedHeight note below. */
private val BRAND_BAR_HEIGHT = 48.dp

/** One entry in the top-bar vehicle switcher. */
data class AppBarVehicle(val slug: String, val name: String)

/** What the shared top bar shows; produced by [com.pitstop.ui.AppBarViewModel]. */
data class AppBarState(
    val vehicleName: String? = null,
    val vehicles: List<AppBarVehicle> = emptyList(),
    val selectedSlug: String = "",
    val loggingLabel: String = "Idle",
    val loggingTone: PillTone = PillTone.Neutral,
)

/** [AppBarState] plus its three actions — provided once by MainActivity. */
class AppBarHost(
    val state: AppBarState,
    val onSelectVehicle: (String) -> Unit = {},
    val onOpenStatus: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    /** Open Settings straight at one setting (e.g. the Places API key). */
    val onOpenSettingsAt: (com.pitstop.ui.config.SettingsTarget) -> Unit = {},
)

/**
 * Null outside the tab shell (Settings, the setup wizard, previews that
 * don't provide one): the bar then falls back to the brand wordmark.
 */
val LocalAppBarHost = compositionLocalOf<AppBarHost?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PitstopTopAppBar(
    @Suppress("UNUSED_PARAMETER") title: String? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    val host = LocalAppBarHost.current
    if (host != null) {
        AppShellTopBar(host = host, scrollBehavior = scrollBehavior, actions = actions)
        return
    }
    // Per Material 3 guidance: when bottom NavigationBar already labels
    // the active destination, the TopAppBar's screen title is redundant.
    // Outside the tab shell the bar shows only the brand chrome.
    //
    // Also: windowInsets = WindowInsets(0) — the outer Scaffold (in
    // MainActivity) already absorbs the status-bar inset for the whole
    // pager. Without this override the per-screen inner Scaffold's
    // TopAppBar re-applies the same inset on top, ending up with
    // double-padding.
    CenterAlignedTopAppBar(
        title = {
            androidx.compose.foundation.layout.Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                BrandMark(sizeDp = 22)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "pitstop",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        scrollBehavior = scrollBehavior,
        windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        expandedHeight = BRAND_BAR_HEIGHT,
    )
}

/**
 * The tab shell's bar: vehicle name ▾ (a switcher when there is more than
 * one vehicle), the logging-status chip that opens the bridge sheet, and
 * the Settings gear. Settings left the bottom bar for this gear.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppShellTopBar(
    host: AppBarHost,
    scrollBehavior: TopAppBarScrollBehavior?,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val st = host.state
    TopAppBar(
        title = {
            var open by remember { mutableStateOf(false) }
            val canSwitch = st.vehicles.size > 1
            Box {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = canSwitch, onClickLabel = "Switch vehicle") { open = true }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                ) {
                    BrandMark(sizeDp = 20)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = st.vehicleName ?: "pitstop",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp),
                    )
                    if (canSwitch) {
                        Icon(
                            Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for (v in st.vehicles) {
                        DropdownMenuItem(
                            text = { Text(v.name) },
                            trailingIcon = {
                                if (v.slug == st.selectedSlug) Icon(Icons.Filled.Check, contentDescription = "Selected")
                            },
                            onClick = {
                                open = false
                                if (v.slug != st.selectedSlug) host.onSelectVehicle(v.slug)
                            },
                        )
                    }
                }
            }
        },
        actions = {
            actions()
            // 48 dp touch area around the compact pill.
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(onClickLabel = "Logging status") { host.onOpenStatus() }
                    .padding(horizontal = 2.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                StatusPill(tone = st.loggingTone, label = st.loggingLabel, compact = true, subject = "Logging")
            }
            IconButton(onClick = host.onOpenSettings) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
        scrollBehavior = scrollBehavior,
        windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        expandedHeight = BRAND_BAR_HEIGHT + 4.dp,
    )
}

/**
 * Tiny arc-ticks-redline-needle mark drawn directly with Compose
 * Canvas: 270° arc from -135° to +135°, redline +95° → +135°, ticks
 * every 30°, triangular needle from the hub to the redline boundary.
 *
 * A SIMPLIFIED variant of the launcher icon / favicon, not a copy — at
 * top-bar size the differences are invisible, and everything here is
 * derived from `cx`/`cy`/`radius` so it cannot drift the way hand-placed
 * coordinates did. Two deliberate differences from the icon: ticks are a
 * regular 30° sweep (the icon uses an irregular symmetric 7) and the
 * needle sits on the +95° boundary rather than +105°. The comment that
 * used to claim "same geometry as the web favicon" was not true of
 * either.
 */
@Composable
private fun BrandMark(sizeDp: Int) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface

    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.minDimension
        val cx = w / 2f
        // Dial centre = box centre, geometrically. This used to carry a
        // +4 % downward nudge, which left 0.18w of slack above the arc
        // against 0.10w below — the mark read as sitting low in the bar,
        // the same off-centre complaint the launcher icon had. The mark
        // is a circle, so its perceived centre IS its geometric centre;
        // there is nothing here for an optical shift to correct.
        val cy = w / 2f
        val radius = w * 0.36f
        val arcStroke = (w * 0.06f).coerceAtLeast(1.5f)
        val tickLen = w * 0.14f
        val tickStroke = (w * 0.045f).coerceAtLeast(1f)

        fun pointAt(angleDeg: Float, r: Float): Offset {
            val rad = ((angleDeg - 90f) * PI / 180f).toFloat()
            return Offset(cx + cos(rad) * r, cy + sin(rad) * r)
        }

        // Cool body arc: -135° → +95°
        val coolPath = Path().apply {
            val start = pointAt(-135f, radius)
            moveTo(start.x, start.y)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(
                    Offset(cx - radius, cy - radius),
                    Size(radius * 2, radius * 2),
                ),
                startAngleDegrees = -135f - 90f,
                sweepAngleDegrees = 230f,
                forceMoveTo = false,
            )
        }
        drawPath(
            path = coolPath,
            color = ink.copy(alpha = 0.92f),
            style = Stroke(width = arcStroke),
        )

        // Redline segment: +95° → +135°
        val redPath = Path().apply {
            val start = pointAt(95f, radius)
            moveTo(start.x, start.y)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(
                    Offset(cx - radius, cy - radius),
                    Size(radius * 2, radius * 2),
                ),
                startAngleDegrees = 95f - 90f,
                sweepAngleDegrees = 40f,
                forceMoveTo = false,
            )
        }
        drawPath(
            path = redPath,
            color = accent,
            style = Stroke(width = arcStroke),
        )

        // Major ticks every 30° from -135° → +135°
        for (deg in -135..135 step 30) {
            val a = deg.toFloat()
            val isRed = a >= 95f
            val outer = pointAt(a, radius - arcStroke / 2f - 1f)
            val inner = pointAt(a, radius - arcStroke / 2f - 1f - tickLen)
            drawLine(
                color = if (isRed) accent else ink.copy(alpha = 0.9f),
                start = inner,
                end = outer,
                strokeWidth = tickStroke,
            )
        }

        // Triangular needle pointing at the redline boundary (+95°).
        // Tip at 78 % radius — same proportion the web variant uses
        // (0.80 of r=24 ≈ 19.2; here 0.78 of (radius - arcStroke/2)
        // gives the same visual stop just inside the arc).
        val needleR = radius - arcStroke / 2f
        val tip = pointAt(95f, needleR * 0.78f)
        // Base width: 5 % of canvas on each side of hub, perpendicular
        // to the needle axis. Two helpers compute the perpendicular by
        // taking pointAt at angles ±90° from the needle direction at a
        // small radius from the hub.
        val baseHalfW = w * 0.05f
        val perpA = Offset(
            cx + cos(((95f - 90f) - 90f) * (PI / 180f)).toFloat() * baseHalfW,
            cy + sin(((95f - 90f) - 90f) * (PI / 180f)).toFloat() * baseHalfW,
        )
        val perpB = Offset(
            cx + cos(((95f - 90f) + 90f) * (PI / 180f)).toFloat() * baseHalfW,
            cy + sin(((95f - 90f) + 90f) * (PI / 180f)).toFloat() * baseHalfW,
        )
        val needlePath = Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(perpA.x, perpA.y)
            lineTo(perpB.x, perpB.y)
            close()
        }
        drawPath(path = needlePath, color = ink)

        // Hub dot — slightly larger than the baseline (0.06 vs 0.045)
        // so the needle reads anchored rather than floating.
        drawCircle(
            color = accent,
            radius = w * 0.06f,
            center = Offset(cx, cy),
        )
    }
    @Suppress("UNUSED_VARIABLE")
    val _x: Color = ink // keep linter happy when only one branch uses ink
}
