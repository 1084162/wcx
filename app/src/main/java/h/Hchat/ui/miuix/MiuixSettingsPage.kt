package h.Hchat.ui.miuix

import android.content.Context

/**
 * 买家专属版（daimeng-buyer3）：Hchat 的 Miuix 设置浮层已整体删除，
 * 只留这个空壳保持调用方编译通过。三个功能的开关在呆萌定制设置列表里
 * （自动抢红包 / 自动接收转账 / 防撤回），红包引擎默认开，
 * 不再需要 Hchat 设置页。
 */
object MiuixSettingsPage {

    @JvmStatic
    fun show(context: Context) {
        // 专属版无此页面
    }

    @JvmStatic
    fun closeIfOpen(context: Context): Boolean = false

    @JvmStatic
    fun showScriptPlugin(context: Context) {
        // 专属版无脚本插件
    }

    @JvmStatic
    fun showFeature(context: Context, featureId: String): Boolean = false
}
