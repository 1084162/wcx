package com.Johnny.wcx.license

import android.content.Context
import com.Johnny.wcx.features.items.beautify.Themes

/**
 * 液态玻璃总开关：同时受两个条件控制，缺一不可——
 *   1. 已激活（含 7 天断网宽限期）；
 *   2. 当前主题为默认主题（「无」主题）。
 *
 * 买家在主题商城里应用了某个主题后，玻璃效果让位给主题；切回默认主题，
 * 下次启动微信时玻璃自动回来。主题切换本身要重启微信生效，所以这里
 * 每次启动时现读一次就够了，不用监听主题切换事件。
 *
 * 未激活 / 过期降级时不应用玻璃；激活是默认开启的，没有额外开关。
 */
object LiquidGlassGate {

    /** 模块自身界面 + 微信原生界面共用这一个判断。 */
    @JvmStatic
    fun isActive(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            LicenseManager.isLicensed(context) && Themes.isDefaultTheme()
        }.getOrDefault(false)
    }

    /** 仅判断「已激活」，不看主题（门禁用）。 */
    @JvmStatic
    fun isLicensed(context: Context?): Boolean {
        return runCatching { LicenseManager.isLicensed(context) }.getOrDefault(false)
    }
}
