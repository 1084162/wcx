package com.Johnny.wcx.features.items.system

import android.content.Context
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.hexToBytes
import dev.ujhhgtg.reflekt.reflekt

/**
 * Wtlogin 签名哈希隐藏（实验性，默认开启）。
 *
 * 已证实的检测点（微信 8.0.79 原包静态分析，2026-12-10）：
 * - 登录 SDK `Lhe6/d;-><init>(Context, I)`（classes17.dex）：初始化时
 *   `getPackageInfo(pkg, 0x40)` → `signatures[0].toByteArray()` →
 *   `ke6/d.k(...)`（纯 Java MD5）→ 存入实例字段 `this.a.q`
 *   （a: he6/h，q: [B），随后
 *   被 `he6/i.g` / `he6/i.h`（登录包构造器）读走，随登录握手发给登录
 *   服务器。这是全包唯一一处把“微信自己签名哈希”发给服务端的地方。
 *   改版的签名必然不是官方签名，所以每次登录都在告诉服务端签名不是官方的。
 * - 官方 8.0.79 签名哈希（MD5）= `18c867f0717aa67b2ab7347505ba07ed`，
 *   对 v2 签名块里第一张证书的 DER 字节算得，Python hashlib 与 openssl
 *   双方法交叉验证一致。
 *
 * 本功能的办法（窄化到调用点，零误伤）：
 * - 绝不动 `ke6/d.k` 本身：`k()` 全包共 5 处调用方，后 4 处全是密钥派生
 *   （设备密钥、会话密钥、token 缓存 3DES 密钥、登录包密钥），全局 Hook
 *   返回固定值会破坏登录加密，登录直接失败。
 * - 只 Hook `he6/d.<init>` 的 hookAfter：构造完成时签名哈希已写入
 *   `this.a.q`，本功能只把该字段换成官方 16 字节常量，不碰 `k()` 调用、
 *   不碰其它任何字段。`he6/i.g` / `he6/i.h` 随后读到的就是官方值。
 * - 三重守卫：q 为空不伪造（若某设备 signatures[0] 为空，官方发的是
 *   MD5("")，换成官方证书哈希反而自证篡改）；q 已是官方值不重复写；
 *   字段类型不是 [B 或字段不存在时直接放行。带 try/catch，失败时原样
 *   放行，绝不抛异常。
 *
 * 为什么现在默认开（2026-12-12 用户定，voice-2）：买家用 voice-1 时
 * 防封开关全关裸用，几次后被警告→验证→封号；用户定改为装好即开。
 * 下面是当初默认关的理由，风险仍然成立，尤其签名哈希登录未真机验证：
 * 1. 这是伪造登录身份。服务端若拿其它信号交叉验证（例如签名哈希与
 *    其它上报的包信息不一致），反而可能更可疑；需要用户自己选。
 * 2. v6 的教训：一个默认开的新 Hook 让买家打开微信直接闪退。任何新 Hook
 *    默认开之前都要有真机验证；本功能没有真机验证，所以只做 opt-in。
 * 3. **登录未实测验证**：没有任何真机能测改完还能不能登录。本功能设计上
 *    是窄化的（只换一个静态字段、不动密钥派生），但“登录流程本身不受
 *    影响”这一点未经真机验证；开启后请先用小号自测，确认能正常登录收发
 *    再长期开；若登录失败，关掉本开关、重启微信即可恢复。
 *
 * 残留风险：WCProbe 原生指纹、SOTER 硬件证明、服务端行为风控一律盖不住；
 * 若服务端在登录之外的其它地方也校验签名（目前静态分析未发现），本功能
 * 盖不到；不承诺不封号。
 */
@Feature(
    name = "Wtlogin 签名哈希隐藏（实验性）",
    categories = ["系统与隐私"],
    description = "登录时把发给登录服务器的应用签名哈希换成官方 8.0.79 的值（he6/h.q → 官方 MD5）。默认开启；伪造登录身份，存在登录失败风险，未经真机验证，需重启微信后生效。"
)
object WtloginSigHashHider : SwitchFeature(), IResolveDex {

    // 默认开（2026-12-12 用户定，voice-2）：买家开关全关裸用被封，改为装好即开。
    override val defaultEnabled: Boolean = true

    private const val TAG = "WtloginSigHashHider"

    /** 官方微信 8.0.79 签名哈希（MD5，对 v2 签名块第一张证书 DER 算得）。 */
    private const val OFFICIAL_SIG_MD5_HEX = "18c867f0717aa67b2ab7347505ba07ed"

    private val officialSigMd5: ByteArray? = hexToBytes(OFFICIAL_SIG_MD5_HEX)

    /** Wtlogin 登录 SDK 初始化类 he6/d（<init>(Context, int)）。 */
    private val classHe6D by dexClass(allowFailure = true) {
        matcher {
            className = "he6.d"
        }
    }

    /** 签名哈希持有类 he6/h（实例字段 q:[B，挂在 he6/d.a 上）。 */
    private val classHe6H by dexClass(allowFailure = true) {
        matcher {
            className = "he6.h"
        }
    }

    @Volatile
    private var loggedReplace = false

    /**
     * 自检：目标类定位失败即确认未挂载，诊断页列为“开着但没生效”。
     */
    override fun runtimeIssue(): String? {
        return if (classHe6D.isPlaceholder || classHe6H.isPlaceholder) {
            "8.0.79 未找到 Wtlogin 类 he6.d/he6.h，未挂载（DexKit 定位失败）"
        } else {
            null
        }
    }

    override fun onEnable() {
        val target = officialSigMd5
        if (target == null) {
            WeLogger.w(TAG, "官方签名哈希 hex 解码失败，本项未挂载")
            return
        }
        if (classHe6D.isPlaceholder || classHe6H.isPlaceholder) {
            WeLogger.w(TAG, "Wtlogin 类 he6.d/he6.h 定位失败，本项未挂载")
            return
        }
        // he6/d.<init>(Context, int)：构造完成时签名哈希已写入实例字段
        // this.a.q（a: he6/h，q: [B）；hookAfter 里只把该字段换成官方
        // 常量，不碰 ke6/d.k 本身。
        // 注意：q 是实例字段不是静态字段。2026-12-12 原生版查出旧写法
        // 用 getStatic/setStatic 读写 q 必抛异常被吞，开关开了等于没开
        // （safe-10/voice-1/buyer3 均受影响），voice-2 改为写 this.a.q。
        val ctor = classHe6D.reflekt().firstConstructorOrNull {
            parameters(Context::class, Int::class)
        }
        if (ctor == null) {
            WeLogger.w(TAG, "he6/d.<init>(Context, int) 定位失败，本项未挂载")
            return
        }
        ctor.hookAfter {
            try {
                val d = thisObject ?: return@hookAfter
                val sigInfo = d.reflekt().firstFieldOrNull { name = "a" }?.get()
                    ?: return@hookAfter
                val qField = sigInfo.reflekt().firstFieldOrNull { name = "q" }
                    ?: return@hookAfter
                if (qField.type != ByteArray::class.java) return@hookAfter
                val current = qField.get() as? ByteArray
                // 空值不伪造：若某设备 signatures[0] 为空，官方发的是 MD5("")，
                // 换成官方证书哈希反而自证篡改；只换非空且不是官方值的。
                if (current == null || current.isEmpty()) return@hookAfter
                if (current.contentEquals(target)) return@hookAfter
                qField.set(target.copyOf())
                if (!loggedReplace) {
                    loggedReplace = true
                    WeLogger.i(TAG, "replaced he6/h.q with official signature MD5")
                }
            } catch (_: Throwable) {
                // 兜底异常捕获，防止单条 Hook 异常导致微信主线程崩溃
            }
        }
    }
}
