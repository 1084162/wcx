package com.Johnny.wcx.features.items.system

import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger

/**
 * 调用栈 scrub：补全 PreventXposedDetection 只盖布尔检查方法的缺口。
 *
 * 已证实的检测点（微信 8.0.61 反编译，C1；8.0.79 实测确认）：微信扫异常调用栈
 * 找 Xposed 框架签名（8.0.79 是 j3.a）。本功能只按特征串过滤，不依赖微信内部类名。
 *
 * 只在命中特征串时改结果，不命中时原样返回：
 * - Throwable.getStackTrace() / Thread.getStackTrace()：去掉类名含
 *   de.robv.android.xposed / io.github.libxposed / org.lsposed / com.Johnny.wcx 的帧；
 * - Thread.getAllStackTraces() 整表扫描也过滤含特征串的帧（单线程 getStackTrace
 *   拦不住整表扫描）。
 *
 * v7 删掉了 Class.forName 拦截（单参数与三参数重载）：v5 加这两处拦截后，
 * v5/v6 买家出现打开即闪退、到不了登录界面的报告。Class.forName 是 App 启动
 * 类加载阶段最高频调用的方法之一，Hook 它本身就是启动期 ART 层风险；而
 * forName 探测在 8.0.79 上是未经证实的向量（v6 扫 18 个 dex 只证实了 j3.a
 * 的栈扫描检测，没有 forName 探测）。留下的栈过滤覆盖的是已证实的检测向量，
 * 且只是 hookAfter 只读过滤、不抛异常，风险低得多。不要在没有真机验证的
 * 情况下把 forName 拦截加回来。
 *
 * 去留判断（防封新思路）：保留默认开。它只改进程内读栈的结果，不发任何请求、
 * 不改任何上报字段；与已装应用列表不同，调用栈在服务端没有可比对的“真值”，
 * 省略几帧不构成自证的伪造字段。残留风险：hook 高频的 getStackTrace 本身
 * 会增加 ArtMethod 暴露；微信若用其它方式读栈（如 native 层、其它字符串）
 * 或在 8.0.79 上改了检测点，本功能盖不住；只降低被栈扫描发现的可能。
 *
 * 挂载证据：首次真正过滤掉帧时记一条日志；日志从未出现即本功能在该机上一次
 * 也没起作用，不要只看“没崩溃”就当它生效。
 */
@Feature(
    name = "清理调用栈中的框架痕迹",
    categories = ["系统与隐私"],
    description = "过滤调用栈里含 Xposed/LSPosed/模块包名的帧"
)
object StackTraceScrubber : SwitchFeature() {

    private const val TAG = "StackTraceScrubber"

    override val defaultEnabled: Boolean = true

    private val FRAME_MARKERS = listOf(
        "de.robv.android.xposed",
        "io.github.libxposed",
        "org.lsposed",
        "com.Johnny.wcx",
        // v6：8.0.79 的 j3.a 还认 "com.zte.heartyservice.SCC.FrameworkBridge"，
        // 崩溃栈里若有它的帧，之前不在过滤名单里，会被 j3.a 扫到。
        "com.zte.heartyservice"
    )

    @Volatile
    private var loggedFilter = false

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

        // v7 已删 Class.forName 拦截（单参数与三参数重载）：见文件头注释。
        // 只保留调用栈过滤（getStackTrace / getAllStackTraces），不碰类加载入口。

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
