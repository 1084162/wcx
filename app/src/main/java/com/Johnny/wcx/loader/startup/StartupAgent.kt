package com.Johnny.wcx.loader.startup

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import dev.ujhhgtg.reflekt.utils.ReflectionClassLoader
import com.Johnny.wcx.loader.abc.IHookBridge
import com.Johnny.wcx.loader.abc.ILoaderService
import com.Johnny.wcx.loader.utils.HybridClassLoader
import com.Johnny.wcx.loader.utils.NativeLoader
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.lang.reflect.Field
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

object StartupAgent {

    private const val TAG = "StartupAgent"

    private var initialized = false

    @OptIn(ExperimentalPathApi::class)
    fun startup(
        loaderService: ILoaderService,
        hookBridge: IHookBridge?,
        modulePath: String,
        application: Application
    ) {
        if (initialized) return
        initialized = true

        val realClassLoader = application.baseContext.classLoader
        HybridClassLoader.hostClassLoader = realClassLoader
        ReflectionClassLoader.value = realClassLoader
        StartupInfo.loaderService = loaderService
        StartupInfo.hookBridge = hookBridge

        // v8（任务⑥）：startup() 本身已被 callApplicationOnCreate 回调的 runCatching
        // 包住，抛错不会崩主线程，但任一步骤抛错会跳过后面的 WeLauncher.init，等于
        // 模块静默全灭。各步骤单独包起来，某步失败只记日志、继续往下走。
        runCatching { ensureHiddenApiAccess() }
            .onFailure { WeLogger.e(TAG, "ensureHiddenApiAccess failed", it) }
        runCatching { checkWriteXorExecuteForModulePath(modulePath) }
            .onFailure { WeLogger.e(TAG, "checkWriteXorExecuteForModulePath failed", it) }

        runCatching { HostInfo.init(application) }
            .onFailure { WeLogger.e(TAG, "HostInfo.init failed", it) }
        runCatching { NativeLoader.init(application) }
            .onFailure { WeLogger.e(TAG, "NativeLoader.init failed", it) }
        // FIXME: some people have hiding on, which causes false positives in signature verifier
//        SignatureVerifier.verify(application)
        WeLauncher.init(application)

        runCatching {
            application.dataDir.toPath().resolve("app_qqprotect").deleteRecursively()
        }.onFailure { WeLogger.e(TAG, "failed to delete app_qqprotect", it) }
    }

    private fun checkWriteXorExecuteForModulePath(modulePath: String) {
        val moduleFile = File(modulePath)
        if (moduleFile.canWrite()) {
            WeLogger.w(TAG, "module path is writable: $modulePath\nThis may cause issues on Android 15+, please check your Xposed framework")
        }
    }

    private fun ensureHiddenApiAccess() {
        if (!isHiddenApiAccessible()) {
            WeLogger.w(
                TAG,
                "hidden api is not accessible, SDK_INT is ${Build.VERSION.SDK_INT}"
            )
            HiddenApiBypass.setHiddenApiExemptions("L")
        }
    }

    @SuppressLint("BlockedPrivateApi", "PrivateApi")
    fun isHiddenApiAccessible(): Boolean {
        val kContextImpl = runCatching {
            Class.forName("android.app.ContextImpl")
        }.getOrElse { return false }

        var mActivityToken: Field? = null
        var mToken: Field? = null

        try {
            mActivityToken = kContextImpl.getDeclaredField("mActivityToken")
        } catch (_: NoSuchFieldException) {
        }
        try {
            mToken = kContextImpl.getDeclaredField("mToken")
        } catch (_: NoSuchFieldException) {
        }

        return mActivityToken != null || mToken != null
    }
}
