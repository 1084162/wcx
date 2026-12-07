package com.Johnny.wcx.activity.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.Johnny.wcx.license.LicenseManager
import com.Johnny.wcx.license.LiquidGlassCard
import com.Johnny.wcx.license.LiquidGlassGate
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 呆萌定制卡密激活页。
 *
 * 全页液态玻璃：根容器挂 layerBackdrop（粉色渐变 + 装饰圆做折射底衬），
 * 状态卡与激活卡都是 LiquidGlassCard（drawBackdrop + vibrancy + blur + lens）。
 * Android 13+ 是 GPU 真折射，低版本自动退化为磨砂（库内判断，见 LiquidGlassUi）。
 *
 * 注意：本页不用 PageScaffold——它自带不透明底色，玻璃折射不到后面的内容。
 */
@Composable
fun LicenseActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val backdrop = rememberLayerBackdrop()

    var status by remember { mutableStateOf(LicenseManager.status(context)) }
    var lease by remember { mutableStateOf(LicenseManager.currentLease(context)) }
    var glassOn by remember { mutableStateOf(LiquidGlassGate.isActive(context)) }
    var cardInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        status = LicenseManager.status(context)
        lease = LicenseManager.currentLease(context)
        glassOn = LiquidGlassGate.isActive(context)
    }

    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }
    fun formatSec(sec: Long): String =
        if (sec <= 0) "—" else dateFormat.format(Date(sec * 1000))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .layerBackdrop(backdrop),
    ) {
        // 折射底衬：粉色渐变 + 两颗半透明装饰圆，玻璃卡片采样它们做折射。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFFFFD6E8), Color(0xFFFFF1F6), Color(0xFFE3F2FF)),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .offset(x = 220.dp, y = (-40).dp)
                .size(220.dp)
                .background(Color(0xFFFF9EC7).copy(alpha = 0.55f), CircleShape),
        )
        Box(
            modifier = Modifier
                .offset(x = (-70).dp, y = 420.dp)
                .size(260.dp)
                .background(Color(0xFF9ED8FF).copy(alpha = 0.45f), CircleShape),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(text = "返回", color = Color(0xFFE75480), fontSize = 15.sp)
                }
                Text(
                    text = "卡密激活",
                    color = Color(0xFF333333),
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                item {
                    LiquidGlassCard(
                        backdrop = backdrop,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "当前状态",
                                fontSize = 13.sp,
                                color = Color(0xFF888888),
                            )
                            Spacer(Modifier.height(8.dp))
                            StatusRow("状态", status.label)
                            StatusRow("产品", lease?.let { productLabel(it.product) } ?: "—")
                            StatusRow("卡密到期", lease?.let { formatSec(it.cardExpiresAtSec) } ?: "—")
                            StatusRow("租约到期", lease?.let { formatSec(it.leaseExpiresAtSec) } ?: "—")
                            StatusRow(
                                "液态玻璃",
                                if (glassOn) "已开启" else "未开启（需激活且使用默认主题）",
                            )
                            LicenseManager.storedCardKey(context)?.let { key ->
                                StatusRow("已绑卡密", maskCardKey(key))
                            }
                        }
                    }
                }

                item {
                    Spacer(Modifier.height(14.dp))
                    LiquidGlassCard(
                        backdrop = backdrop,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "输入卡密激活",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF333333),
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = cardInput,
                                onValueChange = { cardInput = it.trim() },
                                label = { Text("卡密，例如 WX-XXXX-XXXX") },
                                singleLine = true,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    if (cardInput.isBlank()) {
                                        message = "请先输入卡密"
                                        return@Button
                                    }
                                    busy = true
                                    message = "正在激活…"
                                    LicenseManager.activate(context, cardInput) { result ->
                                        busy = false
                                        when (result) {
                                            is LicenseManager.ActivateResult.Success -> {
                                                message = "激活成功，有效期至 ${formatSec(result.lease.cardExpiresAtSec)}，重启微信后生效"
                                                cardInput = ""
                                                refresh()
                                            }
                                            is LicenseManager.ActivateResult.Failure -> {
                                                message = "激活失败：${result.message}"
                                            }
                                        }
                                    }
                                },
                                enabled = !busy && cardInput.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (busy) "激活中…" else "激活")
                            }
                            message?.let {
                                Spacer(Modifier.height(8.dp))
                                Text(text = it, fontSize = 13.sp, color = Color(0xFF555555))
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "激活后需重启微信，功能与液态玻璃才会生效；到期后功能暂停、玻璃关闭；断网时按租约到期后 7 天宽限期放行。",
                                fontSize = 12.sp,
                                color = Color(0xFF888888),
                            )
                        }
                    }
                }

                item {
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                busy = true
                                message = "正在校验…"
                                LicenseManager.validateOnline(context) { result ->
                                    busy = false
                                    when (result) {
                                        is LicenseManager.ActivateResult.Success -> {
                                            message = "校验成功，租约已刷新"
                                            refresh()
                                        }
                                        is LicenseManager.ActivateResult.Failure -> {
                                            message = result.message
                                            refresh()
                                        }
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("重新校验")
                        }
                        Spacer(Modifier.width(10.dp))
                        TextButton(
                            onClick = {
                                LicenseManager.clear(context)
                                cardInput = ""
                                message = "已清除本地卡密，重启微信后功能停用"
                                refresh()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("清除卡密")
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 14.sp, color = Color(0xFF888888), modifier = Modifier.width(76.dp))
        Text(text = value, fontSize = 14.sp, color = Color(0xFF333333), fontWeight = FontWeight.Medium)
    }
}

private fun productLabel(product: String): String = when (product) {
    "monthly" -> "月卡"
    "quarterly" -> "季卡"
    "yearly" -> "年卡"
    "lifetime" -> "永久卡"
    else -> product
}

private fun maskCardKey(key: String): String {
    if (key.length <= 8) return key
    return key.take(4) + "****" + key.takeLast(4)
}
