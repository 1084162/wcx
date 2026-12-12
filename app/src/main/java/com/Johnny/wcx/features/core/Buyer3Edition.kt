package com.Johnny.wcx.features.core

import com.Johnny.wcx.features.api.ui.WeSettingsInjector
import com.Johnny.wcx.features.items.chat.AntiMessageRecall
import com.Johnny.wcx.features.items.payment.AutoAcceptTransfers
import com.Johnny.wcx.features.items.payment.AutoOpenRedPackets
import com.Johnny.wcx.features.items.system.AccessibilityTypeHider
import com.Johnny.wcx.features.items.system.CloneDetectionHider
import com.Johnny.wcx.features.items.system.CoolAssistHider
import com.Johnny.wcx.features.items.system.FileMd5Spoofer
import com.Johnny.wcx.features.items.system.K3FingerprintCleaner
import com.Johnny.wcx.features.items.system.MarsVpnHider
import com.Johnny.wcx.features.items.system.NativeAntiDetection
import com.Johnny.wcx.features.items.system.PayPreDataCleaner
import com.Johnny.wcx.features.items.system.RootDetectionHider
import com.Johnny.wcx.features.items.system.WtloginSigHashHider
import com.Johnny.wcx.features.items.system.WtloginSuHider

/**
 * 买家专属版（daimeng-buyer3 分支专用）白名单。
 *
 * 本文件只存在于买家专属版分支；safe/full/voice 分支没有它，合并回主线前必须先处理。
 *
 * 专属版只留三样东西：
 * - 自动收红包（AutoOpenRedPackets 总闸 + Hchat 模板引擎，见 HchatBootstrap）；
 * - 自动收转账（AutoAcceptTransfers）；
 * - 防撤回（AntiMessageRecall）；
 * 外加设置入口（卡密激活）与防封开关（6 个低风险默认开，其余默认关）。
 * 其余功能源码已删除；万一有漏删的，也在加载（FeaturesLoader）、设置列表
 * （VisibleHookItems）、热重载（ModuleLoader.hotReload）三处按本白名单拦掉：
 * 不启动、不显示。卡密门禁原样保留，不走这里绕过。
 */
object Buyer3Edition {

    /** 防封开关：6 个低风险默认开；签名哈希/Root/分身/支付清理/高强度反检测默认关。 */
    val allowedSwitches: Set<Class<out BaseFeature>> = setOf(
        AccessibilityTypeHider::class.java,
        CloneDetectionHider::class.java,
        CoolAssistHider::class.java,
        FileMd5Spoofer::class.java,
        K3FingerprintCleaner::class.java,
        MarsVpnHider::class.java,
        NativeAntiDetection::class.java,
        PayPreDataCleaner::class.java,
        RootDetectionHider::class.java,
        WtloginSigHashHider::class.java,
        WtloginSuHider::class.java,
    )

    /** 买家专属的三个功能（默认开）。 */
    val buyerFeatures: Set<Class<out BaseFeature>> = setOf(
        AutoOpenRedPackets::class.java,
        AutoAcceptTransfers::class.java,
        AntiMessageRecall::class.java,
    )

    fun isBuyer3Feature(feature: BaseFeature): Boolean {
        return feature is WeSettingsInjector ||
            feature.javaClass in allowedSwitches ||
            feature.javaClass in buyerFeatures
    }
}
