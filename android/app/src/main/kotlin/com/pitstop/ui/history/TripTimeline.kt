package com.pitstop.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.RvHookup
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pitstop.domain.DriveSummary
import com.pitstop.http.TripDto
import com.pitstop.ui.components.is24HourClock
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.ext
import com.pitstop.util.DateLabel
import com.pitstop.util.UnitFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

// ── Grouping (pure, unit-tested in TripRowsTest) ──────────────────────

/** One headed run of trips on the timeline. */
data class TripGroup(val key: String, val label: String, val trips: List<TripDto>)

/**
 * Timeline groups. In date order every calendar day is its own group; any
 * other order is one ranked list over all dates.
 */
fun tripGroups(
    trips: List<TripDto>,
    sort: TripSortOrder,
    filter: TripSourceFilter,
    towingOnly: Boolean = false,
    hidden: Set<String> = emptySet(),
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
): List<TripGroup> {
    val sorted = sortTrips(trips, sort, filter, towingOnly, hidden)
    if (sorted.isEmpty()) return emptyList()
    if (sort != TripSortOrder.RecentFirst) {
        // A full page is the server's best 200, not every trip there is.
        return listOf(TripGroup("all", if (sorted.size >= TRIP_PAGE) "Top ${sorted.size}" else "All dates", sorted))
    }
    return sorted
        .groupBy { localDateOf(it.startedAt, zone) }
        .entries.sortedBy { it.key == null } // an unreadable date goes last; the rest keep their order
        .map { (day, items) -> TripGroup(day?.toString() ?: "undated", tripDayLabel(day, today), items) }
}

/** "Today", "Yesterday", "Wed, Dec 23"; with the year once it isn't this one. */
fun tripDayLabel(day: LocalDate?, today: LocalDate): String = when {
    day == null -> "No date"
    day == today -> "Today"
    day == today.minusDays(1) -> "Yesterday"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE, MMM d" else "EEE, MMM d, yyyy", Locale.US))
}

/** The ranked figure for the orders whose number the row doesn't already show. */
fun tripRankNote(trip: TripDto, sort: TripSortOrder, system: String): String? = when (sort) {
    TripSortOrder.HighestRpm -> trip.maxRpm?.let { "top ${UnitFormat.count(it.toLong())} rpm" }
    TripSortOrder.MostFuel -> trip.fuelUsedL?.let { UnitFormat.volumeL(it, system) }
    else -> null
}

/** What the list is narrowed or ordered by, in words; null on the plain list. */
fun tripListNote(sort: TripSortOrder, filter: TripSourceFilter, towingOnly: Boolean): String? = listOfNotNull(
    sort.takeIf { it != TripSortOrder.RecentFirst }?.label,
    filter.takeIf { it != TripSourceFilter.All }?.label,
    "Towing only".takeIf { towingOnly },
).mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar(Char::lowercase) }
    .joinToString(", ").ifEmpty { null }

// ── Header controls ───────────────────────────────────────────────────

/** Section title with the map and filter icons at its right. */
@Composable
internal fun TripsTitleRow(title: String, filtered: Boolean, onMap: (() -> Unit)?, onFilter: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (onMap != null) IconButton(onClick = onMap) { Icon(Icons.Outlined.Map, contentDescription = "Map of all trips") }
        IconButton(onClick = onFilter) {
            Icon(
                Icons.Outlined.Tune,
                contentDescription = "Sort and filter",
                tint = if (filtered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Title over the trips map, with the way back to the list. */
@Composable
internal fun TripsMapBar(onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to the trip list")
        }
        Text("Map of all trips", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

/** A line of text with one action, used for the filter note and drives waiting to upload. */
@Composable
internal fun TripsNoteRow(text: String, color: Color, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/**
 * Drives waiting to upload, or a list that could not be brought up to date.
 * Nothing otherwise: an up-to-date list needs no line saying so.
 */
@Composable
internal fun TripsSyncNote(info: RefreshInfo?, failed: Boolean, pendingDrives: Int, syncing: Boolean, onSync: () -> Unit) {
    if (pendingDrives > 0 && !syncing) {
        TripsNoteRow(
            "$pendingDrives drive${if (pendingDrives == 1) "" else "s"} not uploaded yet",
            MaterialTheme.colorScheme.onSurface,
            "Sync now",
            onSync,
        )
    }
    if (failed) {
        TripsNoteRow("Couldn't refresh", MaterialTheme.colorScheme.error)
    } else if (info?.fromCache == true) {
        val at = DateLabel.time(Instant.ofEpochMilli(info.atMs).atZone(ZoneId.systemDefault()), is24HourClock())
        TripsNoteRow("Offline, checked $at", MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Body of the sort-and-filter sheet. */
@Composable
internal fun TripFilterOptions(
    sort: TripSortOrder,
    filter: TripSourceFilter,
    towingOnly: Boolean,
    onSort: (TripSortOrder) -> Unit,
    onFilter: (TripSourceFilter) -> Unit,
    onTowingOnly: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        OptionTitle("Sort by")
        Column(Modifier.selectableGroup()) {
            for (o in TripSortOrder.entries) OptionRow(o.label, o == sort) { onSort(o) }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        OptionTitle("Show")
        Column(Modifier.selectableGroup()) {
            for (o in TripSourceFilter.entries) OptionRow(o.label, o == filter) { onFilter(o) }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = towingOnly, role = Role.Switch, onValueChange = onTowingOnly)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Towing only", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = towingOnly, onCheckedChange = null)
        }
    }
}

@Composable
internal fun OptionTitle(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleMedium,
    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).semantics { heading() },
)

@Composable
internal fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

// ── Timeline ──────────────────────────────────────────────────────────

/** Sticky day heading: the day, and what was driven in it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TripDayHeader(label: String, summary: String) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

internal val EDGE = 12.dp
internal val RAIL = 14.dp
internal val GAP = 12.dp

/**
 * Width of the time column, so "12:42 PM" stays on one line at any text size.
 * Scaled from the text's own 14 sp: Android enlarges big sp values less than
 * small ones, so 62.sp would fall behind the text it has to hold.
 */
@Composable
internal fun timeColumn(): Dp = with(LocalDensity.current) { 14.sp.toDp() * 4.4f }

/**
 * The rail: a dot beside the row's first line, joined to the rows above and
 * below it within the same day. A filled dot has an economy figure, a
 * hollow one doesn't.
 */
@Composable
internal fun Modifier.rail(color: Color, filled: Boolean, first: Boolean, last: Boolean): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    val x = EDGE + timeColumn() + GAP + RAIL / 2
    val dotY = with(LocalDensity.current) { ROW_TOP + 18.sp.toDp() * 0.6f }
    return drawBehind {
        val cx = x.toPx()
        val cy = dotY.toPx()
        val r = 5.dp.toPx()
        val w = 2.dp.toPx()
        if (!first) drawLine(line, Offset(cx, 0f), Offset(cx, cy - r - w), w)
        if (!last) drawLine(line, Offset(cx, cy + r + w), Offset(cx, size.height), w)
        if (filled) drawCircle(color, r + w / 2, Offset(cx, cy))
        else drawCircle(color, r, Offset(cx, cy), style = Stroke(w))
    }
}

internal val ROW_TOP = 8.dp

/** One trip: when on the left, what it covered and how it did on the right. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun TripTimelineRow(
    trip: TripDto,
    is24h: Boolean,
    selection: TripSelection,
    first: Boolean,
    last: Boolean,
    /** Rows under a day heading show the time only; otherwise the date too. */
    underDay: Boolean,
    avgMpg: Double?,
    /** The figure the list is ranked by, when nothing else on the row shows it. */
    rankNote: String? = null,
    onOpen: (String) -> Unit,
    onToggleSelect: (String) -> Unit,
    onLongPress: (String) -> Unit,
) {
    val system = LocalUnitSystem.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val selected = trip.id in selection.ids
    val mpg = tripMpg(trip)
    val color = economyColor(mpg, avgMpg)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background)
            .combinedClickable(
                onClickLabel = if (selection.mode) "Toggle selection" else "Open trip",
                onLongClickLabel = "Select",
                onClick = { if (selection.mode) onToggleSelect(trip.id) else onOpen(trip.id) },
                // Long-press enters multi-select seeded with this trip, and
                // keeps toggling once there.
                onLongClick = { if (selection.mode) onToggleSelect(trip.id) else onLongPress(trip.id) },
            )
            .then(if (selection.mode) Modifier else Modifier.rail(color, filled = mpg != null, first = first, last = last))
            .padding(start = EDGE, end = 20.dp, top = ROW_TOP, bottom = 10.dp),
    ) {
        Text(
            tripTimeLabel(trip.startedAt, underDay, is24h),
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
            textAlign = TextAlign.End,
            modifier = Modifier.width(timeColumn()).padding(top = 1.dp),
        )
        if (selection.mode) {
            // Null: the whole row is the toggle.
            Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(horizontal = GAP - 3.dp))
        } else {
            Spacer(Modifier.width(GAP + RAIL + GAP))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                listOfNotNull(
                    UnitFormat.distanceKm(trip.distanceKm, system),
                    trip.category?.takeIf { it.isNotBlank() },
                ).joinToString(", "),
                style = MaterialTheme.typography.titleLarge,
            )
            val idle = idleShare(trip)
            val highIdle = idle != null && idle > HIGH_IDLE
            val idleText = idle?.let { "${trip.idleS?.let(DriveSummary::durationLabel)} (${(it * 100).roundToInt()} %)" }
            val weather = trip.weatherTempC?.let { t ->
                listOfNotNull(UnitFormat.temp(t, system).replace(" °", "°"), weatherWord(trip.weatherCode)?.lowercase()).joinToString(" ")
            }
            Text(
                listOfNotNull(
                    rankNote,
                    trip.durationS?.let(DriveSummary::durationLabel),
                    trip.maxSpeedKph?.let { "top ${UnitFormat.Quantity.SpeedKph.format(it, system, 0)}" },
                    idleText?.takeIf { !highIdle }?.let { "idle $it" },
                    weather,
                    tripEconomyLabel(trip, system).takeIf { mpg == null },
                ).joinToString(", "),
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
            )
            if (highIdle || trip.gpsOnly || trip.isTowing || trip.dtcCount > 0) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (trip.dtcCount > 0) {
                        FlagWord(
                            Icons.Outlined.ErrorOutline,
                            "${trip.dtcCount} trouble code${if (trip.dtcCount == 1) "" else "s"}",
                            MaterialTheme.ext.bad,
                        )
                    }
                    if (trip.isTowing) FlagWord(Icons.Outlined.RvHookup, "Towing", MaterialTheme.ext.tow)
                    if (highIdle) FlagWord(Icons.Outlined.HourglassEmpty, "Idle $idleText", MaterialTheme.ext.warn)
                    if (trip.gpsOnly) FlagWord(Icons.Outlined.SatelliteAlt, "GPS only", MaterialTheme.ext.gps)
                }
            }
            if (mpg != null) {
                Row(
                    Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TripMpgBar(mpg, avgMpg, Modifier.weight(1f))
                    Text(
                        tripEconomyLabel(trip, system),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (avgMpg == null || mpg >= avgMpg) MaterialTheme.ext.good else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Idling for more than this share of the drive is called out in amber. */
private const val HIGH_IDLE = 0.2

/** Time under a day heading; elsewhere the date rules every list uses, with the time on its own line. */
internal fun tripTimeLabel(startedAt: String, underDay: Boolean, is24h: Boolean): String {
    val ms = DateLabel.epochMs(startedAt) ?: return "—"
    val time = DateLabel.time(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()), is24h)
    if (underDay) return time
    val full = DateLabel.list(startedAt, withTime = true, grouped = false, is24h = is24h)
    return if (full.endsWith(time)) full.removeSuffix(time).trimEnd(' ', ',') + "\n" + time else full
}

/** Status as a coloured icon and word. */
@Composable
internal fun FlagWord(icon: ImageVector, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = color)
    }
}

/** A run of consecutive short hops as one quiet row; tapping unfolds the trips under it. */
@Composable
internal fun ShortHopsTimelineRow(
    hops: TripRow.ShortHops,
    expanded: Boolean,
    first: Boolean,
    last: Boolean,
    onToggle: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Hide them" else "Show them", onClick = onToggle)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .rail(MaterialTheme.colorScheme.outline, filled = false, first = first, last = last)
            .padding(start = EDGE, end = 16.dp, top = ROW_TOP, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(timeColumn() + GAP + RAIL + GAP))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${hops.trips.size} short hops", style = MaterialTheme.typography.titleMedium)
            Text(
                "${UnitFormat.distanceKm(hops.distanceKm, LocalUnitSystem.current)} together",
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
            )
        }
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = muted,
        )
    }
}
