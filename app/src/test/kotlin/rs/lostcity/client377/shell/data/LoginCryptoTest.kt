package rs.lostcity.client377.shell.data

import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * LoginVault crypto core (v1.1.0 remembered login): round trip, random
 * IVs, tamper/wrong-key rejection -> null. The AndroidKeyStore glue is
 * verified on device.
 */
class LoginCryptoTest {

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun roundTripsUserAndPassword() {
        val blob = LoginCrypto.encrypt(key, LoginCrypto.randomIv(), "bankcheck1", "kt dev pass 1F\u001Fodd")
        val saved = LoginCrypto.decrypt(key, blob)!!
        assertEquals("bankcheck1", saved.username)
        assertEquals("kt dev pass 1F\u001Fodd", saved.password)
    }

    @Test
    fun roundTripsEmptyDevAccount() {
        val blob = LoginCrypto.encrypt(key, LoginCrypto.randomIv(), "", "")
        val saved = LoginCrypto.decrypt(key, blob)!!
        assertEquals("", saved.username)
        assertEquals("", saved.password)
    }

    @Test
    fun ivIsFreshEachSeal() {
        val a = LoginCrypto.encrypt(key, LoginCrypto.randomIv(), "u", "p")
        val b = LoginCrypto.encrypt(key, LoginCrypto.randomIv(), "u", "p")
        assertNotEquals(a.joinToString(), b.joinToString())
    }

    @Test
    fun wrongKeyAndTamperedBlobYieldNull() {
        val blob = LoginCrypto.encrypt(key, LoginCrypto.randomIv(), "u", "p")
        assertNull(LoginCrypto.decrypt(otherKey, blob))
        val tampered = blob.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull(LoginCrypto.decrypt(key, tampered))
        assertNull(LoginCrypto.decrypt(key, ByteArray(LoginCrypto.IV_LEN)))
    }

    @Test
    fun autoIvRoundTripsAndVaries() {
        val a = LoginCrypto.encryptAutoIv(key, "u1", "p1")
        val b = LoginCrypto.encryptAutoIv(key, "u2", "p2")
        val sa = LoginCrypto.decrypt(key, a)!!
        val sb = LoginCrypto.decrypt(key, b)!!
        assertEquals("u1", sa.username)
        assertEquals("p1", sa.password)
        assertEquals("u2", sb.username)
        assertNotEquals(a.joinToString(), b.joinToString())
    }

    @Test
    fun ivPrefixRoundTrips() {
        val iv = LoginCrypto.randomIv()
        val blob = LoginCrypto.encrypt(key, iv, "u", "p")
        assertArrayEquals(iv, blob.copyOfRange(0, LoginCrypto.IV_LEN))
    }
}
