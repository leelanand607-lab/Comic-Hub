package com.example.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object CredentialCrypto {
  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val KEY_ALIAS = "panelrip_credential_key_v1"
  private const val TRANSFORMATION = "AES/GCM/NoPadding"
  private const val PREFIX = "enc:v1:"
  private const val GCM_TAG_BITS = 128

  fun isEncrypted(value: String?): Boolean = value?.startsWith(PREFIX) == true

  fun protectForStorage(plain: String): String {
    if (plain.isEmpty() || isEncrypted(plain)) return plain
    val cipherText =
      try {
        val key = getOrCreateKey() ?: return plain
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        if (iv.isEmpty() || iv.size > 64) return plain
        val combined = ByteArray(1 + iv.size + encrypted.size)
        combined[0] = iv.size.toByte()
        iv.copyInto(combined, destinationOffset = 1)
        encrypted.copyInto(combined, destinationOffset = 1 + iv.size)
        Base64.getEncoder().encodeToString(combined)
      } catch (_: Throwable) {
        return plain
      }
    return "$PREFIX$cipherText"
  }

  fun unprotectFromStorage(stored: String?): String {
    if (stored.isNullOrEmpty()) return ""
    if (!isEncrypted(stored)) return stored
    return try {
      val key = getOrCreateKey() ?: return ""
      val raw = Base64.getDecoder().decode(stored.removePrefix(PREFIX))
      if (raw.size < 2) return ""
      val ivLen = raw[0].toInt() and 0xFF
      if (ivLen <= 0 || raw.size <= 1 + ivLen) return ""
      val iv = raw.copyOfRange(1, 1 + ivLen)
      val cipherBytes = raw.copyOfRange(1 + ivLen, raw.size)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
      String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    } catch (_: Throwable) {
      ""
    }
  }

  private fun getOrCreateKey(): SecretKey? {
    val ks =
      try {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      } catch (_: Throwable) {
        return null
      }
    val existing =
      try {
        ks.getKey(KEY_ALIAS, null) as? SecretKey
      } catch (_: Throwable) {
        null
      }
    if (existing != null) return existing

    return try {
      val spec =
        KeyGenParameterSpec.Builder(
          KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          .setRandomizedEncryptionRequired(true)
          .build()
      val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
      kg.init(spec)
      kg.generateKey()
    } catch (_: Throwable) {
      null
    }
  }
}
