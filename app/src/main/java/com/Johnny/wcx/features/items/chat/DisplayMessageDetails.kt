package com.Johnny.wcx.features.items.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Info
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.utils.ChatInfoIcon
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.android.copyToClipboard
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.formatEpoch
import com.Johnny.wcx.utils.normalizeEpochMillis

@Feature(name = "显示消息详情", categories = ["聊天"], description = "向消息长按菜单添加菜单项, 可查看消息详情")
object DisplayMessageDetails : SwitchFeature(),
    WeChatMessageContextMenuApi.IMenuItemsProvider {
    override val defaultEnabled: Boolean = true

    override fun onEnable() {
        WeChatMessageContextMenuApi.addProvider(this)
    }

    override fun onDisable() {
        WeChatMessageContextMenuApi.removeProvider(this)
    }

    override fun getMenuItems(): List<WeChatMessageContextMenuApi.MenuItem> {
        return listOf(
            WeChatMessageContextMenuApi.MenuItem(
                777005, "查看详情",
                ChatInfoIcon, MaterialSymbols.Outlined.Info, { _ -> true },
                // per-message detail dialog; has no meaning for a batch selection
                multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported
            )
            { view, _, msgInfo ->
                val displayItems = mutableListOf<Pair<String, String>>()
                // 发送时间放第一行：createTime 单位不统一（秒/毫秒都见过），先归一化再格式化。
                displayItems += "发送时间" to runCatching {
                    formatEpoch(normalizeEpochMillis(msgInfo.createTime), "yyyy/MM/dd HH:mm:ss")
                }.getOrElse { msgInfo.createTime.toString() }
                displayItems += "消息类型" to
                    "${msgInfo.type?.displayName ?: "未知"} (${msgInfo.typeCode})"
                displayItems += "ID" to msgInfo.id.toString()
                displayItems += "服务器 ID" to msgInfo.serverId.toString()
                displayItems += "对方/群聊 ID" to msgInfo.talker
                displayItems += "发送者 ID" to msgInfo.sender
                displayItems += "内容" to msgInfo.content

                showComposeDialog(view.context) {
                    AlertDialogContent(
                        title = { Text("消息详情") },
                        text = {
                            LazyColumn(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.large)
                            ) {
                                items(displayItems) { (key, value) ->
                                    ListItem(
                                        modifier = Modifier.clickable {
                                            copyToClipboard(value)
                                            showToast("已复制")
                                        },
                                        supportingContent = { Text(value) },
                                        headlineContent = { Text(key) },
                                    )
                                }
                            }
                        },
                        confirmButton = { Button(onDismiss) { Text("关闭") } }
                    )
                }
            }
        )
    }
}
