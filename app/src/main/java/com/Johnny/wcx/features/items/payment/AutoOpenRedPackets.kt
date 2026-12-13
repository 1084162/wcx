package com.Johnny.wcx.features.items.payment

import com.Johnny.wcx.utils.strings.isGroupChatWxId
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Johnny.wcx.utils.HostInfo
import h.Hchat.hooks.items.payment.core.AutoRedPacketFeature
import h.Hchat.hooks.items.payment.core.RedPacketSettings
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.SettingsUI
import com.Johnny.wcx.activity.RedPacketStatsActivity
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.net.toUri
import dev.ujhhgtg.reflekt.utils.createInstance
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.core.models.MessageType
import com.Johnny.wcx.features.api.net.WeNetSceneApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.items.payment.stats.RedPacketStatsManager
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.random.Random

@SuppressLint("DiscouragedApi")
@Feature(name = "自动抢红包", categories = ["红包与支付"], description = "监听消息并自动拆开红包（默认关闭；至少延迟 1 秒、每天最多 30 个/每小时 6 个、激活后 7 天养号期；自动抢红包有封号风险，后果自负）")
object AutoOpenRedPackets : ClickableFeature(), IResolveDex {
    // 防封 v7：默认关。抢红包是默认开的功能里风险最高的（高频自动抢先触功能
    // 限制，再犯封号）；v6/v5 买家闪退后用户已同意把抢红包改成默认关。用户想抢
    // 自己在设置里开（开时有警告弹窗）。引擎总闸与本开关同步，见 onEnable。
    override val defaultEnabled: Boolean = false

    // 碰网络（抢红包发请求；v7 起默认关，安全模式下关闭）：安全模式下关闭。
    override val isNetworkTouching: Boolean = true
    private const val TAG = "AutoOpenRedPackets"

    private val classReceiveLuckyMoney by dexClass {
        matcher {
            methods {
                add {
                    name = "<init>"
                    usingEqStrings("MicroMsg.NetSceneReceiveLuckyMoney")
                }
            }
        }
    }
    private val classOpenLuckyMoney by dexClass {
        matcher {
            methods {
                add {
                    name = "<init>"
                    usingEqStrings("MicroMsg.NetSceneOpenLuckyMoney")
                }
            }
        }
    }
    private val methodReceiveOnGYNetEnd by dexMethod {
        matcher {
            declaredClass(classReceiveLuckyMoney.clazz)
            name = "onGYNetEnd"
            paramCount = 3
        }
    }
    private val methodOpenOnGYNetEnd by dexMethod {
        matcher {
            declaredClass(classOpenLuckyMoney.clazz)
            name = "onGYNetEnd"
            paramCount = 3
        }
    }

    private val currentRedPacketMap = ConcurrentHashMap<String, RedPacketInfo>()

    private var packetNotif by WePrefs.prefOption("red_packet_notification", false)
    private var packetSelf by WePrefs.prefOption("red_packet_self", false)
    private var packetUseWhitelist by WePrefs.prefOption("red_packet_use_whitelist", false)
    private var packetWhitelist by WePrefs.prefOption("red_packet_whitelist", emptySet())
    private var packetBlacklist by WePrefs.prefOption("red_packet_blacklist", emptySet())
    private var packetDelayCustom by WePrefs.prefOption("red_packet_delay_custom", "0")
    private var packetDelayRandomRange by WePrefs.prefOption("red_packet_delay_random_range", "300")
    private var packetAutoReply by WePrefs.prefOption("red_packet_auto_reply", "")

    // ── 新增：私聊/群聊分离延迟配置 ─────────────────────────────────────────────────
    // 防封 v7：延迟默认 1000–3500ms。此前私聊 200–500ms、群聊 300–800ms，
    // 亚秒级反应不像真人。注意：这四个值目前没有调用方（实际抢红包走 Hchat
    // 引擎），改默认值是为与引擎保持一致，避免将来接上时沿用旧的快延迟。
    private var packetDelayMinPrivate by WePrefs.prefOption("red_packet_delay_min_private", "1000")
    private var packetDelayMaxPrivate by WePrefs.prefOption("red_packet_delay_max_private", "3500")
    private var packetDelayMinGroup by WePrefs.prefOption("red_packet_delay_min_group", "1000")
    private var packetDelayMaxGroup by WePrefs.prefOption("red_packet_delay_max_group", "3500")

    // ── 极速模式 ──────────────────────────────────────────────────────────────────
    private var packetSpeedMode by WePrefs.prefOption("red_packet_speed_mode", false)

    // ── 去重与重试 ────────────────────────────────────────────────────────────────
    private val processedSendIds = ConcurrentHashMap.newKeySet<String>()
    private val retryCountMap = ConcurrentHashMap<String, Int>()
    private const val MAX_RETRIES = 3
    private const val MIN_DELAY_MS = 100L // 内置最小延迟保护

    private data class RedPacketInfo(
        val sendId: String,
        val nativeUrl: String,
        val talker: String,
        val msgType: Int,
        val channelId: Int,
        val headImg: String = "",
        val nickName: String = "",
        /** 这个红包是不是自己发的：自己发的红包即使被抢（「抢自己的红包」开启）也不自动回复、不计入统计。 */
        val isSelfSender: Boolean = false,
    )

    override fun onEnable() {
        // 抢红包执行统一交给模板引擎（h.Hchat 的 RedPacketHooker）：它支持多模板、
        // 按群绑定、关键词、避让时段、通知/祝福/自动回复等完整能力，配置页就是他那一套。
        // 这里不再注册旧的消息监听与网络回调，避免两套引擎同时抢同一个红包（重复请求、统计双记）。
        // 本开关作为引擎总闸：开启时同步打开模板页里的「自动抢红包」。
        runCatching {
            HchatStorage.preferences(HostInfo.application, RedPacketSettings.PREFS_NAME)
                .edit()
                .putBoolean(RedPacketSettings.KEY_ENABLE, true)
                .apply()
        }.onFailure { WeLogger.e(TAG, "sync redpacket engine switch failed", it) }
    }

    override fun onDisable() {
        currentRedPacketMap.clear()
        processedSendIds.clear()
        retryCountMap.clear()
        runCatching {
            HchatStorage.preferences(HostInfo.application, RedPacketSettings.PREFS_NAME)
                .edit()
                .putBoolean(RedPacketSettings.KEY_ENABLE, false)
                .apply()
        }.onFailure { WeLogger.e(TAG, "sync redpacket engine switch failed", it) }
    }

    override fun onClick(context: ComponentActivity) {
        // 打开模板引擎的完整设置页（多模板/按群绑定/关键词/通知/回复等）。
        val opened = runCatching {
            SettingsUI.showFeature(context, AutoRedPacketFeature.ID)
        }.getOrDefault(false)
        if (!opened) {
            // 引擎设置页依赖模板引擎完成加载；刚启动时可能还没就绪，给出明确提示而不是「点了没反应」。
            showToast("自动抢红包设置页还没准备好，请稍后重试（或重启微信）")
        }
    }

    override fun onBeforeToggle(newState: Boolean, context: Context): Boolean {
        if (newState) {
            showComposeDialog(context) {
                AlertDialogContent(
                    title = { Text(text = "警告") },
                    text = { Text(text = "此功能可能导致账号异常, 确定要启用吗?") },
                    confirmButton = {
                        Button(onClick = {
                            applyToggle(true)
                            onDismiss()
                        }) { Text("确定") }
                    },
                    dismissButton = { TextButton(onDismiss) { Text("取消") } }
                )
            }
            return false
        }

        return true
    }
}