package com.Johnny.wcx.extensions

import java.io.File
import java.security.MessageDigest

/**
 * 买家专属版：扩展包子系统已删除，只留 ResourcesInjector 还在用的 sha256。
 */
object PackFs {

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
