package rs.lostcity.client377.game.dash3d

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Golden replay for the [Model] decoder (plan §7.3): raw (gunzipped) model
 * files from `testdata/models/` decoded through [Model.unpack]/[Model.load],
 * geometry serialized and FNV-1a hashed exactly like
 * `webclient289/scripts/capture-models.ts`.
 */
class ModelParityTest {

    private companion object {
        fun testdata(): File {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/models").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/models not found" }
            }
            return File(dir, "testdata/models")
        }

        fun ser(v: IntArray?): String = if (v == null) "null" else v.joinToString(",", "[", "]")
        fun fnv1a(text: String): String {
            var h = -2128831035 // 2166136261 as signed Int32
            for (c in text) {
                h = h xor (c.code and 0xff)
                h = (h * 0x01000193).toInt()
            }
            return (h.toLong() and 0xffffffffL).toString(16)
        }
    }

    @Test
    fun modelDecodeMatchesTsReference() {
        val dir = testdata()
        val rows = File(dir, "golden.txt").readLines().filter { it.isNotEmpty() }.map { it.split('\t') }
        check(rows.isNotEmpty())
        Model.meta = arrayOfNulls(70000)

        for ((_, idStr, counts, checksum) in rows) {
            val id = idStr.toInt()
            val src = File(dir, "$id.bin").readBytes()
            Model.unpack(id, src)
            val m = Model.loadModel(id)
            check(m != null) { "load($id) null" }
            assertEquals("numPoints $id", counts.split(' ')[0].toInt(), m.numPoints)
            assertEquals("numFaces $id", counts.split(' ')[1].toInt(), m.numFaces)
            assertEquals("numT $id", counts.split(' ')[2].toInt(), m.numT)

            val text = buildString {
                append("priority=").append(m.priority)
                append(";pointX=").append(ser(m.pointX))
                append(";pointY=").append(ser(m.pointY))
                append(";pointZ=").append(ser(m.pointZ))
                append(";faceVertexA=").append(ser(m.faceVertexA))
                append(";faceVertexB=").append(ser(m.faceVertexB))
                append(";faceVertexC=").append(ser(m.faceVertexC))
                append(";faceColour=").append(ser(m.faceColour))
                append(";faceTextureP=").append(ser(m.faceTextureP))
                append(";faceTextureM=").append(ser(m.faceTextureM))
                append(";faceTextureN=").append(ser(m.faceTextureN))
                append(";vertexLabel=").append(ser(m.vertexLabel))
                append(";faceRenderType=").append(ser(m.faceRenderType))
                append(";facePriority=").append(ser(m.facePriority))
                append(";faceAlpha=").append(ser(m.faceAlpha))
                append(";faceLabel=").append(ser(m.faceLabel))
            }
            assertEquals("model $id geometry checksum", checksum, fnv1a(text))
        }
    }
}
