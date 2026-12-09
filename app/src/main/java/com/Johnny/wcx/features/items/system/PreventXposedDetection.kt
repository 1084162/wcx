package com.Johnny.wcx.features.items.system

import android.content.Context
import androidx.compose.material3.Text
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger

@Feature(name = "禁止微信检测 Xposed", categories = ["系统与隐私"], description = "防止微信检测 Xposed 框架是否存在")
object PreventXposedDetection : SwitchFeature(), IResolveDex {
    // v6 实测修好（2026-12-09，静态分析官方微信 8.0.79 原包，18 个 dex 全扫）：
    // 微信 8.0.79 的 Java 层 Xposed 检测只有一个方法：
    //   com.tencent.mm.app.j3.a([Ljava/lang/StackTraceElement;)Z
    // 它扫调用栈找类名含 "de.robv.android.xposed.XposedBridge" 或
    // "com.zte.heartyservice.SCC.FrameworkBridge" 的帧，找到返回 true。
    // 全包 18 个 dex 里只有这一个方法用这两个串，DexKit 不会定位错。
    // 唯一活调用链：全局崩溃处理 l3.uncaughtException(Thread, Throwable)
    //   -> j3.c(Throwable)（TinkerCrashProtect）-> j3.a(stack)。
    // 崩溃时扫到 Xposed 只会打一条 "have xposed: just clean tinker" 日志并
    // 清掉 Tinker 热补丁，不直接封号；另一条调用（vv1/x$$d.a(File)I）无调用者，是死代码。
    // v5 说它定位不到是错的：v5 只给了一个串去匹配一个同时用了两个串的方法。
    // 另外核查过：8.0.79 的 dex 里没有任何 ArtMethod/入口校验检测
    // （无 ArtMethod、GetArtMethod、isHooked、detectHook、InlineHook 串），
    // 5 个主 native 库里也没有 Xposed/ArtMethod 串；"checkHook" 只是微信自己
    // 的信号处理 hook 安装守卫，不是反 hook 检测。所以直接 Hook j3.a 让它
    // 恒返回 false，与其它模块 Hook 同级风险，不会因此多出一个检测信号。
    // 残留风险：j3.c 里还有一条独立的 "Class ref in pre-verified class"
    // 异常信息检查，不走调用栈，本功能盖不住；服务端行为风控也藏不住。
    // 本功能只降客户端崩溃栈被认出的概率，不承诺不封号。
    override val defaultEnabled: Boolean = true

    private val methodCheckStackTraceElements by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.app")
        matcher {
            usingEqStrings(
                "de.robv.android.xposed.XposedBridge",
                "com.zte.heartyservice.SCC.FrameworkBridge"
            )
        }
    }

    @Volatile
    private var loggedHookFired = false

    /**
     * 自检：定位失败（placeholder）即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (methodCheckStackTraceElements.isPlaceholder) {
            "8.0.79 未找到目标方法，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        if (methodCheckStackTraceElements.isPlaceholder || HostInfo.isHostGooglePlay) {
            WeLogger.w(
                "PreventXposedDetection",
                "DexKit 定位失败（8.0.79 无目标方法），本功能未挂载"
            )
            return
        }

        methodCheckStackTraceElements.hookBefore {
            try {
                // 仅当原方法返回 boolean 时才设置 result = false，避免对非 boolean 方法（如 getInstance）造成 ClassCastException
                if (method is java.lang.reflect.Method) {
                    val returnType = (method as java.lang.reflect.Method).returnType
                    if (returnType == Boolean::class.javaPrimitiveType || returnType == java.lang.Boolean::class.java) {
                        result = false
                        // 挂载证据（只记一次）：真正拦住一次栈扫描才记，日志从未出现即本功能在该机上一次也没起作用。
                        if (!loggedHookFired) {
                            loggedHookFired = true
                            WeLogger.i("PreventXposedDetection", "blocked Xposed stack scan (j3.a -> false)")
                        }
                    }
                }
            } catch (e: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }

    override fun onBeforeToggle(newState: Boolean, context: Context): Boolean {
        if (newState && HostInfo.isHostGooglePlay) {
            showComposeDialog(context) {
                AlertDialogContent(
                    title = { Text("禁止微信检测 Xposed") },
                    text = {
                        Text("Google Play 版微信无此检测, 开启可能导致闪退, 已关闭功能!")
                    },
                    confirmButton = { TextButton(onDismiss) { Text("取消") } })
            }
            return false
        }

        return true
    }
}
