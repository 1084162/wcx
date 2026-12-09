package com.Johnny.wcx.license

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import h.Hchat.preferences.HchatStorage
import com.Johnny.wcx.utils.WeLogger
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

/**
 * 呆萌定制卡密校验（模块端）。
 *
 * 租约模型：服务端签发租约 JSON + RSA-SHA256 签名，模块离线验签后放行。
 * 租约 JSON 字段（时间均为 Unix 秒）：
 *   { "device_id": "...", "product": "monthly|quarterly|yearly|lifetime",
 *     "card_expires_at": 1790000000, "lease_expires_at": 1780000000 }
 * 签名对象是按 key 排序后的规范 JSON（见 [canonicalJson]），签名算法 SHA256withRSA，
 * 公钥内嵌在下面（只含公钥，不含任何私钥）。
 *
 * 服务端约定（与服务端实现对齐）：
 *   入口域名不写死：GET https://bito.li/dmmwU 跟随重定向拿到当前隧道域名，
 *   再 POST {隧道}/wx/activate {card_key, device_id} 取租约，
 *   POST {隧道}/wx/validate {device_id} 续租约。
 *   两个接口成功时都返回 {"lease": {…四字段…}, "signature": "<Base64>"}，
 *   其中 lease 也可以是 JSON 字符串形式。
 *
 * 存储：HchatStorage（FastKV，文件在宿主 dataDir/Hchat/ 下），与 ConfigStore 的
 * 功能配置同一套存取方式；设置页与微信进程同处一个进程，读写同一份文件，
 * 且不需要等 MMKV 初始化（模块早期 hook 时点也能读）。
 *
 * 激活后需重启微信，门禁才生效；液态玻璃默认关闭，需在设置里手动开启，开启后重启生效；
 * 过期后功能暂停，液态玻璃关闭（玻璃默认关：部分机型/GPU 扛不住启动时的玻璃渲染会闪退）。
 */
object LicenseManager {

    private const val TAG = "DaimengLicense"
    private const val PREFS_NAME = "daimeng_license"

    private const val KEY_LEASE_JSON = "lease_json"
    private const val KEY_SIGNATURE = "lease_signature"
    private const val KEY_CARD_KEY = "card_key"
    private const val KEY_DEVICE_ID_FALLBACK = "device_id_fallback"
    private const val KEY_LAST_VALIDATE_AT = "last_validate_at"
    private const val KEY_LAST_SERVER_BASE = "last_server_base"

    /** 首次激活时间（毫秒）：只在第一次激活时记，续租/重激活不刷新。 */
    private const val KEY_FIRST_ACTIVATED_AT = "first_activated_at"

    /** 养号期：首次激活后 7 天内只开本地功能，抢红包禁用。 */
    const val NURTURING_PERIOD_MS = 7L * 24 * 60 * 60 * 1000

    /** 液态玻璃用户开关：默认关闭，用户在设置 → 界面里手动开启。激活不再自动开玻璃。 */
    private const val KEY_LIQUID_GLASS_ENABLED = "liquid_glass_enabled"

    /** 短链手动跟随的最大跳数（bito.li 一跳 + 隧道根路径到 /login 一跳，通常 2 跳）。 */
    private const val MAX_REDIRECTS = 5

    /** 断网宽限期：租约过期后 7 天内仍放行，超期降级。 */
    const val GRACE_PERIOD_MS = 7L * 24 * 60 * 60 * 1000

    /** 服务端短链入口：每次联网都重新解析；解析失败时用上次成功的 base 兜底，不写死隧道地址。 */
    const val SHORT_LINK_ENTRY = "https://bito.li/dmmwU"

    /**
     * 离线验签用 RSA 公钥（单行 Base64，X.509 SPKI，SHA256withRSA）。
     * 只用于验证服务端签名；卡密本身不在模块端做任何判断。
     */
    private const val PUBLIC_KEY_B64 =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAqh2YDaucENWGYMtMW8bxlizMWBDTrux5/HPSyoybk1K9JCdip0My+Gr+MmOb/Kab0rhvt90+vN56hLfdAAp4N1dRfOWECjDGf27CDID6mO7p3aPeNdc+/9As9MB38VaAT4VetosPydsoZQQX0Nbu07ITv0UNRG+OxzDE/UmMk2kD+qEGsAr3lLA3naFfaFHRNxAKBEq1CBgIXThjw+aIyazQsOiLvs9hZreJaoVNWDY9Y6D7z3CqIJzbZblECy0TZkPPKW7kHY+/hrnKiuCFnfpU5/p3/kp6MvLNiFqLzLNXTsMhWN5GMNynsY+RMEsIBEA7bqptsU3RufRd7U1tuwIDAQAB"

    data class Lease(
        val deviceId: String,
        val product: String,
        val cardExpiresAtSec: Long,
        val leaseExpiresAtSec: Long,
    ) {
        val cardExpiresAtMs: Long get() = cardExpiresAtSec * 1000
        val leaseExpiresAtMs: Long get() = leaseExpiresAtSec * 1000
    }

    enum class Status {
        NOT_ACTIVATED, ACTIVE, GRACE, EXPIRED, INVALID_SIGNATURE, DEVICE_MISMATCH;

        val label: String
            get() = when (this) {
                NOT_ACTIVATED -> "未激活"
                ACTIVE -> "已激活"
                GRACE -> "已激活（断网宽限期）"
                EXPIRED -> "已过期，请续费"
                INVALID_SIGNATURE -> "租约签名无效"
                DEVICE_MISMATCH -> "租约与本设备不符"
            }
    }

    sealed interface ActivateResult {
        data class Success(val lease: Lease) : ActivateResult
        data class Failure(val message: String) : ActivateResult
    }

    // ------------------------------------------------------------------
    // 存储
    // ------------------------------------------------------------------

    private fun prefs(context: Context) =
        HchatStorage.preferences(context.applicationContext ?: context, PREFS_NAME)

    @JvmStatic
    fun currentLease(context: Context?): Lease? {
        if (context == null) return null
        return runCatching {
            val json = prefs(context).getString(KEY_LEASE_JSON, null) ?: return null
            parseLease(json)
        }.getOrNull()
    }

    @JvmStatic
    fun storedCardKey(context: Context?): String? {
        if (context == null) return null
        return runCatching { prefs(context).getString(KEY_CARD_KEY, null) }.getOrNull()
    }

    /** 液态玻璃用户开关（默认 false）：只在设置里手动改，不随激活自动变。 */
    @JvmStatic
    fun isLiquidGlassEnabled(context: Context?): Boolean {
        if (context == null) return false
        return runCatching { prefs(context).getBoolean(KEY_LIQUID_GLASS_ENABLED, false) }
            .getOrDefault(false)
    }

    fun setLiquidGlassEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIQUID_GLASS_ENABLED, enabled).apply()
    }

    fun saveLease(context: Context, leaseJson: String, signature: String, cardKey: String?) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val firstActivated = p.getLong(KEY_FIRST_ACTIVATED_AT, 0L)
        p.edit()
            .putString(KEY_LEASE_JSON, leaseJson)
            .putString(KEY_SIGNATURE, signature)
            .apply {
                if (cardKey != null) putString(KEY_CARD_KEY, cardKey)
                putLong(KEY_LAST_VALIDATE_AT, now)
                // 养号期：只在首次激活时记一次；续租不刷新，养号期只走一回。
                if (firstActivated <= 0L) putLong(KEY_FIRST_ACTIVATED_AT, now)
            }.apply()
    }

    @JvmStatic
    fun clear(context: Context) {
        runCatching {
            prefs(context).edit()
                .remove(KEY_LEASE_JSON)
                .remove(KEY_SIGNATURE)
                .remove(KEY_CARD_KEY)
                .remove(KEY_LAST_VALIDATE_AT)
                .remove(KEY_FIRST_ACTIVATED_AT)
                .apply()
        }
    }

    // ------------------------------------------------------------------
    // 设备标识：Android ID，取不到时用一次生成并持久化的随机 UUID。
    // 同一设备多次取到同一值；换机/双清后会变，需重新激活。
    // ------------------------------------------------------------------

    @JvmStatic
    fun deviceId(context: Context?): String {
        if (context == null) return "unknown"
        return runCatching {
            val androidId = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ANDROID_ID,
            )
            if (!androidId.isNullOrBlank() && androidId != "9774d56d682e549c") return androidId
            val p = prefs(context)
            var fallback = p.getString(KEY_DEVICE_ID_FALLBACK, null)
            if (fallback.isNullOrBlank()) {
                fallback = UUID.randomUUID().toString()
                p.edit().putString(KEY_DEVICE_ID_FALLBACK, fallback).apply()
            }
            fallback
        }.getOrDefault("unknown")
    }

    // ------------------------------------------------------------------
    // 验签：签名对象是按 key 排序后的规范 JSON。
    // 规范形式（字段按字母序，数字不加引号，字符串用标准 JSON 转义）：
    // {"card_expires_at":1790000000,"device_id":"…","lease_expires_at":1780000000,"product":"monthly"}
    // ------------------------------------------------------------------

    fun canonicalJson(lease: Lease): String {
        val sb = StringBuilder()
        sb.append("{\"card_expires_at\":").append(lease.cardExpiresAtSec)
        sb.append(",\"device_id\":").append(JSONObject.quote(lease.deviceId))
        sb.append(",\"lease_expires_at\":").append(lease.leaseExpiresAtSec)
        sb.append(",\"product\":").append(JSONObject.quote(lease.product))
        sb.append("}")
        return sb.toString()
    }

    fun parseLease(jsonText: String): Lease? {
        return runCatching {
            val o = JSONObject(jsonText)
            Lease(
                deviceId = o.getString("device_id"),
                product = o.getString("product"),
                cardExpiresAtSec = o.getLong("card_expires_at"),
                leaseExpiresAtSec = o.getLong("lease_expires_at"),
            )
        }.getOrNull()
    }

    fun verifySignature(lease: Lease, signatureB64: String): Boolean {
        return runCatching {
            val keyBytes = Base64.decode(PUBLIC_KEY_B64, Base64.DEFAULT)
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(keyBytes))
            val sig = Signature.getInstance("SHA256withRSA")
            sig.initVerify(publicKey)
            sig.update(canonicalJson(lease).toByteArray(Charsets.UTF_8))
            sig.verify(Base64.decode(signatureB64, Base64.DEFAULT))
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------------
    // 本地状态：验签名 → 验 device_id → 验 lease_expires_at。
    // 断网时不联网：按 lease_expires_at + 7 天宽限期放行。
    // ------------------------------------------------------------------

    @JvmStatic
    fun status(context: Context?): Status {
        if (context == null) return Status.NOT_ACTIVATED
        return runCatching {
            val p = prefs(context)
            val leaseJson = p.getString(KEY_LEASE_JSON, null) ?: return Status.NOT_ACTIVATED
            val signature = p.getString(KEY_SIGNATURE, null) ?: return Status.INVALID_SIGNATURE
            val lease = parseLease(leaseJson) ?: return Status.INVALID_SIGNATURE
            if (!verifySignature(lease, signature)) return Status.INVALID_SIGNATURE
            if (lease.deviceId != deviceId(context)) return Status.DEVICE_MISMATCH
            val now = System.currentTimeMillis()
            when {
                now <= lease.leaseExpiresAtMs -> Status.ACTIVE
                now <= lease.leaseExpiresAtMs + GRACE_PERIOD_MS -> Status.GRACE
                else -> Status.EXPIRED
            }
        }.getOrDefault(Status.NOT_ACTIVATED)
    }

    /** 门禁总开关：已激活（含 7 天断网宽限期）才放行。 */
    @JvmStatic
    fun isLicensed(context: Context?): Boolean {
        return when (status(context)) {
            Status.ACTIVE, Status.GRACE -> true
            else -> false
        }
    }

    /** 首次激活时间（毫秒），0 = 从未激活（老用户首次激活前也是 0，不进养号期）。 */
    @JvmStatic
    fun firstActivatedAtMs(context: Context?): Long {
        if (context == null) return 0L
        return runCatching { prefs(context).getLong(KEY_FIRST_ACTIVATED_AT, 0L) }.getOrDefault(0L)
    }

    /** 养号期：首次激活 7 天内只开本地功能，抢红包禁用（红包引擎在派发前查这个）。 */
    @JvmStatic
    fun isInNurturingPeriod(context: Context?): Boolean {
        val first = firstActivatedAtMs(context)
        if (first <= 0L) return false
        return System.currentTimeMillis() - first < NURTURING_PERIOD_MS
    }

    /** 过期降级提示：只在「曾经激活、现已超期」时弹一次 Toast，未激活的新用户不打扰。 */
    @JvmStatic
    fun notifyIfExpired(context: Context?) {
        if (context == null) return
        if (status(context) != Status.EXPIRED) return
        Handler(Looper.getMainLooper()).post {
            runCatching {
                Toast.makeText(
                    context.applicationContext ?: context,
                    "呆萌定制卡密已过期，功能已暂停，续费后重启微信恢复",
                    Toast.LENGTH_LONG,
                ).show()
            }.onFailure { WeLogger.e(TAG, "expired toast failed", it) }
        }
    }

    // ------------------------------------------------------------------
    // 服务端联网：短链解析 + 激活 / 续租。全部在后台线程跑，结果回主线程。
    // 注意：服务端 /wx/activate、/wx/validate 由服务端另行实现；本模块只定协议。
    // ------------------------------------------------------------------

    /**
     * GET 短链入口，手动跟随重定向拿到当前隧道域名（隧道会轮换，每次现取）。
     *
     * 之前写法（connect() 后读 conn.url）永远返回 null：Android 的
     * HttpURLConnectionImpl 里 connect() 只发请求不读响应，跳转只在读响应时
     * 跟随，且只有跟随跳转时才更新 url 字段；所以 conn.url 永远是原始短链
     * 地址，host 恒等于 bito.li，resolve 永远返回 null，激活永远报
     * “服务器联系不上”。这里关掉自动跟随，手动读 responseCode + Location
     * 头逐跳跟随（最多 [MAX_REDIRECTS] 跳），用 URL(base, location) 处理
     * 相对地址。解析成功后把 base 存入 prefs；解析失败时返回上次成功的
     * base 兜底。
     */
    fun resolveServerBase(context: Context? = null): String? {
        var conn: HttpURLConnection? = null
        val resolved = runCatching {
            var current = URL(SHORT_LINK_ENTRY)
            var finalUrl: URL? = null
            var hops = 0
            while (hops < MAX_REDIRECTS) {
                conn = (current.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                }
                val code = conn!!.responseCode
                if (code in 300..399) {
                    val location = conn!!.getHeaderField("Location")
                    if (location.isNullOrBlank()) {
                        WeLogger.w(TAG, "redirect without Location, code=$code url=$current")
                        break
                    }
                    runCatching { conn?.disconnect() }
                    conn = null
                    current = URL(current, location)
                    hops++
                    continue
                }
                finalUrl = current
                break
            }
            val url = finalUrl ?: return null
            if (url.host.equals("bito.li", ignoreCase = true)) {
                WeLogger.w(TAG, "short link did not redirect, host=${url.host}")
                return null
            }
            val portPart = if (url.port != -1 && url.port != url.defaultPort) {
                ":${url.port}"
            } else ""
            "${url.protocol}://${url.host}$portPart"
        }.onFailure { WeLogger.e(TAG, "resolve server base failed", it) }
            .getOrNull()
            .also { runCatching { conn?.disconnect() } }
        if (resolved != null) {
            if (context != null) {
                runCatching {
                    prefs(context).edit().putString(KEY_LAST_SERVER_BASE, resolved).apply()
                }
            }
            return resolved
        }
        if (context != null) {
            val cached = runCatching {
                prefs(context).getString(KEY_LAST_SERVER_BASE, null)
            }.getOrNull()
            if (!cached.isNullOrBlank()) {
                WeLogger.w(TAG, "resolve failed, using cached server base")
                return cached
            }
        }
        return null
    }

    private fun postJson(url: String, body: JSONObject): JSONObject? {
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            OutputStreamWriter(conn!!.outputStream, Charsets.UTF_8).use {
                it.write(body.toString())
            }
            val code = conn!!.responseCode
            // 非 2xx 也读错误体：服务端用 4xx + {"error": "..."} 返回业务错误，
            // 上层靠 resp.has("error") 显示具体原因；读不到体才返回 null。
            val stream = if (code in 200..299) conn!!.inputStream else conn!!.errorStream
            if (stream == null) {
                WeLogger.w(TAG, "POST $url -> HTTP $code (no body)")
                return null
            }
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (text.isBlank()) {
                WeLogger.w(TAG, "POST $url -> HTTP $code (empty body)")
                return null
            }
            JSONObject(text)
        }.onFailure { WeLogger.e(TAG, "POST $url failed", it) }
            .getOrNull()
            .also { runCatching { conn?.disconnect() } }
    }

    /** 从服务端响应里取出并验签租约；验不过返回 null。 */
    private fun leaseFromResponse(context: Context, resp: JSONObject): Lease? {
        val leaseJson = when (val leaseRaw = resp.opt("lease")) {
            is JSONObject -> leaseRaw.toString()
            is String -> leaseRaw
            else -> return null
        }
        val signature = resp.optString("signature", "")
        if (signature.isBlank()) return null
        val lease = parseLease(leaseJson) ?: return null
        if (!verifySignature(lease, signature)) {
            WeLogger.w(TAG, "server lease signature invalid")
            return null
        }
        if (lease.deviceId != deviceId(context)) {
            WeLogger.w(TAG, "server lease device mismatch")
            return null
        }
        return lease
    }

    private fun postResultOnMain(result: ActivateResult, callback: (ActivateResult) -> Unit) {
        Handler(Looper.getMainLooper()).post { callback(result) }
    }

    /** 卡密激活：POST {隧道}/wx/activate {card_key, device_id}。 */
    fun activate(context: Context, cardKey: String, callback: (ActivateResult) -> Unit) {
        val appContext = context.applicationContext ?: context
        Thread {
            val base = resolveServerBase(appContext)
            if (base == null) {
                postResultOnMain(
                    ActivateResult.Failure("激活服务器暂时联系不上，请检查网络后重试"),
                    callback,
                )
                return@Thread
            }
            val resp = postJson(
                "$base/wx/activate",
                JSONObject().apply {
                    put("card_key", cardKey.trim())
                    put("device_id", deviceId(appContext))
                },
            )
            if (resp == null) {
                postResultOnMain(
                    ActivateResult.Failure("激活请求失败，服务端未返回有效结果"),
                    callback,
                )
                return@Thread
            }
            if (resp.has("error")) {
                postResultOnMain(
                    ActivateResult.Failure(resp.optString("error", "卡密无效")),
                    callback,
                )
                return@Thread
            }
            val lease = leaseFromResponse(appContext, resp)
            if (lease == null) {
                postResultOnMain(
                    ActivateResult.Failure("服务端返回的租约验签失败，请联系客服"),
                    callback,
                )
                return@Thread
            }
            val leaseRaw = resp.opt("lease")
            val leaseJson = if (leaseRaw is JSONObject) leaseRaw.toString() else leaseRaw as String
            saveLease(appContext, leaseJson, resp.getString("signature"), cardKey.trim())
            postResultOnMain(ActivateResult.Success(lease), callback)
        }.start()
    }

    /** 在线续租：POST {隧道}/wx/validate {device_id}，成功则刷新本地租约。 */
    fun validateOnline(context: Context, callback: (ActivateResult) -> Unit) {
        val appContext = context.applicationContext ?: context
        Thread {
            val base = resolveServerBase(appContext)
            if (base == null) {
                // 断网不断服务：本地租约 + 7 天宽限期继续放行。
                postResultOnMain(
                    ActivateResult.Failure("网络不可用，已按本地租约继续使用"),
                    callback,
                )
                return@Thread
            }
            val resp = postJson(
                "$base/wx/validate",
                JSONObject().apply { put("device_id", deviceId(appContext)) },
            )
            if (resp == null) {
                postResultOnMain(
                    ActivateResult.Failure("校验请求失败，已按本地租约继续使用"),
                    callback,
                )
                return@Thread
            }
            if (resp.has("error")) {
                postResultOnMain(
                    ActivateResult.Failure(resp.optString("error", "校验失败")),
                    callback,
                )
                return@Thread
            }
            val lease = leaseFromResponse(appContext, resp)
            if (lease == null) {
                postResultOnMain(
                    ActivateResult.Failure("服务端返回的租约验签失败"),
                    callback,
                )
                return@Thread
            }
            val leaseRaw = resp.opt("lease")
            val leaseJson = if (leaseRaw is JSONObject) leaseRaw.toString() else leaseRaw as String
            saveLease(appContext, leaseJson, resp.getString("signature"), storedCardKey(appContext))
            postResultOnMain(ActivateResult.Success(lease), callback)
        }.start()
    }
}
