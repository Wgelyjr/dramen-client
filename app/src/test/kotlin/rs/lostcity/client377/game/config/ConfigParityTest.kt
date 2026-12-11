package rs.lostcity.client377.game.config

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import rs.lostcity.client377.game.io.JagFile

/**
 * Golden parity suite for the config decoders (plan §7.3): replays the
 * FNV-1a checksum over *every* definition plus serialized samples against
 * `testdata/config/golden.txt`, captured by
 * `webclient289/scripts/capture-config.ts` from the reference TS classes.
 */
class ConfigParityTest {

    companion object {
        private lateinit var testdata: File

        // golden: type -> numDefinitions, checksum, samples
        private data class GoldenType(val numDefinitions: Int, val checksum: String, val samples: List<Pair<Int, String>>)

        private lateinit var golden: Map<String, GoldenType>

        @JvmStatic
        @BeforeClass
        fun setUp() {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/config").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/config not found" }
            }
            testdata = File(dir, "testdata/config")

            val types = HashMap<String, GoldenType>()
            val samples = HashMap<String, MutableList<Pair<Int, String>>>()
            File(testdata, "golden.txt").readLines().forEach { line ->
                val f = line.split('\t')
                when (f[0]) {
                    "TYPE" -> types[f[1]] = GoldenType(f[2].toInt(), f[3], emptyList())
                    "ID" -> samples.getOrPut(f[1]) { mutableListOf() }.add(f[2].toInt() to f[3])
                }
            }
            for ((k, v) in types) types[k] = v.copy(samples = samples[k].orEmpty())
            golden = types

            val jag = JagFile(File(testdata, "config.jag").readBytes())
            SeqType.init(jag)
            LocType.init(jag)
            FloType.init(jag)
            ObjType.init(jag, true)
            NpcType.init(jag)
            IdkType.init(jag)
            SpotType.init(jag)
            VarpType.init(jag)
            VarBitType.init(jag)
            IfType.init(JagFile(File(testdata, "interface.jag").readBytes()))
        }

        // --- serializer mirroring the TS capture (byte-for-byte) --------------

        fun ser(v: Any?): String = when (v) {
            null -> "null"
            is Int -> v.toString()
            is Boolean -> v.toString()
            is String -> serString(v)
            is IntArray -> buildString {
                append('[')
                v.forEachIndexed { i, x -> if (i > 0) append(','); append(ser(x)) }
                append(']')
            }
            is ShortArray -> buildString {
                append('[')
                v.forEachIndexed { i, x -> if (i > 0) append(','); append(ser(x.toInt())) }
                append(']')
            }
            is Array<*> -> buildString {
                append('[')
                v.forEachIndexed { i, x -> if (i > 0) append(','); append(ser(x)) }
                append(']')
            }
            else -> throw IllegalStateException("unserializable: $v")
        }

        /** Mirrors `JSON.stringify` for strings (TS `ser` uses it verbatim). */
        private fun serString(s: String): String = buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c < ' ') append("\\u").append(String.format("%04x", c.code)) else append(c)
                }
            }
            append('"')
        }

        fun fields(vararg kv: Pair<String, Any?>): String = kv.joinToString(";") { (k, v) -> "$k=${ser(v)}" }

        fun fnv1a(prev: Int, text: String): Int {
            var h = prev
            for (b in text.toByteArray(Charsets.UTF_8)) {
                h = h xor b.toInt()
                h *= 0x01000193
            }
            return h
        }

        fun checksum(numDefinitions: Int, serOf: (Int) -> String): String {
            var h = 0x811C9DC5.toInt()
            for (id in 0 until numDefinitions) {
                h = fnv1a(h, serOf(id) + "\n")
            }
            return h.toUInt().toString(16)
        }
    }

    // --- per-type field serializers (key order pinned by the capture) --------

    private fun serVarBit(t: VarBitType) = fields(
        "basevar" to t.basevar, "startbit" to t.startbit, "endbit" to t.endbit, "debugname" to t.debugname,
    )

    private fun serVarp(t: VarpType) = fields("clientcode" to t.clientcode)

    private fun serFlo(t: FloType) = fields(
        "colour" to t.colour, "mapcolour" to t.mapcolour, "texture" to t.texture,
        "overlay" to t.overlay, "occlude" to t.occlude, "debugname" to t.debugname,
        "hue" to t.hue, "saturation" to t.saturation, "lightness" to t.lightness,
        "chroma" to t.chroma, "underlayHue" to t.underlayHue,
    )

    private fun serSeq(t: SeqType) = fields(
        "numFrames" to t.numFrames, "frames" to t.frames, "iframes" to t.iframes, "delay" to t.delay,
        "loops" to t.loops, "walkmerge" to t.walkmerge, "reachforward" to t.reachforward,
        "priority" to t.priority, "replaceheldleft" to t.replaceheldleft, "replaceheldright" to t.replaceheldright,
        "maxloops" to t.maxloops, "preanim_move" to t.preanimMove, "postanim_move" to t.postanimMove,
        "duplicatebehaviour" to t.duplicatebehaviour,
    )

    private fun serIdk(t: IdkType) = fields(
        "part" to t.part, "model" to t.model, "recol_s" to t.recolS, "recol_d" to t.recolD,
        "head" to t.head, "disable" to t.disable,
    )

    private fun serSpot(t: SpotType) = fields(
        "id" to t.id, "model" to t.model, "anim" to t.anim, "recol_s" to t.recolS, "recol_d" to t.recolD,
        "resizeh" to t.resizeh, "resizev" to t.resizev, "angle" to t.angle, "ambient" to t.ambient,
        "contrast" to t.contrast,
    )

    private fun serNpc(t: NpcType) = fields(
        "id" to t.id, "name" to t.name, "desc" to t.desc, "size" to t.size, "model" to t.model,
        "head" to t.head, "readyanim" to t.readyanim, "walkanim" to t.walkanim, "walkanim_b" to t.walkanimB,
        "walkanim_r" to t.walkanimR, "walkanim_l" to t.walkanimL, "recol_s" to t.recolS, "recol_d" to t.recolD,
        "op" to t.op, "minimap" to t.minimap, "vislevel" to t.vislevel, "resizeh" to t.resizeh,
        "resizev" to t.resizev, "alwaysontop" to t.alwaysontop, "ambient" to t.ambient, "contrast" to t.contrast,
        "headicon" to t.headicon, "turnspeed" to t.turnspeed, "multivarbit" to t.multivarbit,
        "multivarp" to t.multivarp, "multinpc" to t.multinpc, "active" to t.active,
    )

    private fun serLoc(t: LocType) = fields(
        "id" to t.id, "model" to t.model, "shape" to t.shape, "name" to t.name, "desc" to t.desc,
        "recol_s" to t.recolS, "recol_d" to t.recolD, "width" to t.width, "length" to t.length,
        "blockwalk" to t.blockwalk, "blockrange" to t.blockrange, "active" to t.active,
        "hillskew" to t.hillskew, "sharelight" to t.sharelight, "occlude" to t.occlude, "anim" to t.anim,
        "wallwidth" to t.wallwidth, "ambient" to t.ambient, "contrast" to t.contrast, "op" to t.op,
        "mapfunction" to t.mapfunction, "mapscene" to t.mapscene, "mirror" to t.mirror, "shadow" to t.shadow,
        "resizex" to t.resizex, "resizey" to t.resizey, "resizez" to t.resizez, "offsetx" to t.offsetx,
        "offsety" to t.offsety, "offsetz" to t.offsetz, "forceapproach" to t.forceapproach,
        "forcedecor" to t.forcedecor, "breakroutefinding" to t.breakroutefinding,
        "raiseobject" to t.raiseobject, "multiloc" to t.multiloc, "multivarbit" to t.multivarbit,
        "multivarp" to t.multivarp,
    )

    private fun serObj(t: ObjType) = fields(
        "id" to t.id, "model" to t.model, "name" to t.name, "desc" to t.desc, "recol_s" to t.recolS,
        "recol_d" to t.recolD, "zoom2d" to t.zoom2d, "xan2d" to t.xan2d, "yan2d" to t.yan2d,
        "zan2d" to t.zan2d, "xof2d" to t.xof2d, "yof2d" to t.yof2d, "stackable" to t.stackable,
        "cost" to t.cost, "members" to t.members, "op" to t.op, "iop" to t.iop, "manwear" to t.manwear,
        "manwear2" to t.manwear2, "manwearOffset" to t.manwearOffset, "womanwear" to t.womanwear,
        "womanwear2" to t.womanwear2, "womanwearOffset" to t.womanwearOffset, "manwear3" to t.manwear3,
        "womanwear3" to t.womanwear3, "manhead" to t.manhead, "manhead2" to t.manhead2,
        "womanhead" to t.womanhead, "womanhead2" to t.womanhead2, "countobj" to t.countobj,
        "countco" to t.countco, "certlink" to t.certlink, "certtemplate" to t.certtemplate,
        "resizex" to t.resizex, "resizey" to t.resizey, "resizez" to t.resizez, "ambient" to t.ambient,
        "contrast" to t.contrast, "team" to t.team,
    )

    private fun check(
        type: String,
        numDefinitions: Int,
        serOf: (Int) -> String,
    ) {
        val g = golden.getValue(type)
        assertEquals("$type numDefinitions", g.numDefinitions, numDefinitions)
        assertEquals("$type full-set checksum", g.checksum, checksum(numDefinitions, serOf))
        for ((id, expected) in g.samples) {
            assertEquals("$type id $id", expected, serOf(id))
        }
    }

    @Test fun varbitMatchesTsReference() = check("varbit", VarBitType.numDefinitions) { serVarBit(VarBitType.list[it]) }
    @Test fun varpMatchesTsReference() = check("varp", VarpType.numDefinitions) { serVarp(VarpType.list[it]) }
    @Test fun floMatchesTsReference() = check("flo", FloType.numDefinitions) { serFlo(FloType.list[it]) }
    @Test fun seqMatchesTsReference() = check("seq", SeqType.numDefinitions) { serSeq(SeqType.list[it]) }
    @Test fun idkMatchesTsReference() = check("idk", IdkType.numDefinitions) { serIdk(IdkType.list[it]) }
    @Test fun spotanimMatchesTsReference() = check("spotanim", SpotType.numDefinitions) { serSpot(SpotType.list[it]) }
    @Test fun npcMatchesTsReference() = check("npc", NpcType.numDefinitions) { serNpc(NpcType.list(it)) }
    @Test fun locMatchesTsReference() = check("loc", LocType.numDefinitions) { serLoc(LocType.list(it)) }
    @Test fun objMatchesTsReference() = check("obj", ObjType.numDefinitions) { serObj(ObjType.list(it)) }
    @Test fun interfaceMatchesTsReference() = check("interface", IfType.numDefinitions) {
        IfType.list[it]?.let { com -> serIf(com) } ?: "UNDEF"
    }

    private fun serIf(t: IfType) = fields(
        "id" to t.id, "layerId" to t.layerId, "type" to t.type, "buttonType" to t.buttonType,
        "clientCode" to t.clientCode, "width" to t.width, "height" to t.height, "trans" to t.trans,
        "overLayerId" to t.overLayerId, "scriptComparator" to t.scriptComparator,
        "scriptOperand" to t.scriptOperand, "scripts" to t.scripts, "scrollHeight" to t.scrollHeight,
        "hide" to t.hide, "children" to t.children, "childX" to t.childX, "childY" to t.childY,
        "linkObjType" to t.linkObjType, "linkObjNumber" to t.linkObjNumber, "objSwap" to t.objSwap,
        "objOps" to t.objOps, "objUse" to t.objUse, "objReplace" to t.objReplace,
        "marginX" to t.marginX, "marginY" to t.marginY, "invBackgroundX" to t.invBackgroundX,
        "invBackgroundY" to t.invBackgroundY, "iop" to t.iop, "fill" to t.fill, "centre" to t.centre,
        "shadow" to t.shadow, "text" to t.text, "text2" to t.text2, "colour" to t.colour,
        "colour2" to t.colour2, "colourOver" to t.colourOver, "colour2Over" to t.colour2Over,
        "model1Type" to t.model1Type, "model1Id" to t.model1Id, "model2Id" to t.model2Id,
        "model2Type" to t.model2Type, "modelAnim" to t.modelAnim, "modelAnim2" to t.modelAnim2,
        "modelZoom" to t.modelZoom, "modelXAn" to t.modelXAn, "modelYAn" to t.modelYAn,
        "targetVerb" to t.targetVerb, "targetBase" to t.targetBase, "targetMask" to t.targetMask,
        "buttonText" to t.buttonText,
    )
}
