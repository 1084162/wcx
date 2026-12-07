@file:Suppress("NOTHING_TO_INLINE")

package com.Johnny.wcx.utils

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

fun formatBytesSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB", "PiB")
    val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt()

    // Format to 2 decimal places
    val value = bytes / 1024.0.pow(digitGroups.toDouble())
    return "%.2f %s".format(value, units[digitGroups])
}

inline fun formatEpoch(epochMs: Long, includeDate: Boolean = false): String {
    return formatEpoch(epochMs, if (includeDate) "yyyy/MM/dd HH:mm:ss" else "HH:mm:ss")
}

fun formatEpoch(epochMs: Long, pattern: String): String {
    val formatter =
        DateTimeFormatter.ofPattern(pattern)
            .withZone(ZoneId.of("Asia/Shanghai"))
            .withLocale(Locale.CHINA)

    return formatter.format(Instant.ofEpochMilli(epochMs))
}

/**
 * 微信 createTime 的单位不统一：同一微信版本在不同库上见过秒（10 位）与毫秒（13 位）
 * 两种（见 WeDatabaseApi.messageTimeScale）。按毫秒算秒值会显示成 1970 年，
 * 按秒算毫秒值相对时间会错几个数量级；按量级归一化成毫秒再用。
 */
fun normalizeEpochMillis(epoch: Long): Long =
    if (epoch > 100_000_000_000L) epoch else epoch * 1000
