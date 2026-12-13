package com.Johnny.wcx.features.items.batch

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeConversationApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.api.ui.UiMessageSender
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.OutboundRateLimit
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.android.showToastSuspend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 群发消息（高风险功能，默认关闭）。
 *
 * 最低风险实现（用户定稿）：
 * - 只对已有聊天逐条发：收件人必须是本地已有会话的联系人/群，新好友、陌生人
 *   （没有会话记录）一律排除；
 * - 禁止相同内容连发：内容里必须含 {昵称}（按收件人替换，每条都不同）才能
 *   发给多人；不含变量时一次只允许发给一个人；
 * - 只发文本：卡片 XML 走不了输入栏模拟，已移除；
 * - 每次群发都要用户在界面上确认（选收件人 + 发送前二次确认），不支持一键全发；
 * - 全部走 UI 模拟发送（打开聊天 → 输入栏填文本 → 点「发送」），不直接调发送接口；
 *   发不出去就停下报错，绝不回退到直接发接口；
 * - 限速与上限（产品侧保守值，不是微信公布的阈值）：每条之间随机 30–90 秒，
 *   与定时发送共用每日上限 20 人次；超限自动停并提示；
 * - 本地记行为日志（时间、对象、条数），仅供用户核对，不上传。
 *
 * 使用即有封号风险：群发属于微信官方点名的违规行为，可能导致功能受限或封号。
 */
@Feature(
    name = "群发消息",
    categories = ["批量操作"],
    description = "高风险：仅对已有聊天逐条发文本，须含 {昵称} 变量才能发多人；UI 模拟发送，30–90 秒随机间隔，每日上限 20 人次。使用即有封号风险"
)
object MassSendMessage : ClickableFeature() {

    private const val TAG = "MassSendMessage"

    override val noSwitchWidget = true

    /** 碰网络：安全模式开启时强制关闭，不可绕过。 */
    override val isNetworkTouching: Boolean = true

    /** 本功能没有设置页开关，首次使用时弹风险提示（以 WePrefs 记一次确认）。 */
    private const val PREF_RISK_ACK = "mass_send_risk_acknowledged"

    /** 内容模板变量：按收件人显示名替换，让每条内容都不同。 */
    private const val VAR_NICKNAME = "{昵称}"

    override fun onClick(context: ComponentActivity) {
        if (!WePrefs.getBoolOrDef(PREF_RISK_ACK, false)) {
            showComposeDialog(context) {
                AlertDialogContent(
                    title = { Text("风险提示") },
                    text = {
                        Text(
                            "微信《可接受使用政策》7.2 禁止使用自动化软件、未授权第三方软件" +
                                "修改或干扰微信；群发属于官方点名的违规行为，可能导致功能受限或封号。" +
                                "继续使用即表示你已知晓该风险。"
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            WePrefs.putBool(PREF_RISK_ACK, true)
                            onDismiss()
                            openSendDialog(context)
                        }) { Text("已知晓，继续") }
                    },
                    dismissButton = { TextButton(onDismiss) { Text("取消") } }
                )
            }
            return
        }
        openSendDialog(context)
    }

    private fun openSendDialog(context: ComponentActivity) {
        // 只留已有会话的收件人：新好友、陌生人（没有会话记录）不出现在这里。
        val contacts = (WeDatabaseApi.getFriends() + WeDatabaseApi.getGroups())
            .filter { contact ->
                runCatching {
                    WeConversationApi.getConversationByTalker(contact.wxId) != null
                }.getOrDefault(false)
            }

        showComposeDialog(context) {
            MassSendMessageDialog(
                context = context,
                contacts = contacts,
                onDismiss = onDismiss
            )
        }
    }

    @Composable
    private fun MassSendMessageDialog(
        context: Context,
        contacts: List<IWeContact>,
        onDismiss: () -> Unit
    ) {
        var text by remember { mutableStateOf("") }

        AlertDialogContent(
            title = { Text("群发消息") },
            text = {
                DefaultColumn {
                    Text(
                        "高风险功能：群发属于微信官方点名的违规行为，使用即有封号风险。" +
                            "仅对已有聊天的收件人逐条发送，每条之间随机间隔 30–90 秒，" +
                            "与定时发送共用每日上限 ${OutboundRateLimit.DAILY_LIMIT} 人次。"
                    )
                    Text(
                        "内容里写 $VAR_NICKNAME 会按收件人替换（如“${VAR_NICKNAME}你好”）；" +
                            "不含变量时一次只能发给一个人，相同内容不连发。"
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("消息内容（仅文本）") },
                        singleLine = false,
                        minLines = 3,
                        maxLines = 8
                    )
                }
            },
            dismissButton = { TextButton(onDismiss) { Text("取消") } },
            confirmButton = {
                Button(onClick = {
                    if (text.isBlank()) {
                        showToast("请输入消息内容")
                        return@Button
                    }

                    onDismiss()
                    pickRecipientsAndSend(context, contacts, text)
                }) { Text("选择对象") }
            }
        )
    }

    private fun pickRecipientsAndSend(
        context: Context,
        contacts: List<IWeContact>,
        text: String
    ) {
        showComposeDialog(context) {
            ContactsSelector(
                title = "选择群发对象（仅已有聊天）",
                contacts = contacts,
                initialSelectedWxIds = emptySet(),
                onDismiss = onDismiss,
                onConfirm = { selectedWxIds ->
                    if (selectedWxIds.isEmpty()) {
                        showToast("请选择至少一个对象")
                        return@ContactsSelector
                    }

                    onDismiss()
                    confirmAndSend(context, contacts, selectedWxIds, text)
                }
            )
        }
    }

    /** 发送前二次确认：让用户再看一遍收件人数与内容，确认后才开始逐条发。 */
    private fun confirmAndSend(
        context: Context,
        contacts: List<IWeContact>,
        selectedWxIds: Set<String>,
        text: String
    ) {
        val personalized = text.contains(VAR_NICKNAME)
        if (!personalized && selectedWxIds.size > 1) {
            showComposeDialog(context) {
                AlertDialogContent(
                    title = { Text("相同内容不能连发") },
                    text = {
                        Text(
                            "你选了 ${selectedWxIds.size} 个对象，但内容里没有 $VAR_NICKNAME，" +
                                "相同内容连发会被判定为群发轰炸。请在内容里加入 $VAR_NICKNAME " +
                                "（每条按收件人替换），或一次只发给一个人。"
                        )
                    },
                    dismissButton = { TextButton(onDismiss) { Text("知道了") } }
                )
            }
            return
        }

        val names = contacts.filter { it.wxId in selectedWxIds }
            .joinToString("、") { it.displayName }
        showComposeDialog(context) {
            AlertDialogContent(
                title = { Text("确认群发") },
                text = {
                    Text(
                        "将逐条发送给 ${selectedWxIds.size} 个对象（$names），" +
                            "每条之间随机间隔 30–90 秒，今日剩余额度 " +
                            "${OutboundRateLimit.remainingToday()} 人次。发送过程会逐个打开聊天，" +
                            "请勿中途切换到其它应用。"
                    )
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    Button(onClick = {
                        onDismiss()
                        sendToAll(contacts, selectedWxIds, text)
                    }) { Text("确认发送") }
                }
            )
        }
    }

    private fun sendToAll(
        contacts: List<IWeContact>,
        wxIds: Set<String>,
        text: String
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val granted = OutboundRateLimit.tryReserveDaily(wxIds.size)
            if (granted <= 0) {
                showToastSuspend("今日群发已达上限（每天 ${OutboundRateLimit.DAILY_LIMIT} 人次），请明天再发")
                return@launch
            }
            val targets = wxIds.take(granted)
            val nameById = contacts.associate { it.wxId to it.displayName }

            showToastSuspend(
                if (targets.size < wxIds.size) {
                    "正在群发到 ${targets.size} 个对象（今日剩余额度 ${targets.size} 人次）..."
                } else {
                    "正在群发到 ${targets.size} 个对象..."
                }
            )

            val appContext = HostInfo.application
            var success = 0
            var failed = 0
            targets.forEachIndexed { index, wxId ->
                val personalizedText = text.replace(
                    VAR_NICKNAME,
                    nameById[wxId].orEmpty()
                )
                val sent = runCatching {
                    UiMessageSender.sendTextViaUi(appContext, wxId, personalizedText)
                }.getOrElse {
                    WeLogger.e(TAG, "failed to send message to $wxId", it)
                    false
                }
                if (sent) {
                    success++
                    OutboundRateLimit.logSend("群发", wxId)
                } else {
                    failed++
                    WeLogger.w(TAG, "UI send failed for $wxId, stopped (no direct-send fallback)")
                    showToastSuspend("发给 ${nameById[wxId] ?: wxId} 失败（UI 发送未完成），已停止群发")
                    return@launch
                }
                if (index < targets.size - 1) {
                    delay(OutboundRateLimit.randomMassIntervalMs())
                }
            }

            showToastSuspend(
                if (failed == 0) "已群发到 $success 个对象"
                else "已群发到 $success/${targets.size} 个对象"
            )
        }
    }
}
