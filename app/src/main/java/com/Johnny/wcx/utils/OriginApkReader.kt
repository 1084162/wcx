package com.Johnny.wcx.utils

import android.content.Context
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * 从 LSPatch 包内嵌的官方原包 `assets/lspatch/origin.apk` 里按 (条目名, 偏移, 长度)
 * 算 MD5，供 D08（文件 MD5 抽查）应答用。
 *
 * 为什么需要这个类：服务端下发的 ClientCheckConsistency 会点名要某个文件
 * （如 `@classes.dex`、 `@lib/arm64-v8a/libxxx.so`）在某个偏移处的一段字节的
 * MD5。原包 `origin.apk` 是官方 8.0.79 的完整 APK，LSPatch 把它以 STORED
 * （不压缩）方式嵌进买家包，所以能用 AssetFileDescriptor 拿到它在 APK 文件
 * 里的真实偏移，再按 ZIP 中央目录解析出目标条目的数据位置，直接读那一段算
 * MD5——不需要把 285MB 的原包解压到磁盘，也不需要一次读完整条目进内存。
 *
 * 运行时可读性已在打包层核实（2026-12-10，v9）：
 * - 买家包里 `assets/lspatch/origin.apk` 的 compress_type = 0（STORED），
 *   file_size = compress_size = 285283432 字节；
 * - 因此 `AssetManager.openFd("lspatch/origin.apk")` 能拿到真实 fd + 偏移，
 *   这是 openFd 能用的前提（压缩过的 asset 会抛异常）。
 * - 真机上 AssetManager 是否可读、LSPatch 进程里 fd 是否有效，未经真机验证；
 *   任何一步失败都返回 null，调用方原样放行（走原方法算重打包后的 MD5，
 *   即不启用本功能时的既有行为，不更差）。
 *
 * 实现要点：
 * - 中央目录只解析一次并缓存（条目名 → 数据偏移/压缩大小/压缩方法）；
 * - STORED 条目：FileChannel 定向读（positioned read，线程安全），分块喂 MD5；
 * - DEFLATED 条目：Channel 上的流 + InflaterInputStream（raw deflate）跳过
 *   offset 再读 length，分块喂 MD5；不把整条目读进内存；
 * - 全部失败路径返回 null，绝不抛异常；MD5 hex 用小写（与微信 v8.k 的
 *   `String.format("%02x")` 逐字节格式一致）。
 */
object OriginApkReader {

    private const val TAG = "OriginApkReader"
    private const val ASSET_PATH = "lspatch/origin.apk"
    private const val BUFFER_SIZE = 8192

    private const val EOCD_SIG = 0x06054b50L
    private const val CD_SIG = 0x02014b50L
    private const val LOCAL_SIG = 0x04034b50L

    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8

    /** EOCD 尾部扫描上限（ZIP 注释最长 64KB）。 */
    private const val MAX_EOCD_SCAN = 65557

    /** 中央目录过大时直接放弃（原包 285MB 的中央目录约 1MB，不会到这）。 */
    private const val MAX_CD_SIZE = 64 * 1024 * 1024

    /** 索引构建失败后 60 秒内不再重试（抽查本身是低频调用，避免反复做无用功）。 */
    private const val BUILD_RETRY_INTERVAL_MS = 60_000L

    private class Entry(val dataOffset: Long, val compressedSize: Long, val method: Int)

    private class Index(
        val channel: FileChannel,
        val baseOffset: Long,
        val entries: Map<String, Entry>,
    )

    @Volatile
    private var index: Index? = null

    @Volatile
    private var lastBuildFailureAtMs: Long = 0L

    private val indexLock = Any()

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    /**
     * 算 `origin.apk` 里 [entryName] 条目从 [offset] 起 [length] 字节的 MD5
     * （小写 hex）。任何失败返回 null（调用方应原样放行，不改结果）。
     */
    fun md5(entryName: String, offset: Long, length: Long): String? {
        if (offset < 0 || length < 0) return null
        return try {
            val idx = getOrBuildIndex() ?: return null
            val entry = idx.entries[entryName] ?: return null
            when (entry.method) {
                METHOD_STORED -> md5Stored(idx, entry, offset, length)
                METHOD_DEFLATED -> md5Deflated(idx, entry, offset, length)
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    // ----------------------------------------------------------------------------------
    // 索引构建
    // ----------------------------------------------------------------------------------

    private fun getOrBuildIndex(): Index? {
        index?.let { return it }
        synchronized(indexLock) {
            index?.let { return it }
            val now = System.currentTimeMillis()
            if (now - lastBuildFailureAtMs < BUILD_RETRY_INTERVAL_MS) return null
            val built = try {
                buildIndex()
            } catch (_: Throwable) {
                null
            }
            if (built != null) {
                index = built
                return built
            }
            lastBuildFailureAtMs = now
            return null
        }
    }

    private fun buildIndex(): Index? {
        val context = appContext() ?: return null
        val afd = try {
            context.assets.openFd(ASSET_PATH)
        } catch (_: Throwable) {
            // 关键点：openFd 只对 STORED 的 asset 有效；若原包被压缩过，这里抛异常，
            // 本功能直接不可用（返回 null，调用方放行）。
            return null
        }
        val channel = try {
            FileInputStream(afd.fileDescriptor).channel
        } catch (_: Throwable) {
            return null
        }
        val base = afd.startOffset
        val total = afd.declaredLength
        if (total <= 0) return null

        // 1. 找 EOCD：先读最后 22 字节，不中再往回扫（ZIP 注释最长 64KB）。
        val tailSize = minOf(total, MAX_EOCD_SCAN.toLong()).toInt()
        val tail = readFully(channel, base + total - tailSize, tailSize) ?: return null
        var eocdPos = -1
        var i = tail.size - 22
        while (i >= 0) {
            if (u32(tail, i) == EOCD_SIG) {
                // 校验：注释长度必须正好顶到文件尾，避免误中文件名里的假签名。
                if (u16(tail, i + 20) == tail.size - i - 22) {
                    eocdPos = i
                    break
                }
            }
            i--
        }
        if (eocdPos < 0) return null

        // EOCD 布局：sig(4) disk(2) cdDisk(2) entriesDisk(2) entriesTotal(2)
        // cdSize(4)@12 cdOffset(4)@16 commentLen(2)@20。
        val cdSize = u32(tail, eocdPos + 12)
        val cdOffset = u32(tail, eocdPos + 16)
        if (cdSize <= 0 || cdSize > MAX_CD_SIZE) return null

        // 2. 读中央目录。
        val cd = readFully(channel, base + cdOffset, cdSize.toInt()) ?: return null

        // 3. 逐条解析中央目录；每条再读一次 local header 算出数据起始偏移。
        val entries = HashMap<String, Entry>()
        var p = 0
        while (p + 46 <= cd.size) {
            if (u32(cd, p) != CD_SIG) break
            // 中央目录条目布局：sig(4) verMade(2) verNeed(2) flag(2) method(2)@10
            // time(2) date(2) crc(4) compSize(4)@20 uncompSize(4)@24
            // nameLen(2)@28 extraLen(2)@30 commentLen(2)@32
            // diskStart(2) intAttr(2) extAttr(4) localOff(4)@42 name...
            val method = u16(cd, p + 10)
            val compSize = u32(cd, p + 20)
            val nameLen = u16(cd, p + 28)
            val extraLen = u16(cd, p + 30)
            val commentLen = u16(cd, p + 32)
            val localOff = u32(cd, p + 42)
            if (p + 46 + nameLen > cd.size) break
            val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
            // local header 布局：sig(4) ver(2) flag(2) method(2) time(2) date(2)
            // crc(4) compSize(4) uncompSize(4) nameLen(2)@26 extraLen(2)@28。
            val local = readFully(channel, base + localOff, 30) ?: break
            if (u32(local, 0) != LOCAL_SIG) break
            val dataOff = localOff + 30 + u16(local, 26) + u16(local, 28)
            entries[name] = Entry(dataOff, compSize, method)
            p += 46 + nameLen + extraLen + commentLen
        }
        if (entries.isEmpty()) return null
        return Index(channel, base, entries)
    }

    // ----------------------------------------------------------------------------------
    // 两种压缩方法的 MD5
    // ----------------------------------------------------------------------------------

    private fun md5Stored(idx: Index, entry: Entry, offset: Long, length: Long): String? {
        return try {
            val md = MessageDigest.getInstance("MD5")
            var pos = idx.baseOffset + entry.dataOffset + offset
            var toRead = length
            val buf = ByteArray(BUFFER_SIZE)
            while (toRead > 0) {
                val want = minOf(buf.size.toLong(), toRead).toInt()
                val n = idx.channel.read(ByteBuffer.wrap(buf, 0, want), pos)
                if (n <= 0) return null
                md.update(buf, 0, n)
                pos += n
                toRead -= n
            }
            toHex(md.digest())
        } catch (_: Throwable) {
            null
        }
    }

    private fun md5Deflated(idx: Index, entry: Entry, offset: Long, length: Long): String? {
        return try {
            // ZIP 的 deflate 是 raw 流（无 zlib 头），Inflater(true)。
            val raw = ChannelInputStream(idx.channel, idx.baseOffset + entry.dataOffset, entry.compressedSize)
            val inflater = InflaterInputStream(raw, Inflater(true))
            val buf = ByteArray(BUFFER_SIZE)
            var toSkip = offset
            while (toSkip > 0) {
                val n = inflater.read(buf, 0, minOf(buf.size.toLong(), toSkip).toInt())
                if (n <= 0) return null
                toSkip -= n
            }
            val md = MessageDigest.getInstance("MD5")
            var toRead = length
            while (toRead > 0) {
                val n = inflater.read(buf, 0, minOf(buf.size.toLong(), toRead).toInt())
                if (n <= 0) return null
                md.update(buf, 0, n)
                toRead -= n
            }
            toHex(md.digest())
        } catch (_: Throwable) {
            null
        }
    }

    // ----------------------------------------------------------------------------------
    // 小工具
    // ----------------------------------------------------------------------------------

    private fun appContext(): Context? {
        return try {
            val atClass = Class.forName("android.app.ActivityThread")
            val method = atClass.getMethod("currentApplication")
            method.invoke(null) as? Context
        } catch (_: Throwable) {
            null
        }
    }

    private fun readFully(channel: FileChannel, position: Long, size: Int): ByteArray? {
        if (size < 0) return null
        return try {
            val out = ByteArray(size)
            val buf = ByteBuffer.wrap(out)
            var pos = position
            while (buf.hasRemaining()) {
                val n = channel.read(buf, pos)
                if (n <= 0) return null
                pos += n
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun u16(buf: ByteArray, off: Int): Int {
        return (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(buf: ByteArray, off: Int): Long {
        return (buf[off].toLong() and 0xFF) or
            ((buf[off + 1].toLong() and 0xFF) shl 8) or
            ((buf[off + 2].toLong() and 0xFF) shl 16) or
            ((buf[off + 3].toLong() and 0xFF) shl 24)
    }

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[b ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[b and 0x0F]
        }
        return String(out)
    }

    /**
     * FileChannel 上一段连续区间的 InputStream（定点读，不动 channel 自身的
     * position，可多线程共用同一个 channel）。
     */
    private class ChannelInputStream(
        private val channel: FileChannel,
        private var position: Long,
        private var remaining: Long,
    ) : InputStream() {

        override fun read(): Int {
            if (remaining <= 0) return -1
            val buf = ByteArray(1)
            val n = channel.read(ByteBuffer.wrap(buf), position)
            if (n <= 0) return -1
            position += n
            remaining -= n
            return buf[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val want = minOf(len.toLong(), remaining).toInt()
            val n = channel.read(ByteBuffer.wrap(b, off, want), position)
            if (n <= 0) return -1
            position += n
            remaining -= n
            return n
        }
    }
}
