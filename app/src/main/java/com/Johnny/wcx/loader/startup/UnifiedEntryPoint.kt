package com.Johnny.wcx.loader.startup

import android.app.Application
import android.content.Context
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.toClass
import com.Johnny.wcx.loader.abc.IHookBridge
import com.Johnny.wcx.loader.abc.ILoaderService
import com.Johnny.wcx.loader.utils.HybridClassLoader
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.hookAfterDirectly
import com.Johnny.wcx.utils.reflection.ClassLoaders

object UnifiedEntryPoint {

    private const val TAG = "UnifiedEntryPoint"

    fun entry(
        loaderService: ILoaderService,
        hookBridge: IHookBridge?,
        initialClassLoader: ClassLoader,
        modulePath: String
    ) {
        val self = ClassLoaders.MODULE
        val selfParent = self.parent
        // v8 加固：安装段（HybridClassLoader 接管 + attachBaseContext hook 注册）包
        // try/catch。注册本身失败只记日志，绝不能把异常抛回给调用方（ModuleLoader
        // 虽包了 runCatching，但这里一旦抛错等于启动链还没开始就全断）。
        // 注意与 AGENTS.md 约定的区分：这里包的是安装/注册调用点，不是 Hook 回调体
        // （HookAction 回调体仍按约定不包 try-catch）；下面 attachBaseContext 回调
        // 体内的 callApplicationOnCreate hook 注册同样是安装段，也包起来——它若抛错
        // 会直接透传进微信 Application.attachBaseContext，造成主线程未捕获 Java
        // 异常，这正是 v8 嫌疑②的崩溃路径。回调体内真正的业务（StartupAgent.startup）
        // 原本就包在 runCatching 里，保持不动。
        runCatching {
            HybridClassLoader.moduleParentClassLoader = selfParent
            self.reflekt()
                .firstField { name = "parent"; superclass() }
                .set(HybridClassLoader)

            WeLogger.d(TAG, "hooking Application.attachBaseContext")

            "com.tencent.mm.app.Application".toClass(initialClassLoader).reflekt()
                .firstMethod { name = "attachBaseContext" }
                .hookAfterDirectly {
                    WeLogger.d(TAG, "Application.attachBaseContext invoked, hooking Instrumentation.callApplicationOnCreate")
                    // v8 加固：安装段包 try/catch，失败只记日志、不透传进 attachBaseContext。
                    runCatching {
                        val currentClassLoader = (thisObject as Context).classLoader
                        "android.app.Instrumentation".toClass(currentClassLoader).reflekt()
                            .firstMethod("callApplicationOnCreate").hookAfterDirectly {
                                WeLogger.d(TAG, "Instrumentation.callApplicationOnCreate invoked, running StartupAgent")
                                runCatching {
                                    StartupAgent.startup(
                                        loaderService,
                                        hookBridge,
                                        modulePath,
                                        args[0] as Application
                                    )
                                }.onFailure { WeLogger.e(TAG, "StartupAgent failed", it) }
                            }
                    }.onFailure { WeLogger.e(TAG, "failed to hook callApplicationOnCreate", it) }
                }
        }.onFailure { WeLogger.e(TAG, "failed to hook attachBaseContext", it) }
    }
}
