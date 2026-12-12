package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.OriginApkReader
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt

/**
 * 文件 MD5 抽查应答（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - 服务端主动下发的 ClientCheckConsistency（sysmsg，`Ll41/t.a7` 分发）：
 *   点名要某个文件的 MD5，`Ll41/t;->a(Ljava/lang/String;JJ)Ljava/lang/String;`
 *   （classes11.dex）负责算——名字以 `@` 开头时，打开自身 APK
 *   （ApplicationInfo.sourceDir）当 ZIP，按条目名/偏移/长度读一段算 MD5；
 *   否则走 vfs 读普通文件。重打包后 APK 内容变了，算出来的 MD5 与官方原包
 *   对不上，服务端抽查即发现篡改。
 * - 本功能只在 `@` 条目这条分支上改返回值：从 LSPatch 包内嵌的官方原包
 *   `assets/lspatch/origin.apk`（见 OriginApkReader）读同一条目、同一偏移、
 *   同一段算 MD5 返回。非 `@` 路径（vfs 文件）原样放行；原包里找不到条目、
 *   读失败、或原包不可读时也原样放行（走原方法算重打包后的 MD5，即不启用
 *   本功能时的既有行为，不更差）。带返回类型守卫与 try/catch，allowFailure
 *   与“未挂载”诚实上报保留。MD5 hex 用小写，与微信 v8.k 的 `%02x` 格式一致。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造应答给服务端的数据（用原包的 MD5 冒充当前包）。服务端若拿
 *    其它信号交叉验证，反而可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. 运行时可读性：打包层已核实原包在买家包里是 STORED（不压缩），
 *    AssetManager.openFd 能拿到真实 fd；但真机上 AssetManager 是否可读、
 *    LSPatch 进程里 fd 是否有效，未经真机验证——读不到时本功能静默不生效
 *    （诊断页仍显示已挂载，因为 Hook 本身装上了；能否读到原包只在第一次
 *    真正应答时才知道，见日志）。
 *
 * 残留风险：服务端行为风控藏不住；WCProbe 原生指纹、登录签名哈希、SOTER
 * 硬件证明与本功能无关；不承诺不封号。另注意：本功能只覆盖 `Ll41/t.a`
 * 这一处 MD5 计算；服务端若换其它路径验文件完整性，不受本功能影响。
 */
@Feature(
    name = "文件 MD5 抽查应答（实验性）",
    categories = ["系统与隐私"],
    description = "服务端抽查文件 MD5 时，用包内嵌的官方原包算同一段的 MD5 应答（@ 条目）。默认开启；读不到原包时原样放行，需重启微信后生效。"
)
object FileMd5Spoofer : SwitchFeature(), IResolveDex {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "FileMd5Spoofer"

    // l41/t 类：Ll41/t（类名精确匹配）。a(String,long,long)String 是类内同名唯一方法。
    private val classBigBall by dexClass(allowFailure = true) {
        matcher {
            className = "l41/t"
        }
    }

    @Volatile
    private var loggedAnswer = false

    @Volatile
    private var loggedFallback = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classBigBall.isPlaceholder) {
            "8.0.79 未找到文件 MD5 计算类 l41/t，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (classBigBall.isPlaceholder) {
            WeLogger.w(TAG, "文件 MD5 计算类 l41/t 定位失败，本项未挂载")
            return
        }
        // a(String name, long offset, long length)String：类内同名方法唯一。
        classBigBall.reflekt().firstMethod {
            name = "a"
            parameterCount = 3
        }.hookBefore {
            try {
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType != String::class.java) return@hookBefore
                }
                val name = args.getOrNull(0) as? String ?: return@hookBefore
                // 只有 "@条目名" 走 APK 内文件分支；其它名字走 vfs，原样放行。
                if (!name.startsWith("@")) return@hookBefore
                val offset = args.getOrNull(1) as? Long ?: return@hookBefore
                val length = args.getOrNull(2) as? Long ?: return@hookBefore
                if (offset < 0 || length < 0) return@hookBefore
                val hex = OriginApkReader.md5(name.substring(1), offset, length)
                if (hex == null) {
                    // 原包不可读/无此条目：原样放行（走原方法算重打包后的 MD5）。
                    if (!loggedFallback) {
                        loggedFallback = true
                        WeLogger.w(TAG, "origin.apk unreadable for $name, falling through to original")
                    }
                    return@hookBefore
                }
                result = hex
                if (!loggedAnswer) {
                    loggedAnswer = true
                    WeLogger.i(TAG, "answered Ll41/t.a($name, $offset, $length) from origin.apk")
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
