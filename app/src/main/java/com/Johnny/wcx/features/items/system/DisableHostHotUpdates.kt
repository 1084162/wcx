package com.Johnny.wcx.features.items.system

import android.annotation.SuppressLint
import android.content.ComponentName
import com.tencent.tinker.loader.shareutil.ShareTinkerInternals
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.setEnabled
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.deleteRecursively

@Feature(name = "禁用微信热更新", categories = ["系统与隐私"], description = "禁止微信热更新, 避免被强制更新到不兼容版本")
object DisableHostHotUpdates : SwitchFeature() {
    // 防封：保持默认开启。家长研究要求关掉 Tinker 热更新（C1 检出后的处置链会清理并
    // 禁用 Tinker，热更新也可能把微信推到模块不兼容的版本）；补充研究建议默认关的
    // 理由（“旧版客户端在服务端看来不自然”）在其自己的未证实清单里，无代码或官方
    // 依据，故不采纳。分歧见防封汇报的争议栏。
    override val defaultEnabled: Boolean = true

    private val componentNames = listOf(
        "com.tencent.tinker.lib.service.TinkerPatchForeService",
        "com.tencent.tinker.lib.service.TinkerPatchService",
        $$"com.tencent.tinker.lib.service.TinkerPatchService$InnerService",
        "com.tencent.tinker.lib.service.DefaultTinkerResultService",
    )

    @Volatile
    private var loggedForceDisabled = false

    @SuppressLint("SdCardPath")
    @OptIn(ExperimentalPathApi::class)
    override fun onEnable() {
        runCatching { Path("/data/data/${HostInfo.packageName}/tinker").deleteRecursively() }

        ShareTinkerInternals::class.reflekt()
            .methods {
                name {
                    it.startsWith("isTinkerEnabled")
                }
            }
            .forEach {
                it.hookBefore {
                    try {
                        // isTinkerEnabled 系列方法返回 boolean，仅当返回类型匹配时才设置 result
                        if (method is java.lang.reflect.Method) {
                        val returnType = (method as java.lang.reflect.Method).returnType
                        if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                            result = false
                            // 挂载证据（只记一次）：真正把一次热更新检查压成 false 才记。
                            if (!loggedForceDisabled) {
                                loggedForceDisabled = true
                                WeLogger.i(TAG, "forced isTinkerEnabled* to false (hot update disabled)")
                            }
                        }
                    }
                    } catch (e: Throwable) {
                        // 兜底异常捕获
                    }
                }
            }

        batchSetEnabled(false)
    }

    override fun onDisable() {
        batchSetEnabled(true)
    }

    private fun batchSetEnabled(enabled: Boolean) {
        HostInfo.application.apply {
            componentNames.forEach {
                runCatching {
                    ComponentName(
                        this,
                        it
                    ).setEnabled(this, enabled)
                }.onFailure { WeLogger.e(TAG, "failed to set $enabled state for $it") }
            }
        }
    }

    private const val TAG = "DisableHostHotUpdates"
}
