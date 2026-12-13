package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.config.ComponentType
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.config.NpcType
import rs.lostcity.client377.game.config.ObjType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.graphics.Colour
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.graphics.Pix32

/**
 * TS `Client.drawInterface` (10451-10790) + `drawScrollbar` (10879): walks a
 * component tree painting regions/text/graphics/inventory icons with the
 * hover/active colouring and `%1`..`%5` var substitution. [hitComponent]
 * resolves the interactive component under a point (TS mouse-loop walk).
 */
object InterfaceRenderer {

    private const val SCROLLBAR_TRACK = 0x2c1908
    private const val SCROLLBAR_GRIP_FOREGROUND = 0x5d5447
    private const val SCROLLBAR_GRIP_HIGHLIGHT = 0x9c8863
    private const val SCROLLBAR_GRIP_LOWLIGHT = 0x3b3122

    /** Model render cache (TS IfType.modelCache). */
    /**
     * Set when an inv slot wanted an icon that was not renderable yet
     * (the item's 3D model js5 is still on demand). TS repaints every frame
     * so icons appear the moment the model lands; the dock's per-revision
     * bitmap cache needs this hint to re-render instead of freezing empty.
     */
    @Volatile
    var pendingIconRetry = false

    private class ModelNode(val model: Model?) : rs.lostcity.client377.game.datastruct.Linkable2()

    private var modelCache: rs.lostcity.client377.game.datastruct.LruCache<ModelNode>? =
        rs.lostcity.client377.game.datastruct.LruCache(30)

    /** Last composed design preview (TS idkDesignRedraw pairing). */
    private var designPreviewRevision = -1L
    private var designModel: Model? = null

    /** TS `IfType.getTempModel`: resolve + anim-copy the component model. */
    private fun getTempModel(state: InterfaceState, com: IfType, primaryFrame: Int, secondaryFrame: Int, active: Boolean): Model? {
        val cache = modelCache ?: return null
        val type = if (active) com.model2Type else com.model1Type
        val id = if (active) com.model2Id else com.model1Id
        if (type == 5 && id == -1) {
            return null
        }
        val key = (type shl 16) + id
        // TS `IfType.getModel`: the cache holds the BASE model; the animated,
        // lit copy is rebuilt every draw (below).
        var base = cache.find(key.toLong())?.model
        if (base == null) {
            var model: Model? = null
            // TS `IfType.getModel`: 1 = graphics model, 2 = npc head,
            // 3 = local-player head, 4 = obj model unlit. (This port once had
            // 1 = npc / 2 = obj — every interface MODEL component drew another
            // entity; the level-up popup icon bug.)
            if (type == 1) {
                model = Model.loadModel(id)
            } else if (type == 2) {
                model = if (id in 0 until NpcType.numDefinitions) NpcType.list(id).getHead() else null
            } else if (type == 3) {
                // local-player chat head (TS type 3): the avatar rebuilt from
                // every appearance slot's head model (ClientPlayer.getHeadModel).
                model = state.headPlayer?.getHeadModel()
            } else if (type == 4) {
                model = ObjType.list(id).getModelUnlit(50)
            }
            // type 0 (unset) and 5 draw nothing, as in TS.
            if (model == null) {
                return null
            }
            base = model
            cache.put(ModelNode(base), key.toLong())
        }
        // TS `IfType.getTempModel` tail: copyForAnim + animate + calculateNormals.
        // The `calculateNormals(64, 768, -50, -10, -50, true)` is what allocates
        // faceColourA/B/C — without it render3 NPEs on the throw and the whole
        // model silently drops (interface MODEL components — chat heads —
        // rendered as empty space, v0.31.16).
        if (primaryFrame == -1 && secondaryFrame == -1 && base.faceColour == null) {
            return base
        }
        val tmp = Model.copyForAnim(
            base,
            true,
            rs.lostcity.client377.game.dash3d.AnimFrame.animateTransparencies(primaryFrame) &&
                rs.lostcity.client377.game.dash3d.AnimFrame.animateTransparencies(secondaryFrame),
            false,
        )
        if (primaryFrame != -1 || secondaryFrame != -1) {
            tmp.prepareAnim()
        }
        if (primaryFrame != -1) {
            tmp.animate(primaryFrame)
        }
        if (secondaryFrame != -1) {
            tmp.animate(secondaryFrame)
        }
        tmp.calculateNormals(64, 768, -50, -10, -50, true)
        return tmp
    }

    /**
     * TS `clientComponent` CC_DESIGN_PREVIEW tail: compose the design
     * preview (7 kit models + recolors + ready-anim frame 0) and cache it
     * under IfType model type 5 / id 0 — the key [getTempModel] reads. The
     * cache entry is refreshed whenever the design revision moves, so an LRU
     * eviction between edits cannot strand the component on a stale model.
     */
    private fun ensureDesignPreview(state: InterfaceState, com: IfType) {
        val cache = modelCache ?: return
        val key = (5 shl 16).toLong()
        if (state.designRevision == designPreviewRevision && designModel != null) {
            // Re-seat after an LRU eviction rather than strand the component.
            if (cache.find(key) == null) {
                cache.put(ModelNode(designModel), key)
            }
            com.model1Type = 5
            com.model1Id = 0
            return
        }
        val models = arrayOfNulls<Model>(7)
        var count = 0
        for (part in 0 until 7) {
            val kit = state.designParts[part]
            if (kit >= 0) {
                val idk = rs.lostcity.client377.game.config.IdkType.list.getOrNull(kit) ?: continue
                if (!idk.checkModel()) {
                    return // models still downloading; TS bails the same way
                }
                models[count++] = idk.getModelNoCheck()
            }
        }
        val composed = Model.combineForAnim(models, count) ?: return
        for (part in 0 until 5) {
            val colour = state.designColours[part]
            if (colour != 0) {
                val recol = rs.lostcity.client377.game.dash3d.ClientPlayer.RECOL_1D[part]
                composed.recolour(recol[0], recol[colour])
                if (part == 1) {
                    val recol2 = rs.lostcity.client377.game.dash3d.ClientPlayer.RECOL_2D
                    composed.recolour(recol2[0], recol2[colour])
                }
            }
        }
        composed.prepareAnim()
        state.headPlayer?.let { player ->
            val frames = SeqType.list.getOrNull(player.readyanim)?.frames
            if (frames != null && frames.isNotEmpty()) {
                composed.animate(frames[0].toInt())
            }
        }
        composed.calculateNormals(64, 850, -30, -50, -30, true)
        com.model1Type = 5
        com.model1Id = 0
        designPreviewRevision = state.designRevision
        designModel = composed
        cache.put(ModelNode(composed), key)
    }

    /**
     * Draw [root] at (x, y) with [scrollY] applied (TS `drawInterface`).
     * [state] supplies the var VM + hover ids; [worldCycle] drives spin anims.
     */
    @Suppress("CyclomaticComplexMethod", "LongMethod")
    /**
     * True while a panel is drawn into the dark dock: interface text colors
     * target light parchment panels and vanish on the dock's brown, so dark
     * colors are lifted toward a warm near-white.
     */
    @Volatile var contrastBoost = false

    private fun boostTextColour(c: Int): Int {
        if (!contrastBoost) {
            return c
        }
        val r = (c shr 16) and 0xff
        val g = (c shr 8) and 0xff
        val b = c and 0xff
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        if (lum >= 110) {
            return c
        }
        if (r == 0 && g == 0 && b == 0) {
            return 0xFFF4E6C8.toInt()
        }
        // v0.31.36 (user: "fix the colours" on the dialogue): hue-preserving
        // lift. The old +160/+150/+130 channel shift turned the NPC name's
        // dark red (0x800000) into salmon; scale the channels instead so the
        // color READS as the same (just brighter) colour on the dark plate.
        val maxC = maxOf(r, maxOf(g, b))
        val k = 255f / maxC
        return 0xff000000.toInt() or
            ((r * k).toInt().coerceAtMost(255) shl 16) or
            ((g * k).toInt().coerceAtMost(255) shl 8) or
            ((b * k).toInt().coerceAtMost(255))
    }

    fun drawInterface(
        state: InterfaceState,
        root: IfType,
        x: Int,
        y: Int,
        scrollY: Int,
        worldCycle: Int,
        topLevel: Boolean = false,
    ) {
        if (root.type != ComponentType.TYPE_LAYER || root.children == null) {
            return
        }
        if (root.hide && state.overMainComId != root.id && state.overSideComId != root.id && state.overChatComId != root.id) {
            return
        }

        val left = Pix2D.clipMinX
        val top = Pix2D.clipMinY
        val right = Pix2D.clipMaxX
        val bottom = Pix2D.clipMaxY
        if (topLevel && scrollY == 0) {
            // Full-screen interface roots (IF_OPENFULL welcome screens) place
            // children — even the buttons — outside the root's own rect; clip
            // to the union so they draw and read as the 2004 screen did.
            val span = state.rootChildSpan(root)
            Pix2D.setClipping(x + span[0], y + span[1], x + span[2], y + span[3])
        } else {
            Pix2D.setClipping(x, y, x + root.width, y + root.height)
        }

        val children = root.children!!
        for (i in children.indices) {
            val child = IfType.list[children[i]] ?: continue
            state.clientComponent(child, worldCycle)
            if (child.clientCode == InterfaceState.CC_DESIGN_PREVIEW) {
                ensureDesignPreview(state, child)
            }
            var childX = (root.childX?.getOrNull(i) ?: 0) + x + child.x
            var childY = (root.childY?.getOrNull(i) ?: 0) + y - scrollY + child.y

            if (child.type == ComponentType.TYPE_LAYER) {
                if (child.scrollPos > child.scrollHeight - child.height) {
                    child.scrollPos = child.scrollHeight - child.height
                }
                if (child.scrollPos < 0) {
                    child.scrollPos = 0
                }
                drawInterface(state, child, childX, childY, child.scrollPos, worldCycle)
                if (child.scrollHeight > child.height) {
                    drawScrollbar(childX + child.width, childY, child.scrollPos, child.scrollHeight, child.height, state)
                }
            } else if (child.type == ComponentType.TYPE_INV) {
                drawInv(state, child, childX, childY)
            } else if (child.type == ComponentType.TYPE_RECT) {
                var hovered = false
                if (state.overChatComId == child.id || state.overSideComId == child.id || state.overMainComId == child.id) {
                    hovered = true
                }
                var colour = if (state.getIfActive(child)) {
                    if (hovered && child.colour2Over != 0) child.colour2Over else child.colour2
                } else {
                    if (hovered && child.colourOver != 0) child.colourOver else child.colour
                }
                if (child.trans == 0) {
                    if (child.fill) {
                        Pix2D.fillRect(childX, childY, child.width, child.height, colour)
                    } else {
                        Pix2D.drawRect(childX, childY, child.width, child.height, colour)
                    }
                } else if (child.fill) {
                    Pix2D.fillRectTrans(childX, childY, child.width, child.height, colour, 256 - (child.trans and 0xff))
                } else {
                    Pix2D.drawRectTrans(childX, childY, child.width, child.height, colour, 256 - (child.trans and 0xff))
                }
            } else if (child.type == ComponentType.TYPE_TEXT) {
                val font = child.font
                var text = child.text ?: continue
                var hovered = false
                if (state.overChatComId == child.id || state.overSideComId == child.id || state.overMainComId == child.id) {
                    hovered = true
                }
                val colour: Int
                if (state.getIfActive(child)) {
                    colour = if (hovered && child.colour2Over != 0) child.colour2Over else child.colour2
                    val over = child.text2
                    if (!over.isNullOrEmpty()) {
                        text = over
                    }
                } else {
                    colour = if (hovered && child.colourOver != 0) child.colourOver else child.colour
                }
                val boosted = boostTextColour(colour)
                if (child.buttonType == 6 && state.resumedPauseButton) {
                    text = "Please wait..."
                }
                if (font == null || text == null) {
                    continue
                }
                var lineY = childY + font.height
                while (text.isNotEmpty()) {
                    if ('%' in text) {
                        for (slot in 0 until 5) {
                            val marker = "%${slot + 1}"
                            while (true) {
                                val index = text.indexOf(marker)
                                if (index == -1) {
                                    break
                                }
                                text = text.substring(0, index) + state.inf(state.getIfVar(child, slot)) + text.substring(index + marker.length)
                            }
                        }
                    }
                    // TS 10718: config text encodes a line break as the two
                    // chars '\\' + 'n' (a real LF would terminate gjstr), so
                    // the split searches for the literal backslash-n pair.
                    val newline = text.indexOf("\\n")
                    val split: String
                    if (newline != -1) {
                        split = text.substring(0, newline)
                        text = text.substring(newline + 2)
                    } else {
                        split = text
                        text = ""
                    }
                    if (child.centre) {
                        font.centreStringTag(split, childX + child.width / 2, lineY, boosted, child.shadow)
                    } else {
                        font.drawStringTag(split, childX, lineY, boosted, child.shadow)
                    }
                    lineY += font.height
                }
            } else if (child.type == ComponentType.TYPE_GRAPHIC) {
                val image = if (state.getIfActive(child)) child.graphic2 else child.graphic
                image?.plotSprite(childX, childY)
            } else if (child.type == ComponentType.TYPE_MODEL) {
                val tmpX = Pix3D.originX
                val tmpY = Pix3D.originY
                Pix3D.originX = childX + child.width / 2
                Pix3D.originY = childY + child.height / 2

                val eyeY = (Pix3D.sinTable[child.modelXAn and 0x7ff] * child.modelZoom) shr 16
                // TS: the renderer's distance is the FULL cos-derived eye
                // distance — passing modelZoom/2 inflated every MODEL
                // component (289 chat heads ~10x, bank item models 2x).
                val eyeZ = (Pix3D.cosTable[child.modelXAn and 0x7ff] * child.modelZoom) shr 16
                val active = state.getIfActive(child)
                val seqId = if (active) child.modelAnim2 else child.modelAnim
                var frame = -1
                var ifFrame = -1
                if (seqId != -1) {
                    val seq = SeqType.list.getOrNull(seqId)
                    val frames = seq?.frames
                    val iframes = seq?.iframes
                    if (frames != null && iframes != null && child.animFrame < frames.size) {
                        frame = frames[child.animFrame].toInt()
                        ifFrame = iframes[child.animFrame].toInt()
                    }
                } else {
                    child.animCycle++
                    if (child.animCycle > 6) {
                        child.animCycle = 0
                        child.animFrame = child.animFrame + 1 and 0x7fff
                    }
                }
                val model = getTempModel(state, child, frame, ifFrame, active)
                if (model != null) {
                    model.objRender(0, child.modelYAn, 0, child.modelXAn, 0, eyeY, eyeZ)
                }
                Pix3D.originX = tmpX
                Pix3D.originY = tmpY
            }
        }
        Pix2D.setClipping(left, top, right, bottom)
    }

    private fun drawInv(state: InterfaceState, child: IfType, childX: Int, childY: Int) {
        val invType = child.linkObjType ?: return
        val invNumber = child.linkObjNumber ?: return
        val bgX = child.invBackgroundX ?: return
        val bgY = child.invBackgroundY ?: return
        var slot = 0
        for (row in 0 until child.height) {
            for (col in 0 until child.width) {
                var slotX = childX + col * (child.marginX + 32)
                var slotY = childY + row * (child.marginY + 32)
                if (slot < 20) {
                    slotX += bgX[slot].toInt()
                    slotY += bgY[slot].toInt()
                }
                if (invType[slot] > 0) {
                    if (slotX > Pix2D.clipMinX - 32 && slotX < Pix2D.clipMaxX && slotY > Pix2D.clipMinY - 32 && slotY < Pix2D.clipMaxY) {
                        val id = invType[slot] - 1
                        val icon = ObjType.getSprite(id, invNumber[slot], 0)
                        if (icon == null) pendingIconRetry = true // model js5 not in yet
                        if (icon != null) {
                            icon.plotSprite(slotX, slotY)
                            if (icon.owi == 33 || invNumber[slot] != 1) {
                                val count = invNumber[slot]
                                // TS 10578 draws counts with Client.p11 — the
                                // inventory component itself has no font (bug:
                                // "quantities of objects in inventory are not
                                // displaying" — child.font was always null).
                                val font = state.invCountFont ?: child.font
                                font?.let {
                                    it.drawString(state.invNumber(count), slotX + 1, slotY + 10, Colour.BLACK)
                                    it.drawString(state.invNumber(count), slotX, slotY + 9, Colour.YELLOW)
                                }
                            }
                        }
                    }
                } else if (slot < 20) {
                    child.invBackground?.get(slot)?.plotSprite(slotX, slotY)
                }
                slot++
            }
        }
    }

    /** TS `drawScrollbar` (10879) — track + grip for a scrolled layer. */
    fun drawScrollbar(x: Int, y: Int, scrollY: Int, scrollHeight: Int, height: Int, state: InterfaceState) {
        state.scrollbar1?.plotSprite(x, y)
        state.scrollbar2?.plotSprite(x, y + height - 16)
        Pix2D.fillRect(x, y + 16, 16, height - 32, SCROLLBAR_TRACK)

        var gripSize = ((height - 32) * height) / scrollHeight
        if (gripSize < 8) {
            gripSize = 8
        }
        val gripY = ((height - gripSize - 32) * scrollY) / (scrollHeight - height)
        Pix2D.fillRect(x, y + gripY + 16, 16, gripSize, SCROLLBAR_GRIP_FOREGROUND)
        Pix2D.vline(x, y + gripY + 16, gripSize, SCROLLBAR_GRIP_HIGHLIGHT)
        Pix2D.vline(x + 1, y + gripY + 16, gripSize, SCROLLBAR_GRIP_HIGHLIGHT)
        Pix2D.hline(x, y + gripY + 16, 16, SCROLLBAR_GRIP_HIGHLIGHT)
        Pix2D.hline(x, y + gripY + 17, 16, SCROLLBAR_GRIP_HIGHLIGHT)
        Pix2D.vline(x + 15, y + gripY + 16, gripSize, SCROLLBAR_GRIP_LOWLIGHT)
        Pix2D.vline(x + 14, y + gripY + 17, gripSize - 1, SCROLLBAR_GRIP_LOWLIGHT)
        Pix2D.hline(x, y + gripY + gripSize + 15, 16, SCROLLBAR_GRIP_LOWLIGHT)
        Pix2D.hline(x + 1, y + gripY + gripSize + 14, 15, SCROLLBAR_GRIP_LOWLIGHT)
    }

    /**
     * Interactive component under (x, y) inside [root] placed at (rootX, rootY)
     * — mirrors the TS mouse-loop child walk (clickable = buttonType != 0 or
     * inventory; later siblings and inner layers win).
     */
    fun hitComponent(root: IfType, x: Int, y: Int, rootX: Int, rootY: Int, scrollY: Int): IfType? {
        if (root.hide) {
            return null
        }
        val children = root.children ?: return null
        var found: IfType? = null
        for (i in children.indices) {
            val child = IfType.list[children[i]] ?: continue
            val childX = (root.childX?.getOrNull(i) ?: 0) + rootX + child.x
            val childY = (root.childY?.getOrNull(i) ?: 0) + rootY - scrollY + child.y
            if (child.type == ComponentType.TYPE_LAYER) {
                componentInside(child, x, y, childX, childY, child.scrollPos)?.let { found = it }
            }
            // TYPE_INV stores slot COLUMNS/ROWS, not pixels (289 cache:
            // bank_main:inv is 8x36 slots); drawInv paints them
            // (margin+32) apart, so hit-test the painted grid, not an
            // 8x36-px rect (bank deposit taps — v0.31.33).
            val hitW: Int
            val hitH: Int
            if (child.type == ComponentType.TYPE_INV) {
                hitW = child.width * (child.marginX + 32)
                hitH = child.height * (child.marginY + 32)
            } else {
                hitW = child.width
                hitH = child.height
            }
            if (x >= childX && x < childX + hitW && y >= childY && y < childY + hitH &&
                !child.hide &&
                (child.buttonType != 0 || child.clientCode != 0 || child.type == ComponentType.TYPE_INV)
            ) {
                // clientCode != 0: TS `clickInterface` also accepts pure
                // client-code buttons (the design screen's Accept is client
                // code 206 with buttonType 0 — v0.31.33).
                found = child
            }
        }
        return found
    }

    /** Topmost interactive component over the open panels, null otherwise. */
    fun componentInside(root: IfType, x: Int, y: Int, rootX: Int, rootY: Int, scrollY: Int): IfType? =
        hitComponent(root, x, y, rootX, rootY, scrollY)

    /**
     * Deepest scrollable TYPE_LAYER (scrollHeight > height) under (x, y) —
     * the drag-scroll target inside a modal (bank grid layer). Mirrors
     * [hitComponent]'s bounds (inv components sized by slot pitch) but
     * matches layers instead of buttons and prefers the innermost one.
     */
    fun scrollLayerFor(root: IfType, x: Int, y: Int, rootX: Int, rootY: Int, scrollY: Int): IfType? {
        if (root.hide) {
            return null
        }
        val children = root.children ?: return null
        for (i in children.indices) {
            val child = IfType.list[children[i]] ?: continue
            val childX = (root.childX?.getOrNull(i) ?: 0) + rootX
            val childY = (root.childY?.getOrNull(i) ?: 0) + rootY - scrollY
            val hitW = if (child.type == ComponentType.TYPE_INV) child.width * (child.marginX + 32) else child.width
            val hitH = if (child.type == ComponentType.TYPE_INV) child.height * (child.marginY + 32) else child.height
            if (x >= childX && x < childX + hitW && y >= childY && y < childY + hitH && !child.hide) {
                val inner = scrollLayerFor(
                    child, x, y, childX, childY,
                    if (child.type == ComponentType.TYPE_LAYER) child.scrollPos else 0,
                )
                if (inner != null) {
                    return inner
                }
                if (child.type == ComponentType.TYPE_LAYER && child.children != null &&
                    child.scrollHeight > child.height
                ) {
                    return child
                }
            }
        }
        return null
    }

    /**
     * TS hover pass (Client.ts 10189): deepest component containing (x, y)
     * with an overLayerId wins — the hidden info layer it names (spell
     * description, skill level line, prayer effect) then draws while
     * overSideComId stays set. -1 when the point hits nothing overlayered.
     */
    fun overLayerFor(root: IfType, x: Int, y: Int, rootX: Int, rootY: Int, scrollY: Int): Int {
        if (root.hide) {
            return -1
        }
        val children = root.children ?: return -1
        var found = -1
        for (i in children.indices) {
            val child = IfType.list.getOrNull(children[i]) ?: continue
            val childX = (root.childX?.getOrNull(i) ?: 0) + rootX + child.x
            val childY = (root.childY?.getOrNull(i) ?: 0) + rootY - scrollY + child.y
            if (child.type == ComponentType.TYPE_LAYER) {
                val inner = overLayerFor(child, x, y, childX, childY, child.scrollPos)
                if (inner >= 0) {
                    found = inner
                }
            }
            // TYPE_INV width/height are slot counts — see hitComponent.
            val hovW = if (child.type == ComponentType.TYPE_INV) child.width * (child.marginX + 32) else child.width
            val hovH = if (child.type == ComponentType.TYPE_INV) child.height * (child.marginY + 32) else child.height
            if (x >= childX && x < childX + hovW && y >= childY && y < childY + hovH &&
                !child.hide && child.overLayerId >= 0
            ) {
                found = child.overLayerId
            }
        }
        return found
    }
}
