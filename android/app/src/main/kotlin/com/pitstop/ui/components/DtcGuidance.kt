package com.pitstop.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pitstop.domain.DtcGuide
import com.pitstop.domain.DtcGuideEntry
import com.pitstop.domain.DtcSeverity
import com.pitstop.ui.theme.ext

/** Text and icon colour for a severity. */
@Composable
fun severityColor(s: DtcSeverity): Color = when (s) {
    DtcSeverity.STOP_NOW -> MaterialTheme.ext.bad
    DtcSeverity.CHECK_SOON -> MaterialTheme.ext.warn
    DtcSeverity.MONITOR -> MaterialTheme.colorScheme.onSurfaceVariant
}

internal fun severityIcon(s: DtcSeverity): ImageVector = when (s) {
    DtcSeverity.STOP_NOW -> Icons.Outlined.ReportProblem
    DtcSeverity.CHECK_SOON -> Icons.Outlined.ErrorOutline
    DtcSeverity.MONITOR -> Icons.Outlined.Info
}

/**
 * DTC detail's plain-language card: severity, "Can I keep driving?",
 * common causes, and the not-a-diagnosis line. Unknown codes say so.
 */
@Composable
fun DtcGuidanceCard(entry: DtcGuideEntry, modifier: Modifier = Modifier, heading: String = entry.title) {
    val fg = severityColor(entry.severity)
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    severityIcon(entry.severity),
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    heading,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                Text(
                    entry.severity.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = fg,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Severity: ${entry.severity.label}" },
                )
            }
            if (!entry.known) {
                Text(
                    "Not in Pitstop's table. General guidance for ${DtcGuide.familyLabel(entry.code)} codes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Safe to drive?", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(entry.safeToDrive, style = MaterialTheme.typography.bodyMedium)
            }
            if (entry.causes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Common causes", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (c in entry.causes) {
                        Text("•  $c", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Text(
                DtcGuide.DISCLAIMER,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
