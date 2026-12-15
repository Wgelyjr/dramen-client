package rs.lostcity.client377.shell.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Remembered login (v1.1.0): username + password persisted across app
 * runs, sealed with an AES/GCM key that lives in the Android Keystore
 * (hardware-backed where the device supports it; the key is
 * non-exportable, so the plaintext is unrecoverable from the file).
 *
 * The blob layout is `iv(12) || ciphertext+tag`, base64'd into the shell
 * DataStore. Corruption or a wiped keystore resolves to "no saved
 * login" — never a crash. Account and password are joined with 0x1F,
 * a character the 2003 login flow never carries.
 */
data class SavedLogin(val username: String, val password: String)

/** Pure crypto half; unit-testable with any [SecretKey] (no Android needed). */
object LoginCrypto {

    const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val SEP = '\u001F'

    fun encrypt(key: SecretKey, iv: ByteArray, username: String, password: String): ByteArray {
        require(iv.size == IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return iv + cipher.doFinal("$username$SEP$password".toByteArray())
    }

    /**
     * Provider-IV variant: AndroidKeyStore GCM ciphers refuse caller IVs
     * ("Caller-provided IV not permitted") and always generate one; the
     * generated IV is read back off the cipher. Device-verified path.
     */
    fun encryptAutoIv(key: SecretKey, username: String, password: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal("$username$SEP$password".toByteArray())
    }

    /** Null when the blob is corrupt, tampered with, or the key changed. */
    fun decrypt(key: SecretKey, blob: ByteArray): SavedLogin? = try {
        if (blob.size <= IV_LEN) {
            null
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, blob.copyOfRange(0, IV_LEN)),
            )
            val plain = String(cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN))
            val parts = plain.split(SEP, limit = 2)
            if (parts.size != 2) null else SavedLogin(parts[0], parts[1])
        }
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    fun randomIv(): ByteArray = ByteArray(IV_LEN).also { java.security.SecureRandom().nextBytes(it) }
}

/** Android Keystore wrapper: fetch-or-create the sealing key. */
object LoginKeyring {

    private const val ANDROID_NS = "AndroidKeyStore"
    private const val ALIAS = "rs.lostcity.client377.login"

    fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_NS).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_NS)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    fun seal(username: String, password: String): String =
        Base64.getEncoder().encodeToString(LoginCrypto.encryptAutoIv(key(), username, password))

    fun open(blob: String): SavedLogin? = try {
        LoginCrypto.decrypt(key(), Base64.getDecoder().decode(blob))
    } catch (e: IllegalArgumentException) {
        null
    }
}
