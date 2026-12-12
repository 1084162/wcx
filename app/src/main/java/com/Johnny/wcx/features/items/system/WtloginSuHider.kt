package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt
import java.io.File

/**
 * Wtlogin su 路径隐藏（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - 登录 SDK `Lhe6/d;-><init>`（classes17.dex）：初始化末尾连查三个 su
 *   路径是否存在——`/system/bin/su`、`/system/xbin/su`、`/sbin/su`，
 *   结果写进登录上报；同一方法里还取应用签名哈希发给登录服务器（那一处
 *   是签名哈希检测点，只做研究、不在本功能里动，见检测点报告 D05）。
 * - 本功能只在 `java.io.File.exists()` 这一层做窄化拦截：仅当路径恰好是
 *   上述三个 su 路径之一时返回 false，其它一切路径原样放行。不改文件
 *   系统、不改登录流程的其它部分。带 try/catch，失败时原样放行。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造上报给登录服务器的数据。服务端若拿其它信号交叉验证，反而
 *    可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 性能注意：`File.exists()` 是全进程最高频调用点之一（与 forName、
 *    Settings.Secure.getInt 同级）。本 Hook 的回调只做一次 `thisObject`
 *    取路径 + 三次字符串比较，开销极小，但仍只建议按需开启；且只覆盖
 *    Wtlogin 登录 SDK 的 su 检查，不覆盖其它 Root 检测路径（f36 链、
 *    Kinda isRoot 等各有自己的覆盖项）。
 *
 * 残留风险：登录签名哈希（ke6/d.k）没动、也动不了（官方签名哈希值未知，
 * 且伪造签名哈希一旦对不上反而自证篡改）；服务端行为风控藏不住；
 * 不承诺不封号。
 */
@Feature(
    name = "Wtlogin su 路径隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "拦截登录 SDK 的 su 文件检查（/system/bin/su、/system/xbin/su、/sbin/su → 不存在）。默认开启；只影响这三个路径的 exists() 结果，其它文件调用原样放行，需重启微信后生效。"
)
object WtloginSuHider : SwitchFeature() {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "WtloginSuHider"

    /** Wtlogin 登录 SDK 查的三个 su 路径（he6/d.<init>，精确匹配，不做前缀匹配）。 */
    private val SU_PATHS = setOf("/system/bin/su", "/system/xbin/su", "/sbin/su")

    @Volatile
    private var loggedIntercept = false

    override fun onEnable() {
        // java.io.File.exists()：实例方法，thisObject 就是被查的 File。
        File::class.reflekt().firstMethod {
            name = "exists"
        }.hookBefore {
            try {
                val file = thisObject as? File ?: return@hookBefore
                // 只拦三个 su 路径：一次 path 取值 + 集合查找，其它路径立即放行。
                if (file.path in SU_PATHS) {
                    result = false
                    if (!loggedIntercept) {
                        loggedIntercept = true
                        WeLogger.i(TAG, "intercepted File.exists(${file.path}) -> false")
                    }
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
