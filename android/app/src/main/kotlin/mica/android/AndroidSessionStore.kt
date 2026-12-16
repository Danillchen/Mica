package mica.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Run on an IO dispatcher. Ciphertext and a fresh IV are stored as one entry. */
internal class AndroidSessionStore(context: Context, namespace: String = "mica-session") : SessionVault {
    private val alias = "$namespace-v1"
    private val preferences = context.applicationContext.getSharedPreferences(namespace, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    override fun save(token: ByteArray) {
        require(token.isNotEmpty() && token.size <= 16384)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build())
            }.generateKey()
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val data = cipher.iv + cipher.doFinal(token)
        check(preferences.edit().putString(ENTRY, Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }

    @Synchronized
    override fun load(): ByteArray? {
        try {
            val entry = preferences.getString(ENTRY, null) ?: return null
            require(entry.length <= 22000)
            val bytes = Base64.decode(entry, Base64.NO_WRAP)
            require(bytes.size in (IV_BYTES + 17)..(IV_BYTES + 16 + 16384))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, checkNotNull(existingKey()), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        } catch (error: java.security.GeneralSecurityException) {
            throw SessionStorageException(error)
        } catch (error: IllegalArgumentException) {
            throw SessionStorageException(error)
        } catch (error: IllegalStateException) {
            throw SessionStorageException(error)
        } catch (error: ClassCastException) {
            throw SessionStorageException(error)
        }
    }

    @Synchronized
    override fun clear() {
        check(preferences.edit().remove(ENTRY).commit())
        keyStore.deleteEntry(alias)
    }

    private fun existingKey() = keyStore.getKey(alias, null) as? SecretKey

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ENTRY = "encrypted-session"
        const val IV_BYTES = 12
    }
}

internal class SessionStorageException(cause: Exception) : IllegalStateException(cause)
