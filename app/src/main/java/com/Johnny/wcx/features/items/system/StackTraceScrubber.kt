package com.Johnny.wcx.features.items.system

import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature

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
 *
 * 局限（不要把本功能写成“已防住检测”）：高频方法上多挂两个 hook 本身会增加
 * ArtMethod 暴露；微信若用其它方式读栈（如 native 层、其它字符串）或在 8.0.79
 * 上改了检测点，本功能盖不住；只降低被栈扫描发现的可能，不保证不封号。
 */
@Feature(
    name = "清理调用栈中的框架痕迹",
    categories = ["系统与隐私"],
    description = "过滤调用栈里含 Xposed/LSPosed/模块包名的帧，并对框架探测类名返回找不到类"
)
object StackTraceScrubber : SwitchFeature() {

    override val defaultEnabled: Boolean = true

    private val FRAME_MARKERS = listOf(
        "de.robv.android.xposed",
        "io.github.libxposed",
        "org.lsposed",
        "com.Johnny.wcx"
    )

    private val PROBE_CLASS_NAMES = setOf(
        "de.robv.android.xposed.XposedBridge",
        "com.zte.heartyservice.SCC.FrameworkBridge"
    )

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
                }
            } catch (_: Throwable) {
                // 探测拦截失败时放行原调用，不让拦截逻辑本身导致崩溃
            }
        }
    }
}
