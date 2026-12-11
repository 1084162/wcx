package com.Johnny.wcx.features.core

import com.Johnny.wcx.features.api.ui.WeSettingsInjector
import com.Johnny.wcx.features.items.system.AccessibilityTypeHider
import com.Johnny.wcx.features.items.system.CloneDetectionHider
import com.Johnny.wcx.features.items.system.CoolAssistHider
import com.Johnny.wcx.features.items.system.FileMd5Spoofer
import com.Johnny.wcx.features.items.system.K3FingerprintCleaner
import com.Johnny.wcx.features.items.system.MarsVpnHider
import com.Johnny.wcx.features.items.system.PayPreDataCleaner
import com.Johnny.wcx.features.items.system.WtloginSigHashHider
import com.Johnny.wcx.features.items.system.WtloginSuHider

/**
 * 语音版（daimeng-voice 分支专用）白名单。
 *
 * 本文件只存在于语音版分支；safe/full 分支没有它，合并回主线前必须先处理。
 *
 * 语音版只留两样东西：
 * - 语音转发（Hchat 的 VoiceForwardFeature，见 HchatBootstrap 的安装列表）；
 * - 下面 9 个防封开关（safe-10 的完整防封栈，全部默认关闭，不改默认值）。
 * 其余所有功能在加载（FeaturesLoader）与设置列表（VisibleHookItems）两处
 * 都被拦掉：不启动、不显示。卡密门禁原样保留，不走这里绕过。
 */
object VoiceEdition {

    /** 9 个防封开关（safe-10 同款，默认关）。 */
    val allowedSwitches: Set<Class<out BaseFeature>> = setOf(
        AccessibilityTypeHider::class.java,
        CloneDetectionHider::class.java,
        CoolAssistHider::class.java,
        FileMd5Spoofer::class.java,
        K3FingerprintCleaner::class.java,
        MarsVpnHider::class.java,
        PayPreDataCleaner::class.java,
        WtloginSigHashHider::class.java,
        WtloginSuHider::class.java,
    )

    /**
     * 语音版里唯一允许加载/显示的新系统功能：设置入口（卡密激活入口常驻）
     * + 9 个防封开关。其余一律拦掉。
     */
    fun isVoiceOnlyFeature(feature: BaseFeature): Boolean {
        return feature is WeSettingsInjector || feature.javaClass in allowedSwitches
    }
}
