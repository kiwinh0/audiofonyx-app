package org.audiofonyx.app.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.WorkerThread
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores account tokens as AES-GCM ciphertext in app-private preferences.
 * The AES key is generated and retained by Android Keystore; it is never
 * exported to Kotlin or written to disk by this class.
 *
 * Call these methods from an IO/worker thread. Close every returned
 * [SecretBytes] as soon as the token has been handed to its consumer. The
 * caller retains ownership of input arrays and should zero them when finished.
 */
class AndroidCredentialStore(context: Context) {
    private val preferences: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @WorkerThread
    fun store(reference: String, secret: ByteArray) = synchronized(processLock) {
        requireValidReference(reference)
        require(secret.isNotEmpty()) { "Credential cannot be empty." }

        val alias = keyAlias(reference)
        val plaintext = secret.copyOf()
        var ciphertext: ByteArray? = null
        var envelope: ByteArray? = null
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
            ciphertext = cipher.doFinal(plaintext)
            val nonce = cipher.iv
            envelope = ByteBuffer.allocate(1 + nonce.size + ciphertext.size)
                .put(FORMAT_VERSION)
                .put(nonce)
                .put(ciphertext)
                .array()

            val saved = preferences.edit()
                .putString(preferenceKey(reference), Base64.encodeToString(envelope, Base64.NO_WRAP))
                .commit()
            if (!saved) throw CredentialStoreException()
        } catch (_: Exception) {
            throw CredentialStoreException()
        } finally {
            plaintext.fill(0)
            ciphertext?.fill(0)
            envelope?.fill(0)
        }
    }

    @WorkerThread
    fun retrieve(reference: String): SecretBytes? = synchronized(processLock) {
        requireValidReference(reference)
        val encoded = preferences.getString(preferenceKey(reference), null) ?: return@synchronized null
        var envelope: ByteArray? = null
        var ciphertext: ByteArray? = null
        try {
            envelope = Base64.decode(encoded, Base64.NO_WRAP)
            if (envelope.size < 1 + GCM_NONCE_BYTES + GCM_TAG_BYTES || envelope[0] != FORMAT_VERSION) {
                throw CredentialStoreException()
            }
            val nonce = envelope.copyOfRange(1, 1 + GCM_NONCE_BYTES)
            ciphertext = envelope.copyOfRange(1 + GCM_NONCE_BYTES, envelope.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey(keyAlias(reference)), GCMParameterSpec(GCM_TAG_BITS, nonce))
            SecretBytes(cipher.doFinal(ciphertext))
        } catch (_: Exception) {
            throw CredentialStoreException()
        } finally {
            envelope?.fill(0)
            ciphertext?.fill(0)
        }
    }

    @WorkerThread
    fun delete(reference: String) = synchronized(processLock) {
        requireValidReference(reference)
        val removed = preferences.edit().remove(preferenceKey(reference)).commit()
        if (!removed) throw CredentialStoreException()
        try {
            val keyStore = keyStore()
            val alias = keyAlias(reference)
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        } catch (_: Exception) {
            throw CredentialStoreException()
        }
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val keyStore = keyStore()
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun getExistingKey(alias: String): SecretKey =
        (keyStore().getKey(alias, null) as? SecretKey) ?: throw CredentialStoreException()

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun keyAlias(reference: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(reference.toByteArray(StandardCharsets.UTF_8))
        return "audiofonyx.credential." + digest.joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }

    private fun preferenceKey(reference: String): String = keyAlias(reference)

    private fun requireValidReference(reference: String) {
        require(reference.isNotBlank() && reference.none(Char::isISOControl)) {
            "Credential reference is invalid."
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "audiofonyx.credentials.v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_VERSION: Byte = 1
        const val KEY_SIZE_BITS = 256
        const val GCM_NONCE_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        val processLock = Any()
    }
}

/** A short-lived token buffer that overwrites its bytes when closed. */
class SecretBytes internal constructor(bytes: ByteArray) : AutoCloseable {
    private var contents: ByteArray? = bytes

    /** The caller must overwrite the returned copy after using the secret. */
    fun copy(): ByteArray = synchronized(this) {
        checkNotNull(contents) { "Secret has already been closed." }.copyOf()
    }

    override fun close() = synchronized(this) {
        contents?.fill(0)
        contents = null
    }
}

class CredentialStoreException : Exception("Secure credential storage is unavailable or the entry is invalid.")
