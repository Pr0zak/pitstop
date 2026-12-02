package com.pitstop.ui.theme

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * Colours for every filled (primary) Button: the [ExtendedColors.accentFill]
 * fill with white text (~5:1) instead of M3's default primary fill, which
 * would put white on the #FF5B3A accent at 3.1:1. Pass as `colors =` on each
 * `Button`; the FAB takes the same two colours.
 */
@Composable
fun accentButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.ext.accentFill,
    contentColor = MaterialTheme.ext.onAccentFill,
)
