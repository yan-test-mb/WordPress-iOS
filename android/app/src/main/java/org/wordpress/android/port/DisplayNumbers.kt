package org.wordpress.android.port

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale

internal fun DateTimeFormatter.withDisplayLocale(locale: Locale): DateTimeFormatter =
    withLocale(locale).withDecimalStyle(DecimalStyle.of(locale))

@Composable
internal fun displayCount(value: Number): String =
    NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(value)

@Composable
internal fun displayPercent(value: Double): String =
    NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(value)
