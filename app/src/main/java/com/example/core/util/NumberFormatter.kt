package com.example.core.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Formats numbers and localized date/time values.
 * Numbers default to Latin digits for readability across both Persian and English,
 * with optional conversion to Persian digits (۰-۹) when toggled in Settings.
 */
object NumberFormatter {

  private val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

  fun formatInt(value: Int, usePersianDigits: Boolean): String =
    applyDigits(value.toString(), usePersianDigits)

  fun formatText(text: String, usePersianDigits: Boolean): String =
    applyDigits(text, usePersianDigits)

  fun formatTime(timestampMillis: Long, locale: Locale, usePersianDigits: Boolean): String {
    if (timestampMillis <= 0L) return "--"
    val pattern = "HH:mm:ss"
    val formatter = SimpleDateFormat(pattern, locale)
    return applyDigits(formatter.format(Date(timestampMillis)), usePersianDigits)
  }

  fun formatShortTime(timestampMillis: Long, locale: Locale, usePersianDigits: Boolean): String {
    if (timestampMillis <= 0L) return "--"
    val formatter = SimpleDateFormat("HH:mm", locale)
    return applyDigits(formatter.format(Date(timestampMillis)), usePersianDigits)
  }

  fun formatDateTime(timestampMillis: Long, locale: Locale, usePersianDigits: Boolean): String {
    if (timestampMillis <= 0L) return "--"
    val formatter = SimpleDateFormat("MMM d, HH:mm", locale)
    return applyDigits(formatter.format(Date(timestampMillis)), usePersianDigits)
  }

  private fun applyDigits(input: String, usePersianDigits: Boolean): String {
    if (!usePersianDigits) return input
    val sb = StringBuilder(input.length)
    for (ch in input) {
      if (ch in '0'..'9') {
        sb.append(persianDigits[ch - '0'])
      } else {
        sb.append(ch)
      }
    }
    return sb.toString()
  }
}
