package app.parley.speech.gemini

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SecretBox {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-GCM under a key that Android Keystore made and never gives out. */
internal class KeystoreBox(private val alias: String = "parley.gemini") : SecretBox {

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val AES_GCM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

internal class GeminiKeyStore(private val file: File, private val box: SecretBox) {
    private val _isSet = MutableStateFlow(file.exists())
    val isSet: StateFlow<Boolean> = _isSet

    fun save(key: String) {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(box.seal(key.toByteArray()))
        check(part.renameTo(file)) { "Could not store the key" }
        _isSet.value = true
    }

    /**
     * Null when no key is set, or when what is stored can never be opened again because Android has dropped or replaced the
     * key that protected it. Any other trouble with Keystore is thrown: it may pass, and is no reason to lose the user's key.
     */
    fun read(): String? {
        if (!file.exists()) return null
        val lost = try {
            return String(box.open(file.readBytes()))
        } catch (e: GeneralSecurityException) {
            e
        } catch (e: IllegalArgumentException) {
            e
        }
        if (lost is AEADBadTagException || lost is InvalidKeyException || lost is IllegalArgumentException) {
            clear()
            return null
        }
        throw lost
    }

    fun clear() {
        file.delete()
        _isSet.value = false
    }
}
