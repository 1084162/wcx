package com.Johnny.wcx.features.items.system

import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * 调用栈 scrub：补全 PreventXposedDetection 只盖布尔检查方法的缺口。
 *
 * 已证实的检测点（微信 8.0.61 反编译，C1）：微信扫异常调用栈找 Xposed 框架签名，
 * 并用 Class.forName 探测框架类。已核实 8.0.79 的类名可能已变，本功能只按特征串
 * 过滤，不依赖微信内部类名。
 *
 * 只在命中特征串时改结果，不命中时原样返回：
 * - Throwable.getStackTrace() / Thread.getStackTrace()：去掉类名含
 *   de.robv.android.xposed / io.github.libxposed / org.lsposed / com.Johnny.wcx 的帧；
 * - Class.forName(String)：请求 XposedBridge 或 FrameworkBridge 时抛 ClassNotFoundException。
 *   只拦这两个探测类名，不碰 ClassLoader.loadClass（框架自身走 loadClass 加载，
 *   拦它可能破坏模块运行）。
 * - v5 新增：Class.forName(String, boolean, ClassLoader) 三参数重载同样拦截
 *   （探测方换个重载就能绕过单参数版）；Thread.getAllStackTraces() 整表扫描
 *   也过滤含特征串的帧（单线程 getStackTrace 拦不住整表扫描）。
 *
 * 去留判断（防封新思路，v8 已改默认关）：保留默认开的理由曾是它只改进程内读栈的
 * 结果、不发请求、不改上报字段；但 forName 拦截是 v8 闪退嫌疑①，默认关，设置里
 * 保留手动开关，用户可手动开。残留风险：hook 高频的 getStackTrace 本身
 * 会增加 ArtMethod 暴露；微信若用其它方式读栈（如 native 层、其它字符串）
 * 或在 8.0.79 上改了检测点，本功能盖不住；只降低被栈扫描发现的可能。
 *
 * 挂载证据：首次真正过滤掉帧、首次拦住探测类名时各记一条日志；日志从未出现
 * 即本功能在该机上一次也没起作用，不要只看“没崩溃”就当它生效。
 *
 * v8 复核（forName 拦截改默认关）：逐行重审两处 forName 回调，未发现具体缺陷——
 * 签名（1 参/3 参重载）与注册时点（onEnable，门禁放行后）都对；回调体内只有参数
 * 取值、集合判断、构造 ClassNotFoundException、一次 WeLogger.i；WeLogger.i 只
 * Log.i + 往预建 ArrayBlockingQueue offer，不调 forName，无递归口子；只对两个
 * 探测类名抛 CNFE。但 forName 是全进程最高频的调用点之一，Hook 装上后每一次
 * Class.forName 都要过一遍 XC 回调，且它是 v8 闪退嫌疑①（时间线全对得上，机制
 * 未证实）。在无真机可验证的前提下，默认关是最安全的选择：启动期不安装，用户
 * 可在设置里手动打开本开关恢复拦截。getStackTrace / getAllStackTraces 的 scrub
 * 与 forName 共用同一个开关，一并默认关（同属调用栈清理，不宜拆成两个开关
 * 增加设置复杂度；手动开即全开）。
 */
@Feature(
    name = "清理调用栈中的框架痕迹",
    categories = ["系统与隐私"],
    description = "过滤调用栈里含 Xposed/LSPosed/模块包名的帧，并对框架探测类名返回找不到类"
)
object StackTraceScrubber : SwitchFeature() {

    private const val TAG = "StackTraceScrubber"

    // v8：默认关（原为 true）。见文件头 v8 复核注释。
    override val defaultEnabled: Boolean = false

    private val FRAME_MARKERS = listOf(
        "de.robv.android.xposed",
        "io.github.libxposed",
        "org.lsposed",
        "com.Johnny.wcx",
        // v6：8.0.79 的 j3.a 还认 "com.zte.heartyservice.SCC.FrameworkBridge"，
        // 崩溃栈里若有它的帧，之前不在过滤名单里，会被 j3.a 扫到。
        "com.zte.heartyservice"
    )

    private val PROBE_CLASS_NAMES = setOf(
        "de.robv.android.xposed.XposedBridge",
        "com.zte.heartyservice.SCC.FrameworkBridge"
    )

    @Volatile
    private var loggedFilter = false

    @Volatile
    private var loggedProbe = false

    override fun onEnable() {
        Throwable::class.reflekt().firstMethod {
            name = "getStackTrace"
        }.hookAfter {
            try {
                val stack = (result as? Array<*>)
                    ?.filterIsInstance<StackTraceElement>()
                    ?.toTypedArray()
                    ?: return@hookAfter
                if (stack.any { element -> FRAME_MARKERS.any { marker -> element.className.contains(marker) } }) {
                    result = stack.filterNot { element ->
                        FRAME_MARKERS.any { marker -> element.className.contains(marker) }
                    }.toTypedArray()
                    // 挂载证据（只记一次）：真正过滤到帧才记，日志出现即 hook 已生效。
                    if (!loggedFilter) {
                        loggedFilter = true
                        WeLogger.i(TAG, "filtered framework frames from Throwable.getStackTrace()")
                    }
                }
            } catch (_: Throwable) {
                // scrub 失败时保持原结果，不让清理逻辑本身导致崩溃
            }
        }

        Thread::class.reflekt().firstMethod {
            name = "getStackTrace"
        }.hookAfter {
            try {
                val stack = (result as? Array<*>)
                    ?.filterIsInstance<StackTraceElement>()
                    ?.toTypedArray()
                    ?: return@hookAfter
                if (stack.any { element -> FRAME_MARKERS.any { marker -> element.className.contains(marker) } }) {
                    result = stack.filterNot { element ->
                        FRAME_MARKERS.any { marker -> element.className.contains(marker) }
                    }.toTypedArray()
                    if (!loggedFilter) {
                        loggedFilter = true
                        WeLogger.i(TAG, "filtered framework frames from Thread.getStackTrace()")
                    }
                }
            } catch (_: Throwable) {
                // scrub 失败时保持原结果，不让清理逻辑本身导致崩溃
            }
        }

        Class::class.reflekt().firstMethod {
            name = "forName"
            parameterCount = 1
        }.hookBefore {
            try {
                val name = args.getOrNull(0) as? String
                if (name != null && name in PROBE_CLASS_NAMES) {
                    throwable = ClassNotFoundException(name)
                    // 挂载证据（只记一次）：真正拦住一次探测类名才记。
                    if (!loggedProbe) {
                        loggedProbe = true
                        WeLogger.i(TAG, "blocked Class.forName probe: $name")
                    }
                }
            } catch (_: Throwable) {
                // 探测拦截失败时放行原调用，不让拦截逻辑本身导致崩溃
            }
        }

        // v5：三参数重载 Class.forName(String, boolean, ClassLoader) 同样拦截，
        // 否则探测方换个重载就能绕过单参数版。
        Class::class.reflekt().firstMethod {
            name = "forName"
            parameterCount = 3
        }.hookBefore {
            try {
                val name = args.getOrNull(0) as? String
                if (name != null && name in PROBE_CLASS_NAMES) {
                    throwable = ClassNotFoundException(name)
                    if (!loggedProbe) {
                        loggedProbe = true
                        WeLogger.i(TAG, "blocked Class.forName probe: $name")
                    }
                }
            } catch (_: Throwable) {
                // 探测拦截失败时放行原调用，不让拦截逻辑本身导致崩溃
            }
        }

        // v5：Thread.getAllStackTraces() 是整表扫描的另一入口，只拦单线程
        // getStackTrace 盖不住它。只改含特征串的帧，其余线程/帧原样返回。
        Thread::class.reflekt().firstMethod {
            name = "getAllStackTraces"
        }.hookAfter {
            try {
                val all = result as? Map<*, *> ?: return@hookAfter
                var changed = false
                val cleaned = LinkedHashMap<Any?, Any?>()
                for ((thread, stack) in all) {
                    val frames = (stack as? Array<*>)
                        ?.filterIsInstance<StackTraceElement>()
                        ?.toTypedArray()
                    if (frames != null && frames.any { element ->
                            FRAME_MARKERS.any { marker -> element.className.contains(marker) }
                        }) {
                        changed = true
                        cleaned[thread] = frames.filterNot { element ->
                            FRAME_MARKERS.any { marker -> element.className.contains(marker) }
                        }.toTypedArray()
                    } else {
                        cleaned[thread] = stack
                    }
                }
                if (changed) {
                    result = cleaned
                    if (!loggedFilter) {
                        loggedFilter = true
                        WeLogger.i(TAG, "filtered framework frames from Thread.getAllStackTraces()")
                    }
                }
            } catch (_: Throwable) {
                // scrub 失败时保持原结果，不让清理逻辑本身导致崩溃
            }
        }
    }
}
