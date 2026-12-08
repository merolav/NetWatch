package com.netwatch.dvr34567

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedDvrCredentials(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val rememberPassword: Boolean,
)

object CredentialStore {
    private const val PREFS_NAME = "netwatch_34567"
    private const val KEY_ALIAS = "netwatch_34567_cred_aes"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_USER = "user"
    private const val KEY_REMEMBER_PASS = "remember_pass"
    private const val KEY_PASS_IV = "pass_iv"
    private const val KEY_PASS_CT = "pass_ct"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): Pair<String, String>? {
        if (plain.isEmpty()) return Pair("", "")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            Pair(iv, ct)
        } catch (_: Exception) {
            null
        }
    }

    private fun decrypt(ivB64: String, ctB64: String): String {
        if (ivB64.isEmpty() || ctB64.isEmpty()) return ""
        return try {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun load(context: Context): SavedDvrCredentials {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rememberPass = prefs.getBoolean(KEY_REMEMBER_PASS, true)
        val pass = if (rememberPass) {
            decrypt(
                prefs.getString(KEY_PASS_IV, "") ?: "",
                prefs.getString(KEY_PASS_CT, "") ?: "",
            )
        } else {
            ""
        }
        return SavedDvrCredentials(
            host = prefs.getString(KEY_HOST, "") ?: "",
            port = prefs.getInt(KEY_PORT, 34567),
            username = prefs.getString(KEY_USER, "admin") ?: "admin",
            password = pass,
            rememberPassword = rememberPass,
        )
    }

    fun save(
        context: Context,
        host: String,
        port: Int,
        username: String,
        password: String,
        rememberPassword: Boolean,
    ) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_HOST, host)
            .putInt(KEY_PORT, port)
            .putString(KEY_USER, username)
            .putBoolean(KEY_REMEMBER_PASS, rememberPassword)

        if (rememberPassword) {
            val enc = encrypt(password)
            if (enc != null) {
                editor.putString(KEY_PASS_IV, enc.first)
                editor.putString(KEY_PASS_CT, enc.second)
            }
        } else {
            editor.remove(KEY_PASS_IV).remove(KEY_PASS_CT)
        }
        editor.apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
