package com.Johnny.wcx.features.items.moments

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.DexClassDelegate
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.api.core.WeApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.utils.reflection.ClassLoaders
import com.Johnny.wcx.features.core.ClickableFeature
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.matchers.ClassMatcher
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 朋友圈导出：把自己的朋友圈导出为 Markdown 或 JSON。
 *
 * 数据来源：本地枚举自己的朋友圈（SnsInfo 表 + SnsInfo 解密后的 ContentDesc），仅读本地库，不发请求。
 */
@Feature(
    name = "朋友圈导出",
    categories = ["朋友圈"],
    description = "把自己的朋友圈导出为 Markdown 或 JSON 文件"
)
object MomentsExport : ClickableFeature(), IResolveDex {

    private const val TAG = "MomentsExport"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    private val RANGES = listOf("全部", "近一年", "近三年")

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var rangeIndex by remember { mutableStateOf(0) }
            var jsonFormat by remember { mutableStateOf(false) }

            AlertDialogContent(
                title = { Text("朋友圈导出") },
                text = {
                    DefaultColumn(scrollable = true) {
                        RANGES.forEachIndexed { i, label ->
                            ListItem(
                                modifier = Modifier.clickable { rangeIndex = i },
                                headlineContent = { Text(label) },
                                trailingContent = {
                                    if (rangeIndex == i) Text("已选") else Text("")
                                }
                            )
                        }
                        ListItem(
                            modifier = Modifier.clickable { jsonFormat = !jsonFormat },
                            headlineContent = { Text("导出为 JSON") },
                            trailingContent = { Switch(checked = jsonFormat, onCheckedChange = null) }
                        )
                        Text("图片保留链接；文件位置：WCX/moments_export")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val range = rangeIndex
                        val asJson = jsonFormat
                        onDismiss()
                        exportAsync(context, range, asJson)
                    }) { Text("开始导出") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }

    private fun exportAsync(context: Activity, rangeIndex: Int, asJson: Boolean) {
        showToast(context, "开始导出…")
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val yearTo = Calendar.getInstance().get(Calendar.YEAR)
                val yearFrom = when (rangeIndex) {
                    1 -> yearTo - 1
                    2 -> yearTo - 3
                    else -> 2014
                }
                val items = loadMyMoments(
                    DeleteOptions(
                        mode = FilterMode.BY_YEAR,
                        yearFrom = yearFrom,
                        yearTo = yearTo,
                        limit = 5000,
                    )
                )
                if (items.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        showToast(context, "没有读取到朋友圈数据；若确认有内容，可能是当前微信版本的数据层未适配")
                    }
                    return@launch
                }

                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "WCX"
                )
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                val name = "朋友圈_$stamp" + if (asJson) ".json" else ".md"
                val file = File(dir, name)
                val content = if (asJson) buildJson(items) else buildMarkdown(items)
                file.writeText(content, Charsets.UTF_8)

                WeLogger.i(TAG, "exported ${items.size} -> ${file.absolutePath}")
                withContext(Dispatchers.Main) {
                    showToast(context, "已导出 ${items.size} 条 → ${file.absolutePath}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WeLogger.e(TAG, "export failed", e)
                withContext(Dispatchers.Main) { showToast(context, "导出失败：" + e.message) }
            }
        }
    }

    private fun buildMarkdown(items: List<MomentItem>): String {
        val sb = StringBuilder()
        sb.append("# 朋友圈导出\n\n")
        sb.append("导出时间：")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date()))
            .append("\n\n共 ").append(items.size).append(" 条\n")
        var lastMonth = ""
        for (item in items) {
            if (item.yearMonth != lastMonth) {
                lastMonth = item.yearMonth
                sb.append("\n## ").append(lastMonth).append("\n\n")
            }
            sb.append("### ").append(item.createTimeText)
            if (item.kind.isNotBlank()) sb.append(" · ").append(item.kind)
            sb.append("\n\n")
            if (item.preview.isNotBlank()) {
                sb.append(item.preview.trim()).append("\n\n")
            }
            item.images.forEachIndexed { i, url ->
                sb.append("![图片").append(i + 1).append("](").append(url).append(")\n")
            }
            if (item.images.isNotEmpty()) sb.append("\n")
        }
        return sb.toString()
    }

    private fun buildJson(items: List<MomentItem>): String {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("snsId", item.snsId.toString())
            obj.put("localId", item.localId)
            obj.put("createTime", item.createTime)
            obj.put("createTimeText", item.createTimeText)
            obj.put("yearMonth", item.yearMonth)
            obj.put("type", item.type)
            obj.put("kind", item.kind)
            obj.put("text", item.preview)
            obj.put("imageCount", item.imageCount)
            val imgs = JSONArray()
            item.images.forEach { imgs.put(it) }
            obj.put("images", imgs)
            arr.put(obj)
        }
        val root = JSONObject()
        root.put("exportedAt", System.currentTimeMillis())
        root.put("total", items.size)
        root.put("moments", arr)
        return root.toString(2)
    }
// ── 朋友圈枚举（原属批量删除朋友圈；安全版删掉删除能力后，枚举逻辑移至此处，
//    仅供本地导出与自检快照使用，不发任何删除/服务端请求） ───────────────────────
    /**
     * 最近一次枚举的解析统计，供「模块自检 → 功能活体」直接引用。
     * 只读快照，不参与任何业务逻辑。
     */
    @Volatile
    var lastParseStats: String? = null

    /**
     * 最近一次枚举到的第一条可用媒体地址，供「模块自检 → 网络与 CDN」做 Referer 实测。
     * 用真实地址而不是写死的测试图，结论才有意义。
     */
    @Volatile
    var lastProbeUrl: String? = null

    /**
     * SnsCore 的类定位（DexKit 多候选二次筛选）。
     *
     * 微信 8.0.80 起把 SnsCore 混淆成短名（实测 `p4`），原类名
     * `com.tencent.mm.plugin.sns.model.SnsCore` 已不存在；同时 TAG 串
     * 「MicroMsg.SnsCore」被它的一批内部类/匿名类同时引用，直接
     * `usingEqStrings` 会命中多个类并抛「Multiple classes found」。
     *
     * 这里放宽匹配后自己筛：排除内部类（类名含 `$`），并要求该类有
     * 「静态 0 参、返回 com.tencent.mm.plugin.sns.storage.* 里那个带
     * `delete(String,String,String[])` 的类」的方法——即 getSnsInfoStorage()。
     */
    private val delegateSnsCore = DexClassDelegate("MomentsExport:snsCore") { d, dexKit ->
        val candidates = runCatching {
            dexKit.findClass(
                FindClass.create()
                    .searchPackages("com.tencent.mm.plugin.sns.model")
                    .matcher(ClassMatcher.create().usingEqStrings("MicroMsg.SnsCore"))
            )
        }.getOrElse {
            WeLogger.w(TAG, "DexKit 定位 SnsCore 失败：${it.message}")
            emptyList()
        }
        val picked = candidates.firstOrNull { cd -> isSnsCoreLike(cd.name) }
        if (picked == null) {
            WeLogger.w(TAG, "DexKit 候选里没有 SnsCore：${candidates.joinToString { it.name }}")
            false
        } else {
            d.setDescriptor(picked.name)
            true
        }
    }

    /**
     * SnsInfo DAO 里「按 snsId 取 SnsInfo」的方法（8.0.80 实测是 f2.M2(String)）。
     *
     * 朋友圈正文（ContentDesc）不在 SnsInfo 表的 content 列里——content 只存
     * id/username/contentStyle 这类基础字段，正文走 attrBuf 加密存放，必须由
     * SnsInfo 自己解密后经 getTimeLine() 取出。
     */
    private val methodSnsInfoById by dexMethod(allowMultiple = true, allowFailure = true) {
        searchPackages("com.tencent.mm.plugin.sns.storage")
        matcher {
            paramTypes("java.lang.String")
            returnType("com.tencent.mm.plugin.sns.storage.SnsInfo")
        }
    }

    /**
     * 按 snsId(long) 直接查 SnsInfo 的方法。
     *
     * 8.0.80 = com.tencent.mm.plugin.sns.storage.f2.V1，内部 SQL 就是
     * `select *,rowid from SnsInfo where SnsInfo.snsId=<id> limit 1`，
     * 比「把 snsId 转成字符串再查」稳得多（后者极易挑到按 localId 查的那个方法）。
     */
    private val methodSnsInfoBySnsId by dexMethod(allowMultiple = true, allowFailure = true) {
        searchPackages("com.tencent.mm.plugin.sns.storage")
        matcher {
            paramTypes("long")
            returnType("com.tencent.mm.plugin.sns.storage.SnsInfo")
        }
    }

    @Volatile
    private var cachedSnsDao: Any? = null

    /** 用 SnsInfoStorage 构造 DAO 实例（DAO 构造器只接受 storage）。 */
    private fun resolveSnsDao(storage: Any): Any? {
        cachedSnsDao?.let { return it }
        // 优先用委托自己解析出来的 Method 反查声明类（这条路径一定通）；
        // loadClass 只在两者都拿不到时兜底，且要兼容 descriptor / 点分两种写法。
        val cls = runCatching { methodSnsInfoById.method.declaringClass }.getOrNull()
            ?: runCatching { methodSnsInfoBySnsId.method.declaringClass }.getOrNull()
            ?: runCatching {
                val raw = methodSnsInfoById.candidates.firstOrNull()?.className
                    ?: methodSnsInfoBySnsId.candidates.firstOrNull()?.className
                    ?: return@runCatching null
                val dotted = if (raw.startsWith("L") && raw.endsWith(";")) {
                    raw.substring(1, raw.length - 1).replace('/', '.')
                } else raw.replace('/', '.')
                ClassLoaders.HOST.loadClass(dotted)
            }.getOrNull()
        if (cls == null) {
            WeLogger.w(TAG, "SnsInfo DAO 类定位失败（method 与 candidates 均为空）")
            return null
        }

        // 构造器参数类型不一定和 storage 的运行时类型完全相等（storage 可能是模型的包装对象），
        // 所以按 isAssignableFrom 挑，而不是要求精确类型。
        val ctor = runCatching {
            cls.declaredConstructors.firstOrNull {
                it.parameterCount == 1 && it.parameterTypes[0].isAssignableFrom(storage.javaClass)
            } ?: cls.getDeclaredConstructor(storage.javaClass)
        }.getOrNull()
        if (ctor == null) {
            WeLogger.w(
                TAG,
                "SnsInfo DAO 构造器未找到：${cls.name} <- ${storage.javaClass.name}，候选=" +
                    cls.declaredConstructors.joinToString(" | ") {
                        it.parameterTypes.joinToString(",") { p -> p.name }
                    },
            )
            return null
        }

        val dao = runCatching {
            ctor.isAccessible = true
            ctor.newInstance(storage)
        }.onFailure {
            WeLogger.w(TAG, "构造 SnsInfo DAO 失败（${cls.name} <- ${storage.javaClass.name}）：${it.message}")
        }.getOrNull()
        if (dao != null) WeLogger.i(TAG, "SnsInfo DAO 已就绪：${cls.name}")
        cachedSnsDao = dao
        return dao
    }

    private fun snsInfoOf(dao: Any, snsId: Long): Any? {
        // 直接在这个 DAO 实例的类上按签名找方法，完全绕开 DexKit 委托：
        // 委托的 candidates 只有在「本轮真的跑过查找」时才有值，从缓存恢复时是空的；
        // 而 .method 也可能落到按 localId 查的那个方法上（传 snsId 永远查不到）。
        // DAO 类（8.0.80 = com.tencent.mm.plugin.sns.storage.f2）上同时存在：
        //   V1(long)   select *,rowid from SnsInfo where SnsInfo.snsId=<id> limit 1
        //   M2(String) getByServerStrId
        //   I2(String) getByLocalId   ← 传 snsId 查不到
        // 按「1 个形参 + 返回 SnsInfo」筛出来，long 优先、String 次之，逐个试。
        val methods = cachedDaoQueryMethods ?: run {
            val found = runCatching {
                dao.javaClass.methods.filter { m ->
                    m.parameterCount == 1 &&
                        m.returnType.name.endsWith("SnsInfo") &&
                        (
                            m.parameterTypes[0] == java.lang.Long.TYPE ||
                                m.parameterTypes[0] == java.lang.Long::class.java ||
                                m.parameterTypes[0] == String::class.java
                            )
                }.sortedBy { if (it.parameterTypes[0] == String::class.java) 1 else 0 }
            }.getOrDefault(emptyList())
            cachedDaoQueryMethods = found
            WeLogger.i(
                TAG,
                "SnsInfo 查询方法 " + found.size + " 个：" +
                    found.joinToString(" | ") { it.name + "(" + it.parameterTypes[0].simpleName + ")" },
            )
            found
        }
        if (methods.isEmpty()) {
            WeLogger.w(TAG, "snsInfoOf: DAO 上没有可用的 SnsInfo 查询方法")
            return null
        }

        for (method in methods) {
            val paramType = method.parameterTypes[0]
            val args: List<Any> = when {
                paramType == java.lang.Long.TYPE || paramType == java.lang.Long::class.java ->
                    listOf(snsId)
                paramType == String::class.java ->
                    listOf(java.lang.Long.toUnsignedString(snsId), snsId.toString())
                else -> continue
            }
            runCatching { method.isAccessible = true }
            for (arg in args) {
                val result = runCatching { method.invoke(dao, arg) }.getOrNull()
                if (result != null) return result
            }
        }
        return null
    }

    @Volatile
    private var cachedDaoQueryMethods: List<java.lang.reflect.Method>? = null

    /** SnsInfo.getLocalid()，微信详情页用它定位；取不到时按无符号 snsId 拼。 */
    private fun snsInfoLocalId(snsInfo: Any?, snsId: Long): String {
        val fromInfo = runCatching {
            snsInfo?.javaClass?.getDeclaredMethod("getLocalid")?.apply { isAccessible = true }
                ?.invoke(snsInfo) as? String
        }.getOrNull()
        return fromInfo?.takeIf { it.isNotEmpty() }
            ?: ("sns_table_" + java.lang.Long.toUnsignedString(snsId))
    }

    /** SnsInfo.getTimeLine().ContentDesc —— 朋友圈正文。 */
    private fun snsInfoText(snsInfo: Any?): String {
        if (snsInfo == null) return ""
        val tl = runCatching {
            snsInfo.javaClass.getDeclaredMethod("getTimeLine").apply { isAccessible = true }
                .invoke(snsInfo)
        }.getOrNull() ?: return ""
        return runCatching { tl.javaClass.getField("ContentDesc").get(tl) as? String }
            .getOrNull().orEmpty().trim()
    }

    /** 兜底二：SnsInfo.content 那列 XML 里也带 media 信息，抓其中的图片地址。 */
    /**
     * 是否是「朋友圈自己的媒体图」。
     *
     * 朋友圈 XML 里不止有配图，还夹着小程序卡片缩略图（wxappthumb.tc.qq.com）、
     * 头像（qlogo / headimg）等。这些地址必然加载失败，会占满 take(3) 的名额，
     * 导致真正能显示的 mmsns 图片被挤掉——表现就是整片灰框。
     */
    private fun isMomentImageUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("wxappthumb") || lower.contains("qlogo") || lower.contains("headimg")) return false
        return lower.contains("mmsns") || lower.contains("snsvideodownload")
    }

    private fun extractImageUrlsFromXml(xml: String?, max: Int = 3): List<String> {
        if (xml.isNullOrBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        // 优先取媒体标签里的地址（朋友圈 XML 里图片是 <url>/<cdnurl>/<thumburl>）
        Regex(
            """<(?:url|cdnurl|thumburl|thumb)>\s*(?:<!\[CDATA\[)?\s*(https?://[^\]<\s]+)""",
            RegexOption.IGNORE_CASE,
        ).findAll(xml).forEach { m ->
            val v = m.groupValues.getOrNull(1).orEmpty().trim()
            if (v.startsWith("http") && isMomentImageUrl(v)) out.add(v)
        }
        // 标签没命中时再按域名兜底
        if (out.isEmpty()) {
            Regex("""https?://[^ "<>]+""").findAll(xml)
                .map { it.value }
                .filter { isMomentImageUrl(it) }
                .forEach { out.add(it) }
        }
        return out.map { normalizeImageUrl(it) }.take(max)
    }

    /**
     * 从 SnsInfo 里找出媒体列表。
     *
     * 层级通常是 TimeLineObject.ContentObj(SnsObject) → .ContentObj(SnsContentObj) → .MediaList，
     * 但真机日志显示按 public 字段递归找不到（media=0），所以这里改用 declaredFields + setAccessible
     * 全量遍历，并且放宽识别条件（元素类型名含 Media / 元素里能取到 http 地址）。
     */
    private fun snsInfoMediaList(snsInfo: Any?): List<*>? {
        if (snsInfo == null) return null
        val timeLine = runCatching {
            snsInfo.javaClass.getDeclaredMethod("getTimeLine").apply { isAccessible = true }
                .invoke(snsInfo)
        }.getOrNull() ?: return null
        if (!structureLogged) {
            structureLogged = true
            runCatching {
                WeLogger.i(
                    TAG,
                    "TimeLineObject 字段：" + allFields(timeLine.javaClass).joinToString(" | ") {
                        it.name + ":" + it.type.simpleName
                    },
                )
            }
        }
        return findMediaListIn(timeLine, 0)
    }

    /** 在媒体对象上找一个可直接加载的图片地址：优先缩略图，其次原图；只认 http(s)。 */
    private fun pickMediaUrl(media: Any): String? {
        val candidates = ArrayList<String>(4)
        for (field in allFields(media.javaClass)) {
            runCatching { field.isAccessible = true }
            val value = runCatching { field.get(media) }.getOrNull() ?: continue
            when (value) {
                // URL 字段可能是 String，也可能是 List<String>（多分辨率），两种都收
                is String -> {
                    if (isLoadableImageUrl(value)) candidates.add(value)
                }
                is List<*> -> {
                    for (item in value) {
                        if (item is String && isLoadableImageUrl(item)) candidates.add(item)
                    }
                }
            }
        }
        if (candidates.isEmpty()) return null
        val picked = candidates.firstOrNull { it.contains("thumb", ignoreCase = true) }
            ?: candidates.first()
        return normalizeImageUrl(picked)
    }

    private fun pickMediaUrl2(media: Any?): String? =
        if (media == null) null else pickMediaUrl(media)

    /** 调 getSnsInfoStorage()：优先按方法名，退化到「静态 0 参且返回类型名含 SnsInfoStorage」。 */
    private fun resolveSnsInfoStorage(): Any? {
        val cls = snsCoreClass() ?: return null
        val byName = runCatching {
            cls.declaredMethods.firstOrNull {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 &&
                    it.name == "getSnsInfoStorage"
            }
        }.getOrNull()
        val target = byName ?: runCatching {
            cls.declaredMethods.firstOrNull { m ->
                java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 0 &&
                    isSnsInfoStorageType(m.returnType)
            }
        }.getOrNull()
        if (target == null) {
            WeLogger.w(TAG, "SnsCore 里没找到 getSnsInfoStorage()")
            return null
        }
        return runCatching {
            target.isAccessible = true
            target.invoke(null)
        }.onFailure { WeLogger.e(TAG, "调用 getSnsInfoStorage 失败", it) }.getOrNull()
    }

    @Volatile
    private var cachedSnsDb: Any? = null

    @Volatile
    private var snsDbResolveFailed = false

    private fun resolveSnsDb(): Any? {
        cachedSnsDb?.let { return it }
        if (snsDbResolveFailed) return null
        val storage = resolveSnsInfoStorage()
        if (storage == null) {
            snsDbResolveFailed = true
            return null
        }
        val db = findDbIn(storage, 0)
        if (db == null) {
            WeLogger.w(TAG, "SnsInfoStorage 里没找到 SQLiteDatabase 字段")
        } else {
            cachedSnsDb = db
            WeLogger.i(TAG, "朋友圈库已定位：${db.javaClass.name}")
        }
        return db
    }

    /**
     * 在 SnsInfoStorage 里找可执行查询的对象。
     *
     * 微信 8.0.80 的库封装类被混淆成短名（实测 `gg5.k0`），方法名也一并混淆
     * （rawQuery 变成 `B`），所以不能只靠「字段类型是不是 SQLiteDatabase」
     * 判断，改为行为匹配：凡是持有「接受 (String, String[]) 且返回 Cursor」
     * 方法的对象，都当作可查询的库。
     */
    private fun findDbIn(obj: Any, depth: Int): Any? {
        if (depth > 3) return null
        for (f in obj.javaClass.declaredFields) {
            val v = runCatching {
                f.isAccessible = true
                f.get(obj)
            }.getOrNull() ?: continue
            val tn = f.type.name
            if (tn == "com.tencent.wcdb.database.SQLiteDatabase" ||
                tn == "android.database.sqlite.SQLiteDatabase" ||
                queryMethodOf(v) != null
            ) {
                WeLogger.i(TAG, "朋友圈库对象：${v.javaClass.name}（字段 ${f.name}）")
                return v
            }
        }
        for (f in obj.javaClass.declaredFields) {
            val v = runCatching {
                f.isAccessible = true
                f.get(obj)
            }.getOrNull() ?: continue
            if (v.javaClass.name.startsWith("com.tencent.mm.plugin.sns")) {
                findDbIn(v, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /**
     * 找「(String, String[]) -> Cursor」的方法，即 rawQuery（方法名可能被混淆）。
     */
    private fun queryMethodOf(target: Any): java.lang.reflect.Method? = runCatching {
        target.javaClass.methods.firstOrNull { m ->
            m.parameterTypes.size == 2 &&
                m.parameterTypes[0] == String::class.java &&
                m.parameterTypes[1].name == "[Ljava.lang.String;" &&
                android.database.Cursor::class.java.isAssignableFrom(m.returnType) &&
                m.name != "query" &&
                m.name != "queryWithFactory"
        }
    }.getOrNull()

    /** 优先查朋友圈库，失败回退主库。 */
    private fun querySns(sql: String, args: Array<String>?): android.database.Cursor? {
        val db = resolveSnsDb()
        if (db != null) {
            // 1) 标准 rawQuery
            val cur = runCatching {
                val m = db.javaClass.getMethod(
                    "rawQuery",
                    String::class.java,
                    Array<String>::class.java,
                )
                m.invoke(db, sql, args) as? android.database.Cursor
            }.getOrNull()
            if (cur != null) return cur
            // 2) 8.0.80+ 方法名被混淆：按签名找 (String, String[]) -> Cursor
            val cur2 = runCatching {
                val m = queryMethodOf(db) ?: return@runCatching null
                m.isAccessible = true
                m.invoke(db, sql, args) as? android.database.Cursor
            }.onFailure { WeLogger.w(TAG, "朋友圈库查询异常：${db.javaClass.name}", it) }.getOrNull()
            if (cur2 != null) return cur2
            WeLogger.w(TAG, "朋友圈库不可查询，回退主库：${db.javaClass.name}")
        }
        return runCatching {
            @Suppress("UNCHECKED_CAST")
            WeDatabaseApi.rawQuery(sql, args as Array<Any>?)
        }.getOrNull()
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /** 类里是否有「静态 0 参且返回朋友圈库对象」的方法。 */
    private fun isSnsCoreLike(name: String): Boolean {
        if (name.contains('$')) return false
        return runCatching {
            Class.forName(name, false, ClassLoaders.HOST).declaredMethods.any { m ->
                java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 0 &&
                    isSnsInfoStorageType(m.returnType)
            }
        }.getOrDefault(false)
    }

    /** 返回类型是不是 SnsInfoStorage：它独有 `delete(String, String, String[])`。 */
    private fun isSnsInfoStorageType(t: Class<*>): Boolean = runCatching {
        t.name.startsWith("com.tencent.mm.plugin.sns.storage.") &&
            !t.name.endsWith(".SnsInfo") &&
            t.declaredMethods.any { m ->
                m.name == "delete" && m.parameterTypes.size == 3 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1] == String::class.java &&
                    m.parameterTypes[2].name == "[Ljava.lang.String;"
            }
    }.getOrDefault(false)

    private fun snsCoreClass(): Class<*>? {
        if (!snsStorageClassTried) {
            snsStorageClassTried = true
            // 1) 原类名（微信 <= 8.0.79 保留）
            snsStorageClass = runCatching {
                Class.forName("com.tencent.mm.plugin.sns.model.SnsCore", false, ClassLoaders.HOST)
            }.getOrNull()
            // 2) DexKit 多候选二次筛选（8.0.80+ 混淆成短名）
            if (snsStorageClass == null) {
                snsStorageClass = runCatching { delegateSnsCore.clazz }.getOrElse {
                    WeLogger.w(TAG, "SnsCore 定位失败：${it.message}")
                    null
                }
            }
            snsStorageClass?.let { WeLogger.i(TAG, "SnsCore 已定位：${it.name}") }
        }
        return snsStorageClass
    }

    /** 读取 SnsInfo 表的列名，避免硬编码列名在版本间失效。 */
    private fun snsInfoColumns(): Set<String> = runCatching {
        val cols = mutableSetOf<String>()
        querySns("PRAGMA table_info(SnsInfo)", null)?.use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) cols.add(c.getString(nameIdx))
            }
        }
        cols
    }.getOrElse {
        WeLogger.e(TAG, "读取 SnsInfo 表结构失败", it)
        emptySet()
    }

    /**
     * 枚举自己的朋友圈。
     *
     * 依赖列：snsId / userName / createTime / type / content（缺列时降级跳过）。
     */
    fun loadMyMoments(options: DeleteOptions = DeleteOptions()): List<MomentItem> {
        val self = WeApi.selfWxId
        if (self.isNullOrEmpty()) {
            WeLogger.w(TAG, "selfWxId 为空，无法枚举朋友圈")
            return emptyList()
        }

        val cols = snsInfoColumns()
        if (cols.isEmpty()) return emptyList()

        val hasUser = "userName" in cols
        val hasTime = "createTime" in cols
        if (!hasTime) {
            WeLogger.w(TAG, "SnsInfo 缺少 createTime 列，无法按时间筛选")
            return emptyList()
        }

        val where = buildString {
            append(" WHERE ")
            if (hasUser) append("userName = ?")
            else append("1=1")
        }

        val sql = "SELECT snsId, createTime, type, content FROM SnsInfo$where ORDER BY createTime DESC"
        val args = if (hasUser) arrayOf(self) else null

        // 详情页要的 localId、以及正文 ContentDesc，都得走 SnsInfo 对象；
        // SnsInfo 由 DAO（f2）按 snsId 查出来，DAO 用 storage 构造。
        val storageObj = runCatching { resolveSnsInfoStorage() }.getOrNull()
        val dao = storageObj?.let { resolveSnsDao(it) }

        val result = mutableListOf<MomentItem>()
        var sampleLogged = false
        var urlLogged = false
        var droppedLogged = false
        runCatching {
            querySns(sql, args)?.use { c ->
                val iSnsId = c.getColumnIndex("snsId")
                val iTime = c.getColumnIndex("createTime")
                val iType = c.getColumnIndex("type")
                val iContent = c.getColumnIndex("content")
                if (iSnsId < 0 || iTime < 0) return@use

                while (c.moveToNext()) {
                    val snsId = c.getLong(iSnsId)
                    if (snsId == 0L) continue
                    val createTime = c.getLong(iTime)
                    val type = if (iType >= 0) c.getInt(iType) else 0
                    val rawXml = if (iContent >= 0) {
                        runCatching { c.getBlob(iContent)?.let { String(it, Charsets.UTF_8) } }.getOrNull()
                    } else null

                    // 正文只能靠 SnsInfo 解密后的 TimeLineObject 拿到
                    val snsInfo = dao?.let { runCatching { snsInfoOf(it, snsId) }.getOrNull() }
                    val bodyText = runCatching { snsInfoText(snsInfo) }.getOrDefault("")
                    // 只解析一次媒体列表：同一条既要用 URL 又要数量，重复递归没必要。
                    val mediaList = runCatching { snsInfoMediaList(snsInfo) }.getOrNull()
                    val imageCount = mediaList?.size ?: 0
                    val images = mediaList?.let { list ->
                        runCatching {
                            list.asSequence()
                                .mapNotNull { pickMediaUrl2(it) }
                                .distinct()
                                .take(3)
                                .toList()
                        }.getOrDefault(emptyList())
                    }.orEmpty()
                    // 兜底二：protobuf 结构拿不到图时，从 content 列 XML 里抓图片地址。
                    // 注意 images 也可能来自 toString() 兜底，里面会混进小程序卡片图，
                    // 所以出口统一再过一遍 isMomentImageUrl，避免整片灰框。
                    val rawCandidates = if (images.isEmpty()) {
                        runCatching { extractImageUrlsFromXml(rawXml) }.getOrDefault(emptyList())
                    } else images
                    // 小程序卡片的缩略图（wxappthumb）/公众号封面（mmbiz）也放进预览，
                    // 否则整屏都是「含 N 张图片/视频，暂无预览」灰字；真图（mmsns/视频号）
                    // 排在前面，避免被卡片图挤掉。
                    val candidateUrls = rawCandidates
                        .filter {
                            isMomentImageUrl(it) ||
                                it.contains("wxappthumb") ||
                                it.contains("mmbiz.")
                        }
                        .distinct()
                    val finalImages = candidateUrls
                        .sortedByDescending { url ->
                            url.contains("mmsns") || url.contains("snsvideodownload")
                        }
                        .take(3)
                    val droppedUrls = rawCandidates.filter { url -> candidateUrls.none { it == url } }
                    if (!droppedLogged && droppedUrls.isNotEmpty()) {
                        droppedLogged = true
                        WeLogger.i(
                            TAG,
                            "未进预览的媒体地址（样本）：" +
                                droppedUrls.take(3).joinToString(" | ") { u -> u.take(140) },
                        )
                    }
                    if (!sampleLogged) {
                        sampleLogged = true
                        WeLogger.i(
                            TAG,
                            "样本诊断：snsId=$snsId, snsInfo=${snsInfo != null}, " +
                                "bodyLen=${bodyText.length}, type=$type, " +
                                "media=$imageCount, urls=${images.size}, xmlUrls=${finalImages.size}",
                        )
                    }
                    // 单独打印「第一条真正带图的」地址：样本那条很可能本来就纯文字，
                    // 只有这条才能看出真实图片地址长什么样。
                    if (!urlLogged && finalImages.isNotEmpty()) {
                        urlLogged = true
                        WeLogger.i(TAG, "首条图片地址：${finalImages.first().take(160)}")
                    }
                    val localId = snsInfoLocalId(snsInfo, snsId)

                    result.add(
                        MomentItem(
                            snsId = snsId,
                            createTime = createTime,
                            createTimeText = formatTime(createTime),
                            yearMonth = formatYearMonth(createTime),
                            type = type,
                            kind = summarizeKind(rawXml),
                            preview = summarizeText(rawXml, bodyText),
                            localId = localId,
                            images = finalImages,
                            imageCount = imageCount,
                        )
                    )
                }
            }
        }.onFailure { WeLogger.e(TAG, "枚举朋友圈失败", it) }

        val statsLine = "共 ${result.size} 条：有正文 ${result.count { it.preview.isNotBlank() }}，" +
            "有图 ${result.count { it.images.isNotEmpty() }}" +
            "（self=$self, storage=${storageObj != null}, dao=${dao != null}）"
        lastParseStats = statsLine
        runCatching {
            lastProbeUrl = result.firstOrNull { it.images.isNotEmpty() }?.images?.firstOrNull()
        }
        WeLogger.i(TAG, "枚举到 $statsLine")
        return result
    }

    private fun formatTime(seconds: Long): String =
        runCatching { dateFormat.format(Date(seconds * 1000)) }.getOrDefault("")

    private fun formatYearMonth(seconds: Long): String =
        runCatching { yearMonthFormat.format(Date(seconds * 1000)) }.getOrDefault("未知时间")

    /** 类型标签：从 content XML 的 contentStyle / media 数量推断。 */
    /**
     * 判断这条朋友圈「是什么」。
     *
     * 按内容类型自动切换，不写死：视频号 / 小程序 / 视频 / 音乐 / 图片 / 链接 / 纯文字。
     * 判断依据都取 XML 里的真实标签，越具体的类型越先判断。
     */
    private fun summarizeKind(raw: String?): String {
        val xml = raw ?: ""
        val lower = xml.lowercase()

        // 视频号分享（finderFeed / finderUsername / objectid + objectnonceid）
        if (lower.contains("finderfeed") || lower.contains("finderusername") ||
            (lower.contains("objectid") && lower.contains("objectnonceid"))
        ) {
            return "视频号"
        }
        // 小程序 / 公众号卡片
        if (lower.contains("<appinfo") || lower.contains("appname")) {
            return "小程序"
        }
        // 视频（视频朋友圈既有 videoid，也有 thumb/url）
        if (lower.contains("<videoid") || lower.contains("<videourl")) {
            return "视频"
        }
        // 音乐分享
        if (lower.contains("<musicurl") || lower.contains("<musictitle")) {
            return "音乐"
        }

        val style = xmlTag(xml, "contentStyle").toIntOrNull()
        val mediaCount = runCatching { Regex("<media>").findAll(xml).count() }.getOrDefault(0)
        return when (style) {
            1 -> "文字"
            2 -> if (mediaCount > 1) "图片×$mediaCount" else "图片"
            3 -> "视频"
            4 -> "音乐"
            5 -> "链接"
            else -> when {
                mediaCount > 0 -> if (mediaCount > 1) "图片×$mediaCount" else "图片"
                lower.contains("<url") -> "链接"
                else -> ""
            }
        }
    }

    private fun summarizeText(raw: String?, bodyText: String = ""): String {
        val xml = raw ?: ""
        val body = bodyText.ifBlank {
            listOf("ContentDesc", "contentDesc", "title", "description")
                .map { xmlTag(xml, it) }
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
        }.replace(Regex("\\s+"), " ").trim()
        return if (body.length > 60) body.take(60) + "…" else body
    }

    /** 取 XML 里第一个 <tag>…</tag> 的文本（含 CDATA / 常见实体反转义）。 */
    private fun xmlTag(xml: String, tag: String): String = runCatching {
        Regex("<$tag>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</$tag>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.getOrNull(1)
            ?.replace("&lt;", "<")
            ?.replace("&gt;", ">")
            ?.replace("&quot;", "\"")
            ?.replace("&apos;", "'")
            ?.replace("&amp;", "&")
            ?.trim()
            .orEmpty()
    }.getOrDefault("")

    // ── 数据结构 ──────────────────────────────────────────────────────────────
    data class MomentItem(
        val snsId: Long,
        val createTime: Long,
        val createTimeText: String,
        /** 分组用：如「2023年5月」 */
        val yearMonth: String,
        val type: Int,
        /** 类型标签：图片 / 图片×3 / 视频 / 音乐 / 链接 / 文字，空串表示未知。 */
        val kind: String,
        /** 正文摘要（SnsInfo 解密后的 ContentDesc，回落 XML 标签）。 */
        val preview: String,
        /** 微信内部本地 id（形如 `sns_table_xxx`），详情页靠它定位这条朋友圈。 */
        val localId: String,
        /** 缩略图地址（最多 3 张，来自 TimeLineObject 里的 MediaList）。 */
        val images: List<String> = emptyList(),
        /** 这条朋友圈实际含有的媒体数量（即使拿不到 URL，也能据此提示「含 N 张图/视频」）。 */
        val imageCount: Int = 0,
    )

    enum class FilterMode { BY_YEAR, BY_COUNT }

    data class DeleteOptions(
        val mode: FilterMode = FilterMode.BY_YEAR,
        val yearFrom: Int = 2014,
        val yearTo: Int = Calendar.getInstance().get(Calendar.YEAR),
        val limit: Int = 100,
        val intervalMs: Long = 5000L,
        val batchSize: Int = 20,
        val batchPauseMs: Long = 60000L,
        val dailyLimit: Int = 200,
    )

    init {
        registerDexDelegate(delegateSnsCore)
    }

    /** 含 private 在内的全部字段（含父类）。protobuf 字段未必是 public，必须这样取。 */
    private fun allFields(cls: Class<*>): List<java.lang.reflect.Field> {
        val out = ArrayList<java.lang.reflect.Field>()
        var current: Class<*>? = cls
        var guard = 0
        while (current != null && current != Any::class.java && guard < 8) {
            runCatching { out.addAll(current.declaredFields) }
            current = current.superclass
            guard++
        }
        return out
    }

    private fun findMediaListIn(node: Any?, depth: Int): List<*>? {
        if (node == null || depth > 5) return null
        if (node is String || node is Number || node is Boolean || node is Collection<*>) return null
        val cls = node.javaClass
        if (cls.isPrimitive || cls.name.startsWith("java.") || cls.name.startsWith("kotlin.")) return null

        for (field in allFields(cls)) {
            runCatching { field.isAccessible = true }
            val value = runCatching { field.get(node) }.getOrNull() ?: continue
            if (value is List<*>) {
                val first = value.firstOrNull { it != null } ?: continue
                val elemName = first.javaClass.name
                val looksLikeMedia = elemName.contains("Media", ignoreCase = true) ||
                    elemName.contains("Img", ignoreCase = true) ||
                    (
                        !elemName.contains("Comment", ignoreCase = true) &&
                            !elemName.contains("User", ignoreCase = true) &&
                            pickMediaUrl(first) != null
                        )
                if (looksLikeMedia) return value
            } else if (!field.type.isPrimitive &&
                !field.type.name.startsWith("java.") &&
                !field.type.name.startsWith("android.") &&
                !field.type.name.startsWith("kotlin.")
            ) {
                // 不能只认 com.tencent.mm.* —— 8.0.80 里 TimeLineObject.ContentObj 的类型
                // 被微信重打包成 gd5.na0（媒体容器整个搬到短包名），按包名过滤会整棵子树跳过。
                findMediaListIn(value, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun isLoadableImageUrl(value: String): Boolean {
        if (!value.startsWith("http")) return false
        if (value.contains("headimg", ignoreCase = true) ||
            value.contains("avatar", ignoreCase = true)
        ) return false
        return true
    }

    /**
     * 把抓到的地址整理成能直接加载的形式。
     *
     * 微信朋友圈 CDN 给的常常是 http://mmsns.qpic.cn/...，而模块没有开明文流量，
     * Android 9+ 会直接拦掉（表现就是有灰框、图不出来）。这里统一升到 https，
     * 顺便把 XML 里的 &amp; 还原成 &，否则带了查询串的地址也会 404。
     */
    private fun normalizeImageUrl(url: String): String {
        var v = url.trim().replace("&amp;", "&")
        if (v.startsWith("//")) v = "https:$v"
        return v
    }

    @Volatile
    private var structureLogged = false

    private val yearMonthFormat = SimpleDateFormat("yyyy年M月", Locale.US)

    private var snsStorageClass: Class<*>? = null

    // ── 朋友圈数据库（SnsMicroMsg.db）─────────────────────────────────────────
    /**
     * 微信把 SnsInfo 表放在独立的 SnsMicroMsg.db 里，EnMicroMsg.db 中没有这张表，
     * 在主库上执行 `SELECT ... FROM SnsInfo` 会直接返回空。
     *
     * 取库路径：SnsCore.getSnsInfoStorage() 拿 SnsInfoStorage，再反射它的
     * SQLiteDatabase 字段。这里**不用 DexKit 定位类**——用类名字符串匹配会同时
     * 命中 SnsCore$23 / c5 / p4$$a / p4$$b / p4 五个类，DexKit 抛
     * 「Multiple classes found」导致整个功能装挂。因此这里先用原类名反射
     * （微信 <= 8.0.79 保留），失败再走 [delegateSnsCore] 的 DexKit 多候选筛选
     * （8.0.80 起混淆成短名，如 `p4`）。
     */
    private var snsStorageClassTried = false


}
