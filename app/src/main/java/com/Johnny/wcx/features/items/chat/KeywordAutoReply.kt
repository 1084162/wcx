package com.Johnny.wcx.features.items.chat

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.features.api.ui.UiMessageSender
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SafeModeGate
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.OutboundRateLimit
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Delete
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 关键词自动回复（高风险功能，默认关闭）。
 *
 * 最低风险实现（用户定稿）：
 * - 仅关键词触发、仅好友：群聊不回复（群聊规则已停用），陌生人/非好友不回复；
 * - 全部走 UI 模拟发送（仅在用户正看的聊天里回；不在当前聊天时不回），
 *   不直接调发送接口；发不出去就跳过，绝不回退到直接发接口；
 * - 限速与上限（产品侧保守值，不是微信公布的阈值）：每小时全局上限 5 条，
 *   每会话每天上限 10 条，回复延迟默认 10 秒加随机抖动；
 * - 回复模板由用户自己写，不内置营销话术；本地记行为日志（时间、对象、条数），不上传。
 *
 * 使用即有封号风险：自动回复属于微信官方点名的违规行为，可能导致功能受限或封号。
 */
@SuppressLint("SetTextI18n")
@Feature(
    name = "关键词自动回复",
    categories = ["聊天"],
    description = "高风险：仅关键词触发、仅好友、仅当前聊天；每小时上限 5 条，每会话每天上限 10 条；UI 模拟发送。使用即有封号风险"
)
object KeywordAutoReply : ClickableFeature(), WeDatabaseListenerApi.IInsertListener {

    private const val TAG = "KeywordAutoReply"

    /** 碰网络：安全模式开启时强制关闭，不可绕过。 */
    override val isNetworkTouching: Boolean = true

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    // ==================== 私聊规则 ====================
    private var privateEnabled by prefOption("kw_reply_private_enabled", false)
    private var privateRulesJson by prefOption("kw_reply_private_rules", "[]")

    // ==================== 群聊规则（已停用） ====================
    // 群聊自动回复已关闭（仅好友可用）：群聊规则数据保留在本地，但 onInsert 不再读取、
    // 设置页不再展示。群聊多发言人、@、关键词误触发的风险更高，最低风险实现不做群聊。
    @Suppress("unused")
    private var groupEnabled by prefOption("kw_reply_group_enabled", false)
    @Suppress("unused")
    private var groupRulesJson by prefOption("kw_reply_group_rules", "[]")

    // ==================== 全局设置 ====================
    private var cooldownSeconds by prefOption("kw_reply_cooldown", 10)
    private var ignoreSelf by prefOption("kw_reply_ignore_self", true)
    private var replyDelaySeconds by prefOption("kw_reply_delay_seconds", 10)
    private var timeframeEnable by prefOption("kw_reply_timeframe_enable", false)
    private var timeframeStart by prefOption("kw_reply_timeframe_start", 8)
    private var timeframeEnd by prefOption("kw_reply_timeframe_end", 22)
    private var excludeWxIds by prefOption("kw_reply_exclude", emptySet<String>())
    private var dailyMax by prefOption("kw_reply_daily_max", 10)

    @Serializable
    data class KeywordRule(
        val keywords: List<String> = emptyList(),
        val replyText: String = "",
        val matchMode: Int = 0 // 0 = exact match, 1 = contains
    )

    enum class MatchMode(val value: Int, val description: String) {
        EXACT(0, "精确匹配"),
        CONTAINS(1, "消息包含关键词")
    }

    // 冷却记录：talker -> 上次回复时间戳
    private val cooldownMap = mutableMapOf<String, Long>()

    // 防封：首次开启弹风险提示。自动回复是微信官方点名的违规行为。
    override fun onBeforeToggle(newState: Boolean, context: Context): Boolean {
        if (newState) {
            showComposeDialog(context) {
                AlertDialogContent(
                    title = { Text("风险提示") },
                    text = {
                        Text(
                            "微信《可接受使用政策》7.2 禁止使用自动化软件、未授权第三方软件" +
                                "修改或干扰微信；自动回复属于官方点名的违规行为，可能导致功能受限或封号。" +
                                "是否继续开启？"
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            applyToggle(true)
                            onDismiss()
                        }) { Text("确定开启") }
                    },
                    dismissButton = { TextButton(onDismiss) { Text("取消") } }
                )
            }
            return false
        }

        return true
    }

    private fun getPrivateRules(): List<KeywordRule> {
        return runCatching {
            json.decodeFromString<List<KeywordRule>>(privateRulesJson)
        }.getOrDefault(emptyList())
    }

    override fun onEnable() {
        WeDatabaseListenerApi.addListener(this)
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        cooldownMap.clear()
    }

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        // 安全模式开着时不回（纵深防御：主门在 SwitchFeature.enable，监听器已随停用摘掉，
        // 这里再拦一次，防止监听器残留时误发）。
        if (SafeModeGate.isEnabled) return

        val msgInfo = runCatching { MessageInfo.fromContentValues(values) }.getOrNull() ?: return

        if (ignoreSelf && msgInfo.isSelfSender) return
        if (!inTimeframe()) return
        if (msgInfo.talker in excludeWxIds) return
        if (msgInfo.type?.isText != true) return

        val talker = msgInfo.talker
        val content = msgInfo.content ?: return
        // 仅好友：群聊不回；私聊也只回通讯录好友，陌生人/非好友不回。
        if (talker.isGroupChatWxId) return
        if (!isFriend(talker)) return

        if (!privateEnabled) return
        val rules = getPrivateRules()
        if (rules.isEmpty()) return
        processRules(talker, content, rules)
    }

    /** 好友集合缓存（10 分钟）：每条消息都查库太贵，缓存够用；新加的好友最多 10 分钟后生效。 */
    private var friendIdsCache: Set<String>? = null
    private var friendIdsCacheAt = 0L

    private fun isFriend(wxId: String): Boolean {
        val now = System.currentTimeMillis()
        val cached = friendIdsCache
        if (cached == null || now - friendIdsCacheAt > 10 * 60 * 1000L) {
            val fresh = runCatching {
                WeDatabaseApi.getFriends().map { it.wxId }.toSet()
            }.getOrDefault(emptySet())
            friendIdsCache = fresh
            friendIdsCacheAt = now
            return wxId in fresh
        }
        return wxId in cached
    }

    private val dailyCount = HashMap<String, Pair<String, Int>>()

    /**
     * 每会话每天上限：用户设置超过 10 按 10 算，0（旧版“不限”）也按 10 算。
     * 上限是产品侧保守值，不是微信公布的阈值。
     */
    private fun tryDailyQuota(talker: String): Boolean {
        val max = dailyMax.coerceIn(1, OutboundRateLimit.AUTOREPLY_DAILY_PER_TALKER_LIMIT)
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        synchronized(dailyCount) {
            val current = dailyCount[talker]
            val count = if (current?.first == today) current.second else 0
            if (count >= max) return false
            dailyCount[talker] = today to (count + 1)
            return true
        }
    }

    private fun inTimeframe(): Boolean {
        if (!timeframeEnable) return true
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val start = timeframeStart.coerceIn(0, 23)
        val end = timeframeEnd.coerceIn(0, 23)
        return if (start <= end) hour in start until end else (hour >= start || hour < end)
    }

    private fun processRules(talker: String, content: String, rules: List<KeywordRule>) {
        for (rule in rules) {
            val matched = rule.keywords.any { keyword ->
                if (keyword.isBlank()) return@any false
                when (rule.matchMode) {
                    MatchMode.EXACT.value -> content.trim() == keyword.trim()
                    MatchMode.CONTAINS.value -> content.contains(keyword, ignoreCase = true)
                    else -> false
                }
            }

            if (matched && rule.replyText.isNotBlank()) {
                if (!tryDailyQuota(talker)) {
                    WeLogger.d(TAG, "daily quota reached for $talker")
                    return
                }
                // 每小时全局上限 5 条：超限本次不回。
                if (!OutboundRateLimit.tryReserveAutoReplyHour()) {
                    WeLogger.d(TAG, "hourly auto-reply quota reached, skipped for $talker")
                    return
                }
                // 冷却检查
                val now = System.currentTimeMillis()
                val lastReply = cooldownMap[talker]
                if (lastReply != null && (now - lastReply) < cooldownSeconds * 1000L) {
                    WeLogger.d(TAG, "cooldown active for $talker, skipped")
                    return
                }
                cooldownMap[talker] = now
                // 清理过期冷却记录
                cooldownMap.entries.removeAll { (now - it.value) > 300_000L }

                CoroutineScope(Dispatchers.IO).launch {
                    runCatching {
                        // 回复延迟加随机抖动（默认 10 秒起，下限 5 秒），避免固定间隔。
                        delay(OutboundRateLimit.randomReplyDelayMs(replyDelaySeconds))
                        // 只在用户正看的聊天里回：不在当前聊天时不回（不会为自动回复
                        // 把聊天顶到前台，那本身就是可被看见的自动化特征）。
                        if (!UiMessageSender.isInChat(talker)) {
                            WeLogger.d(TAG, "not in current chat for $talker, auto-reply skipped")
                            return@launch
                        }
                        val sent = UiMessageSender.sendTextViaUi(
                            HostInfo.application, talker, rule.replyText
                        )
                        if (sent) {
                            OutboundRateLimit.logSend("自动回复", talker)
                            WeLogger.i(TAG, "keyword reply sent to $talker")
                        } else {
                            WeLogger.w(TAG, "keyword UI reply failed for $talker (no direct-send fallback)")
                        }
                    }.onFailure { e ->
                        WeLogger.e(TAG, "keyword reply failed", e)
                    }
                }
                return
            }
        }
    }

    // ==================== UI ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var localPrivateEnabled by remember { mutableStateOf(privateEnabled) }
            var localCooldown by remember { mutableStateOf(cooldownSeconds) }
            var localIgnoreSelf by remember { mutableStateOf(ignoreSelf) }
            var localDelay by remember { mutableStateOf(replyDelaySeconds) }
            var localTimeframe by remember { mutableStateOf(timeframeEnable) }
            var localStart by remember { mutableStateOf(timeframeStart) }
            var localEnd by remember { mutableStateOf(timeframeEnd) }
            var localDailyMax by remember { mutableStateOf(dailyMax.toString()) }
            var localExclude by remember { mutableStateOf(excludeWxIds) }
            var contactList by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                contactList = withContext(Dispatchers.IO) {
                    runCatching {
                        val friends: List<IWeContact> = WeDatabaseApi.getContacts()
                        val groups: List<IWeContact> = WeDatabaseApi.getGroups()
                        friends + groups
                    }.getOrDefault(emptyList())
                }
            }

            val privateRules = remember { mutableStateListOf<KeywordRule>().also { it.addAll(getPrivateRules()) } }

            AlertDialogContent(
                title = { Text("关键词自动回复设置") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            "高风险功能：自动回复属于微信官方点名的违规行为，使用即有封号风险。" +
                                "仅关键词触发、仅好友、仅当前聊天；每小时上限 5 条，每会话每天上限 10 条。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("全局设置", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                        OutlinedTextField(
                            value = localCooldown.toString(),
                            onValueChange = { v -> v.toIntOrNull()?.let { localCooldown = it.coerceIn(0, 3600) } },
                            label = { Text("冷却时间（秒）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localDelay.toString(),
                            onValueChange = { v -> v.toIntOrNull()?.let { localDelay = it.coerceIn(0, 600) } },
                            label = { Text("回复延迟（秒）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = localDailyMax.toString(),
                            onValueChange = { v -> localDailyMax = v.filter { it.isDigit() }.take(3) },
                            label = { Text("每日上限（每会话，最高 10）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "排除会话（不自动回复）",
                                        contacts = contactList,
                                        initialSelectedWxIds = localExclude,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            localExclude = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("排除会话") },
                            supportingContent = {
                                Text(if (localExclude.isEmpty()) "无" else "${localExclude.size} 个")
                            }
                        )

                        ListItem(
                            modifier = Modifier.clickable { localTimeframe = !localTimeframe },
                            trailingContent = {
                                Switch(checked = localTimeframe, onCheckedChange = null)
                            },
                            headlineContent = { Text("只在指定时段回复") }
                        )

                        if (localTimeframe) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = localStart.toString(),
                                    onValueChange = { v -> v.toIntOrNull()?.let { localStart = it.coerceIn(0, 23) } },
                                    label = { Text("开始（时）") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = localEnd.toString(),
                                    onValueChange = { v -> v.toIntOrNull()?.let { localEnd = it.coerceIn(0, 23) } },
                                    label = { Text("结束（时）") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        ListItem(
                            modifier = Modifier.clickable { localIgnoreSelf = !localIgnoreSelf },
                            trailingContent = {
                                Switch(checked = localIgnoreSelf, onCheckedChange = null)
                            },
                            headlineContent = { Text("忽略自己发送的消息") },
                            supportingContent = { Text("开启后不会回复自己发出的消息") }
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        // 私聊规则
                        Text("私聊规则", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                        ListItem(
                            modifier = Modifier.clickable { localPrivateEnabled = !localPrivateEnabled },
                            trailingContent = {
                                Switch(checked = localPrivateEnabled, onCheckedChange = null)
                            },
                            headlineContent = { Text("启用私聊自动回复") }
                        )

                        if (localPrivateEnabled) {
                            RulesEditor(
                                rules = privateRules,
                                onRulesChanged = { privateRules.clear(); privateRules.addAll(it) }
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        // 群聊自动回复已关闭（仅好友可用）：旧群聊规则数据保留在本地，但不再生效。
                        Text("群聊规则", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "群聊自动回复已关闭，仅好友可用。群聊多发言人、@、关键词误触发的风险更高，" +
                                "最低风险实现不做群聊回复。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("取消") }
                },
                confirmButton = {
                    Button(onClick = {
                        privateEnabled = localPrivateEnabled
                        cooldownSeconds = localCooldown
                        ignoreSelf = localIgnoreSelf
                        replyDelaySeconds = localDelay
                        timeframeEnable = localTimeframe
                        timeframeStart = localStart
                        timeframeEnd = localEnd
                        dailyMax = localDailyMax.toIntOrNull()?.coerceIn(1, 10) ?: 10
                        excludeWxIds = localExclude
                        privateRulesJson = json.encodeToString(privateRules.toList())
                        showToast("设置已保存")
                        onDismiss()
                    }) { Text("保存") }
                }
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun RulesEditor(
        rules: MutableList<KeywordRule>,
        onRulesChanged: (List<KeywordRule>) -> Unit
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            rules.forEachIndexed { index, rule ->
                var localKeywords by remember(rule) { mutableStateOf(rule.keywords.joinToString("\n")) }
                var localReplyText by remember(rule) { mutableStateOf(rule.replyText) }
                var localMatchMode by remember(rule) { mutableStateOf(rule.matchMode) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("规则 ${index + 1}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = {
                            rules.removeAt(index)
                            onRulesChanged(rules.toList())
                        }) {
                            Icon(
                                imageVector = MaterialSymbols.Outlined.Delete,
                                contentDescription = "删除规则"
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MatchMode.values().forEach { mode ->
                            FilterChip(
                                selected = localMatchMode == mode.value,
                                onClick = {
                                    localMatchMode = mode.value
                                    rules[index] = rule.copy(matchMode = localMatchMode)
                                    onRulesChanged(rules.toList())
                                },
                                label = { Text(mode.description) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = localKeywords,
                        onValueChange = { v ->
                            localKeywords = v
                            rules[index] = rule.copy(
                                keywords = v.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            )
                            onRulesChanged(rules.toList())
                        },
                        label = { Text("关键词（每行一个）") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = localReplyText,
                        onValueChange = { v ->
                            localReplyText = v
                            rules[index] = rule.copy(replyText = v)
                            onRulesChanged(rules.toList())
                        },
                        label = { Text("回复文本（支持多行）") },
                        minLines = 2,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                }
            }

            Button(
                onClick = {
                    rules.add(KeywordRule())
                    onRulesChanged(rules.toList())
                },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) {
                Text("添加规则")
            }
        }
    }
}