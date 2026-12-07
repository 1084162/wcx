package com.Johnny.wcx.utils

import com.Johnny.wcx.preferences.WePrefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * 对外发送行为的统一限速与本地日志（群发 / 定时发送 / 自动回复共用）。
 *
 * 数值全部是产品侧保守值，不是微信公布的阈值（微信从未公布过具体数字）：
 * - 群发 + 定时共用一个每日上限：每天最多 20 人次；
 * - 群发/定时每条之间随机间隔 30–90 秒（人手动逐个打开聊天、打字、发送的节奏上限区间）；
 * - 自动回复每小时上限 5 条（全局），每会话每日上限 10 条。
 *
 * 超限时调用方必须停止发送并提示用户，绝不静默绕过；日志只记本地（WePrefs），
 * 不上传、不外发，仅供用户在设置页核对“今天发了多少”。
 */
object OutboundRateLimit {

    private const val TAG = "OutboundRateLimit"

    /** 群发 + 定时发送共用：每天最多发送人次。 */
    const val DAILY_LIMIT = 20

    /** 群发/定时：两条之间随机间隔（毫秒），30–90 秒。 */
    const val MASS_INTERVAL_MIN_MS = 30_000L
    const val MASS_INTERVAL_MAX_MS = 90_000L

    /** 自动回复：每小时最多回复条数（全局，所有会话合计）。 */
    const val AUTOREPLY_HOURLY_LIMIT = 5

    /** 自动回复：每会话每天最多回复条数。 */
    const val AUTOREPLY_DAILY_PER_TALKER_LIMIT = 10

    private const val PREF_DAY_KEY = "outbound_day_key"
    private const val PREF_DAY_COUNT = "outbound_count_day"
    private const val PREF_AR_HOUR_KEY = "outbound_autoreply_hour_key"
    private const val PREF_AR_HOUR_COUNT = "outbound_autoreply_count_hour"
    private const val PREF_LOG_JSON = "outbound_log_json"

    private const val MAX_LOG_ENTRIES = 100

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class LogEntry(
        val time: String,
        val feature: String,
        val talker: String,
        val count: Int = 1
    )

    /** 群发/定时：今天还剩多少人次。 */
    fun remainingToday(): Int {
        val today = LocalDate.now().toString()
        val count = if (WePrefs.getStringOrDef(PREF_DAY_KEY, "") == today) {
            WePrefs.getIntOrDef(PREF_DAY_COUNT, 0)
        } else 0
        return (DAILY_LIMIT - count).coerceAtLeast(0)
    }

    /** 群发/定时：预留 [n] 人次额度，返回实际可发的人次数（0 = 今日已满）。 */
    fun tryReserveDaily(n: Int): Int {
        val remaining = remainingToday()
        val granted = n.coerceAtMost(remaining)
        if (granted > 0) {
            val today = LocalDate.now().toString()
            val count = if (WePrefs.getStringOrDef(PREF_DAY_KEY, "") == today) {
                WePrefs.getIntOrDef(PREF_DAY_COUNT, 0)
            } else 0
            WePrefs.putString(PREF_DAY_KEY, today)
            WePrefs.putInt(PREF_DAY_COUNT, count + granted)
        }
        return granted
    }

    /** 自动回复：本小时还剩多少条。 */
    fun autoReplyHourlyRemaining(): Int {
        val hour = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHH"))
        val count = if (WePrefs.getStringOrDef(PREF_AR_HOUR_KEY, "") == hour) {
            WePrefs.getIntOrDef(PREF_AR_HOUR_COUNT, 0)
        } else 0
        return (AUTOREPLY_HOURLY_LIMIT - count).coerceAtLeast(0)
    }

    /** 自动回复：预留 1 条本小时额度，返回是否成功（false = 本小时已满）。 */
    fun tryReserveAutoReplyHour(): Boolean {
        if (autoReplyHourlyRemaining() <= 0) return false
        val hour = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHH"))
        val count = if (WePrefs.getStringOrDef(PREF_AR_HOUR_KEY, "") == hour) {
            WePrefs.getIntOrDef(PREF_AR_HOUR_COUNT, 0)
        } else 0
        WePrefs.putString(PREF_AR_HOUR_KEY, hour)
        WePrefs.putInt(PREF_AR_HOUR_COUNT, count + 1)
        return true
    }

    /** 群发/定时：两条之间的随机间隔（30–90 秒）。 */
    fun randomMassIntervalMs(): Long =
        Random.nextLong(MASS_INTERVAL_MIN_MS, MASS_INTERVAL_MAX_MS + 1)

    /** 自动回复：在用户配置的延迟秒数上加 0.7–1.5 倍随机抖动，下限 5 秒。 */
    fun randomReplyDelayMs(configuredSeconds: Int): Long {
        val base = (configuredSeconds.coerceAtLeast(0) * 1000L)
        val jittered = (base * (0.7 + Random.nextDouble() * 0.8)).toLong()
        return maxOf(jittered, 5_000L)
    }

    /** 记一条本地行为日志（时间、功能、对象、条数），只保留最近 100 条。 */
    fun logSend(feature: String, talker: String, count: Int = 1) {
        runCatching {
            val now = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            val prev = runCatching {
                json.decodeFromString<List<LogEntry>>(
                    WePrefs.getStringOrDef(PREF_LOG_JSON, "[]")
                )
            }.getOrDefault(emptyList())
            val next = (prev + LogEntry(now, feature, talker, count))
                .takeLast(MAX_LOG_ENTRIES)
            WePrefs.putString(PREF_LOG_JSON, json.encodeToString(next))
            WeLogger.i(TAG, "outbound log: $feature -> $talker x$count at $now")
        }.onFailure { WeLogger.e(TAG, "failed to append outbound log", it) }
    }

    /** 最近若干条本地行为日志（供设置页展示“今天发了多少”）。 */
    fun recentLog(limit: Int = 10): List<LogEntry> = runCatching {
        json.decodeFromString<List<LogEntry>>(WePrefs.getStringOrDef(PREF_LOG_JSON, "[]"))
            .takeLast(limit)
    }.getOrDefault(emptyList())
}
