package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * 分身检测隐藏（实验性，默认关闭，需在设置里手动开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - `Lcom/tencent/mm/sdk/platformtools/d7;->d(Landroid/content/Context;)Z`
 *   （classes13.dex）：`UserManager.getUserProfiles()` 数量 > 1 且
 *   `d7.a(Context)` 返回 "host" 时返回 true，即“运行在系统分身/双开里”。
 *   调用方：`PluginRecovery$1.c()`（打日志并在分身时弹 Toast）和
 *   `WXEntryActivity.B7`（OpenSDK 失败上报带 `inDualApp:%b`）。
 * - 本功能只改这一个叶子判断的返回值（d() → false），不改 UserManager
 *   本身、不改任何其它分身相关逻辑。带返回类型守卫与 try/catch，
 *   allowFailure 与“未挂载”诚实上报保留（定位失败即诊断页显示未挂载，
 *   不冒充生效）。
 *
 * 为什么默认关：
 * 1. 这是伪造上报给服务端的数据（分身状态是真实设备状态）。服务端若拿
 *    其它信号交叉验证，反而可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 注意：本功能与“多开”不是一回事——它只隐藏“在分身里运行”这个信号，
 *    不提供多开能力；用户若本来就用系统分身多开微信，开了它也不会让分身
 *    失效，只是不再上报分身状态。
 *
 * 残留风险：服务端行为风控（分身环境下的其它行为特征）藏不住；WCProbe
 * 原生指纹、登录签名哈希、SOTER 硬件证明与本功能无关；不承诺不封号。
 */
@Feature(
    name = "分身检测隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截微信的分身/双开检测（d7.d → false），让上报结果显示不在分身里运行。默认关闭；这是伪造上报给服务端的数据，需重启微信后生效。"
)
object CloneDetectionHider : SwitchFeature(), IResolveDex {

    // 默认关（见文件头注释）：伪造上报 + 无真机验证，只做 opt-in。
    override val defaultEnabled: Boolean = false

    private const val TAG = "CloneDetectionHider"

    // d7 类：com.tencent.mm.sdk.platformtools.d7（类名精确匹配，无字符串歧义）。
    private val classD7 by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.mm.sdk.platformtools.d7"
        }
    }

    @Volatile
    private var loggedIntercept = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classD7.isPlaceholder) {
            "8.0.79 未找到分身检测类 d7，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (classD7.isPlaceholder) {
            WeLogger.w(TAG, "分身检测类 d7 定位失败，本项未挂载")
            return
        }
        // d(Context)Z：类内同名方法唯一（a/b/c/d 各不相同），无需再按签名过滤。
        classD7.reflekt().firstMethod {
            name = "d"
            parameterCount = 1
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        // 挂载证据（只记一次）：真正拦住一次才记。
                        if (!loggedIntercept) {
                            loggedIntercept = true
                            WeLogger.i(TAG, "intercepted d7.d (dual-app) -> false")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
