package app.vaultchat.platform.lock

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.vaultchat.domain.lock.PasscodeHasher
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Hashes the chats passcode (D-36) with HMAC-SHA256 under a key that never leaves the Android Keystore, so the short
 * passcode cannot be guessed from a copy of the app's files on another device.
 */
class KeystorePasscodeHasher : PasscodeHasher {
    @Volatile private var cached: SecretKey? = null

    override fun hash(salt: ByteArray, code: String): ByteArray {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(key())
        mac.update(salt)
        return mac.doFinal(code.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    private fun key(): SecretKey {
        cached?.let { return it }
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        val key = existing ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
        return key.also { cached = it }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "chat_lock_passcode_v1"
        const val ALGORITHM = "HmacSHA256"
    }
}
