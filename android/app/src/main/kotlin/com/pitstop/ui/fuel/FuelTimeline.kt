package com.pitstop.ui.fuel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pitstop.domain.FuelCharts
import com.pitstop.domain.RangeEstimate
import com.pitstop.http.FillupDto
import com.pitstop.ui.components.FuelBar
import com.pitstop.ui.components.RangeFormat
import com.pitstop.ui.history.EDGE
import com.pitstop.ui.history.FillupFilter
import com.pitstop.ui.history.FillupSortOrder
import com.pitstop.ui.history.GAP
import com.pitstop.ui.history.OptionRow
import com.pitstop.ui.history.OptionTitle
import com.pitstop.ui.history.RAIL
import com.pitstop.ui.history.ROW_TOP
import com.pitstop.ui.history.TripMpgBar
import com.pitstop.ui.history.economyColor
import com.pitstop.ui.history.rail
import com.pitstop.ui.history.sortFillups
import com.pitstop.ui.history.timeColumn
import com.pitstop.ui.theme.LocalUnitSystem
import com.pitstop.ui.theme.ext
import com.pitstop.util.UnitFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Grouping (pure, unit-tested in FillupGroupsTest) ──────────────────

/** One headed run of fill-ups on the timeline. */
data class FillupGroup(val key: String, val label: String, val fillups: List<FillupDto>)

/** Calendar months in date order; any other order is one ranked list over all dates. */
fun fillupGroups(
    fillups: List<FillupDto>,
    sort: FillupSortOrder,
    filter: FillupFilter,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
): List<FillupGroup> {
    val sorted = sortFillups(fillups, sort, filter)
    if (sorted.isEmpty()) return emptyList()
    if (sort != FillupSortOrder.RecentFirst) return listOf(FillupGroup("all", "All dates", sorted))
    return sorted
        .groupBy { f -> FuelCharts.localDate(f.fillupDate, zone)?.let(YearMonth::from) }
        .entries.sortedBy { it.key == null } // an unreadable date goes last; the rest keep their order
        .map { (month, items) ->
            val label = month?.format(DateTimeFormatter.ofPattern(if (month.year == today.year) "MMMM" else "MMMM yyyy", Locale.US))
            FillupGroup(month?.toString() ?: "undated", label ?: "No date", items)
        }
}

/** "3 fill-ups, 37.3 gal, $122.95". */
fun fillupGroupSummary(fillups: List<FillupDto>, system: String): String = listOfNotNull(
    "${fillups.size} fill-up${if (fillups.size == 1) "" else "s"}",
    fillups.sumOf { it.fuelVolume ?: 0.0 }.takeIf { it > 0 }?.let { UnitFormat.volumeGal(it, system, 1) },
    fillups.sumOf { it.priceTotal ?: 0.0 }.takeIf { it > 0 }?.let { UnitFormat.money(it) },
).joinToString(", ")

/** What the list is narrowed or ordered by, in words; null on the plain list. */
fun fillupListNote(sort: FillupSortOrder, filter: FillupFilter): String? = listOfNotNull(
    sort.takeIf { it != FillupSortOrder.RecentFirst }?.label,
    filter.takeIf { it != FillupFilter.All }?.label,
).mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar(Char::lowercase) }
    .joinToString(", ").ifEmpty { null }

/** "Dec 23"; with the year on its own line once it isn't this one. */
internal fun fillupDateLabel(iso: String, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
    val d = FuelCharts.localDate(iso, zone) ?: return "—"
    return d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "MMM d" else "MMM d\nyyyy", Locale.US))
}

// ── Tank ──────────────────────────────────────────────────────────────

/** Fuel left, big, with the range beside it, over a full-width bar. */
@Composable
internal fun FuelHero(range: RangeEstimate?, nowMs: Long) {
    val system = LocalUnitSystem.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val gal = range?.fuel?.usGallons
    val pct = range?.fuel?.pct
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text("In the tank", style = MaterialTheme.typography.bodyMedium, color = muted)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Row {
                Text(
                    when {
                        gal != null -> UnitFormat.Quantity.VolumeGal.number(gal, system, 1)
                        pct != null -> "${pct.roundToInt()}"
                        else -> "—"
                    },
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 60.sp, lineHeight = 62.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = if (range?.low == true) MaterialTheme.ext.warn else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.alignByBaseline(),
                )
                Text(
                    when {
                        gal != null -> if (system == "imperial") " gal" else " L"
                        pct != null -> " %"
                        else -> ""
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Normal,
                    color = muted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Column(
                Modifier.weight(1f).padding(start = 12.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                if (range?.rangeMi != null) {
                    Text(
                        "${RangeFormat.range(range.rangeMi, system)} range",
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.End,
                    )
                }
                if (pct != null && gal != null) {
                    Text("${pct.roundToInt()} % full", style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                val source = range?.fuel?.let { RangeFormat.fuelSourceLine(it, nowMs) }
                Text(
                    source ?: "No fuel reading yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (RangeFormat.isOld(range?.fuel?.readingAtMs, nowMs)) MaterialTheme.ext.warn else muted,
                    textAlign = TextAlign.End,
                )
            }
        }
        FuelBar(range, Modifier.padding(top = 6.dp))
    }
}

/** The tab's two actions. [onPhoto] is null on phones that can't read photos. */
@Composable
internal fun FuelActions(onLog: () -> Unit, onPhoto: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Button(
            onClick = onLog,
            modifier = Modifier.weight(1.3f).heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.ext.accentFill,
                contentColor = MaterialTheme.ext.onAccentFill,
            ),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Log fill-up", style = MaterialTheme.typography.titleMedium)
        }
        if (onPhoto != null) {
            Button(
                onClick = onPhoto,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(Icons.Outlined.PhotoCamera, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("From photo", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** An icon, a line and its explanation; tapping unfolds what is under it. */
@Composable
internal fun FuelRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    detail: String?,
    open: Boolean,
    onToggle: () -> Unit,
    /** An extra control before the arrow while open. */
    trailing: (@Composable () -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (open) "Hide" else "Show", onClick = onToggle)
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .heightIn(min = 60.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
        }
        trailing?.invoke()
        Icon(
            if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = muted,
        )
    }
}

// ── Fill-ups ──────────────────────────────────────────────────────────

/** Body of the sort-and-filter sheet. */
@Composable
internal fun FillupFilterOptions(
    sort: FillupSortOrder,
    filter: FillupFilter,
    onSort: (FillupSortOrder) -> Unit,
    onFilter: (FillupFilter) -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        OptionTitle("Sort by")
        Column(Modifier.selectableGroup()) {
            for (o in FillupSortOrder.entries) OptionRow(o.label, o == sort) { onSort(o) }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        OptionTitle("Show")
        Column(Modifier.selectableGroup()) {
            for (o in FillupFilter.entries) OptionRow(o.label, o == filter) { onFilter(o) }
        }
    }
}

/** One fill-up: its date on the left; what it cost, how much went in and how the tank did on the right. */
@Composable
internal fun FillupTimelineRow(
    f: FillupDto,
    first: Boolean,
    last: Boolean,
    /** Average of the recent tanks: the mark on the bar. */
    tankAvg: Double?,
    today: LocalDate,
    /** This fill's $/gal minus the EIA US average for its week. */
    vsMarketPerGal: Double?,
    onOpen: (String) -> Unit,
) {
    val system = LocalUnitSystem.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // A missed fill-up before this one makes its economy figure meaningless.
    val mpg = f.mpg?.takeIf { it > 0 && !f.isMissed }
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .clickable(onClickLabel = "Open fill-up") { onOpen(f.id) }
            .rail(economyColor(mpg, tankAvg), filled = mpg != null, first = first, last = last)
            .padding(start = EDGE, end = 20.dp, top = ROW_TOP, bottom = 10.dp),
    ) {
        Text(
            fillupDateLabel(f.fillupDate, today),
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
            textAlign = TextAlign.End,
            modifier = Modifier.width(timeColumn()).padding(top = 1.dp),
        )
        Spacer(Modifier.width(GAP + RAIL + GAP))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                listOfNotNull(
                    f.priceTotal?.let { UnitFormat.money(it) } ?: "No price",
                    f.city?.takeIf { it.isNotBlank() },
                ).joinToString(", "),
                style = MaterialTheme.typography.titleLarge,
            )
            val under = MaterialTheme.ext.good
            val over = MaterialTheme.ext.warn
            Text(
                buildAnnotatedString {
                    val volume = f.fuelVolume?.let { UnitFormat.volumeGal(it, system) }
                    val price = f.pricePerUnit?.let { UnitFormat.pricePerVolume(it, system) }
                    append(listOfNotNull(volume, price).joinToString(" at "))
                    if (vsMarketPerGal != null) {
                        val c = ((UnitFormat.pricePerVolumeValue(vsMarketPerGal, system) ?: vsMarketPerGal) * 100).roundToInt()
                        if (length > 0) append(", ")
                        withStyle(SpanStyle(color = if (c == 0) muted else if (c < 0) under else over)) {
                            append(if (c == 0) "at the US average" else "${abs(c)}¢ ${if (c < 0) "under" else "over"} US average")
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
            )
            val gaps = listOfNotNull(
                "partial fill".takeIf { !f.isFull },
                "a fill-up before it is missing".takeIf { f.isMissed },
            )
            if (gaps.isNotEmpty()) {
                Text(
                    gaps.joinToString(", ").replaceFirstChar(Char::uppercase),
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                )
            }
            if (mpg != null) {
                Row(
                    Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TripMpgBar(mpg, tankAvg, Modifier.weight(1f), avgName = "average of the last tanks")
                    Text(
                        UnitFormat.economy(mpg, system),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (tankAvg == null || mpg >= tankAvg) MaterialTheme.ext.good else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
