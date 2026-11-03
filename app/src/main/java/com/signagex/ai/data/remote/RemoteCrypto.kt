package com.signagex.ai.data.remote

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** API 21-compatible device encryption identity, stored only in app-private preferences. */
class RemoteCrypto(context: Context) {
    private val prefs = context.getSharedPreferences("remote_crypto", Context.MODE_PRIVATE)
    private val keyFile = java.io.File(context.noBackupFilesDir, "remote-encryption-key.json")
    private val pair: KeyPair by lazy {
        val saved = if (keyFile.exists()) JSONObject(keyFile.readText()) else null
        val private = saved?.optString("private") ?: prefs.getString("private", null)
        val public = saved?.optString("public") ?: prefs.getString("public", null)
        val result = if (!private.isNullOrBlank() && !public.isNullOrBlank()) {
            val factory = KeyFactory.getInstance("RSA")
            KeyPair(factory.generatePublic(X509EncodedKeySpec(Base64.decode(public, Base64.DEFAULT))), factory.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(private, Base64.DEFAULT))))
        } else KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        if (!keyFile.exists()) {
            val temp = java.io.File(keyFile.parentFile, "remote-encryption-key.tmp")
            temp.writeText(JSONObject().put("private", b64(result.private.encoded)).put("public", b64(result.public.encoded)).toString())
            check(temp.renameTo(keyFile)) { "Cannot persist device encryption identity" }
            prefs.edit().clear().commit()
        }
        result
    }
    fun sign(data: String): String = java.security.Signature.getInstance("SHA256withRSA").run {
        initSign(pair.private)
        update(data.toByteArray(Charsets.UTF_8))
        b64(sign())
    }
    fun publicKey(): String = b64(pair.public.encoded)
    fun unwrap(wrapped: String): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
        cipher.init(Cipher.DECRYPT_MODE, pair.private)
        return cipher.doFinal(Base64.decode(wrapped, Base64.DEFAULT)).also { require(it.size == 32) }
    }
    fun openEnvelope(encoded: String): JSONObject {
        val box = JSONObject(String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(unwrap(box.getString("key")), "AES"), GCMParameterSpec(128, Base64.decode(box.getString("iv"), Base64.DEFAULT)))
        return JSONObject(String(cipher.doFinal(Base64.decode(box.getString("ciphertext"), Base64.DEFAULT)), Charsets.UTF_8))
    }
    fun seal(json: JSONObject, key: ByteArray, stream: String): JSONObject {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(stream.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val ivText = b64(iv); val dataText = b64(encrypted)
        val signer = java.security.Signature.getInstance("SHA256withRSA")
        signer.initSign(pair.private)
        signer.update("$stream\n$ivText\n$dataText".toByteArray(Charsets.UTF_8))
        return JSONObject().put("signature", b64(signer.sign())).put("action", "sealed_v2").put("sender", "android").put("stream_id", stream)
            .put("iv", ivText).put("data", dataText)
    }
    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
