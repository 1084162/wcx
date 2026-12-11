package com.Johnny.wcx.features.core

import com.tencent.mm.ui.LauncherUI
import com.Johnny.wcx.constants.Preferences
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.cache.DexCacheManager
import com.Johnny.wcx.features.api.ui.WeSettingsInjector
import com.Johnny.wcx.license.LicenseManager
import com.Johnny.wcx.ui.content.DexResolver
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.TargetProcesses
import com.Johnny.wcx.utils.VersionCompat
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

object FeaturesLoader {

    private const val TAG = "FeaturesLoader"

    fun loadFeatures() {
        // 语音版（daimeng-voice）：只加载设置入口 + 9 个防封开关，其余功能
        // 不启动。卡密门禁在下面原样保留，未激活时同样只留设置入口。
        val allFeatures = FeaturesProvider.ALL_HOOK_ITEMS.filter { VoiceEdition.isVoiceOnlyFeature(it) }
        val allDexItems = allFeatures.filterIsInstance<IResolveDex>()

        // v8：缓存有效性计算本身可能抛（如 cacheDir 创建 IO 失败），原来会直接打断
        // 整个 loadFeatures、所有功能都不启动。失败时降级为“全部过期”，走正常
        // 的修复流程（Dex 重扫），而不是静默全灭。
        val outdatedItems = runCatching { DexCacheManager.getOutdatedItems(allDexItems) }
            .onFailure { WeLogger.e(TAG, "failed to check cache validity, treating all as outdated", it) }
            .getOrDefault(allDexItems)
        val validItems = allDexItems - outdatedItems.toSet()

        if (outdatedItems.isNotEmpty())
            WeLogger.i(TAG, "found ${validItems.size} valid items, ${outdatedItems.size} outdated items")

        // Load what we can from cache. Items with *some* missing keys are still partially loaded —
        // their valid delegates work immediately; only the item itself is queued for re-resolution.
        val cacheFailedItems = loadDescriptorsFromCache(validItems)
        val allBrokenItems = (outdatedItems + cacheFailedItems).distinct()

        if (allBrokenItems.isNotEmpty())
            handleBrokenItems(allBrokenItems, allDexItems.size)

        val startedFeatures = mutableListOf<BaseFeature>()
        // 呆萌定制门禁总开关（WCX 正式加载链的唯一集中点）：未激活 / 过期时
        // 不启动任何功能挂钩，只保留设置入口（WeSettingsInjector），让用户
        // 还能进设置页打开卡密激活。激活后需重启微信生效。
        val licensed = runCatching { LicenseManager.isLicensed(HostInfo.application) }
            .getOrDefault(false)
        if (!licensed) {
            WeLogger.i(TAG, "license gate: 未激活或已过期，只保留设置入口")
        }
        val elapsed = measureTime {
            allFeatures.forEach { feature ->
                val isBroken = feature is IResolveDex && allBrokenItems.contains(feature)

                // 当前微信版本已不支持的功能（微信把这部分实现删掉了）：完全不启动，
                // 即便旧配置里开关仍是开着的。unavailableReason 必须是稳定判定（版本号），
                // 不能用 DexKit 解析状态——解析未完成时同样为 true，会误跳过。
                if (feature is SwitchFeature && feature.unavailableReason != null) {
                    WeLogger.i(TAG, "skipping ${feature.name} — 当前微信版本不支持：${feature.unavailableReason}")
                    return@forEach
                }

                if (isBroken && feature !is WeSettingsInjector) {
                    WeLogger.w(TAG, "skipping ${feature.name} — incomplete cache, awaiting re-resolution")
                    return@forEach
                }

                if (!licensed && feature !is WeSettingsInjector) {
                    WeLogger.i(TAG, "skipping ${feature.name} — 未激活，卡密门禁")
                    return@forEach
                }

                // 单个 feature 启动失败绝不能中断整轮加载：之前没有隔离，任何一个 feature
                // 在 startup() 里抛异常，排在它后面的功能（含各类 API 服务）就全都不会启动，
                // 表现成「开关是开的但功能没反应」。
                runCatching { feature.startup() }
                    .onSuccess { startedFeatures += feature }
                    .onFailure { WeLogger.e(TAG, "startup failed for ${feature.displayName}", it) }
            }
        }
        WeLogger.i(TAG, "enabling all hook items took $elapsed")

        // 装载完成 → 回主线程，让「对已存在的宿主 UI 补挂」的功能补一次（见 ILateAttach）。
        // v349 把装载挪到后台线程后，冷启动时聊天页等界面可能先于 hook 建好，
        // 悬浮输入框 / 悬浮标题栏这类样式型功能会错过创建时机（表现为默认样式，
        // 杀掉微信重开或等下一次布局 / onResume 才恢复）。
        if (TargetProcesses.isInMain) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                startedFeatures.forEach { feature ->
                    if (feature is ILateAttach) {
                        runCatching { feature.onLoaderReady() }
                            .onFailure { WeLogger.e(TAG, "onLoaderReady failed for ${feature.displayName}", it) }
                    }
                }
            }
        }

        if (TargetProcesses.isInMain && Preferences.showStartupToast) {
            // v8：Toast 本身也可能抛（如无可用 Activity），包住，别让最后一行
            // 把整轮已装好的功能判定为失败。
            runCatching { showToast("呆萌定制加载成功!") }
                .onFailure { WeLogger.e(TAG, "startup toast failed", it) }
        }
    }

    // ---------------------------------------------------------------------------

    /**
     * 逐委托从缓存恢复状态。
     *
     * - 某个委托的 key 缺失 → 其他委托不受影响，仍正常加载。
     * - 有任意 key 缺失的 item 加入返回列表，等待 DexKit 重新扫描。
     * - 缓存文件整体读取失败 → 删除损坏文件，整个 item 加入返回列表。
     */
    private fun loadDescriptorsFromCache(items: List<IResolveDex>): List<IResolveDex> {
        val failedItems = mutableListOf<IResolveDex>()

        for (item in items) {
            val path = (item as BaseFeature).displayName
            try {
                val cache = DexCacheManager.loadItemCache(item)
                if (cache == null) {
                    WeLogger.w(TAG, "cache missing for $path")
                    failedItems += item
                    continue
                }

                // loadFromCache 逐委托加载；返回未命中的 key 集合
                val missingKeys = item.loadFromCache(cache)
                if (missingKeys.isNotEmpty()) {
                    val total = item.dexDelegates.size
                    val loaded = total - missingKeys.size
                    WeLogger.w(TAG, "$path: loaded $loaded/$total delegates from cache, missing: $missingKeys")
                    failedItems += item
                    // 已命中的委托此时已经可用；hook 仍然跳过（见 loadFeatures），
                    // 等 DexKit 把缺失的部分补齐、cache 更新后下次启动即完整。
                }
            } catch (e: Throwable) {
                // v8：捕 Throwable——Error（如解析时 OOM）也不得打断整轮缓存加载。
                WeLogger.e(TAG, "cache load failed for $path", e)
                runCatching { DexCacheManager.deleteCache(path) }
                failedItems += item
            }
        }

        return failedItems
    }

    private fun handleBrokenItems(brokenItems: List<IResolveDex>, totalResolvable: Int) {
        if (Preferences.noDexResolve) return
        if (!TargetProcesses.isInMain) return

        // 版本兼容性检测：大量 Hook 失效时输出警告日志并提示用户。
        //
        // 必须先排除「首次启动」：微信升级/清数据后的第一次启动没有任何 Dex 缓存，
        // 所有委托都会因为「缺缓存」进 brokenItems —— 这不是「功能没适配」，
        // 之前会把这种情况误报成「当前微信版本部分功能暂未适配」，一装完模块就吓用户一跳。
        // 语音版：totalResolvable 是白名单内的可解析项数（调用方传入），
        // 不是全量 ALL_HOOK_ITEMS，否则首次启动的判定会误报。
        val coldStartWithoutCache = totalResolvable > 0 && brokenItems.size >= totalResolvable
        if (coldStartWithoutCache) {
            WeLogger.i(TAG, "首次启动无 Dex 缓存（${brokenItems.size}/$totalResolvable），跳过版本兼容性提示")
        } else {
            try {
                val (compatible, message) = VersionCompat.checkCompatibility(brokenItems.size, totalResolvable)
                if (!compatible) {
                    WeLogger.w(TAG, "版本兼容性警告: $message")
                    showToast("当前微信版本部分功能暂未适配，等待模块更新")
                } else {
                    WeLogger.i(TAG, "版本兼容性: $message")
                }
            } catch (e: Throwable) {
                WeLogger.e(TAG, "版本兼容性检测异常", e)
            }
        }

        WeLogger.i(TAG, "launching background coroutine to repair ${brokenItems.size} items")

        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            var activity = LauncherUI.getInstance()
            var waited = 0L
            while (activity == null && waited < 30_000L) {
                delay(1_000.milliseconds)
                waited += 1_000
                activity = LauncherUI.getInstance()
            }

            if (activity == null) {
                WeLogger.w(TAG, "no LauncherUI available for dex-repair dialog; skipping")
                return@launch
            }

            val boundActivity = activity
            // v8：showComposeDialog 本身可能抛（如 Activity 正在销毁时 BadToken），
            // 必须包住——否则异常逃出 launch 协程走默认处理器，等同未捕获异常。
            // 弹不出只记日志，不影响已加载的功能。
            runCatching {
                withContext(Dispatchers.Main) {
                    showComposeDialog(boundActivity, directlyDismissable = false) {
                        DexResolver(
                            boundActivity,
                            brokenItems,
                            MainScope(),
                            onDismiss
                        )
                    }
                }
            }.onFailure { WeLogger.e(TAG, "failed to show dex-repair dialog", it) }
        }
    }
}
