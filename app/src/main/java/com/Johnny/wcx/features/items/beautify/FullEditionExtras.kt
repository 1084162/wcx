package com.Johnny.wcx.features.items.beautify

import android.animation.ObjectAnimator
import android.app.Activity
import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.MessageType
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.toClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

/**
 * 全功能版补齐项（2026-12-14 对照同行海报）：全部本地显示/本地保存，
 * 默认关闭，用户手动开启；回调一律 fail-open，定位失败只降级不崩宿主。
 */

private val FULL_COLOR_PRESETS = listOf(
    "奶油白" to 0xFFFFF8EE.toInt(),
    "浅粉" to 0xFFFFE4EC.toInt(),
    "浅紫" to 0xFFE9E4FF.toInt(),
    "薄荷" to 0xFFDFF5EA.toInt(),
    "雾蓝" to 0xFFDCEEFF.toInt(),
    "暖灰" to 0xFFF0ECE6.toInt(),
    "深灰" to 0xFF2B2B2B.toInt(),
    "纯黑" to Color.BLACK,
)

private fun Context.fullFindActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun showColorPicker(
    context: ComponentActivity,
    title: String,
    current: Int,
    onPick: (Int) -> Unit,
) {
    showComposeDialog(context) {
        AlertDialogContent(
            title = { Text(title) },
            text = {
                DefaultColumn(scrollable = true) {
                    FULL_COLOR_PRESETS.forEach { (label, color) ->
                        ListItem(
                            modifier = androidx.compose.ui.Modifier.clickable {
                                onPick(color)
                                onDismiss()
                            },
                            headlineContent = { Text(if (color == current) "$label（当前）" else label) },
                            supportingContent = { Text("#%06X".format(color and 0xFFFFFF)) },
                        )
                    }
                }
            },
            dismissButton = { TextButton(onDismiss) { Text("取消") } },
        )
    }
}

@Feature(
    name = "聊天头像旋转",
    categories = ["界面美化"],
    description = "聊天页头像持续旋转（默认关闭，耗电）",
)
object ChatAvatarRotation : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var periodMs by prefOption("full_avatar_rotation_period_ms", 4000)
    private val animators = WeakHashMap<View, ObjectAnimator>()

    override fun onEnable() {
        runCatching {
            "com.tencent.mm.ui.chatting.view.ChattingAvatarImageView".toClass().reflekt()
                .firstConstructor().hookAfter {
                    runCatching { applyRotation(thisObject as View) }
                }
        }.onFailure { WeLogger.w("ChatAvatarRotation", "定位聊天头像失败", it) }
    }

    override fun onDisable() {
        animators.forEach { (view, animator) ->
            runCatching {
                animator.cancel()
                view.rotation = 0f
            }
        }
        animators.clear()
    }

    private fun applyRotation(view: View) {
        view.post {
            if (!isActive || animators.containsKey(view)) return@post
            val animator = ObjectAnimator.ofFloat(view, "rotation", 0f, 360f).apply {
                duration = periodMs.coerceIn(1000, 60000).toLong()
                repeatCount = ObjectAnimator.INFINITE
                interpolator = LinearInterpolator()
            }
            animators[view] = animator
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (isActive && !animator.isRunning) animator.start()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    animator.pause()
                }
            })
            animator.start()
        }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var value by remember { mutableStateOf(periodMs.toString()) }
            AlertDialogContent(
                title = { Text("聊天头像旋转") },
                text = {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it.filter(Char::isDigit).take(5) },
                        label = { Text("旋转周期（毫秒，1000-60000）") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        periodMs = (value.toIntOrNull() ?: 4000).coerceIn(1000, 60000)
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
            )
        }
    }
}

@Feature(
    name = "设置聊天背景",
    categories = ["界面美化"],
    description = "聊天页背景改为预设纯色（默认关闭；主题包背景优先时可能被覆盖）",
)
object ChatBackgroundStyle : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var color by prefOption("full_chat_background_color", 0xFFFFF8EE.toInt())

    override fun onEnable() {
        runCatching {
            "com.tencent.mm.ui.chatting.ChattingImageBGView".toClass().constructors.forEach { ctor ->
                ctor.hookAfter {
                    runCatching {
                        (thisObject as? ImageView)?.setImageDrawable(ColorDrawable(color))
                    }
                }
            }
        }.onFailure { WeLogger.w("ChatBackgroundStyle", "定位聊天背景失败", it) }
    }

    override fun onClick(context: ComponentActivity) {
        showColorPicker(context, "设置聊天背景", color) { color = it }
    }
}

@Feature(
    name = "设置朋友圈背景",
    categories = ["界面美化"],
    description = "朋友圈页叠加预设纯色氛围层（默认关闭，低透明度）",
)
object MomentsBackgroundStyle : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var color by prefOption("full_moments_background_color", 0xFFFFE4EC.toInt())
    private var callbacks: Application.ActivityLifecycleCallbacks? = null
    private const val TAG_ID = 0x46424D42

    override fun onEnable() {
        if (callbacks != null) return
        val created = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val name = activity.javaClass.name
                if (!name.contains("SnsTimeLineUI") && !name.contains("SnsUserUI")) return
                runCatching {
                    val decor = activity.window?.decorView as? ViewGroup ?: return
                    if (decor.findViewWithTag<View>(TAG_ID) != null) return
                    val overlay = View(activity).apply {
                        tag = TAG_ID
                        setBackgroundColor(color)
                        alpha = 0.16f
                        isClickable = false
                        isFocusable = false
                    }
                    decor.addView(
                        overlay,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }.onFailure { WeLogger.w("MomentsBackgroundStyle", "叠加背景失败", it) }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        runCatching { HostInfo.application.registerActivityLifecycleCallbacks(created) }
            .onSuccess { callbacks = created }
            .onFailure { WeLogger.w("MomentsBackgroundStyle", "注册生命周期失败", it) }
    }

    override fun onDisable() {
        callbacks?.let { runCatching { HostInfo.application.unregisterActivityLifecycleCallbacks(it) } }
        callbacks = null
    }

    override fun onClick(context: ComponentActivity) {
        showColorPicker(context, "设置朋友圈背景", color) { color = it }
    }
}

@Feature(
    name = "隐藏微信号",
    categories = ["界面美化"],
    description = "本地隐藏「我」页与资料页显示的微信号（默认关闭，不改变他人可见性）",
)
object HideOwnWxId : SwitchFeature() {
    override val defaultEnabled: Boolean = false

    override fun onEnable() {
        TextView::class.reflekt()
            .firstMethod { name = "setText"; parameterCount = 1 }.hookBefore {
                runCatching {
                    val text = args.getOrNull(0) as? CharSequence ?: return@hookBefore
                    val s = text.toString()
                    if (!s.startsWith("微信号") && !s.startsWith("WeChat ID")) return@hookBefore
                    val view = thisObject as? TextView ?: return@hookBefore
                    val activity = view.context.fullFindActivity() ?: return@hookBefore
                    val name = activity.javaClass.name
                    if (!name.contains("LauncherUI") && !name.contains("Profile") &&
                        !name.contains("Settings") && !name.contains("ContactInfo")
                    ) return@hookBefore
                    args[0] = if (s.startsWith("微信号")) "微信号：已隐藏" else "WeChat ID: hidden"
                }
            }
    }
}

@Feature(
    name = "自定义未读数量",
    categories = ["界面美化"],
    description = "只改首页未读角标显示数字（默认关闭，不改真实未读状态）",
)
object CustomUnreadBadge : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var count by prefOption("full_custom_unread_count", 99)

    override fun onEnable() {
        TextView::class.reflekt()
            .firstMethod { name = "setText"; parameterCount = 1 }.hookBefore {
                runCatching {
                    val text = (args.getOrNull(0) as? CharSequence)?.toString() ?: return@hookBefore
                    if (!text.matches(Regex("\\d{1,3}\\+?"))) return@hookBefore
                    val view = thisObject as? TextView ?: return@hookBefore
                    if (view.id == View.NO_ID) return@hookBefore
                    val entry = runCatching { view.resources.getResourceEntryName(view.id) }
                        .getOrNull().orEmpty().lowercase()
                    if (!entry.contains("unread") && !entry.contains("badge") &&
                        !entry.contains("red_tip") && !entry.contains("tip_count")
                    ) return@hookBefore
                    val activity = view.context.fullFindActivity() ?: return@hookBefore
                    if (!activity.javaClass.name.contains("LauncherUI")) return@hookBefore
                    args[0] = if (count > 99) "99+" else count.coerceAtLeast(0).toString()
                    view.visibility = if (count <= 0) View.GONE else View.VISIBLE
                }
            }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var value by remember { mutableStateOf(count.toString()) }
            AlertDialogContent(
                title = { Text("自定义未读数量") },
                text = {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it.filter(Char::isDigit).take(4) },
                        label = { Text("显示数量（0 为隐藏）") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        count = (value.toIntOrNull() ?: 99).coerceIn(0, 9999)
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
            )
        }
    }
}

@Feature(
    name = "表情自动保存",
    categories = ["聊天"],
    description = "收到的表情自动保存到 Download/WCX（默认关闭，每天最多 100 个）",
)
object AutoSaveStickers : SwitchFeature(), WeDatabaseListenerApi.IInsertListener {
    override val defaultEnabled: Boolean = false
    override val isNetworkTouching: Boolean = true
    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val gate = Semaphore(2)
    private var scope: CoroutineScope? = null

    override fun onEnable() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        WeDatabaseListenerApi.addListener(this)
    }

    override fun onDisable() {
        WeDatabaseListenerApi.removeListener(this)
        scope?.cancel()
        scope = null
        inFlight.clear()
    }

    override fun onInsert(table: String, values: ContentValues) {
        if (table != "message") return
        val type = values.getAsInteger("type") ?: return
        if (type != MessageType.STICKER.code && type != MessageType.SO_GOU_EMOJI.code) return
        if (values.getAsInteger("isSend") == 1) return
        val msgSvrId = values.getAsLong("msgSvrId") ?: return
        if (msgSvrId == 0L || !inFlight.add(msgSvrId)) return
        val sc = scope
        if (sc == null) {
            inFlight.remove(msgSvrId)
            return
        }
        sc.launch {
            try {
                gate.withPermit {
                    if (!claimDailyQuota()) return@withPermit
                    val path = WeMessageApi.cacheAndSaveSticker(msgSvrId)
                    if (path == null) WeLogger.w("AutoSaveStickers", "保存表情失败 msgSvrId=$msgSvrId")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                WeLogger.w("AutoSaveStickers", "自动保存表情异常", e)
            } finally {
                inFlight.remove(msgSvrId)
            }
        }
    }

    @Synchronized
    private fun claimDailyQuota(): Boolean {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val savedDay = WePrefs.getStringOrDef("full_auto_sticker_day", "")
        val used = if (savedDay == today) WePrefs.getIntOrDef("full_auto_sticker_count", 0) else 0
        if (used >= 100) return false
        WePrefs.putString("full_auto_sticker_day", today)
        WePrefs.putInt("full_auto_sticker_count", used + 1)
        return true
    }
}

@Feature(
    name = "屏蔽灰色提示",
    categories = ["聊天"],
    description = "本地隐藏聊天页系统灰条提示（默认关闭，不删消息）",
)
object HideGreyTips : SwitchFeature() {
    override val defaultEnabled: Boolean = false
    private val patterns = listOf(
        "撤回了一条消息", "加入了群聊", "邀请你加入", "你已添加了",
        "以上是打招呼", "拍了拍", "开启了朋友验证", "消息已发出，但被对方拒收",
    )

    override fun onEnable() {
        TextView::class.reflekt()
            .firstMethod { name = "setText"; parameterCount = 1 }.hookBefore {
                runCatching {
                    val text = (args.getOrNull(0) as? CharSequence)?.toString() ?: return@hookBefore
                    if (text.length > 120 || patterns.none { text.contains(it) }) return@hookBefore
                    val view = thisObject as? TextView ?: return@hookBefore
                    val activity = view.context.fullFindActivity() ?: return@hookBefore
                    if (!activity.javaClass.name.contains("ChattingUI")) return@hookBefore
                    view.post { runCatching { view.visibility = View.GONE } }
                }
            }
    }
}

@Feature(
    name = "屏蔽卡屏文本",
    categories = ["聊天"],
    description = "超长文本本地折叠显示防卡屏（默认关闭，不改原始消息）",
)
object BlockLongCardText : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var threshold by prefOption("full_long_text_threshold", 2000)

    override fun onEnable() {
        TextView::class.reflekt()
            .firstMethod { name = "setText"; parameterCount = 1 }.hookBefore {
                runCatching {
                    val text = args.getOrNull(0) as? CharSequence ?: return@hookBefore
                    val limit = threshold.coerceIn(500, 20000)
                    if (text.length <= limit) return@hookBefore
                    val view = thisObject as? TextView ?: return@hookBefore
                    val activity = view.context.fullFindActivity() ?: return@hookBefore
                    if (!activity.javaClass.name.contains("ChattingUI")) return@hookBefore
                    args[0] = text.subSequence(0, 500).toString() +
                        "\n……（超长文本已折叠，共 ${text.length} 字）"
                }
            }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var value by remember { mutableStateOf(threshold.toString()) }
            AlertDialogContent(
                title = { Text("屏蔽卡屏文本") },
                text = {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it.filter(Char::isDigit).take(5) },
                        label = { Text("超过多少字折叠（500-20000）") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        threshold = (value.toIntOrNull() ?: 2000).coerceIn(500, 20000)
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
            )
        }
    }
}

@Feature(
    name = "自定义字体颜色",
    categories = ["界面美化"],
    description = "首页与聊天页文字统一改色（默认关闭，角标数字不改）",
)
object GlobalFontColor : ClickableFeature() {
    override val defaultEnabled: Boolean = false
    private var color by prefOption("full_global_font_color", 0xFF7A4A21.toInt())

    override fun onEnable() {
        TextView::class.reflekt()
            .firstMethod { name = "setTextColor"; parameterCount = 1 }.hookBefore {
                runCatching {
                    val view = thisObject as? TextView ?: return@hookBefore
                    val text = view.text?.toString().orEmpty()
                    if (text.matches(Regex("\\d{1,3}\\+?"))) return@hookBefore
                    val activity = view.context.fullFindActivity() ?: return@hookBefore
                    val name = activity.javaClass.name
                    if (!name.contains("LauncherUI") && !name.contains("ChattingUI")) return@hookBefore
                    args[0] = color
                }
            }
    }

    override fun onClick(context: ComponentActivity) {
        showColorPicker(context, "自定义字体颜色", color) { color = it }
    }
}
