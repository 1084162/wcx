package com.Johnny.wcx.license

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.isDarkMode
import java.util.Collections
import java.util.WeakHashMap

/**
 * 微信原生界面（View 体系）的液态玻璃近似效果。
 *
 * 现实限制：微信原生界面是腾讯的代码，模块只能在已有的 hook 点上改 View，
 * 拿不到 Compose 的 drawBackdrop 那种「采样背后内容做真折射」的管线；
 * View.setRenderEffect 只能模糊 View 自身画出来的内容，模糊不了背后的列表，
 * 所以原生界面上做的是「磨砂质感」——半透明填充 + 细高光描边 + 圆角，
 * 不是 Android 13+ RuntimeShader 那种真折射。真折射只存在于模块自己的
 * Compose 界面（见 LiquidGlassUi.LiquidGlassCard）。
 *
 * 覆盖点（都走 WCX 已有的美化挂钩点，不新抠微信类）：
 * - 会话列表行：BeautifyConversationList（默认卡片预设 NO_LAYOUT 时才上玻璃，
 *   用户自选了卡片预设则预设优先）；
 * - 消息气泡：CustomMessageBubbles（用户没配自定义气泡颜色/图片时才上玻璃）；
 * - 底部 Tab 栏：TabTheme 的 LauncherUI hook 里尽力定位（类名含 TabBar、
 *   或贴着屏幕底部的栏），定位不到就什么都不做，绝不乱改别的 View；
 * - 弹窗：ApplyDialogBackgroundBlur 已有的窗口级 blur-behind，玻璃激活时
 *   半径至少 24（SDK >= 31 才有效，低版本无效果）。
 *
 * 没覆盖到的：聊天窗口背景、输入栏、朋友圈、通讯录、发现页、小程序等——
 * 这些位置没有现成的 hook 点，要逐个逆向微信 View 结构才能动，本次不做。
 */
object LiquidGlassViews {

    private const val TAG = "DaimengLiquidGlass"

    /** 防止重复给同一个 View 上玻璃的 tag key（避免 onResume 反复重设）。 */
    private const val GLASS_TAG_KEY = 0x6C617373 // "lass"

    private val glassedViews =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))

    /** 半透明磨砂填充：浅色白 55%、深色黑 45%，描边是顶部高光。 */
    fun glassDrawable(context: Context, cornerRadiusDp: Float): Drawable {
        val isDark = context.isDarkMode
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * density
            setColor(if (isDark) 0x73000000.toInt() else 0x8CFFFFFF.toInt())
            setStroke((1f * density).toInt().coerceAtLeast(1), if (isDark) 0x40FFFFFF.toInt() else 0x66FFFFFF.toInt())
        }
    }

    /** 会话列表行：14dp 圆角磨砂。 */
    fun glassRowBackground(context: Context, cornerRadiusDp: Float = 14f): Drawable =
        glassDrawable(context, cornerRadiusDp)

    /**
     * 消息气泡：自己发的带一点微信绿的半透明，收到的纯白/深灰半透明。
     * 注意这会替换掉气泡原来的 nine-patch 背景，只保留圆角 + 半透明；
     * 气泡内边距由调用方（CustomMessageBubbles）原样保留。
     */
    fun glassBubbleBackground(context: Context, isSelfSender: Boolean): Drawable {
        val isDark = context.isDarkMode
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(
                when {
                    isSelfSender && !isDark -> 0xB395EC69.toInt()
                    isSelfSender && isDark -> 0xB32E7D32.toInt()
                    !isDark -> 0xB3FFFFFF.toInt()
                    else -> 0xB33A3A3C.toInt()
                },
            )
            setStroke((1f * density).toInt().coerceAtLeast(1), 0x4DFFFFFF.toInt())
        }
    }

    /**
     * 底部 Tab 栏（尽力而为）：在 decorView 里找类名含 TabBar 的 ViewGroup，
     * 找不到就退而求其次找贴着屏幕底部的横条 ViewGroup；都找不到就返回 false。
     * 只改背景，不动布局与点击；已上过玻璃的 View 不重复处理。
     */
    fun applyBottomBarGlass(decorView: ViewGroup): Boolean {
        return runCatching {
            val candidates = ArrayList<ViewGroup>()
            collectViewGroups(decorView, candidates, 0)
            val displayMetrics = decorView.context.resources.displayMetrics
            val screenHeight = displayMetrics.heightPixels
            val target = candidates.firstOrNull { group ->
                group.javaClass.simpleName.contains("TabBar", ignoreCase = true)
            } ?: candidates.firstOrNull { group ->
                val loc = IntArray(2)
                group.getLocationInWindow(loc)
                val bottom = loc[1] + group.height
                group.height in 1..(160 * displayMetrics.density).toInt() &&
                    bottom >= screenHeight - (8 * displayMetrics.density).toInt() &&
                    group.width >= displayMetrics.widthPixels * 0.8
            } ?: return false
            if (glassedViews.contains(target)) return true
            target.background = glassDrawable(target.context, 0f)
            target.setTag(GLASS_TAG_KEY, true)
            glassedViews.add(target)
            WeLogger.i(TAG, "bottom bar glass applied to ${target.javaClass.name}")
            true
        }.onFailure { WeLogger.w(TAG, "applyBottomBarGlass failed", it) }
            .getOrDefault(false)
    }

    private fun collectViewGroups(root: ViewGroup, out: MutableList<ViewGroup>, depth: Int) {
        if (depth > 8) return
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) as? ViewGroup ?: continue
            out.add(child)
            collectViewGroups(child, out, depth + 1)
        }
    }
}
