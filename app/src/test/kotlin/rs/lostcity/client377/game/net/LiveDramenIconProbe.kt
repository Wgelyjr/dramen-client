// One-shot asset probe: finds the `dramen branch` item in the live cache,
// renders its inventory icon via the production ObjType.getSprite path and
// writes a transparent PAM (/tmp/opencode/dramen-icon.pam) used for the
// app launcher icon. LC377_LIVE=host:port ./gradlew testDebugUnitTest \
//   --tests "*LiveDramenIconProbe*"
package rs.lostcity.client377.game.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.ObjType

class LiveDramenIconProbe {

    @Test
    fun extractDramenBranchIcon() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val loop = GameLoop(OkHttpClient(), host!!)
        try {
            for (tryNo in 0 until 20) {
                try {
                    loop.login(DEV_USER, DEV_PASS)
                    break
                } catch (e: Exception) {
                    if (!e.message.orEmpty().contains("responseCode=5") || tryNo == 19) throw e
                    delay(2000)
                }
            }
            loop.pumpToSpawn()
            loop.loadWorld()
            loop.pumpUntilSpawned()
            repeat(20) { loop.cycleAndRender() }

            var objId = -1
            for (id in 0 until ObjType.numDefinitions) {
                val nm = ObjType.list(id).name ?: continue
                if (nm.contains("dramen", true)) {
                    println("obj $id = $nm")
                    if (nm.equals("dramen branch", true)) objId = id
                }
            }
            println("dramen branch obj id = $objId")
            if (objId == -1) return@runBlocking

            // First getSprite fires the model request; pump until the icon
            // resolves (js5 on demand).
            var sprite: Any? = null
            for (round in 0 until 120) {
                sprite = ObjType.getSprite(objId, 1, 0)
                if (sprite != null) break
                repeat(10) { loop.cycleAndRender() }
            }
            if (sprite == null) {
                println("icon never resolved")
                return@runBlocking
            }
            // Render the returned Pix32 through Pix2D (same as DockRenderer
            // .itemIcon) and dump alpha-preserving PAM.
            loop.withPix2d {
                val px32 = sprite as rs.lostcity.client377.game.graphics.Pix32
                val w = px32.wi
                val h = px32.hi
                println("icon ${w}x$h")
                val buf = IntArray(w * h)
                rs.lostcity.client377.game.graphics.Pix2D.setPixels(buf, w, h)
                px32.plotSprite(0, 0)
                // buf holds raw RGB painted pixels; 0 = untouched. Pix32's
                // own data carries the authored alpha; reuse buf but treat
                // non-zero as opaque (icon art has no translucency in 377).
                java.io.File("/tmp/opencode/dramen-icon.pam").outputStream().use { os ->
                    os.write("P7\nWIDTH $w\nHEIGHT $h\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n".toByteArray())
                    val row = ByteArray(w * 4)
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            val p = buf[y * w + x]
                            row[x * 4] = ((p shr 16) and 0xff).toByte()
                            row[x * 4 + 1] = ((p shr 8) and 0xff).toByte()
                            row[x * 4 + 2] = (p and 0xff).toByte()
                            row[x * 4 + 3] = if (p == 0) 0 else 0xff.toByte()
                        }
                        os.write(row)
                    }
                }
                println("wrote /tmp/opencode/dramen-icon.pam")
            }
        } finally {
            loop.close()
        }
    }
}
