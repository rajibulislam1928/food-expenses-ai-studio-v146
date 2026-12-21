package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface LocalPayloadCipher {
  fun encrypt(plaintext: String): String
  fun decrypt(ciphertext: String): String
}

class KeystoreAesGcmCipher(
  private val keyAlias: String = DEFAULT_KEY_ALIAS,
  private val secretKeyProvider: () -> SecretKey = { getOrCreateAndroidKeystoreKey(keyAlias) },
) : LocalPayloadCipher {
  private val secureRandom = SecureRandom()

  override fun encrypt(plaintext: String): String {
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, secretKeyProvider())
    val iv = cipher.iv
    require(iv != null && iv.size == GCM_IV_BYTES) { "Unexpected GCM IV length." }
    val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val combined = ByteArray(iv.size + encrypted.size)
    System.arraycopy(iv, 0, combined, 0, iv.size)
    System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
    return ENCRYPTED_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
  }

  override fun decrypt(ciphertext: String): String {
    require(ciphertext.startsWith(ENCRYPTED_PREFIX)) { "Payload is not encrypted with $ENCRYPTED_PREFIX" }
    val raw = Base64.decode(ciphertext.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
    require(raw.size > GCM_IV_BYTES) { "Encrypted payload is truncated." }
    val iv = raw.copyOfRange(0, GCM_IV_BYTES)
    val encrypted = raw.copyOfRange(GCM_IV_BYTES, raw.size)
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, secretKeyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
    return String(cipher.doFinal(encrypted), Charsets.UTF_8)
  }

  companion object {
    const val DEFAULT_KEY_ALIAS = "mess_pending_sync_aes_gcm_v1"
    const val ENCRYPTED_PREFIX = "enc:v1:"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    fun isAvailable(): Boolean =
      runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }.isSuccess

    internal fun getOrCreateAndroidKeystoreKey(alias: String): SecretKey {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      val existing = keyStore.getKey(alias, null) as? SecretKey
      if (existing != null) return existing

      val keyGenerator =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
      val spec =
        KeyGenParameterSpec.Builder(
          alias,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          .setRandomizedEncryptionRequired(true)
          .build()
      keyGenerator.init(spec)
      return keyGenerator.generateKey()
    }
  }
}
