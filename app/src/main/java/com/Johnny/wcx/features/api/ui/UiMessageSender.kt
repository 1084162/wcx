package com.Johnny.wcx.features.api.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.Johnny.wcx.constants.PackageNames
import com.Johnny.wcx.utils.WeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * UI 模拟发送：像用户亲手操作一样发消息，而不是直接构造 NetScene 发请求。
 *
 * 路径：打开目标聊天（ChattingUI）→ 在输入栏填入文本 → 点「发送」按钮。
 * 消息最终走微信自己的发送管线（与用户手打发送同一条路），不直接调发送接口。
 *
 * 约束（最低风险实现的要求）：
 * - 发不出去就返回 false，绝不回退到直接发接口；
 * - 只能发文本；图片/语音/视频/文件走不了输入栏，不支持；
 * - 调用方负责限速与上限（见 [com.Johnny.wcx.utils.OutboundRateLimit]），
 *   本文件只做“怎么发”，不管“发多少”。
 */
object UiMessageSender {

    private const val TAG = "UiMessageSender"

    private const val OPEN_TIMEOUT_MS = 6_000L
    private const val SEND_BUTTON_TIMEOUT_MS = 3_000L
    private const val CLEAR_TIMEOUT_MS = 4_000L
    private const val POLL_MS = 200L

    /**
     * 当前前台是不是正在看 [wxId] 的聊天。
     *
     * 两道判断缺一不可：顶部 Activity 是聊天页（ChattingUI），且聊天页当前会话
     * 就是 [wxId]（WeCurrentConversationApi 跟踪 ChatFooter.setUserName）。
     * 只看会话名会误判（用户退回会话列表后会话名还留在上一个聊天）。
     *
     * Java 侧（红包引擎）也可调：[isInChat] 是 @JvmStatic。
     */
    @JvmStatic
    fun isInChat(wxId: String): Boolean {
        if (wxId.isBlank()) return false
        if (WeCurrentConversationApi.value != wxId) return false
        val top = topActivityOrNull() ?: return false
        return top.javaClass.name.contains("ChattingUI")
    }

    /**
     * 经 UI 发送一条文本。返回 true = 输入栏已清空（微信已接手发送），
     * false = 没发出去（聊天打不开 / 找不到输入栏或发送按钮 / 超时）。
     */
    suspend fun sendTextViaUi(context: Context, wxId: String, text: String): Boolean {
        if (wxId.isBlank() || text.isBlank()) return false

        if (!isInChat(wxId)) {
            openChat(context, wxId)
            if (!waitForChat(wxId)) {
                WeLogger.w(TAG, "open chat timeout for $wxId")
                return false
            }
        }

        val activity = topActivityOrNull()
        if (activity == null || !activity.javaClass.name.contains("ChattingUI")) {
            WeLogger.w(TAG, "top activity is not ChattingUI for $wxId")
            return false
        }

        val input = withContext(Dispatchers.Main) {
            findVisibleEditText(activity.window.decorView)
        } ?: run {
            WeLogger.w(TAG, "no visible input EditText in ChattingUI for $wxId")
            return false
        }

        withContext(Dispatchers.Main) {
            runCatching {
                input.setText(text)
                input.setSelection(text.length)
            }.onFailure { WeLogger.e(TAG, "setText failed", it) }
        }

        // 输入文本后发送按钮才会出现：在 IO 线程轮询（主线程不能 sleep，
        // 按钮的出现依赖主线程处理文本变化），找到后切回主线程点它。
        var clicked = false
        val btnDeadline = System.currentTimeMillis() + SEND_BUTTON_TIMEOUT_MS
        while (System.currentTimeMillis() < btnDeadline && !clicked) {
            val button = withContext(Dispatchers.Main) {
                findSendButton(activity.window.decorView)
            }
            if (button != null) {
                clicked = withContext(Dispatchers.Main) {
                    runCatching {
                        button.isShown && button.isEnabled && button.performClick()
                    }.getOrDefault(false)
                }
            } else {
                delay(POLL_MS)
            }
        }
        if (!clicked) {
            WeLogger.w(TAG, "send button not found/clickable for $wxId")
            return false
        }

        // 微信接手发送后会清空输入栏：以此为准确认发出。
        var cleared = false
        val clearDeadline = System.currentTimeMillis() + CLEAR_TIMEOUT_MS
        while (System.currentTimeMillis() < clearDeadline && !cleared) {
            cleared = withContext(Dispatchers.Main) {
                runCatching { input.text.isNullOrEmpty() }.getOrDefault(false)
            }
            if (!cleared) delay(POLL_MS)
        }
        if (!cleared) WeLogger.w(TAG, "input not cleared after send click for $wxId")
        return cleared
    }

    private fun openChat(context: Context, wxId: String) {
        runCatching {
            val intent = Intent().apply {
                setClassName(context.packageName, "${PackageNames.WECHAT}.ui.chatting.ChattingUI")
                putExtra("Chat_User", wxId)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { WeLogger.e(TAG, "open chat failed for $wxId", it) }
    }

    private suspend fun waitForChat(wxId: String): Boolean {
        val deadline = System.currentTimeMillis() + OPEN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (WeCurrentConversationApi.value == wxId) return true
            delay(POLL_MS)
        }
        return WeCurrentConversationApi.value == wxId
    }

    /** 最后一道兜底：ActivityThread.mActivities 里最近的一个 Activity。 */
    private fun topActivityOrNull(): Activity? = runCatching {
        val thread = Class.forName("android.app.ActivityThread")
            .getMethod("currentActivityThread")
            .invoke(null) ?: return@runCatching null
        val activities = thread.javaClass.getDeclaredField("mActivities")
            .apply { isAccessible = true }
            .get(thread) as? Map<*, *> ?: return@runCatching null
        activities.values.asSequence()
            .mapNotNull { record ->
                runCatching {
                    record?.javaClass?.getDeclaredField("activity")
                        ?.apply { isAccessible = true }
                        ?.get(record) as? Activity
                }.getOrNull()
            }
            .lastOrNull()
    }.getOrNull()

    private fun findVisibleEditText(root: View): EditText? {
        if (root is EditText && root.visibility == View.VISIBLE && root.width > 0) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findVisibleEditText(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findSendButton(root: View): TextView? {
        if (root is TextView && root.visibility == View.VISIBLE &&
            root.text?.toString() == "发送" && root.isClickable
        ) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findSendButton(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
