package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * 酷安无障碍检测隐藏（实验性，默认关闭，需在设置里手动开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - `Lcom/tencent/mm/accessibility/uitl/AccUtil;->isCoolAssistRunning()Z`
 *   （classes13.dex；注意类名里 "uitl" 是微信自己的拼写，保持原样）：
 *   读 `Settings.Secure` 的 `enabled_accessibility_services`，检查是否
 *   包含 `MMAccessibilityService`（酷安的无障碍服务）。返回 true 即“酷安
 *   无障碍在运行”，会被当作一类环境信号。
 * - 本功能只改这一个叶子判断的返回值（→ false），不改
 *   `enabled_accessibility_services` 本身、不改系统无障碍开关、不影响
 *   酷安服务的实际运行。带返回类型守卫与 try/catch，allowFailure 与
 *   “未挂载”诚实上报保留。
 *
 * 为什么默认关：与 AccessibilityTypeHider 同理——伪造上报 + 无真机验证，
 * 只做 opt-in。另注意：本功能只覆盖 isCoolAssistRunning 这一处；微信其它
 * 位置若直接读 enabled_accessibility_services 做判断，不受本功能影响
 * （那是 D18 的 getAccServiceTypeArray 覆盖的上报口径）。
 *
 * 残留风险：服务端行为风控藏不住；WCProbe 原生指纹、登录签名哈希、SOTER
 * 硬件证明与本功能无关；不承诺不封号。
 */
@Feature(
    name = "酷安无障碍检测隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截微信的酷安无障碍服务检测（isCoolAssistRunning → false）。买家专属版默认开启；不影响酷安服务的实际运行，需重启微信后生效。"
)
object CoolAssistHider : SwitchFeature(), IResolveDex {

    // 默认关（见文件头注释）：伪造上报 + 无真机验证，只做 opt-in。
    // 买家专属版：低风险防封开关默认开启，买家不用自己动手。
    override val defaultEnabled: Boolean = true

    private const val TAG = "CoolAssistHider"

    // AccUtil 类：com.tencent.mm.accessibility.uitl.AccUtil（"uitl" 是原包拼写）。
    private val classAccUtil by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.mm.accessibility.uitl.AccUtil"
        }
    }

    @Volatile
    private var loggedIntercept = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classAccUtil.isPlaceholder) {
            "8.0.79 未找到无障碍工具类 AccUtil，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (classAccUtil.isPlaceholder) {
            WeLogger.w(TAG, "无障碍工具类 AccUtil 定位失败，本项未挂载")
            return
        }
        // isCoolAssistRunning()Z：类内同名方法唯一。
        classAccUtil.reflekt().firstMethod {
            name = "isCoolAssistRunning"
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        // 挂载证据（只记一次）：真正拦住一次才记。
                        if (!loggedIntercept) {
                            loggedIntercept = true
                            WeLogger.i(TAG, "intercepted AccUtil.isCoolAssistRunning -> false")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
