package com.Johnny.wcx.features.items.system

import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import dev.ujhhgtg.reflekt.reflekt
import org.json.JSONArray
import org.json.JSONObject

/**
 * 支付前置数据清理（实验性，默认关闭，需在设置里手动开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * 支付前，微信会把一整套本地环境数据（“前置数据”/pre-data）聚合成 JSON
 * 发给服务端，里面含多项环境信号：
 * - `Lcom/tencent/liteapp/framework/dynamic_module/WeixinPayService$Companion;`
 *   `->aggregatePayPreDataInternal(Z)Lorg/json/JSONObject;`（classes14.dex）：
 *   顶层就有 `"isRoot"`、`"adbEnable"` 两个键，另有 `nativeNetworkInfo`、
 *   `extendInfo` 等嵌套对象（D15 的 is_vpn / proxy 就在 extendInfo 里，
 *   D21 的截屏状态、D20 的无障碍列表也可能出现在这棵 JSON 树里）。
 * - `Lcom/tencent/mm/plugin/pay/kit/n0;->b(Landroid/content/Context;)Lorg/json/JSONObject;`
 *   （classes13.dex）：支付 kit 的本地前置数据聚合，同样含 root / VPN /
 *   网络等环境字段。
 * - `Lcom/tencent/kinda/framework/app/WxpayKitWeixinPayBridge;`
 *   `->getAccessibilityServiceLocal()Ljava/lang/String;`（classes14.dex）：
 *   返回 `{"serviceList": [{"serviceName": ...}]}`（再包一层 ok 壳），
 *   是无障碍服务列表进入支付前置数据的源头之一（D20）。
 *
 * 本功能的办法是在聚合层统一清（不逐个改数据源）：
 * 1. 两个聚合方法用 hookAfter，在返回的 JSONObject 上原地递归清——
 *    只改敏感键的值（布尔 true → false、数字非 0 → 0、字符串 "true" →
 *    "false"、其它非空字符串 → ""、非空数组 → 空数组），其它键、其它结构
 *    一律不动；原地改的是方法返回的同一个对象，不替换引用。
 * 2. 无障碍列表源头用 hookAfter，把返回的 JSON 字符串里 `serviceList`
 *    置空数组再写回。
 * 3. 全部操作包在 try/catch 里：任何一步失败（解析失败、类型不对、key
 *    不存在）都保留原值、绝不抛异常、绝不破坏支付流程。
 *
 * D06（支付请求里的 isRoot）已核实不需要再 Hook：q63/a 的两个实现
 * `Ln63/l0;->isRoot()Z` 与 `Ln63/p1;->isRoot()Z` 在 8.0.79 原包里本身就
 * 是 `return false`（各 2 条指令），KindaDeviceServiceImpl.isRoot() 也只是
 * 透传 q63/a——整条 isRoot 链在官方包里本来就报 false。剩下的 IsRoot 来源
 * 是 WCProbe 原生 `q()`（nd5/m85.toJSON），那是协议包签名器的一部分，
 * 绝对不能动，本功能也不动它。
 *
 * 为什么默认关：
 * 1. 这是伪造上报给服务端的数据。服务端若拿其它信号交叉验证，反而可能更
 *    可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. **支付未实测验证**：没有任何真机能测支付是否仍成功。本功能设计上是
 *    fail-safe（只改环境信号键、不动金额/订单/签名字段，失败保留原值），
 *    但“支付流程本身不受影响”这一点未经真机验证；开启后请先用小额支付
 *    自测，确认能正常付款再长期开。
 *
 * 残留风险：WCProbe 原生指纹、登录签名哈希、SOTER 硬件证明、服务端行为
 * 风控一律盖不住；支付请求构造器里除 isRoot 外的其它环境字段若走其它通道
 * 上报，不受本功能影响；不承诺不封号。
 */
@Feature(
    name = "支付前置数据清理（实验性）",
    categories = ["系统与隐私"],
    description = "支付前清理前置数据里的环境信号（isRoot/adbEnable/is_vpn/proxy/无障碍列表/截屏状态）。默认关闭；失败时保留原值、绝不破坏支付。支付未实测验证，开启后请先小额自测，需重启微信后生效。"
)
object PayPreDataCleaner : SwitchFeature(), IResolveDex {

    // 默认关（见文件头注释）：伪造上报 + 无真机验证 + 支付未实测，只做 opt-in。
    override val defaultEnabled: Boolean = false

    private const val TAG = "PayPreDataCleaner"

    /** 敏感键名（小写包含匹配）：环境信号类字段。 */
    private val SENSITIVE_SUBSTRINGS = listOf(
        "isroot", "adbenable",
        "is_vpn", "isvpn", "vpn",
        "proxy",
        "accessibility", "servicelist",
        "isscreencaptured", "screen_captured", "screencaptured",
        "mock_location", "isdebugger",
    )

    // WeixinPayService$Companion（类名精确匹配；$ 在 Kotlin 字符串里用 $$ 原始串）。
    private val classWeixinPayCompanion by dexClass(allowFailure = true) {
        matcher {
            className = $$"com.tencent.liteapp.framework.dynamic_module.WeixinPayService$Companion"
        }
    }

    // 支付 kit 前置数据聚合类 n0（类名精确匹配）。
    private val classPayKitPreData by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.mm.plugin.pay.kit.n0"
        }
    }

    // Kinda 支付桥（无障碍列表源头，类名精确匹配）。
    private val classWxpayBridge by dexClass(allowFailure = true) {
        matcher {
            className = "com.tencent.kinda.framework.app.WxpayKitWeixinPayBridge"
        }
    }

    @Volatile
    private var loggedAggregate = false

    @Volatile
    private var loggedPayKit = false

    @Volatile
    private var loggedBridge = false

    /**
     * 自检：任一目标类定位失败即确认未完全挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        val missing = buildList {
            if (classWeixinPayCompanion.isPlaceholder) add("WeixinPayService")
            if (classPayKitPreData.isPlaceholder) add("支付kit(n0)")
            if (classWxpayBridge.isPlaceholder) add("WxpayKit桥")
        }
        return if (missing.isEmpty()) {
            null
        } else {
            "8.0.79 未找到目标类（${missing.joinToString("、")}），未挂载（DexKit 定位失败）"
        }
    }

    override fun onEnable() {
        // 三个聚合点各自独立挂载：一个定位失败不影响其它两个。
        if (classWeixinPayCompanion.isPlaceholder) {
            WeLogger.w(TAG, "WeixinPayService\$Companion 定位失败，本项聚合点未挂载")
        } else {
            // aggregatePayPreDataInternal(Z)JSONObject：类内同名方法唯一。
            classWeixinPayCompanion.reflekt().firstMethod {
                name = "aggregatePayPreDataInternal"
            }.hookAfter {
                try {
                    val res = result
                    if (res is JSONObject && scrubJsonObject(res) && !loggedAggregate) {
                        loggedAggregate = true
                        WeLogger.i(TAG, "scrubbed WeixinPayService.aggregatePayPreDataInternal result")
                    }
                } catch (_: Throwable) {
                    // 兜底异常捕获：任何失败都保留原 JSONObject，绝不破坏支付
                }
            }
        }

        if (classPayKitPreData.isPlaceholder) {
            WeLogger.w(TAG, "支付kit n0 定位失败，本项聚合点未挂载")
        } else {
            // b(Context)JSONObject：类内同名方法唯一。
            classPayKitPreData.reflekt().firstMethod {
                name = "b"
            }.hookAfter {
                try {
                    val res = result
                    if (res is JSONObject && scrubJsonObject(res) && !loggedPayKit) {
                        loggedPayKit = true
                        WeLogger.i(TAG, "scrubbed PayKit n0.b result")
                    }
                } catch (_: Throwable) {
                    // 兜底异常捕获：任何失败都保留原 JSONObject，绝不破坏支付
                }
            }
        }

        if (classWxpayBridge.isPlaceholder) {
            WeLogger.w(TAG, "WxpayKitWeixinPayBridge 定位失败，无障碍列表源头未挂载")
        } else {
            // getAccessibilityServiceLocal()String：类内同名方法唯一。
            // 返回的是 JSON 字符串（ok 壳包着 {"serviceList": [...]}），
            // 解析、清 serviceList、再写回；解析失败则保留原字符串。
            classWxpayBridge.reflekt().firstMethod {
                name = "getAccessibilityServiceLocal"
            }.hookAfter {
                try {
                    val raw = result as? String ?: return@hookAfter
                    val scrubbed = scrubJsonString(raw) ?: return@hookAfter
                    result = scrubbed
                    if (!loggedBridge) {
                        loggedBridge = true
                        WeLogger.i(TAG, "scrubbed WxpayKitWeixinPayBridge.getAccessibilityServiceLocal result")
                    }
                } catch (_: Throwable) {
                    // 兜底异常捕获：任何失败都保留原字符串，绝不破坏支付
                }
            }
        }
    }

    // ----------------------------------------------------------------------------------
    // 递归清理：只改敏感键的叶子值，其它一律不动；任何异常都由调用方兜底。
    // ----------------------------------------------------------------------------------

    private fun isSensitiveKey(key: String): Boolean {
        val lower = key.lowercase()
        return SENSITIVE_SUBSTRINGS.any { lower.contains(it) }
    }

    /**
     * 递归清一个 JSONObject 里的敏感键。返回 true 表示改过东西。
     * 敏感键：布尔 true → false、数字非 0 → 0、字符串 "true" → "false"、
     * 其它非空字符串 → ""、非空数组 → 空数组、对象 → 递归清里面；
     * 非敏感键：只递归进子结构，不动本键的值。
     */
    private fun scrubJsonObject(json: JSONObject): Boolean {
        var changed = false
        // 快照 key 集合：边遍历边改 JSONObject 会抛 ConcurrentModificationException。
        val keys = try {
            json.keys().asSequence().toList()
        } catch (_: Throwable) {
            return false
        }
        for (key in keys) {
            val value = try {
                json.opt(key)
            } catch (_: Throwable) {
                continue
            }
            if (isSensitiveKey(key)) {
                try {
                    when (value) {
                        is JSONObject -> {
                            if (scrubJsonObject(value)) changed = true
                        }
                        is JSONArray -> {
                            if (value.length() > 0) {
                                json.put(key, JSONArray())
                                changed = true
                            }
                        }
                        is Boolean -> {
                            if (value) {
                                json.put(key, false)
                                changed = true
                            }
                        }
                        is Number -> {
                            if (value.toLong() != 0L) {
                                json.put(key, 0)
                                changed = true
                            }
                        }
                        is String -> {
                            when {
                                value.equals("true", ignoreCase = true) -> {
                                    json.put(key, "false")
                                    changed = true
                                }
                                value.isNotEmpty() -> {
                                    json.put(key, "")
                                    changed = true
                                }
                            }
                        }
                        JSONObject.NULL, null -> {
                            // 已是空值，不动。
                        }
                        else -> {
                            json.remove(key)
                            changed = true
                        }
                    }
                } catch (_: Throwable) {
                    // 单个 key 失败不影响其它 key。
                }
            } else {
                try {
                    when (value) {
                        is JSONObject -> {
                            if (scrubJsonObject(value)) changed = true
                        }
                        is JSONArray -> {
                            if (scrubJsonArray(value)) changed = true
                        }
                    }
                } catch (_: Throwable) {
                    // 单个分支失败不影响其它分支。
                }
            }
        }
        return changed
    }

    private fun scrubJsonArray(array: JSONArray): Boolean {
        var changed = false
        for (i in 0 until array.length()) {
            try {
                when (val element = array.opt(i)) {
                    is JSONObject -> {
                        if (scrubJsonObject(element)) changed = true
                    }
                    is JSONArray -> {
                        if (scrubJsonArray(element)) changed = true
                    }
                }
            } catch (_: Throwable) {
                // 单个元素失败不影响其它元素。
            }
        }
        return changed
    }

    /**
     * 清一个 JSON 字符串里的敏感键。改过则返回新字符串；没改过或解析失败
     * 返回 null（调用方保留原字符串）。
     */
    private fun scrubJsonString(raw: String): String? {
        return try {
            val json = JSONObject(raw)
            if (!scrubJsonObject(json)) return null
            json.toString()
        } catch (_: Throwable) {
            null
        }
    }
}
