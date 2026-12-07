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
    // 防封收敛：已改默认关。两点原因：① 8.0.79 底包实测核查——目标字符串
    // "com.zte.heartyservice.SCC.FrameworkBridge" 在整个 dex 里只出现一次且无任何
    // 方法引用它，DexKit 定位不到，allowFailure 后是静默不生效的空开关；
    // ② 它的手法（强行改检测方法的返回值）正是 ArtMethod/入口字节校验能发现的
    // 伪造模式。代码保留（若将来定位到 8.0.79 的新检测点可再接），诊断页会显示
    // “未挂载”，不要把它当成已生效的防护。
    override val defaultEnabled: Boolean = false

    private val methodCheckStackTraceElements by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.app")
        matcher {
            usingEqStrings("com.zte.heartyservice.SCC.FrameworkBridge")
        }
    }

    /**
     * 自检：定位失败（placeholder）即确认未挂载，诊断页列为“开着但没生效”。
     * 8.0.79 上定位不到是已核实的事实，不是偶发失败。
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
