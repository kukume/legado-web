package io.legado.web.security

import io.legado.app.help.engine.Engine
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 保存在数据库里的密码、密钥的加解密（AES-GCM）。密钥由服务器的引擎密钥和 [purpose] 派生，不同用途互不相通
 */
class SecretBox(private val purpose: String) {

    private val key by lazy {
        SecretKeySpec(MessageDigest.getInstance("SHA-256").digest((Engine.secret + ":" + purpose).toByteArray()), "AES")
    }

    fun encrypt(plain: String): String {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + cipher.doFinal(plain.toByteArray()))
    }

    /** 无法解密（服务器密钥变了、内容损坏）时返回 null */
    fun decrypt(enc: String): String? = runCatching {
        val raw = Base64.getDecoder().decode(enc)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        String(cipher.doFinal(raw, 12, raw.size - 12))
    }.getOrNull()
}
