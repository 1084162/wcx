package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.FeaturesProvider
import com.Johnny.wcx.features.core.SafeModeGate
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * 一键安全模式：只留本地功能，其它全关。
 *
 * 打开后立刻把所有碰网络的功能（isNetworkTouching，见 BaseFeature）逐个
 * 关掉并写回开关偏好；安全模式开着期间，任何碰网络的功能都开不起来
 * （判定在 SwitchFeature.enable 一处，不可绕过）。
 *
 * 关闭安全模式时只清掉总开关，不自动恢复任何功能——用户自己决定再开哪个。
 *
 * 新号先用安全模式养一段时间再开全功能：新号上任何自动化行为的风险都更高，
 * 这是多方信源一致的结论；安全模式就是给新号准备的默认姿态。
 * 本功能本身只读本地、不碰网络。
 *
 * 注意：这里替换掉了之前一个从未被调用过的 flag 文件版 SafeMode（safe_mode.flag，
 * 只有定义、没有任何调用点，所谓“下次启动才生效”的旧语义已废弃）。现在的
 * 安全模式是设置页开关，打开立即生效。
 */
@Feature(
    name = "一键安全模式",
    categories = ["系统与隐私"],
    description = "一键关掉一切碰网络的功能，只留本地功能。新号先用安全模式养一段时间再开全功能；关闭安全模式后功能不会自动恢复，需自己再开"
)
object SafeMode : SwitchFeature() {

    private const val TAG = "SafeMode"

    override val defaultEnabled: Boolean = false

    override fun onEnable() {
        SafeModeGate.isEnabled = true
        var turnedOff = 0
        runCatching {
            FeaturesProvider.ALL_HOOK_ITEMS.forEach { feature ->
                val switch = feature as? SwitchFeature ?: return@forEach
                if (switch === this) return@forEach
                if (!switch.isNetworkTouching) return@forEach
                if (!switch.isEnabled) return@forEach
                runCatching {
                    switch.applyToggle(false)
                    turnedOff++
                }.onFailure { WeLogger.e(TAG, "failed to turn off ${switch.displayName}", it) }
            }
        }.onFailure { WeLogger.e(TAG, "safe mode sweep failed", it) }
        WeLogger.i(TAG, "safe mode on: turned off $turnedOff network features")
    }

    override fun onDisable() {
        // 只清总开关，不恢复任何功能（避免用户一关安全模式就自动全开）。
        SafeModeGate.isEnabled = false
        WeLogger.i(TAG, "safe mode off: features stay off until the user re-enables them")
    }
}
