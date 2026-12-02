package com.pitstop.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp

/**
 * Compose typography matching the web design tokens. Geist isn't bundled
 * in the APK — we lean on system sans-serif (Roboto on Android) which is
 * close enough for cluster-style readability. The display* styles used to
 * be monospace, which spaced punctuation out ("25 . 2", "$46 . 74"); they
 * are the sans with tabular figures now, so digits still hold still. Every display*,
 * headline* and title* style sets `fontFeatureSettings = "tnum"` (tabular figures):
 * those are the styles numbers are drawn in, and proportional digits make
 * a ticking value (speed, a count-up age) jitter sideways as its width
 * changes. Body/label styles keep proportional figures for prose.
 *
 * Weights stay in the 400..600 band; we never go heavier (the design
 * leans on letter-spacing + line-height for visual heft, not bold).
 */
private val UiSans = FontFamily.SansSerif

/** OpenType tabular figures — see the class comment. */
private const val TNUM = "tnum"

val PitstopTypography = Typography(
    displayLarge = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 56.sp,
        lineHeight = 56.sp,
        letterSpacing = (-1.0).sp,
    ),
    displayMedium = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 40.sp,
        lineHeight = 40.sp,
        letterSpacing = (-1.0).sp,
    ),
    displaySmall = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.6).sp,
    ),

    headlineLarge = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineSmall = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 22.sp,
    ),

    titleLarge = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 22.sp,
    ),
    titleMedium = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 20.sp,
    ),
    titleSmall = TextStyle(
        fontFeatureSettings = TNUM,
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),

    bodyLarge = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        lineBreak = LineBreak.Paragraph,
    ),
    bodyMedium = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),

    labelLarge = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = UiSans,
        fontWeight = FontWeight.Medium,
        // 11 sp is the text floor; the wide tracking was for all-caps
        // labels, which are sentence case now.
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)
