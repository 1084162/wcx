package com.Johnny.wcx.features.core

import com.Johnny.wcx.preferences.WePrefs

/**
 * 一键安全模式的总开关（放 core 层，避免 features.core.BaseFeature 与
 * items 层功能互相引用形成循环依赖）。
 *
 * 开启时：所有碰网络的功能（[BaseFeature.isNetworkTouching]）一律不启动，
 * 已启动的由「一键安全模式」功能本身关掉；关闭时只清掉本标志，不自动
 * 恢复任何功能（用户自己再去开）。
 *
 * 判定集中在 [BaseFeature.enable] 一处：开机加载、设置页开关、代码里直接
 * enable 都走同一道门，不可绕过。
 */
object SafeModeGate {

    private const val KEY = "safe_mode_enabled"

    var isEnabled: Boolean
        get() = WePrefs.getBoolOrDef(KEY, false)
        set(value) { WePrefs.putBool(KEY, value) }
}
