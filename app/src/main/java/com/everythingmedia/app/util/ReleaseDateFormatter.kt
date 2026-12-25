package com.everythingmedia.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

object ReleaseDateFormatter {
    private val outputFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun format(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val instant = parseToInstant(s) ?: return null
        return try {
            instant.atZone(ZoneOffset.UTC).toLocalDate().format(outputFormatter)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseToInstant(s: String): Instant? {
        if (s.all { it.isDigit() }) {
            return try {
                val v = s.toLong()
                if (s.length >= 13) Instant.ofEpochMilli(v) else Instant.ofEpochSecond(v)
            } catch (_: Exception) {
                null
            }
        }
        try {
            return Instant.parse(s)
        } catch (_: Exception) {
        }
        try {
            return OffsetDateTime.parse(s).toInstant()
        } catch (_: Exception) {
        }
        try {
            return LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .toInstant(ZoneOffset.UTC)
        } catch (_: Exception) {
        }
        try {
            return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant()
        } catch (_: Exception) {
        }
        // Common ISO timestamps with a trailing Z or offset still expose a date prefix.
        if (s.length >= 10 && s[4] == '-' && s[7] == '-') {
            try {
                return LocalDate.parse(s.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant()
            } catch (_: Exception) {
            }
        }
        return null
    }
}
