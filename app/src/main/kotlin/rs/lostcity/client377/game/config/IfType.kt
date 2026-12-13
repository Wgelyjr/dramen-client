package rs.lostcity.client377.game.config

import rs.lostcity.client377.shell.GameLog
import rs.lostcity.client377.game.datastruct.JString
import rs.lostcity.client377.game.datastruct.LruCache
import rs.lostcity.client377.game.graphics.Pix32
import rs.lostcity.client377.game.graphics.PixFont
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Component kinds (`ComponentType` in the TS reference). */
object ComponentType {
    const val TYPE_LAYER = 0
    const val TYPE_UNUSED = 1
    const val TYPE_INV = 2
    const val TYPE_RECT = 3
    const val TYPE_TEXT = 4
    const val TYPE_GRAPHIC = 5
    const val TYPE_MODEL = 6
    const val TYPE_INV_TEXT = 7
}

/** Button kinds (`ButtonType` in the TS reference). */
object ButtonType {
    const val BUTTON_OK = 1
    const val BUTTON_TARGET = 2
    const val BUTTON_CLOSE = 3
    const val BUTTON_TOGGLE = 4
    const val BUTTON_SELECT = 5
    const val BUTTON_CONTINUE = 6
}

/**
 * Interface component definition (port of `config/IfType.ts`). Deviations:
 * TS `Uint16Array`/`Int16Array` fields → `IntArray`/`ShortArray`; scripts are
 * `IntArray` (opcode words). Model cache is deferred with the renderer.
 */
class IfType {
    var animFrame: Int = 0
    var animCycle: Int = 0
    var id: Int = -1
    var layerId: Int = -1

    /** Enclosing panel (assigned in [init] after decode). */
    var parent: IfType? = null
    var x: Int = 0
    var y: Int = 0
    var type: Int = -1
    var buttonType: Int = -1
    var clientCode: Int = 0
    var width: Int = 0
    var height: Int = 0
    var trans: Int = 0
    var overLayerId: Int = -1
    var scripts: Array<IntArray?>? = null
    var scriptComparator: IntArray? = null
    var scriptOperand: IntArray? = null
    var scrollHeight: Int = 0
    var scrollPos: Int = 0
    var hide: Boolean = false
    var children: IntArray? = null
    var childX: IntArray? = null
    var childY: IntArray? = null
    var linkObjType: IntArray? = null
    var linkObjNumber: IntArray? = null
    var objSwap: Boolean = false
    var objOps: Boolean = false
    var objUse: Boolean = false
    var objReplace: Boolean = false
    var marginX: Int = 0
    var marginY: Int = 0
    var invBackgroundX: ShortArray? = null
    var invBackgroundY: ShortArray? = null
    var invBackground: Array<Pix32?>? = null
    var iop: Array<String?>? = null
    var fill: Boolean = false
    var centre: Boolean = false
    var font: PixFont? = null
    var shadow: Boolean = false
    var text: String? = null
    var text2: String? = null
    var colour: Int = 0
    var colour2: Int = 0
    var colourOver: Int = 0
    var colour2Over: Int = 0
    var graphic: Pix32? = null
    var graphic2: Pix32? = null
    var model1Type: Int = 0
    var model1Id: Int = 0
    var model2Id: Int = 0
    var model2Type: Int = 0
    var modelAnim: Int = 0
    var modelAnim2: Int = 0
    var modelZoom: Int = 0
    var modelXAn: Int = 0
    var modelYAn: Int = 0
    var targetVerb: String? = null
    var targetBase: String? = null
    var targetMask: Int = 0
    var buttonText: String? = null

    companion object {
        lateinit var list: Array<IfType?>
            private set
        var numDefinitions: Int = 0
            private set

        private var spriteCache: LruCache<Pix32>? = null

        operator fun get(id: Int): IfType = requireNotNull(list[id]) { "IfType $id" }

        fun init(interfaces: JagFile, media: JagFile? = null, fonts: Array<PixFont?>? = null) {
            spriteCache = LruCache(50000)

            val data = Packet(interfaces.read("data") ?: throw IllegalArgumentException("interface data missing"))
            var layer = -1

            numDefinitions = data.g2()
            list = arrayOfNulls(numDefinitions)

            while (data.pos < data.data.size) {
                var id = data.g2()
                if (id == 65535) {
                    layer = data.g2()
                    id = data.g2()
                }

                val com = IfType().also { list[id] = it }
                com.id = id
                com.layerId = layer

                com.type = data.g1()
                com.buttonType = data.g1()
                com.clientCode = data.g2()
                com.width = data.g2()
                com.height = data.g2()
                com.trans = data.g1b()

                com.overLayerId = data.g1()
                if (com.overLayerId == 0) {
                    com.overLayerId = -1
                } else {
                    com.overLayerId = ((com.overLayerId - 1) shl 8) + data.g1()
                }

                val scriptStackCount = data.g1()
                if (scriptStackCount > 0) {
                    com.scriptComparator = IntArray(scriptStackCount)
                    com.scriptOperand = IntArray(scriptStackCount)

                    for (i in 0 until scriptStackCount) {
                        com.scriptComparator!![i] = data.g1()
                        com.scriptOperand!![i] = data.g2()
                    }
                }

                val scriptCount = data.g1()
                if (scriptCount > 0) {
                    val scripts = arrayOfNulls<IntArray>(scriptCount).also { com.scripts = it }

                    for (i in 0 until scriptCount) {
                        val opcodeCount = data.g2()
                        val script = IntArray(opcodeCount)
                        scripts[i] = script
                        for (j in 0 until opcodeCount) {
                            script[j] = data.g2()
                        }
                    }
                }

                if (com.type == ComponentType.TYPE_LAYER) {
                    com.scrollHeight = data.g2()
                    com.hide = data.g1() == 1

                    val childCount = data.g2()
                    val children = IntArray(childCount).also { com.children = it }
                    val childX = IntArray(childCount).also { com.childX = it }
                    val childY = IntArray(childCount).also { com.childY = it }

                    for (i in 0 until childCount) {
                        children[i] = data.g2()
                        childX[i] = data.g2b()
                        childY[i] = data.g2b()
                    }
                    // 377 packs no parent ref; children decode inside their
                    // parent's block, so link them here (TS derives composit)
                    for (cid in children) {
                        list[cid]?.parent = com
                    }
                }

                if (com.type == ComponentType.TYPE_UNUSED) {
                    data.pos += 3
                }

                if (com.type == ComponentType.TYPE_INV) {
                    com.linkObjType = IntArray(com.width * com.height)
                    com.linkObjNumber = IntArray(com.width * com.height)

                    com.objSwap = data.g1() == 1
                    com.objOps = data.g1() == 1
                    com.objUse = data.g1() == 1
                    com.objReplace = data.g1() == 1

                    com.marginX = data.g1()
                    com.marginY = data.g1()

                    val invBackgroundX = ShortArray(20).also { com.invBackgroundX = it }
                    val invBackgroundY = ShortArray(20).also { com.invBackgroundY = it }
                    com.invBackground = arrayOfNulls(20)

                    for (i in 0 until 20) {
                        if (data.g1() == 1) {
                            invBackgroundX[i] = data.g2b().toShort()
                            invBackgroundY[i] = data.g2b().toShort()

                            val graphic = data.gjstr()
                            if (media != null && graphic.isNotEmpty()) {
                                val spriteIndex = graphic.lastIndexOf(',')
                                com.invBackground!![i] =
                                    getSprite(media, graphic.substring(0, spriteIndex), graphic.substring(spriteIndex + 1).trim().toIntOrNull() ?: 0)
                            }
                        }
                    }

                    val iop = arrayOfNulls<String>(5).also { com.iop = it }
                    for (i in 0 until 5) {
                        iop[i] = data.gjstr().ifEmpty { null }
                    }
                }

                if (com.type == ComponentType.TYPE_RECT) {
                    com.fill = data.g1() == 1
                }

                if (com.type == ComponentType.TYPE_TEXT || com.type == ComponentType.TYPE_UNUSED) {
                    com.centre = data.g1() == 1

                    val font = data.g1()
                    if (fonts != null) {
                        com.font = fonts[font]
                    }

                    com.shadow = data.g1() == 1
                }

                if (com.type == ComponentType.TYPE_TEXT) {
                    com.text = data.gjstr()
                    com.text2 = data.gjstr()
                }

                if (com.type == ComponentType.TYPE_UNUSED || com.type == ComponentType.TYPE_RECT || com.type == ComponentType.TYPE_TEXT) {
                    com.colour = data.g4()
                }

                if (com.type == ComponentType.TYPE_RECT || com.type == ComponentType.TYPE_TEXT) {
                    com.colour2 = data.g4()
                    com.colourOver = data.g4()
                    com.colour2Over = data.g4()
                }

                if (com.type == ComponentType.TYPE_GRAPHIC) {
                    val graphic = data.gjstr()
                    if (media != null && graphic.isNotEmpty()) {
                        val index = graphic.lastIndexOf(',')
                        com.graphic = getSprite(media, graphic.substring(0, index), graphic.substring(index + 1).trim().toIntOrNull() ?: 0)
                    }

                    val activeGraphic = data.gjstr()
                    if (media != null && activeGraphic.isNotEmpty()) {
                        val index = activeGraphic.lastIndexOf(',')
                        com.graphic2 = getSprite(media, activeGraphic.substring(0, index), activeGraphic.substring(index + 1).trim().toIntOrNull() ?: 0)
                    }
                }

                if (com.type == ComponentType.TYPE_MODEL) {
                    val model = data.g1()
                    if (model != 0) {
                        com.model1Type = 1
                        com.model1Id = ((model - 1) shl 8) + data.g1()
                    }

                    val activeModel = data.g1()
                    if (activeModel != 0) {
                        com.model2Type = 1
                        com.model2Id = ((activeModel - 1) shl 8) + data.g1()
                    }

                    com.modelAnim = data.g1()
                    if (com.modelAnim == 0) {
                        com.modelAnim = -1
                    } else {
                        com.modelAnim = ((com.modelAnim - 1) shl 8) + data.g1()
                    }

                    com.modelAnim2 = data.g1()
                    if (com.modelAnim2 == 0) {
                        com.modelAnim2 = -1
                    } else {
                        com.modelAnim2 = ((com.modelAnim2 - 1) shl 8) + data.g1()
                    }

                    com.modelZoom = data.g2()
                    com.modelXAn = data.g2()
                    com.modelYAn = data.g2()
                }

                if (com.type == ComponentType.TYPE_INV_TEXT) {
                    com.linkObjType = IntArray(com.width * com.height)
                    com.linkObjNumber = IntArray(com.width * com.height)

                    com.centre = data.g1() == 1

                    val font = data.g1()
                    if (fonts != null) {
                        com.font = fonts[font]
                    }

                    com.shadow = data.g1() == 1
                    com.colour = data.g4()
                    com.marginX = data.g2b()
                    com.marginY = data.g2b()

                    com.objOps = data.g1() == 1

                    val iop = arrayOfNulls<String>(5).also { com.iop = it }
                    for (i in 0 until 5) {
                        iop[i] = data.gjstr().ifEmpty { null }
                    }
                }

                if (com.type == 8) {
                    // New in 377: a bare text component (engine Component.decode case 8).
                    com.text = data.gjstr()
                }

                if (com.buttonType == ButtonType.BUTTON_TARGET || com.type == ComponentType.TYPE_INV) {
                    com.targetVerb = data.gjstr()
                    com.targetBase = data.gjstr()
                    com.targetMask = data.g2()
                }

                if (com.buttonType == ButtonType.BUTTON_OK || com.buttonType == ButtonType.BUTTON_TOGGLE ||
                    com.buttonType == ButtonType.BUTTON_SELECT || com.buttonType == ButtonType.BUTTON_CONTINUE
                ) {
                    com.buttonText = data.gjstr()

                    if (com.buttonText!!.isEmpty()) {
                        com.buttonText = when (com.buttonType) {
                            ButtonType.BUTTON_OK -> "Ok"
                            ButtonType.BUTTON_TOGGLE -> "Select"
                            ButtonType.BUTTON_SELECT -> "Select"
                            ButtonType.BUTTON_CONTINUE -> "Continue"
                            else -> com.buttonText
                        }
                    }
                }
            }

            // Parent links second pass: the per-decode link above misses
            // children whose records come BEFORE their parent in the data
            // (list[cid] still null then), which broke componentScreen's
            // ancestor walk — bank_main:inv (5382) lost 5292's offset and
            // bank taps computed the wrong slot (v0.31.33).
            for (com in list) {
                val kids = com?.children ?: continue
                for (cid in kids) {
                    list[cid]?.parent = com
                }
            }

            spriteCache = null
        }

        private val missLogged = java.util.HashSet<String>()

        /**
         * uids whose depack failed (missing file / out-of-range sprite).
         * Without this negative cache every frame re-depacks from scratch;
         * the throwaway JagFile read buffers starved the GC into OOM
         * (v0.30.7 device pass). TS can't hit this: a failed `cache.use()`
         * never enqueues a fetch, while the Kotlin read path allocates.
         */
        private val missCached = java.util.HashSet<Long>()

        private fun getSprite(media: JagFile, name: String, spriteIndex: Int): Pix32? {
            val uid = (JString.hashCode(name) shl 8) or spriteIndex.toLong()

            val cached = spriteCache?.find(uid)
            if (cached != null) return cached
            if (missCached.contains(uid)) return null

            return try {
                val image = Pix32.depack(media, name, spriteIndex)
                spriteCache?.put(image, uid)
                image
            } catch (_: Exception) {
                missCached.add(uid)
                if (missLogged.add(name)) runCatching { GameLog.w("LC377", "sprite miss: $name,$spriteIndex") }
                null
            }
        }
    }
}
