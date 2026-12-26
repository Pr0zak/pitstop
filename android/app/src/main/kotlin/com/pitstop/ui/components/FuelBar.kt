package com.pitstop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.pitstop.domain.RangeEstimate
import com.pitstop.ui.theme.ext

/** How full the tank is, full width: green, amber when low, red under 15 %. Empty track without a reading. */
@Composable
internal fun FuelBar(range: RangeEstimate?, modifier: Modifier = Modifier) {
    val pct = range?.fuel?.pct
    Box(
        modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (pct != null) {
            Box(
                Modifier
                    .fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.02f, 1f))
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            pct < 15 -> MaterialTheme.ext.bad
                            pct < 30 || range.low -> MaterialTheme.ext.warn
                            else -> MaterialTheme.ext.good
                        },
                    ),
            )
        }
    }
}
