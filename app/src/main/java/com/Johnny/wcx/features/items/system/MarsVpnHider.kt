package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * Mars VPN 上报隐藏（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - `Lcom/tencent/mars/comm/MarsPlatformComm;->isVpnConnected()Z`
 *   （classes16.dex）：Mars 长连接层判断当前是否走了 VPN（注册
 *   VpnNetworkCallback 监听网络变化，结果缓存进静态 Boolean 字段），
 *   上报给服务端；另有 `getVpnStatus()Z` 供其它调用方直接查 VPN 状态。
 * - 本功能只改这两个叶子判断的返回值（→ false），不改网络本身、不改
 *   ConnectivityManager、不影响 VPN 的实际连接。hookBefore 直接返回，
 *   方法体不执行，所以 VpnNetworkCallback 也不会被注册。带返回类型守卫
 *   与 try/catch，allowFailure 与“未挂载”诚实上报保留。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造上报给服务端的数据（真实走了 VPN 却报没走）。服务端若拿
 *    其它信号交叉验证，反而可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 更重要的提醒已写进买家须知：**挂 VPN 用微信本身就是高风险行为**，
 *    隐藏上报不等于安全，最稳妥的是别挂 VPN 用微信。本功能只是给“不得
 *    不用 VPN 的网络环境”留一个 opt-in 开关，不是鼓励挂 VPN。
 *
 * 残留风险：服务端行为风控藏不住；WCProbe 原生指纹、登录签名哈希、SOTER
 * 硬件证明与本功能无关；不承诺不封号。
 */
@Feature(
    name = "Mars VPN 上报隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截 Mars 长连接层的 VPN 状态上报（isVpnConnected / getVpnStatus → false）。默认开启；不影响 VPN 的实际连接。提醒：挂 VPN 用微信本身有风险，最稳妥是别挂 VPN，需重启微信后生效。"
)
object MarsVpnHider : SwitchFeature(), IResolveDex {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "MarsVpnHider"

    // MarsPlatformComm 类：com.tencent.mars.comm.MarsPlatformComm（类名精确匹配）。
    private val classMarsPlatformComm by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.mars.comm.MarsPlatformComm"
        }
    }

    @Volatile
    private var loggedVpnConnected = false

    @Volatile
    private var loggedVpnStatus = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classMarsPlatformComm.isPlaceholder) {
            "8.0.79 未找到 MarsPlatformComm，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (classMarsPlatformComm.isPlaceholder) {
            WeLogger.w(TAG, "MarsPlatformComm 定位失败，本项未挂载")
            return
        }
        // isVpnConnected()Z：类内同名方法唯一（静态方法）。
        classMarsPlatformComm.reflekt().firstMethod {
            name = "isVpnConnected"
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        if (!loggedVpnConnected) {
                            loggedVpnConnected = true
                            WeLogger.i(TAG, "intercepted MarsPlatformComm.isVpnConnected -> false")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
        // getVpnStatus()Z：供其它调用方直接查 VPN 状态的静态方法，一并覆盖。
        classMarsPlatformComm.reflekt().firstMethod {
            name = "getVpnStatus"
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        if (!loggedVpnStatus) {
                            loggedVpnStatus = true
                            WeLogger.i(TAG, "intercepted MarsPlatformComm.getVpnStatus -> false")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
