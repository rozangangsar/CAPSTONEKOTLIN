package com.example.smart_insole_gait_app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PairIdentity(context: Context, private val address: String) {
    private val prefs = context.getSharedPreferences("insole_pair_v1", Context.MODE_PRIVATE)
    private val rng = SecureRandom()
    private fun random(bytes: Int) = ByteArray(bytes).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
    val slot: String get() = prefs.getString("slot", null) ?: random(6).also { check(prefs.edit().putString("slot", it).commit()) }
    private fun key(): SecretKey {
        val name = "SmartInsolePairV1"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(name, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun credential(create: Boolean): String? {
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        prefs.getString(address,null)?.let {
            val blob = Base64.decode(it,Base64.NO_WRAP)
            aes.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,blob.copyOfRange(0,12)))
            aes.updateAAD(address.toByteArray())
            return String(aes.doFinal(blob,12,blob.size-12),Charsets.US_ASCII)
        }
        if (!create) return null
        val secret = random(32)
        aes.init(Cipher.ENCRYPT_MODE,key())
        aes.updateAAD(address.toByteArray())
        check(prefs.edit().putString(address,Base64.encodeToString(aes.iv+aes.doFinal(secret.toByteArray()),Base64.NO_WRAP)).commit())
        return secret
    }
}
