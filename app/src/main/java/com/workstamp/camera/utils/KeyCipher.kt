package com.workstamp.camera.utils

import java.util.Base64

/**
 * 本地密钥编解码工具。
 * 配合 app/build.gradle.kts 构建期编码逻辑，避免百度 AK 等密钥以明文形式出现在源码或 DEX 字符串常量中。
 */
object KeyCipher {

    private const val DEFAULT_SALT = "WorkStampCameraV1#2026"

    fun encode(plain: String, salt: String = DEFAULT_SALT): String {
        if (plain.isBlank()) return ""
        val data = plain.toByteArray(Charsets.UTF_8)
        val key = salt.toByteArray(Charsets.UTF_8)
        val out = ByteArray(data.size) { i ->
            (data[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        return Base64.getEncoder().encodeToString(out)
    }

    fun decode(encoded: String, salt: String = DEFAULT_SALT): String {
        if (encoded.isBlank()) return ""
        return runCatching {
            val data = Base64.getDecoder().decode(encoded)
            val key = salt.toByteArray(Charsets.UTF_8)
            val out = ByteArray(data.size) { i ->
                (data[i].toInt() xor key[i % key.size].toInt()).toByte()
            }
            String(out, Charsets.UTF_8)
        }.getOrDefault("")
    }
}
