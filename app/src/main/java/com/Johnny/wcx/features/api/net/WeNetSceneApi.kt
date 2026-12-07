package com.Johnny.wcx.features.api.net

import android.os.Looper
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.ApiFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.WeLogger
import kotlin.random.Random

@Feature(name = "NetScene 服务", categories = ["API"], description = "提供 NetScene 发送能力")
object WeNetSceneApi : ApiFeature(), IResolveDex {

    /**
     * 直发总闸（默认开，见下）。关掉后所有经本接口的直接入队一律拒绝并返回 false。
     *
     * 为什么默认开、而不是默认关：模块自有的 WeMessageApi / WeContactApi /
     * WeGroupApi / WePaymentApi / WeTransferApi 全部经 sendNetScene 入队，包括
     * 用户手动触发的撤回、删好友、查标签等正常操作；默认关会静默破坏这些功能，
     * 且本接口没有设置页开关可供用户再打开。真正做到“默认不对普通功能开放”，
     * 需要把发消息/加好友等业务操作逐个迁到 UI 模拟或本地 DB + 官方调用链，
     * 那是后续的大改动（已列入防封汇报的剩余工作），这里先做能安全做的收敛：
     * 总闸 + 限频抖动 + 逐条日志。
     */
    private var directSendAllowed by WePrefs.prefOption("netscene_direct_send_allowed", true)

    fun setDirectSendAllowed(allowed: Boolean) {
        directSendAllowed = allowed
    }

    /** 直发限频：两次入队之间至少 200ms，另加 0–200ms 随机抖动，避免固定间隔。 */
    private const val MIN_DIRECT_SEND_INTERVAL_MS = 200L

    @Volatile
    private var lastDirectSendAt = 0L

    /**
     * 把 netScene 交给微信的网络队列。
     *
     * @return false 表示没能入队（微信 NetSceneQueue 对「同类型任务」有 forbid 机制，
     *         正在等待/运行时会直接拒绝）。调用方必须检查返回值，否则会以为请求已发出、
     *         一直等到超时才判失败。
     */
    fun sendNetScene(netScene: Any): Boolean {
        if (!directSendAllowed) {
            WeLogger.w(TAG, "direct NetScene send blocked by gate: ${netScene.javaClass.name}")
            return false
        }
        throttleDirectSend()
        WeLogger.d(TAG, "sendNetScene: ${netScene.javaClass.name}")
        return runCatching {
            val queue = classMmKernel.clazz.reflekt()
                .firstMethod {
                    returnType = methodAddNetSceneToQueue.method.declaringClass
                }.invokeStatic() ?: return false
            val ret = methodAddNetSceneToQueue.method.invoke(queue, netScene, 0)
            // 方法是 boolean 时按返回值判断，非法/void 时按「已入队」处理
            ret as? Boolean ?: true
        }.getOrElse {
            WeLogger.e(TAG, "sendNetScene 失败：${netScene.javaClass.name}", it)
            false
        }
    }

    private fun throttleDirectSend() {
        val waitMs = synchronized(this) {
            val now = System.currentTimeMillis()
            val interval = MIN_DIRECT_SEND_INTERVAL_MS + Random.nextLong(0L, 201L)
            val wait = (interval - (now - lastDirectSendAt)).coerceAtLeast(0L)
            lastDirectSendAt = now + wait
            wait
        }
        // 主线程上不睡（避免卡界面）；后台线程按抖动后的间隔等一等再发。
        if (waitMs > 0 && Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { Thread.sleep(waitMs) }
        }
    }

    private const val TAG = "WCX:NetSceneApi"

    val classMmKernel by dexClass {
        matcher {
            usingEqStrings("MicroMsg.MMKernel", "Kernel not null, has initialized.")
        }
    }

    val methodAddNetSceneToQueue by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.NetSceneQueue", "forbid in waiting: type=", "forbid in running: type=")
        }
    }
}
