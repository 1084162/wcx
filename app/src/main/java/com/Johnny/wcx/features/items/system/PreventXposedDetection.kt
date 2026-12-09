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
    // v7：默认改回关。v6 把它默认开之后，买家打开微信直接闪退、到不了登录界面；
    // v5（它默认关）同样有买家装完安全版到不了登录的报告，闪退根因尚未拿到真机
    // 日志，只能做代码级推断：v5→v6 唯一的行为改动就是本功能默认开，dex 独立
    // 核查（18 个 dex 全扫，两个串各自只命中 j3.a）证明查询目标是对的，问题
    // 出在 Hook 本身——enable() 有 runCatching 兜着，Java 层异常崩不了宿主，
    // 所以崩溃发生在 native hook 安装 / ART 层，静态分析证实不了、也修不了。
    // 结论：能打开的 App 比一个会闪退的功能重要，默认关回 false（恢复 v5 行
    // 为）；查询本身是对的，代码保留，用户可在设置里手动开启（诊断页如实显示
    // “未挂载”）。若将来拿到真机崩溃日志、定位到安装期问题再议默认开。
    // 残留风险：j3.c 里还有一条独立的 "Class ref in pre-verified class"
    // 异常信息检查，不走调用栈，本功能盖不住；服务端行为风控也藏不住。
    // 本功能只降客户端崩溃栈被认出的概率，不承诺不封号。
    override val defaultEnabled: Boolean = false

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
