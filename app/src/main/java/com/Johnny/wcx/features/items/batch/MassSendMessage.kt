package com.Johnny.wcx.features.items.batch

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.android.showToastSuspend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

@Feature(
    name = "群发消息",
    categories = ["批量操作"],
    description = "编写一条文本或卡片消息, 选择多个好友或群聊后批量发送, 发送间隔带随机抖动, 每日有发送上限"
)
object MassSendMessage : ClickableFeature() {

    private const val TAG = "MassSendMessage"

    override val noSwitchWidget = true

    /** 发送间隔基础值；实际间隔 = 基础值 × 0.7–1.5 随机抖动，不用固定间隔。 */
    private const val SEND_INTERVAL_MS = 800L

    /**
     * 产品侧保守上限：每天最多群发 50 人次。不是微信公布的阈值（微信从未公布过
     * 具体数字），只是把单日批量发送量收敛在较低水平；超限后当天不再发送。
     */
    private const val DAILY_LIMIT = 50
    private const val PREF_DAY_KEY = "mass_send_day_key"
    private const val PREF_DAY_COUNT = "mass_send_count_day"

    /** 本功能没有设置页开关，首次使用时弹风险提示（以 WePrefs 记一次确认）。 */
    private const val PREF_RISK_ACK = "mass_send_risk_acknowledged"

    private enum class SendMode(val displayName: String, val hint: String, val label: String) {
        TEXT("文本消息", "编写要群发的文本消息, 点击「选择对象」挑选发送目标", "消息内容"),
        CARD("卡片消息 (XML)", "粘贴卡片消息的 appmsg XML, 点击「选择对象」挑选发送目标", "卡片 XML")
    }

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
        val contacts = WeDatabaseApi.getFriends() + WeDatabaseApi.getGroups()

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
        var mode by remember { mutableStateOf(SendMode.TEXT) }

        AlertDialogContent(
            title = { Text("群发消息") },
            text = {
                DefaultColumn {
                    SendMode.entries.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { mode = option }
                        ) {
                            RadioButton(
                                selected = mode == option,
                                onClick = { mode = option }
                            )
                            Text(option.displayName)
                        }
                    }
                    Text(mode.hint)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(mode.label) },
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
                    pickRecipientsAndSend(context, contacts, mode, text)
                }) { Text("选择对象") }
            }
        )
    }

    private fun pickRecipientsAndSend(
        context: Context,
        contacts: List<IWeContact>,
        mode: SendMode,
        text: String
    ) {
        showComposeDialog(context) {
            ContactsSelector(
                title = "选择群发对象",
                contacts = contacts,
                initialSelectedWxIds = emptySet(),
                onDismiss = onDismiss,
                onConfirm = { selectedWxIds ->
                    if (selectedWxIds.isEmpty()) {
                        showToast("请选择至少一个对象")
                        return@ContactsSelector
                    }

                    onDismiss()
                    sendToAll(selectedWxIds, mode, text)
                }
            )
        }
    }

    private fun sendToAll(wxIds: Set<String>, mode: SendMode, text: String) {
        CoroutineScope(Dispatchers.IO).launch {
            val today = LocalDate.now().toString()
            val sentToday = if (WePrefs.getStringOrDef(PREF_DAY_KEY, "") == today) {
                WePrefs.getIntOrDef(PREF_DAY_COUNT, 0)
            } else {
                0
            }
            val remaining = (DAILY_LIMIT - sentToday).coerceAtLeast(0)
            if (remaining <= 0) {
                showToastSuspend("今日群发已达上限（每天 $DAILY_LIMIT 人次），请明天再发")
                return@launch
            }
            val targets = wxIds.take(remaining)

            showToastSuspend(
                if (targets.size < wxIds.size) {
                    "正在群发到 ${targets.size} 个对象（今日剩余额度 ${targets.size} 人次）..."
                } else {
                    "正在群发到 ${targets.size} 个对象..."
                }
            )

            var success = 0
            targets.forEachIndexed { index, wxId ->
                val sent = runCatching {
                    when (mode) {
                        SendMode.TEXT -> WeMessageApi.sendText(wxId, text)
                        SendMode.CARD -> WeMessageApi.sendXmlAppMsg(wxId, text)
                    }
                }.getOrElse {
                    WeLogger.e(TAG, "failed to send message to $wxId", it)
                    false
                }
                if (sent) {
                    success++
                    WePrefs.putString(PREF_DAY_KEY, today)
                    WePrefs.putInt(PREF_DAY_COUNT, sentToday + success)
                }
                if (index < targets.size - 1) delay(jitteredIntervalMs().milliseconds)
            }

            showToastSuspend(
                if (success == targets.size) "已群发到 ${targets.size} 个对象"
                else "已群发到 $success/${targets.size} 个对象"
            )
        }
    }

    /** 发送间隔抖动：基础值 × 0.7–1.5 随机，避免固定间隔的机器特征。 */
    private fun jitteredIntervalMs(): Long =
        (SEND_INTERVAL_MS * (0.7 + Random.nextDouble() * 0.8)).toLong()
}
