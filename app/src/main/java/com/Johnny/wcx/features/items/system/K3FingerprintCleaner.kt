package com.Johnny.wcx.features.items.system

import android.os.Debug
import android.provider.Settings
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * K3 指纹清理（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - 核心协议指纹 `Lnormsg/t;->K3(...)`（classes13.dex）：每次握手向服务端
 *   上报一串设备指纹，其中两项是本功能覆盖的：
 *   1. `Settings.Secure.getInt(resolver, "mock_location", 0)`——系统“模拟
 *      位置”开关是否打开；
 *   2. `Debug.isDebuggerConnected()`——当前进程是否挂了调试器。
 *   两项都直接写进指纹结构体发给服务端。
 * - 本功能只改这两处系统 API 的返回值（mock_location → 0、调试器 → false），
 *   不改系统设置本身、不改指纹里的其它字段（k1..k18 设备信息、WCProbe 输出
 *   一律不动）。带 try/catch，失败时原样放行（不抛、不改值）。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造上报给服务端的数据。服务端若拿其它信号交叉验证，反而可能更
 *    可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 性能注意：`Settings.Secure.getInt` 与 `File.exists` 同属全进程最高频
 *    调用点，Hook 本身只做一次字符串比较（仅当 key == "mock_location"
 *    时才改值，其它调用原样放行），开销极小，但仍只建议按需开启。
 *
 * 残留风险：指纹里 WCProbe 的输出、k1..k18 设备信息都没动，服务端仍能从
 * 其它字段交叉验证；服务端行为风控藏不住；不承诺不封号。
 */
@Feature(
    name = "K3 指纹清理（实验性）",
    categories = ["系统与隐私"],
    description = "清理协议指纹里的两项环境信号（模拟位置开关 → 0、调试器 → 未连接）。默认开启；不改系统设置本身，需重启微信后生效。"
)
object K3FingerprintCleaner : SwitchFeature() {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "K3FingerprintCleaner"

    private const val MOCK_LOCATION_KEY = "mock_location"

    @Volatile
    private var loggedMockLocation = false

    @Volatile
    private var loggedDebugger = false

    override fun onEnable() {
        // Settings.Secure.getInt(ContentResolver, String, int)：K3 用的就是这个 3 参重载。
        Settings.Secure::class.reflekt().firstMethod {
            name = "getInt"
            parameterCount = 3
        }.hookBefore {
            try {
                if (args.size >= 2 && args[1] as? String == MOCK_LOCATION_KEY) {
                    result = 0
                    if (!loggedMockLocation) {
                        loggedMockLocation = true
                        WeLogger.i(TAG, "intercepted Settings.Secure.getInt(mock_location) -> 0")
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }

        // Settings.Secure.getInt(ContentResolver, String)：同一 key 的 2 参重载
        // （不存在时原方法抛 SettingNotFoundException，拦截后直接返回 0）。
        Settings.Secure::class.reflekt().firstMethod {
            name = "getInt"
            parameterCount = 2
        }.hookBefore {
            try {
                if (args.size >= 2 && args[1] as? String == MOCK_LOCATION_KEY) {
                    result = 0
                    if (!loggedMockLocation) {
                        loggedMockLocation = true
                        WeLogger.i(TAG, "intercepted Settings.Secure.getInt(mock_location) -> 0")
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }

        // Debug.isDebuggerConnected()：静态方法，无参。
        Debug::class.reflekt().firstMethod {
            name = "isDebuggerConnected"
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        if (!loggedDebugger) {
                            loggedDebugger = true
                            WeLogger.i(TAG, "intercepted Debug.isDebuggerConnected -> false")
                        }
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
