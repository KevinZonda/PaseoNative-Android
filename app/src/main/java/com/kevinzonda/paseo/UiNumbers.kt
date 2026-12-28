package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import java.text.NumberFormat
import java.util.Locale

// Both supported UI languages group counts with commas. NumberFormat is mutable.
private val countFormat = ThreadLocal.withInitial { NumberFormat.getIntegerInstance(Locale.US) }

internal fun displayCount(value: Long): String =
    if (value in -999L..999L) value.toString() else checkNotNull(countFormat.get()).format(value)

internal fun displayCount(value: Int): String = displayCount(value.toLong())

internal fun gitLineCounts(file: Json, separator: String = "  "): String =
    "+${displayCount(file.optLong("additions"))}${separator}−${displayCount(file.optLong("deletions"))}"

// Keep all fractional digits of a host-reported cost or duration. Never apply to arbitrary text.
internal fun displayQuantity(raw: String): String {
    val whole = raw.substringBefore('.').toLongOrNull() ?: return raw
    if (whole in -999L..999L) return raw
    val fraction = raw.substringAfter('.', "")
    if (fraction.any { it !in '0'..'9' }) return raw
    return displayCount(whole) + if (fraction.isEmpty()) "" else ".$fraction"
}
