package rs.lostcity.client377.game.net

import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.io.Packet

/**
 * Live login smoke against a running dev engine. Gated on the `LC377_LIVE`
 * environment variable (points at `host:port`), so CI/offline runs skip it:
 * `LC377_LIVE=localhost:8888 ./gradlew testDebugUnitTest --tests '*LiveLoginTest*'`
 */
class LiveLoginTest {

    @Test
    fun login92AndReadMessages() {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        // jagChecksum: nine g4 ints off /crc (mirrors Client.getJagChecksums)
        val crc = java.net.URL("http://$host/crc").openStream().use { it.readAllBytes() }
        val checksums = Packet(crc)
        val jagChecksum = IntArray(9) { checksums.g4() }

        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        val result = LoginSession.login(host!!, username, "testpass", jagChecksum)
        assertTrue("login failed: $result", result is LoginResult.Success)
        val session = (result as LoginResult.Success).session

        // keepalive like the client sends right after login
        session.beginOut(ClientProt.NO_TIMEOUT)
        session.flushOut()

        var messages = 0
        val seen = StringBuilder()
        while (messages < 25) {
            val (opcode, payload) = session.nextMessage()
            seen.append(opcode).append(':').append(payload.data.size).append(' ')
            messages++
        }
        session.close()
        println("live login OK user=$username — first $messages messages: $seen")
        assertTrue("expected at least one message", messages > 0)
    }

    /**
     * The dev account: the login form's blank username + blank password
     * ("empty credentials") maps to the stable [DEV_USER]/[DEV_PASS] wire
     * pair — the engine itself rejects empty wire strings (`World.ts`
     * requires a 1–12 char username and 1–20 char password), so the client
     * substitutes. The shell's "Play (dev account)" relies on this.
     */
    @Test
    fun devAccountEmptyCredentials() {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val crc = java.net.URL("http://$host/crc").openStream().use { it.readAllBytes() }
        val checksums = Packet(crc)
        val jagChecksum = IntArray(9) { checksums.g4() }

        val result = LoginSession.login(host!!, DEV_USER, DEV_PASS, jagChecksum)
        val code = (result as? LoginResult.Rejected)?.responseCode
        assertTrue("dev login failed: $result${code?.let { " (code $it)" } ?: ""}", result is LoginResult.Success)
        val session = (result as LoginResult.Success).session
        session.beginOut(ClientProt.NO_TIMEOUT)
        session.flushOut()
        var messages = 0
        while (messages < 10) {
            session.nextMessage()
            messages++
        }
        session.close()
        println("dev account login OK ($DEV_USER, stable dev save) — $messages messages")

        // And prove the engine's gate: empty wire credentials are rejected.
        val empty = LoginSession.login(host, "", "", jagChecksum)
        assertTrue("empty credentials unexpectedly accepted: $empty", empty is LoginResult.Rejected)
    }
}
