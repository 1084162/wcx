package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * Root 检测隐藏（实验性，默认关闭，需在设置里手动开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，18 个 dex 全扫，2026-12-09）：
 * - `Lf36/e;->a()I`（SetuidBitChecker）：查 SELinux 是否 enforcing、扫
 *   /system/bin 与 /system/xbin 的 setuid 文件（跳过 run-as），返回 int
 *   （检出数/位掩码）。调用方 `Lc36/a;->b()` 把返回值写进环境上报结构
 *   `Le36/d;` 的静态字段 `n`。
 * - `Lf36/g;->b()Z`（SingleProcessAnalyzer）：遍历进程表，用编译好的
 *   su 进程名正则（含 daemonsu）匹配进程名，命中返回 true。
 * - 两个方法的定位串各自全包唯一（dex 独立核查）：
 *   e.a() 用 "SetuidBitChecker s-bit found : "，
 *   g.b() 用 "SingleProcessAnalyzer match : "。
 *
 * 本功能只改这两个叶子判断的返回值（e.a() → 0，g.b() → false），不改上报
 * 结构的其它字段、不碰进程表本身。带类型守卫与 try/catch，allowFailure 与
 * “未挂载”诚实上报保留（定位失败即诊断页显示未挂载，不冒充生效）。
 *
 * 为什么默认关：
 * 1. 这是伪造上报给服务端的数据。服务端若拿其它信号交叉验证（例如上报说
 *    干净，但同一设备其它行为对不上），反而可能更可疑；风险决策与单纯的
 *    调用栈清理不同，需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook（PreventXposedDetection）让买家打开
 *    微信直接闪退。任何新 Hook 默认开之前都要有真机验证；本功能没有真机
 *    验证，所以只做 opt-in。
 *
 * 残留风险：进程表本身（`Lf36/g;` 的列表）没清，只改了匹配 verdict；若服务
 * 端直接收进程表，本功能盖不住；e36/d.n 之外的其它上报字段也没动；服务端
 * 行为风控藏不住。本功能只降客户端环境上报被认出的概率，不承诺不封号。
 */
@Feature(
    name = "Root 检测隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截微信的 Root 环境上报（setuid 文件扫描与 su 进程名匹配），让上报结果显示干净。默认关闭；这是伪造上报给服务端的数据，服务端交叉验证可能反而更可疑，需重启微信后生效。"
)
object RootDetectionHider : SwitchFeature(), IResolveDex {

    // 默认关（见文件头注释）：伪造上报 + 无真机验证，只做 opt-in。
    override val defaultEnabled: Boolean = false

    private const val TAG = "RootDetectionHider"

    // SetuidBitChecker：f36/e.a()I，定位串全包唯一。
    private val methodSetuidCheck by dexMethod(allowFailure = true) {
        searchPackages("f36")
        matcher {
            usingEqStrings("SetuidBitChecker s-bit found : ")
        }
    }

    // SingleProcessAnalyzer：f36/g.b()Z，定位串全包唯一。
    private val methodSuProcessCheck by dexMethod(allowFailure = true) {
        searchPackages("f36")
        matcher {
            usingEqStrings("SingleProcessAnalyzer match : ")
        }
    }

    @Volatile
    private var loggedSetuidIntercept = false

    @Volatile
    private var loggedSuIntercept = false

    /**
     * 自检：任一目标定位失败即确认未完全挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        val missing = buildList {
            if (methodSetuidCheck.isPlaceholder) add("SetuidBitChecker")
            if (methodSuProcessCheck.isPlaceholder) add("SingleProcessAnalyzer")
        }
        return if (missing.isEmpty()) {
            null
        } else {
            "8.0.79 未找到目标方法（${missing.joinToString("、")}），未挂载（DexKit 定位失败）"
        }
    }

    override fun onEnable() {
        // 两个叶子判断各自独立挂载：一个定位失败不影响另一个。
        if (methodSetuidCheck.isPlaceholder) {
            WeLogger.w(TAG, "SetuidBitChecker 定位失败，本项未挂载")
        } else {
            methodSetuidCheck.hookBefore {
                try {
                    if (method is java.lang.reflect.Method) {
                        val returnType = (method as java.lang.reflect.Method).returnType
                        if (returnType == Int::class.javaPrimitiveType || returnType == Integer::class.java) {
                            result = 0
                            // 挂载证据（只记一次）：真正拦住一次才记。
                            if (!loggedSetuidIntercept) {
                                loggedSetuidIntercept = true
                                WeLogger.i(TAG, "intercepted SetuidBitChecker (f36/e.a -> 0)")
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
                }
            }
        }

        if (methodSuProcessCheck.isPlaceholder) {
            WeLogger.w(TAG, "SingleProcessAnalyzer 定位失败，本项未挂载")
        } else {
            methodSuProcessCheck.hookBefore {
                try {
                    if (method is java.lang.reflect.Method) {
                        val returnType = (method as java.lang.reflect.Method).returnType
                        if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                            result = false
                            // 挂载证据（只记一次）：真正拦住一次才记。
                            if (!loggedSuIntercept) {
                                loggedSuIntercept = true
                                WeLogger.i(TAG, "intercepted SingleProcessAnalyzer (f36/g.b -> false)")
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
                }
            }
        }
    }
}
