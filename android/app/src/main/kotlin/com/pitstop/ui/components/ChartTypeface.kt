package com.pitstop.ui.components

import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalFontFamilyResolver
import com.pitstop.ui.theme.UiSans

/** The app's own font for text drawn straight onto a chart's canvas. */
@Composable
internal fun chartTypeface(): Typeface =
    LocalFontFamilyResolver.current.resolve(UiSans).value as Typeface
