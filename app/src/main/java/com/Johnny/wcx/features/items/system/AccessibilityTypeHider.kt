package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * 无障碍类型上报隐藏（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - `Lcom/tencent/mm/accessibility/core/AccReporter;->getAccServiceTypeArray()Ljava/util/List;`
 *   （classes13.dex）：读 `Settings.Secure` 的 `enabled_accessibility_services`，
 *   拆成服务名列表，筛出 TalkBack / ScreenReader / MyAccessibilityService /
 *   TalkManAccessibilityService 等无障碍服务类型；`reportAppTypeIfNeed()`
 *   把结果上报给服务端。无障碍服务常被外挂/自动化用来读屏、点控，所以微信
 *   把“装了哪些无障碍服务”当作一类环境信号上报。
 * - 本功能只改这一个叶子方法的返回值（→ 空列表），不改
 *   `enabled_accessibility_services` 本身、不改系统无障碍开关、不影响
 *   TalkBack 等服务的实际运行。带返回类型守卫与 try/catch，allowFailure
 *   与“未挂载”诚实上报保留。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造上报给服务端的数据（真实装了哪些无障碍服务是真实设备状态）。
 *    服务端若拿其它信号交叉验证，反而可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 注意：本功能只影响微信自己的上报；系统设置里的无障碍服务列表不变，
 *    其它 App 仍能正常读到。
 *
 * 残留风险：服务端行为风控藏不住；WCProbe 原生指纹、登录签名哈希、SOTER
 * 硬件证明与本功能无关；不承诺不封号。
 */
@Feature(
    name = "无障碍类型上报隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截微信的无障碍服务类型上报（getAccServiceTypeArray → 空列表），让上报结果显示没有启用无障碍服务。默认开启；不影响系统无障碍服务的实际运行，需重启微信后生效。"
)
object AccessibilityTypeHider : SwitchFeature(), IResolveDex {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "AccessibilityTypeHider"

    // AccReporter 类：com.tencent.mm.accessibility.core.AccReporter（类名精确匹配）。
    private val classAccReporter by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.mm.accessibility.core.AccReporter"
        }
    }

    @Volatile
    private var loggedIntercept = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classAccReporter.isPlaceholder) {
            "8.0.79 未找到无障碍上报类 AccReporter，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (classAccReporter.isPlaceholder) {
            WeLogger.w(TAG, "无障碍上报类 AccReporter 定位失败，本项未挂载")
            return
        }
        // getAccServiceTypeArray()List：类内同名方法唯一。
        classAccReporter.reflekt().firstMethod {
            name = "getAccServiceTypeArray"
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == java.util.List::class.java) {
                        // 用可变空列表：调用方若往里写也不会抛 UnsupportedOperationException。
                        result = ArrayList<String>()
                        // 挂载证据（只记一次）：真正拦住一次才记。
                        if (!loggedIntercept) {
                            loggedIntercept = true
                            WeLogger.i(TAG, "intercepted AccReporter.getAccServiceTypeArray -> empty list")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
