package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.io.Packet

/** Model file metadata (TS `Metadata` inside `dash3d/Model.ts`). */
class ModelMetadata {
    var src: ByteArray? = null

    var numPoints: Int = 0
    var numFaces: Int = 0
    var numT: Int = 0

    var vertexOrderOffset: Int = 0
    var vertexXOffset: Int = 0
    var vertexYOffset: Int = 0
    var vertexZOffset: Int = 0
    var vertexLabelOffset: Int = 0

    var faceIndexOffset: Int = 0
    var faceIndexOrderOffset: Int = 0
    var faceColourOffset: Int = 0
    var faceRenderTypeOffset: Int = 0
    var facePriorityOffset: Int = 0
    var faceAlphaOffset: Int = 0
    var faceLabelOffset: Int = 0

    var faceTextureAxisOffset: Int = 0
}

/**
 * Port of `dash3d/Model.ts`: [Model.unpack] / [Model.load] (decode half)
 * and the render half — [calculateNormals], [light], [objRender],
 * [worldRender] + depth/priority bucketing ([render2], [render3],
 * [render3ZClip]). Golden parity: `ModelParityTest` (geometry) and
 * `WorldRenderParityTest` (pixels) against the TS reference.
 */
class Model : ModelSource() {

    var numPoints: Int = 0
    var numFaces: Int = 0
    var numT: Int = 0

    var pointX: IntArray = IntArray(0)
    var pointY: IntArray = IntArray(0)
    var pointZ: IntArray = IntArray(0)

    var faceVertexA: IntArray = IntArray(0)
    var faceVertexB: IntArray = IntArray(0)
    var faceVertexC: IntArray = IntArray(0)

    var faceTextureP: IntArray = IntArray(0)
    var faceTextureM: IntArray = IntArray(0)
    var faceTextureN: IntArray = IntArray(0)

    var vertexLabel: IntArray? = null
    var faceRenderType: IntArray? = null
    var facePriority: IntArray? = null
    var faceAlpha: IntArray? = null
    var faceLabel: IntArray? = null
    var faceColour: IntArray? = IntArray(0)

    var priority: Int = 0

    // bounding volumes + lit model (populated by calculateNormals/light;
    // minY + pointNormal live on ModelSource like the TS base class)
    var maxY: Int = 0
    var minX: Int = 0
    var maxX: Int = 0
    var minZ: Int = 0
    var maxZ: Int = 0
    var objRaise: Int = 0

    var faceColourA: IntArray? = null
    var faceColourB: IntArray? = null
    var faceColourC: IntArray? = null

    var useAABBMouseCheck: Boolean = false

    var radius: Int = 0
    var maxDepth: Int = 0
    var minDepth: Int = 0

    var sharedPointNormal: Array<PointNormal?>? = null

    /** TS `labelFaces`/`labelVertices`: label → vertex/face index lists, built by [prepareAnim]. */
    var labelFaces: Array<IntArray?>? = null
    var labelVertices: Array<IntArray?>? = null

    /** TS `Model.set`: shallow-copy [src] into this scratch model (vertices into the static scratch). */
    fun set(src: Model, shareAlpha: Boolean) {
        numPoints = src.numPoints
        numFaces = src.numFaces
        numT = src.numT

        if (tmpVertexX.size < numPoints) {
            tmpVertexX = IntArray(numPoints + 100)
            tmpVertexY = IntArray(numPoints + 100)
            tmpVertexZ = IntArray(numPoints + 100)
        }

        val px = tmpVertexX
        val py = tmpVertexY
        val pz = tmpVertexZ
        pointX = px
        pointY = py
        pointZ = pz

        for (v in 0 until numPoints) {
            px[v] = src.pointX[v]
            py[v] = src.pointY[v]
            pz[v] = src.pointZ[v]
        }

        if (shareAlpha) {
            faceAlpha = src.faceAlpha
        } else {
            if (tempFTran.size < numFaces) {
                tempFTran = IntArray(numFaces + 100)
            }

            val fa = tempFTran
            faceAlpha = fa

            val srcAlpha = src.faceAlpha
            if (srcAlpha == null) {
                for (f in 0 until numFaces) {
                    fa[f] = 0
                }
            } else {
                for (f in 0 until numFaces) {
                    fa[f] = srcAlpha[f]
                }
            }
        }

        faceRenderType = src.faceRenderType
        faceColour = src.faceColour
        facePriority = src.facePriority
        priority = src.priority

        labelFaces = src.labelFaces
        labelVertices = src.labelVertices

        faceVertexA = src.faceVertexA
        faceVertexB = src.faceVertexB
        faceVertexC = src.faceVertexC

        faceColourA = src.faceColourA
        faceColourB = src.faceColourB
        faceColourC = src.faceColourC

        faceTextureP = src.faceTextureP
        faceTextureM = src.faceTextureM
        faceTextureN = src.faceTextureN
    }

    /**
     * TS `Model.prepareAnim`: bucket [vertexLabel]/[faceLabel] into per-label
     * index lists and drop the raw label arrays (bone animation target sets).
     */
    fun prepareAnim() {
        vertexLabel?.let { vlab ->
            val vertexLabelCount = IntArray(256)
            var count = 0
            for (v in 0 until numPoints) {
                val label = vlab[v]
                vertexLabelCount[label]++
                if (label > count) {
                    count = label
                }
            }

            labelVertices = Array(count + 1) { label -> IntArray(vertexLabelCount[label]) }
            vertexLabelCount.fill(0)

            var v = 0
            while (v < numPoints) {
                val label = vlab[v]
                labelVertices!![label]!![vertexLabelCount[label]++] = v++
            }

            vertexLabel = null
        }

        faceLabel?.let { flab ->
            val labelFaceCount = IntArray(256)
            var count = 0
            for (f in 0 until numFaces) {
                val label = flab[f]
                labelFaceCount[label]++
                if (label > count) {
                    count = label
                }
            }

            labelFaces = Array(count + 1) { label -> IntArray(labelFaceCount[label]) }
            labelFaceCount.fill(0)

            var face = 0
            while (face < numFaces) {
                val label = flab[face]
                labelFaces!![label]!![labelFaceCount[label]++] = face++
            }

            faceLabel = null
        }
    }

    /** TS `Model.animate`: apply one anim-frame's transforms to the labelled skeleton. */
    /**
     * v0.31.12 (bug #12 phase 2): first-stage yaw rotation cache.
     * `worldRender` re-projected every model every frame; for static
     * scenery the yaw-rotation step depends only on (model, yaw), so
     * big models rotate their vertex arrays once per yaw and the frame
     * loop reads those arrays (2006-client trick, scaled down: the
     * camera transform still runs per frame because it depends on the
     * eye). Small models (sprites) skip the cache — their yaw tracks
     * the camera, so the hit rate is nil and the allocations would
     * cost more GC than the math saves. Invalidated by every vertex-
     * mutating operation (animate/resize/rotate/translate).
     */
    private var yawCache: HashMap<Int, Array<IntArray>>? = null

    private fun invalidateYawCache() {
        yawCache?.clear()
    }

    private fun yawRotated(yaw: Int): Array<IntArray> {
        var map = yawCache
        if (map == null) {
            map = HashMap()
            yawCache = map
        }
        map[yaw]?.let { return it }
        val out = Array(3) { IntArray(numPoints) }
        val sy = Pix3D.sinTable[yaw]
        val cy = Pix3D.cosTable[yaw]
        val px = pointX; val py = pointY; val pz = pointZ
        val ox = out[0]; val oy = out[1]; val oz = out[2]
        for (v in 0 until numPoints) {
            val x0 = px[v]; val z0 = pz[v]
            ox[v] = (z0 * sy + x0 * cy) shr 16
            oz[v] = (z0 * cy - x0 * sy) shr 16
            oy[v] = py[v]
        }
        if (map.size >= 8) map.clear() // buildings use one yaw; 8 covers a zone
        map[yaw] = out
        return out
    }

    fun animate(id: Int) {
        invalidateYawCache()
        val labels = labelVertices
        if (labels == null || id == -1) {
            return
        }

        val transform = AnimFrame.list.getOrNull(id) ?: return
        val base = transform.base ?: return
        oX = 0
        oY = 0
        oZ = 0

        val baseLabels = base.labels ?: return
        val baseType = base.type ?: return
        for (i in 0 until transform.size) {
            val ti = transform.ti[i]
            animate2(transform.tx[i], transform.ty[i], transform.tz[i], baseLabels[ti], baseType[ti].toInt())
        }
    }

    /** TS `Model.maskAnimate`: primary frame masked against a secondary frame's skeleton. */
    fun maskAnimate(primaryId: Int, secondaryId: Int, mask: IntArray?) {
        if (primaryId == -1) {
            return
        }

        if (mask == null || secondaryId == -1) {
            animate(primaryId)
            return
        }

        val primary = AnimFrame.list.getOrNull(primaryId) ?: return
        val secondary = AnimFrame.list.getOrNull(secondaryId)
        if (secondary == null) {
            animate(primaryId)
            return
        }

        val skeleton = primary.base ?: return
        val skeletonLabels = skeleton.labels ?: return
        val skeletonType = skeleton.type ?: return

        oX = 0
        oY = 0
        oZ = 0

        var counter = 0
        var maskBase = mask[counter++]

        for (i in 0 until primary.size) {
            val base = primary.ti[i]
            while (base > maskBase) {
                maskBase = mask[counter++]
            }

            if (base != maskBase || skeletonType[base].toInt() == 0) {
                animate2(primary.tx[i], primary.ty[i], primary.tz[i], skeletonLabels[base], skeletonType[base].toInt())
            }
        }

        oX = 0
        oY = 0
        oZ = 0

        counter = 0
        maskBase = mask[counter++]

        for (i in 0 until secondary.size) {
            val base = secondary.ti[i]
            while (base > maskBase) {
                maskBase = mask[counter++]
            }

            if (base == maskBase || skeletonType[base].toInt() == 0) {
                animate2(secondary.tx[i], secondary.ty[i], secondary.tz[i], skeletonLabels[base], skeletonType[base].toInt())
            }
        }
    }

    private fun animate2(x: Int, y: Int, z: Int, labels: ByteArray?, type: Int) {
        if (labels == null) {
            return
        }

        val labelCount = labels.size

        if (type == AnimTransform.ORIGIN) {
            var count = 0
            oX = 0
            oY = 0
            oZ = 0

            for (g in 0 until labelCount) {
                val lv = labelVertices ?: continue
                val label = labels[g].toInt() and 0xff
                if (label < lv.size) {
                    lv[label]?.let { vertices ->
                        for (i in vertices.indices) {
                            val v = vertices[i]
                            oX += pointX[v]
                            oY += pointY[v]
                            oZ += pointZ[v]
                            count++
                        }
                    }
                }
            }

            if (count > 0) {
                oX = (oX / count) + x
                oY = (oY / count) + y
                oZ = (oZ / count) + z
            } else {
                oX = x
                oY = y
                oZ = z
            }
        } else if (type == AnimTransform.TRANSLATE) {
            for (g in 0 until labelCount) {
                val lv = labelVertices ?: continue
                val group = labels[g].toInt() and 0xff
                if (group >= lv.size) {
                    continue
                }

                lv[group]?.let { vertices ->
                    for (i in vertices.indices) {
                        val v = vertices[i]
                        pointX[v] += x
                        pointY[v] += y
                        pointZ[v] += z
                    }
                }
            }
        } else if (type == AnimTransform.ROTATE) {
            for (g in 0 until labelCount) {
                val lv = labelVertices ?: continue
                val label = labels[g].toInt() and 0xff
                if (label >= lv.size) {
                    continue
                }

                lv[label]?.let { vertices ->
                    for (i in vertices.indices) {
                        val v = vertices[i]
                        pointX[v] -= oX
                        pointY[v] -= oY
                        pointZ[v] -= oZ

                        val pitch = (x and 0xff) * 8
                        val yaw = (y and 0xff) * 8
                        val roll = (z and 0xff) * 8

                        var sin: Int
                        var cos: Int

                        if (roll != 0) {
                            sin = Pix3D.sinTable[roll]
                            cos = Pix3D.cosTable[roll]
                            val x_ = (pointY[v] * sin + pointX[v] * cos) shr 16
                            pointY[v] = (pointY[v] * cos - pointX[v] * sin) shr 16
                            pointX[v] = x_
                        }

                        if (pitch != 0) {
                            sin = Pix3D.sinTable[pitch]
                            cos = Pix3D.cosTable[pitch]
                            val y_ = (pointY[v] * cos - pointZ[v] * sin) shr 16
                            pointZ[v] = (pointY[v] * sin + pointZ[v] * cos) shr 16
                            pointY[v] = y_
                        }

                        if (yaw != 0) {
                            sin = Pix3D.sinTable[yaw]
                            cos = Pix3D.cosTable[yaw]
                            val x_ = (pointZ[v] * sin + pointX[v] * cos) shr 16
                            pointZ[v] = (pointZ[v] * cos - pointX[v] * sin) shr 16
                            pointX[v] = x_
                        }

                        pointX[v] += oX
                        pointY[v] += oY
                        pointZ[v] += oZ
                    }
                }
            }
        } else if (type == AnimTransform.SCALE) {
            for (g in 0 until labelCount) {
                val lv = labelVertices ?: continue
                val label = labels[g].toInt() and 0xff
                if (label >= lv.size) {
                    continue
                }

                lv[label]?.let { vertices ->
                    for (i in vertices.indices) {
                        val v = vertices[i]

                        pointX[v] -= oX
                        pointY[v] -= oY
                        pointZ[v] -= oZ

                        pointX[v] = jsDiv(pointX[v] * x, 128)
                        pointY[v] = jsDiv(pointY[v] * y, 128)
                        pointZ[v] = jsDiv(pointZ[v] * z, 128)

                        pointX[v] += oX
                        pointY[v] += oY
                        pointZ[v] += oZ
                    }
                }
            }
        } else if (type == AnimTransform.TRANSPARENCY && labelFaces != null && faceAlpha != null) {
            for (g in 0 until labelCount) {
                val label = labels[g].toInt() and 0xff
                val lf = labelFaces ?: continue
                if (label >= lf.size) {
                    continue
                }

                lf[label]?.let { triangles ->
                    for (i in triangles.indices) {
                        val t = triangles[i]

                        faceAlpha!![t] += x * 8
                        if (faceAlpha!![t] < 0) {
                            faceAlpha!![t] = 0
                        }

                        if (faceAlpha!![t] > 255) {
                            faceAlpha!![t] = 255
                        }
                    }
                }
            }
        }
    }


    fun resize(x: Int, y: Int, z: Int) {
        invalidateYawCache()
        for (v in 0 until numPoints) {
            pointX[v] = jsDiv(pointX[v] * x, 128)
            pointY[v] = jsDiv(pointY[v] * y, 128)
            pointZ[v] = jsDiv(pointZ[v] * z, 128)
        }
    }

    fun calculateNormals(ambient: Int, contrast: Int, x: Int, y: Int, z: Int, doNotShareLight: Boolean) {
        val lightMagnitude =
            toInt32(Math.sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z))
        val scale = (contrast * lightMagnitude) shr 8

        if (faceColourA == null || faceColourB == null || faceColourC == null) {
            faceColourA = IntArray(numFaces)
            faceColourB = IntArray(numFaces)
            faceColourC = IntArray(numFaces)
        }

        if (pointNormal == null) {
            pointNormal = arrayOfNulls(numPoints)
            for (v in 0 until numPoints) {
                pointNormal!![v] = PointNormal()
            }
        }

        for (f in 0 until numFaces) {
            val a = faceVertexA[f]
            val b = faceVertexB[f]
            val c = faceVertexC[f]

            val dxAB = pointX[b] - pointX[a]
            val dyAB = pointY[b] - pointY[a]
            val dzAB = pointZ[b] - pointZ[a]

            val dxAC = pointX[c] - pointX[a]
            val dyAC = pointY[c] - pointY[a]
            val dzAC = pointZ[c] - pointZ[a]

            var nx = dyAB * dzAC - dyAC * dzAB
            var ny = dzAB * dxAC - dzAC * dxAB
            var nz = dxAB * dyAC - dxAC * dyAB

            while (nx > 8192 || ny > 8192 || nz > 8192 || nx < -8192 || ny < -8192 || nz < -8192) {
                nx = nx shr 1
                ny = ny shr 1
                nz = nz shr 1
            }

            var length = toInt32(Math.sqrt(nx.toDouble() * nx + ny.toDouble() * ny + nz.toDouble() * nz))
            if (length <= 0) {
                length = 1
            }

            nx = jsDiv(nx * 256, length)
            ny = jsDiv(ny * 256, length)
            nz = jsDiv(nz * 256, length)

            if (faceRenderType == null || (faceRenderType!![f] and 0x1) == 0) {
                var n: PointNormal? = pointNormal!![a]
                if (n != null) {
                    n.x += nx
                    n.y += ny
                    n.z += nz
                    n.w++
                }

                n = pointNormal!![b]
                if (n != null) {
                    n.x += nx
                    n.y += ny
                    n.z += nz
                    n.w++
                }

                n = pointNormal!![c]
                if (n != null) {
                    n.x += nx
                    n.y += ny
                    n.z += nz
                    n.w++
                }
            } else {
                // face normal
                val d = scale + (scale / 2)
                val lightness = ambient + jsDiv(x * nx + y * ny + z * nz, d)
                val fc = faceColour
                if (fc != null) {
                    faceColourA!![f] = getColour(fc[f], lightness, faceRenderType!![f])
                }
            }
        }

        if (doNotShareLight) {
            light(ambient, scale, x, y, z)
        } else {
            sharedPointNormal = arrayOfNulls(numPoints)
            for (v in 0 until numPoints) {
                val normal: PointNormal? = pointNormal!![v]
                val copy = PointNormal()

                if (normal != null) {
                    copy.x = normal.x
                    copy.y = normal.y
                    copy.z = normal.z
                    copy.w = normal.w
                }

                sharedPointNormal!![v] = copy
            }
        }

        if (doNotShareLight) {
            calcBoundingCylinder()
        } else {
            calcBoundingCube()
        }
    }

    fun light(ambient: Int, contrastArg: Int, x: Int, y: Int, z: Int) {
        var contrast = contrastArg
        for (f in 0 until numFaces) {
            val a = faceVertexA[f]
            val b = faceVertexB[f]
            val c = faceVertexC[f]
            val rt = faceRenderType
            val fc = faceColour
            val pn = pointNormal
            val fca = faceColourA
            val fcb = faceColourB
            val fcc = faceColourC

            if (rt == null && fc != null && pn != null && fca != null && fcb != null && fcc != null) {
                val colour = fc[f]

                val va = pn[a]
                if (va != null) {
                    fca[f] = getColour(colour, ambient + jsDiv(x * va.x + y * va.y + z * va.z, contrast * va.w), 0)
                }

                val vb = pn[b]
                if (vb != null) {
                    fcb[f] = getColour(colour, ambient + jsDiv(x * vb.x + y * vb.y + z * vb.z, contrast * vb.w), 0)
                }

                val vc = pn[c]
                if (vc != null) {
                    fcc[f] = getColour(colour, ambient + jsDiv(x * vc.x + y * vc.y + z * vc.z, contrast * vc.w), 0)
                }
            } else if (rt != null && (rt[f] and 0x1) == 0 && fc != null && pn != null && fca != null && fcb != null && fcc != null) {
                val colour = fc[f]
                val info = rt[f]

                val va = pn[a]
                if (va != null) {
                    fca[f] = getColour(colour, ambient + jsDiv(x * va.x + y * va.y + z * va.z, contrast * va.w), info)
                }

                val vb = pn[b]
                if (vb != null) {
                    fcb[f] = getColour(colour, ambient + jsDiv(x * vb.x + y * vb.y + z * vb.z, contrast * vb.w), info)
                }

                val vc = pn[c]
                if (vc != null) {
                    fcc[f] = getColour(colour, ambient + jsDiv(x * vc.x + y * vc.y + z * vc.z, contrast * vc.w), info)
                }
            }
        }

        pointNormal = null
        sharedPointNormal = null
        vertexLabel = null
        faceLabel = null

        if (faceRenderType != null) {
            for (f in 0 until numFaces) {
                if (faceRenderType!![f] and 0x2 == 2) {
                    return
                }
            }
        }

        faceColour = null
    }

    fun calcBoundingCylinder() {
        minY = 0
        radius = 0
        maxY = 0

        for (i in 0 until numPoints) {
            val x = pointX[i]
            val y = pointY[i]
            val z = pointZ[i]

            if (-y > minY) {
                minY = -y
            }

            if (y > maxY) {
                maxY = y
            }

            val radiusSqr = (x * x + z * z)
            if (radiusSqr > radius) {
                radius = radiusSqr
            }
        }

        radius = toInt32(Math.sqrt(radius.toDouble()) + 0.99)
        minDepth = toInt32(Math.sqrt((radius * radius + minY * minY).toDouble()) + 0.99)
        maxDepth = minDepth + toInt32(Math.sqrt((radius * radius + maxY * maxY).toDouble()) + 0.99)
    }

    private fun calcBoundingCube() {
        minY = 0
        radius = 0
        maxY = 0
        minX = 999999
        maxX = -999999
        maxZ = -99999
        minZ = 99999

        for (v in 0 until numPoints) {
            val x = pointX[v]
            val y = pointY[v]
            val z = pointZ[v]

            if (x < minX) {
                minX = x
            }

            if (x > maxX) {
                maxX = x
            }

            if (z < minZ) {
                minZ = z
            }

            if (z > maxZ) {
                maxZ = z
            }

            if (-y > minY) {
                minY = -y
            }

            if (y > maxY) {
                maxY = y
            }

            val radiusSqr = (x * x + z * z)
            if (radiusSqr > radius) {
                radius = radiusSqr
            }
        }

        radius = toInt32(Math.sqrt(radius.toDouble()))
        minDepth = toInt32(Math.sqrt((radius * radius + minY * minY).toDouble()))
        maxDepth = minDepth + toInt32(Math.sqrt((radius * radius + maxY * maxY).toDouble()))
    }

    fun objRender(
        pitch: Int, yaw: Int, roll: Int,
        eyePitch: Int, eyeX: Int, eyeY: Int, eyeZ: Int,
    ) {
        val sinPitch = Pix3D.sinTable[pitch]
        val cosPitch = Pix3D.cosTable[pitch]

        val sinYaw = Pix3D.sinTable[yaw]
        val cosYaw = Pix3D.cosTable[yaw]

        val sinRoll = Pix3D.sinTable[roll]
        val cosRoll = Pix3D.cosTable[roll]

        val sinEyePitch = Pix3D.sinTable[eyePitch]
        val cosEyePitch = Pix3D.cosTable[eyePitch]

        val midZ = (eyeY * sinEyePitch + eyeZ * cosEyePitch) shr 16

        for (v in 0 until numPoints) {
            var x = pointX[v]
            var y = pointY[v]
            var z = pointZ[v]

            var tmp: Int
            if (roll != 0) {
                tmp = (y * sinRoll + x * cosRoll) shr 16
                y = (y * cosRoll - x * sinRoll) shr 16
                x = tmp
            }

            if (pitch != 0) {
                tmp = (y * cosPitch - z * sinPitch) shr 16
                z = (y * sinPitch + z * cosPitch) shr 16
                y = tmp
            }

            if (yaw != 0) {
                tmp = (z * sinYaw + x * cosYaw) shr 16
                z = (z * cosYaw - x * sinYaw) shr 16
                x = tmp
            }

            x += eyeX
            y += eyeY
            z += eyeZ

            tmp = (y * cosEyePitch - z * sinEyePitch) shr 16
            z = (y * sinEyePitch + z * cosEyePitch) shr 16
            y = tmp

            vertexScreenZ[v] = z - midZ
            // Int division truncates toward zero like JS ToInt32 of the exact
            // quotient; z == 0 must yield 0 exactly as ToInt32(±Infinity/NaN)
            // did (v0.31.11 profile fix — no per-vertex double division).
            vertexScreenX[v] = Pix3D.originX + if (z != 0) (x shl 9) / z else 0
            vertexScreenY[v] = Pix3D.originY + if (z != 0) (y shl 9) / z else 0

            if (numT > 0) {
                vertexViewSpaceX[v] = x
                vertexViewSpaceY[v] = y
                vertexViewSpaceZ[v] = z
            }
        }

        try {
            // try catch for example a model being drawn from 3d can crash like at baxtorian falls
            render2(false, false, 0)
        } catch (e: Exception) {
            // empty
        }
    }

    /** TS `override worldRender` (ModelSource base has no Kotlin counterpart). */
    override fun worldRender(

        yaw: Int,
        sinEyePitch: Int, cosEyePitch: Int, sinEyeYaw: Int, cosEyeYaw: Int,
        relativeX: Int, relativeY: Int, relativeZ: Int, typecode: Int,
    
    ) {
        val zPrime = (relativeZ * cosEyeYaw - relativeX * sinEyeYaw) shr 16
        val midZ = (relativeY * sinEyePitch + zPrime * cosEyePitch) shr 16
        val radiusCosEyePitch = (radius * cosEyePitch) shr 16

        val maxZ = midZ + radiusCosEyePitch
        if (maxZ <= 50 || midZ >= 3500) {
            return
        }

        val midX = (relativeZ * sinEyeYaw + relativeX * cosEyeYaw) shr 16
        var leftX = (midX - radius) shl 9
        if (toInt32(leftX.toDouble() / maxZ) >= Pix2D.maxX) {
            return
        }

        var rightX = (midX + radius) shl 9
        if (toInt32(rightX.toDouble() / maxZ) <= -Pix2D.maxX) {
            return
        }

        val midY = (relativeY * cosEyePitch - zPrime * sinEyePitch) shr 16
        val radiusSinEyePitch = (radius * sinEyePitch) shr 16

        var bottomY = (midY + radiusSinEyePitch) shl 9
        if (toInt32(bottomY.toDouble() / maxZ) <= -Pix2D.maxY) {
            return
        }

        val yPrime = radiusSinEyePitch + ((minY * cosEyePitch) shr 16)
        var topY = (midY - yPrime) shl 9
        if (toInt32(topY.toDouble() / maxZ) >= Pix2D.maxY) {
            return
        }

        val radiusZ = radiusCosEyePitch + ((minY * sinEyePitch) shr 16)

        var clipped = midZ - radiusZ <= 50
        var picking = false

        if (typecode > 0 && mouseCheck) {
            var z = midZ - radiusCosEyePitch
            if (z <= 50) {
                z = 50
            }

            if (midX > 0) {
                leftX = toInt32(leftX.toDouble() / maxZ)
                rightX = toInt32(rightX.toDouble() / z)
            } else {
                rightX = toInt32(rightX.toDouble() / maxZ)
                leftX = toInt32(leftX.toDouble() / z)
            }

            if (midY > 0) {
                topY = toInt32(topY.toDouble() / maxZ)
                bottomY = toInt32(bottomY.toDouble() / z)
            } else {
                bottomY = toInt32(bottomY.toDouble() / maxZ)
                topY = toInt32(topY.toDouble() / z)
            }

            val mouseX = Model.mouseX - Pix3D.originX
            val mouseY = Model.mouseY - Pix3D.originY
            if (mouseX > leftX && mouseX < rightX && mouseY > topY && mouseY < bottomY) {
                if (useAABBMouseCheck) {
                    pickedEntityTypecode[pickedCount++] = typecode
                } else {
                    picking = true
                }
            }
        }

        val centerX = Pix3D.originX
        val centerY = Pix3D.originY

        var sinYaw = 0
        var cosYaw = 0
        if (yaw != 0) {
            sinYaw = Pix3D.sinTable[yaw]
            cosYaw = Pix3D.cosTable[yaw]
        }

        // v0.31.12: yaw-rotate from cache (big models) or inline (small);
        // see yawRotated() for the why.
        val useCache = yaw != 0 && numPoints >= 96
        val srcX: IntArray
        val srcY: IntArray
        val srcZ: IntArray
        if (useCache) {
            val c = yawRotated(yaw)
            srcX = c[0]; srcY = c[1]; srcZ = c[2]
        } else {
            srcX = pointX; srcY = pointY; srcZ = pointZ
        }
        for (v in 0 until numPoints) {
            var x = srcX[v]
            var y = srcY[v]
            var z = srcZ[v]

            var temp: Int
            if (yaw != 0 && !useCache) {
                temp = (z * sinYaw + x * cosYaw) shr 16
                z = (z * cosYaw - x * sinYaw) shr 16
                x = temp
            }

            x += relativeX
            y += relativeY
            z += relativeZ

            temp = (z * sinEyeYaw + x * cosEyeYaw) shr 16
            z = (z * cosEyeYaw - x * sinEyeYaw) shr 16
            x = temp

            temp = (y * cosEyePitch - z * sinEyePitch) shr 16
            z = (y * sinEyePitch + z * cosEyePitch) shr 16
            y = temp

            vertexScreenZ[v] = z - midZ

            if (z >= 50) {
                // z is positive and `x shl 9` cannot overflow int here, so
                // truncating Int division matches the JS `|0` semantics of
                // jsDiv — without the per-vertex double division (v0.31.11
                // profile: worldRender transforms were 50 % of frame time).
                vertexScreenX[v] = centerX + (x shl 9) / z
                vertexScreenY[v] = centerY + (y shl 9) / z
            } else {
                vertexScreenX[v] = -5000
                clipped = true
            }

            if (clipped || numT > 0) {
                vertexViewSpaceX[v] = x
                vertexViewSpaceY[v] = y
                vertexViewSpaceZ[v] = z
            }
        }

        try {
            // try catch for example a model being drawn from 3d can crash like at baxtorian falls
            render2(clipped, picking, typecode)
        } catch (_e: Exception) {
            // empty
        }
    }

    private fun render2(clipped: Boolean, argPicking: Boolean, typecode: Int) {
        var picking = argPicking
        for (depth in 0 until maxDepth) {
            tmpDepthFaceCount[depth] = 0
        }

        for (f in 0 until numFaces) {
            val rt = faceRenderType
            if (rt != null && rt[f] == -1) {
                continue
            }

            val a = faceVertexA[f]
            val b = faceVertexB[f]
            val c = faceVertexC[f]

            val xA = vertexScreenX[a]
            val xB = vertexScreenX[b]
            val xC = vertexScreenX[c]

            val yA = vertexScreenY[a]
            val yB = vertexScreenY[b]
            val yC = vertexScreenY[c]

            val zA = vertexScreenZ[a]
            val zB = vertexScreenZ[b]
            val zC = vertexScreenZ[c]

            if (clipped && (xA == -5000 || xB == -5000 || xC == -5000)) {
                faceNearClipped[f] = true

                val depthAverage = jsDiv(zA + zB + zC, 3) + minDepth
                tmpDepthFaces[depthAverage][tmpDepthFaceCount[depthAverage]++] = f
            } else {
                if (picking && isMouseRoughlyInsideTriangle(mouseX, mouseY, yA, yB, yC, xA, xB, xC)) {
                    pickedEntityTypecode[pickedCount++] = typecode
                    picking = false
                }

                val dxAB = xA - xB
                val dyAB = yA - yB
                val dxCB = xC - xB
                val dyCB = yC - yB

                if (dxAB * dyCB - dyAB * dxCB <= 0) {
                    continue
                }

                faceNearClipped[f] = false
                faceClippedX[f] = xA < 0 || xB < 0 || xC < 0 || xA > Pix2D.sizeX || xB > Pix2D.sizeX || xC > Pix2D.sizeX

                val depthAverage = jsDiv(zA + zB + zC, 3) + minDepth
                tmpDepthFaces[depthAverage][tmpDepthFaceCount[depthAverage]++] = f
            }
        }

        val facePriority = this.facePriority
        if (facePriority == null) {
            for (depth in maxDepth - 1 downTo 0) {
                val count = tmpDepthFaceCount[depth]
                if (count <= 0) {
                    continue
                }

                val faces = tmpDepthFaces[depth]
                for (f in 0 until count) {
                    try {
                        render3(faces[f])
                    } catch (e: Exception) {
                        // chrome's V8 optimizer hates us
                        return
                    }
                }
            }

            return
        }

        for (priority in 0 until 12) {
            tmpPriorityFaceCount[priority] = 0
            tmpPriorityDepthSum[priority] = 0
        }

        for (depth in maxDepth - 1 downTo 0) {
            val faceCount = tmpDepthFaceCount[depth]

            if (faceCount > 0) {
                val faces = tmpDepthFaces[depth]

                for (i in 0 until faceCount) {
                    val priorityDepth = faces[i]
                    val priorityFace = facePriority[priorityDepth]
                    val priorityFaceCount = tmpPriorityFaceCount[priorityFace]++

                    tmpPriorityFaces[priorityFace][priorityFaceCount] = priorityDepth

                    if (priorityFace < 10) {
                        tmpPriorityDepthSum[priorityFace] += depth
                    } else if (priorityFace == 10) {
                        tmpPriority10FaceDepth[priorityFaceCount] = depth
                    } else {
                        tmpPriority11FaceDepth[priorityFaceCount] = depth
                    }
                }
            }
        }

        var averagePriorityDepthSum1_2 = 0
        if (tmpPriorityFaceCount[1] > 0 || tmpPriorityFaceCount[2] > 0) {
            averagePriorityDepthSum1_2 = toInt32(
                (tmpPriorityDepthSum[1] + tmpPriorityDepthSum[2]).toDouble() /
                    (tmpPriorityFaceCount[1] + tmpPriorityFaceCount[2])
            )
        }

        var averagePriorityDepthSum3_4 = 0
        if (tmpPriorityFaceCount[3] > 0 || tmpPriorityFaceCount[4] > 0) {
            averagePriorityDepthSum3_4 = toInt32(
                (tmpPriorityDepthSum[3] + tmpPriorityDepthSum[4]).toDouble() /
                    (tmpPriorityFaceCount[3] + tmpPriorityFaceCount[4])
            )
        }

        var averagePriorityDepthSum6_8 = 0
        if (tmpPriorityFaceCount[6] > 0 || tmpPriorityFaceCount[8] > 0) {
            averagePriorityDepthSum6_8 = toInt32(
                (tmpPriorityDepthSum[6] + tmpPriorityDepthSum[8]).toDouble() /
                    (tmpPriorityFaceCount[6] + tmpPriorityFaceCount[8])
            )
        }

        var priorityFace = 0
        var priorityFaceCount = tmpPriorityFaceCount[10]

        var priorityFaces = tmpPriorityFaces[10]
        var priorityFaceDepths: IntArray? = tmpPriority10FaceDepth
        if (priorityFace == priorityFaceCount) {
            priorityFace = 0
            priorityFaceCount = tmpPriorityFaceCount[11]
            priorityFaces = tmpPriorityFaces[11]
            priorityFaceDepths = tmpPriority11FaceDepth
        }

        var curDepth: Int
        if (priorityFace < priorityFaceCount && priorityFaceDepths != null) {
            curDepth = priorityFaceDepths[priorityFace]
        } else {
            curDepth = -1000
        }

        var priority = 0
        while (priority < 10) {
            while (priority == 0 && curDepth > averagePriorityDepthSum1_2) {
                try {
                    render3(priorityFaces[priorityFace++])

                    if (priorityFace == priorityFaceCount && priorityFaces !== tmpPriorityFaces[11]) {
                        priorityFace = 0
                        priorityFaceCount = tmpPriorityFaceCount[11]
                        priorityFaces = tmpPriorityFaces[11]
                        priorityFaceDepths = tmpPriority11FaceDepth
                    }

                    curDepth = if (priorityFace < priorityFaceCount && priorityFaceDepths != null) {
                        priorityFaceDepths[priorityFace]
                    } else {
                        -1000
                    }
                } catch (e: Exception) {
                    // chrome's V8 optimizer hates us
                    return
                }
            }

            while (priority == 3 && curDepth > averagePriorityDepthSum3_4) {
                try {
                    render3(priorityFaces[priorityFace++])

                    if (priorityFace == priorityFaceCount && priorityFaces !== tmpPriorityFaces[11]) {
                        priorityFace = 0
                        priorityFaceCount = tmpPriorityFaceCount[11]
                        priorityFaces = tmpPriorityFaces[11]
                        priorityFaceDepths = tmpPriority11FaceDepth
                    }

                    curDepth = if (priorityFace < priorityFaceCount && priorityFaceDepths != null) {
                        priorityFaceDepths[priorityFace]
                    } else {
                        -1000
                    }
                } catch (e: Exception) {
                    // chrome's V8 optimizer hates us
                    return
                }
            }

            while (priority == 5 && curDepth > averagePriorityDepthSum6_8) {
                try {
                    render3(priorityFaces[priorityFace++])

                    if (priorityFace == priorityFaceCount && priorityFaces !== tmpPriorityFaces[11]) {
                        priorityFace = 0
                        priorityFaceCount = tmpPriorityFaceCount[11]
                        priorityFaces = tmpPriorityFaces[11]
                        priorityFaceDepths = tmpPriority11FaceDepth
                    }

                    curDepth = if (priorityFace < priorityFaceCount && priorityFaceDepths != null) {
                        priorityFaceDepths[priorityFace]
                    } else {
                        -1000
                    }
                } catch (e: Exception) {
                    // chrome's V8 optimizer hates us
                    return
                }
            }

            val count = tmpPriorityFaceCount[priority]
            val faces = tmpPriorityFaces[priority]

            for (i in 0 until count) {
                try {
                    render3(faces[i])
                } catch (e: Exception) {
                    // chrome's V8 optimizer hates us
                    return
                }
            }
            priority++
        }

        while (curDepth != -1000) {
            try {
                render3(priorityFaces[priorityFace++])

                if (priorityFace == priorityFaceCount && priorityFaces !== tmpPriorityFaces[11]) {
                    priorityFace = 0
                    priorityFaces = tmpPriorityFaces[11]
                    priorityFaceCount = tmpPriorityFaceCount[11]
                    priorityFaceDepths = tmpPriority11FaceDepth
                }

                curDepth = if (priorityFace < priorityFaceCount && priorityFaceDepths != null) {
                    priorityFaceDepths[priorityFace]
                } else {
                    -1000
                }
            } catch (e: Exception) {
                // chrome's V8 optimizer hates us
                return
            }
        }
    }

    private fun render3(face: Int) {
        if (faceNearClipped[face]) {
            render3ZClip(face)
            return
        }

        val a = faceVertexA[face]
        val b = faceVertexB[face]
        val c = faceVertexC[face]

        // TS `if (Model.faceClippedX)` — the static array is always truthy
        Pix3D.hclip = faceClippedX[face]

        Pix3D.trans = faceAlpha?.get(face) ?: 0

        val rt = faceRenderType
        val type = rt?.get(face)?.and(0x3) ?: 0
        val fca = faceColourA!!

        when (type) {
            0 -> Pix3D.gouraudTriangle(
                vertexScreenX[a], vertexScreenX[b], vertexScreenX[c],
                vertexScreenY[a], vertexScreenY[b], vertexScreenY[c],
                fca[face], faceColourB!![face], faceColourC!![face]
            )
            1 -> Pix3D.flatTriangle(
                vertexScreenX[a], vertexScreenX[b], vertexScreenX[c],
                vertexScreenY[a], vertexScreenY[b], vertexScreenY[c],
                Pix3D.colourTable[fca[face]]
            )
            2 -> {
                val texturedFace = rt!![face] shr 2
                val tA = faceTextureP[texturedFace]
                val tB = faceTextureM[texturedFace]
                val tC = faceTextureN[texturedFace]

                Pix3D.textureTriangle(
                    vertexScreenX[a], vertexScreenX[b], vertexScreenX[c],
                    vertexScreenY[a], vertexScreenY[b], vertexScreenY[c],
                    fca[face], faceColourB!![face], faceColourC!![face],
                    vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                    vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                    vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                    vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                    faceColour!![face]
                )
            }
            3 -> {
                val texturedFace = rt!![face] shr 2
                val tA = faceTextureP[texturedFace]
                val tB = faceTextureM[texturedFace]
                val tC = faceTextureN[texturedFace]

                Pix3D.textureTriangle(
                    vertexScreenX[a], vertexScreenX[b], vertexScreenX[c],
                    vertexScreenY[a], vertexScreenY[b], vertexScreenY[c],
                    fca[face], fca[face], fca[face],
                    vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                    vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                    vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                    vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                    faceColour!![face]
                )
            }
        }
    }

    private fun d2(i: Int): Int = if (i in Pix3D.divTable2.indices) Pix3D.divTable2[i] else 0

    private fun render3ZClip(face: Int) {
        var elements = 0

        val centerX = Pix3D.originX
        val centerY = Pix3D.originY

        val a = faceVertexA[face]
        val b = faceVertexB[face]
        val c = faceVertexC[face]

        val zA = vertexViewSpaceZ[a]
        val zB = vertexViewSpaceZ[b]
        val zC = vertexViewSpaceZ[c]

        if (zA >= 50) {
            clippedX[elements] = vertexScreenX[a]
            clippedY[elements] = vertexScreenY[a]
            clippedColour[elements++] = faceColourA!![face]
        } else {
            val xA = vertexViewSpaceX[a]
            val yA = vertexViewSpaceY[a]
            val colourA = faceColourA!![face]

            if (zC >= 50) {
                val scalar = (50 - zA) * d2(zC - zA)
                clippedX[elements] = centerX + jsDiv((xA + (((vertexViewSpaceX[c] - xA) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yA + (((vertexViewSpaceY[c] - yA) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourA + (((faceColourC!![face] - colourA) * scalar) shr 16)
            }

            if (zB >= 50) {
                val scalar = (50 - zA) * d2(zB - zA)
                clippedX[elements] = centerX + jsDiv((xA + (((vertexViewSpaceX[b] - xA) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yA + (((vertexViewSpaceY[b] - yA) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourA + (((faceColourB!![face] - colourA) * scalar) shr 16)
            }
        }

        if (zB >= 50) {
            clippedX[elements] = vertexScreenX[b]
            clippedY[elements] = vertexScreenY[b]
            clippedColour[elements++] = faceColourB!![face]
        } else {
            val xB = vertexViewSpaceX[b]
            val yB = vertexViewSpaceY[b]
            val colourB = faceColourB!![face]

            if (zA >= 50) {
                val scalar = (50 - zB) * d2(zA - zB)
                clippedX[elements] = centerX + jsDiv((xB + (((vertexViewSpaceX[a] - xB) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yB + (((vertexViewSpaceY[a] - yB) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourB + (((faceColourA!![face] - colourB) * scalar) shr 16)
            }

            if (zC >= 50) {
                val scalar = (50 - zB) * d2(zC - zB)
                clippedX[elements] = centerX + jsDiv((xB + (((vertexViewSpaceX[c] - xB) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yB + (((vertexViewSpaceY[c] - yB) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourB + (((faceColourC!![face] - colourB) * scalar) shr 16)
            }
        }

        if (zC >= 50) {
            clippedX[elements] = vertexScreenX[c]
            clippedY[elements] = vertexScreenY[c]
            clippedColour[elements++] = faceColourC!![face]
        } else {
            val xC = vertexViewSpaceX[c]
            val yC = vertexViewSpaceY[c]
            val colourC = faceColourC!![face]

            if (zB >= 50) {
                val scalar = (50 - zC) * d2(zB - zC)
                clippedX[elements] = centerX + jsDiv((xC + (((vertexViewSpaceX[b] - xC) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yC + (((vertexViewSpaceY[b] - yC) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourC + (((faceColourB!![face] - colourC) * scalar) shr 16)
            }

            if (zA >= 50) {
                val scalar = (50 - zC) * d2(zA - zC)
                clippedX[elements] = centerX + jsDiv((xC + (((vertexViewSpaceX[a] - xC) * scalar) shr 16)) shl 9, 50)
                clippedY[elements] = centerY + jsDiv((yC + (((vertexViewSpaceY[a] - yC) * scalar) shr 16)) shl 9, 50)
                clippedColour[elements++] = colourC + (((faceColourA!![face] - colourC) * scalar) shr 16)
            }
        }

        val x0 = clippedX[0]
        val x1 = clippedX[1]
        val x2 = clippedX[2]
        val y0 = clippedY[0]
        val y1 = clippedY[1]
        val y2 = clippedY[2]

        if ((x0 - x1) * (y2 - y1) - (y0 - y1) * (x2 - x1) <= 0) {
            return
        }

        Pix3D.hclip = false

        val rt = faceRenderType
        val type = rt?.get(face)?.and(0x3) ?: 0
        val fca = faceColourA

        if (elements == 3) {
            if (x0 < 0 || x1 < 0 || x2 < 0 || x0 > Pix2D.sizeX || x1 > Pix2D.sizeX || x2 > Pix2D.sizeX) {
                Pix3D.hclip = true
            }

            when (type) {
                0 -> Pix3D.gouraudTriangle(
                    x0, x1, x2,
                    y0, y1, y2,
                    clippedColour[0], clippedColour[1], clippedColour[2]
                )
                1 -> if (fca != null) {
                    Pix3D.flatTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        Pix3D.colourTable[fca[face]]
                    )
                }
                2 -> {
                    val texturedFace = rt!![face] shr 2
                    val tA = faceTextureP[texturedFace]
                    val tB = faceTextureM[texturedFace]
                    val tC = faceTextureN[texturedFace]

                    Pix3D.textureTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        clippedColour[0], clippedColour[1], clippedColour[2],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )
                }
                3 -> {
                    val texturedFace = rt!![face] shr 2
                    val tA = faceTextureP[texturedFace]
                    val tB = faceTextureM[texturedFace]
                    val tC = faceTextureN[texturedFace]

                    Pix3D.textureTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        fca!![face], fca[face], fca[face],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )
                }
            }
        } else if (elements == 4) {
            if (x0 < 0 || x1 < 0 || x2 < 0 || x0 > Pix2D.sizeX || x1 > Pix2D.sizeX || x2 > Pix2D.sizeX || clippedX[3] < 0 || clippedX[3] > Pix2D.sizeX) {
                Pix3D.hclip = true
            }

            when (type) {
                0 -> {
                    Pix3D.gouraudTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        clippedColour[0], clippedColour[1], clippedColour[2]
                    )

                    Pix3D.gouraudTriangle(
                        x0, x2, clippedX[3],
                        y0, y2, clippedY[3],
                        clippedColour[0], clippedColour[2], clippedColour[3]
                    )
                }
                1 -> {
                    if (fca != null) {
                        val colour = Pix3D.colourTable[fca[face]]

                        Pix3D.flatTriangle(
                            x0, x1, x2,
                            y0, y1, y2,
                            colour
                        )

                        Pix3D.flatTriangle(
                            x0, x2, clippedX[3],
                            y0, y2, clippedY[3],
                            colour
                        )
                    }
                }
                2 -> {
                    val texturedFace = rt!![face] shr 2
                    val tA = faceTextureP[texturedFace]
                    val tB = faceTextureM[texturedFace]
                    val tC = faceTextureN[texturedFace]

                    Pix3D.textureTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        clippedColour[0], clippedColour[1], clippedColour[2],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )

                    Pix3D.textureTriangle(
                        x0, x2, clippedX[3],
                        y0, y2, clippedY[3],
                        clippedColour[0], clippedColour[2], clippedColour[3],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )
                }
                3 -> {
                    val texturedFace = rt!![face] shr 2
                    val tA = faceTextureP[texturedFace]
                    val tB = faceTextureM[texturedFace]
                    val tC = faceTextureN[texturedFace]

                    Pix3D.textureTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        fca!![face], fca[face], fca[face],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )

                    Pix3D.textureTriangle(
                        x0, x2, clippedX[3],
                        y0, y2, clippedY[3],
                        fca!![face], fca[face], fca[face],
                        vertexViewSpaceX[tA], vertexViewSpaceY[tA], vertexViewSpaceZ[tA],
                        vertexViewSpaceX[tB], vertexViewSpaceX[tC],
                        vertexViewSpaceY[tB], vertexViewSpaceY[tC],
                        vertexViewSpaceZ[tB], vertexViewSpaceZ[tC],
                        faceColour!![face]
                    )
                }
            }
        }
    }

    fun isMouseRoughlyInsideTriangle(
        x: Int, y: Int,
        yA: Int, yB: Int, yC: Int,
        xA: Int, xB: Int, xC: Int,
    ): Boolean {
        if (y < yA && y < yB && y < yC) {
            return false
        } else if (y > yA && y > yB && y > yC) {
            return false
        } else if (x < xA && x < xB && x < xC) {
            return false
        } else return !(x > xA && x > xB && x > xC)
    }

    // ---- geometry helpers (LocType.buildModel chain, TS `Model`) -----------

    /** TS `mirror`: flip Z and swap face winding. */
    fun mirror() {
        for (v in 0 until numPoints) {
            pointZ[v] = -pointZ[v]
        }
        for (f in 0 until numFaces) {
            val tmp = faceVertexA[f]
            faceVertexA[f] = faceVertexC[f]
            faceVertexC[f] = tmp
        }
    }

    /** TS `rotate90` (yaw around +Y). */
    fun rotate90() {
        invalidateYawCache()
        for (v in 0 until numPoints) {
            val tmp = pointX[v]
            pointX[v] = pointZ[v]
            pointZ[v] = -tmp
        }
    }

    /** TS `rotateXAxis`. */
    fun rotateXAxis(angle: Int) {
        invalidateYawCache()
        val sin = Pix3D.sinTable[angle]
        val cos = Pix3D.cosTable[angle]
        for (v in 0 until numPoints) {
            val tmp = (pointY[v] * cos - pointZ[v] * sin) shr 16
            pointZ[v] = (pointY[v] * sin + pointZ[v] * cos) shr 16
            pointY[v] = tmp
        }
    }

    /** TS `translate` (argument order `(y, x, z)` as in the reference). */
    fun translate(y: Int, x: Int, z: Int) {
        invalidateYawCache()
        for (v in 0 until numPoints) {
            pointX[v] += x
            pointY[v] += y
            pointZ[v] += z
        }
    }

    /** TS `recolour`. */
    fun recolour(src: Int, dst: Int) {
        val colours = faceColour ?: return
        for (f in 0 until numFaces) {
            if (colours[f] == src) {
                colours[f] = dst
            }
        }
    }

    /** TS `recalcBoundingCylinder`: re-derive Y extents, keep radius. */
    fun recalcBoundingCylinder() {
        minY = 0
        maxY = 0
        for (i in 0 until numPoints) {
            val y = pointY[i]
            if (-y > minY) minY = -y
            if (y > maxY) maxY = y
        }
        minDepth = toInt32(Math.sqrt((radius * radius + minY * minY).toDouble()) + 0.99)
        maxDepth = minDepth + toInt32(Math.sqrt((radius * radius + maxY * maxY).toDouble()) + 0.99)
    }

    /**
     * TS `addPoint`: append a vertex unless the position already exists
     * (combine-time dedup). `this` is the combined model.
     */
    fun addPoint(src: Model, vertex: Int): Int {
        var index = -1
        val x = src.pointX[vertex]
        val y = src.pointY[vertex]
        val z = src.pointZ[vertex]
        for (v in 0 until numPoints) {
            if (pointX[v] == x && pointY[v] == y && pointZ[v] == z) {
                index = v
                break
            }
        }
        if (index == -1) {
            pointX[numPoints] = x
            pointY[numPoints] = y
            pointZ[numPoints] = z
            src.vertexLabel?.let { vertexLabel!![numPoints] = it[vertex] }
            index = numPoints++
        }
        return index
    }

    companion object {

        // TS statics shared while applying a bone transform (`animate2` ORIGIN pivot)
        internal var oX = 0
        internal var oY = 0
        internal var oZ = 0

        // render scratch (TS statics)
        val vertexScreenX = IntArray(4096)
        val vertexScreenY = IntArray(4096)
        val vertexScreenZ = IntArray(4096)

        val vertexViewSpaceX = IntArray(4096)
        val vertexViewSpaceY = IntArray(4096)
        val vertexViewSpaceZ = IntArray(4096)

        val faceClippedX = BooleanArray(4096)
        val faceNearClipped = BooleanArray(4096)

        val tmpDepthFaceCount = IntArray(1500)
        val tmpDepthFaces = Array(1500) { IntArray(512) }
        val tmpPriorityFaceCount = IntArray(12)
        val tmpPriorityFaces = Array(12) { IntArray(2000) }
        val tmpPriority10FaceDepth = IntArray(2000)
        val tmpPriority11FaceDepth = IntArray(2000)
        val tmpPriorityDepthSum = IntArray(12)

        val clippedX = IntArray(10)
        val clippedY = IntArray(10)
        val clippedColour = IntArray(10)

        // TS statics: `Model.set` scratch + the shared per-frame display-model buffer
        var tmpVertexX = IntArray(0)
        var tmpVertexY = IntArray(0)
        var tmpVertexZ = IntArray(0)
        var tempFTran = IntArray(0)
        val tempModel = Model()

        var mouseCheck: Boolean = false
        var mouseX: Int = 0
        var mouseY: Int = 0
        var pickedCount: Int = 0
        val pickedEntityTypecode = IntArray(1000)

        /** JS `(expr / divisor) | 0` with ToInt32 semantics (±Infinity → 0). */
        internal fun jsDiv(dividend: Int, divisor: Int): Int =
            toInt32(dividend.toDouble() / divisor.toDouble())

        fun getColour(hsl: Int, scalarArg: Int, faceRenderType: Int): Int {
            var scalar = scalarArg
            if (faceRenderType and 0x2 == 2) {
                // getTexLight
                if (scalar < 0) {
                    scalar = 0
                } else if (scalar > 127) {
                    scalar = 127
                }

                return 127 - scalar
            } else {
                // getColour
                scalar = (scalar * (hsl and 0x7f)) shr 7

                if (scalar < 2) {
                    scalar = 2
                } else if (scalar > 126) {
                    scalar = 126
                }

                return (hsl and 0xff80.toInt()) + scalar
            }
        }

        var meta: Array<ModelMetadata?> = arrayOfNulls(0)

        /** One-shot log guard for the missing-normals hardening below. */
        private var skippedNormalsNoPn = false

        /** TS `Model.copyForAnim` — mutable copy for the build/anim chain. */
        fun copyForAnim(src: Model, shareColours: Boolean, shareAlpha: Boolean, shareVertices: Boolean): Model {
            val model = Model()

            model.numPoints = src.numPoints
            model.numFaces = src.numFaces
            model.numT = src.numT

            if (shareVertices) {
                model.pointX = src.pointX
                model.pointY = src.pointY
                model.pointZ = src.pointZ
            } else {
                model.pointX = IntArray(model.numPoints)
                model.pointY = IntArray(model.numPoints)
                model.pointZ = IntArray(model.numPoints)
                for (v in 0 until model.numPoints) {
                    model.pointX[v] = src.pointX[v]
                    model.pointY[v] = src.pointY[v]
                    model.pointZ[v] = src.pointZ[v]
                }
            }

            if (shareColours) {
                model.faceColour = src.faceColour
            } else {
                model.faceColour = IntArray(model.numFaces)
                for (f in 0 until model.numFaces) {
                    model.faceColour!![f] = src.faceColour!![f]
                }
            }

            if (shareAlpha) {
                model.faceAlpha = src.faceAlpha
            } else {
                model.faceAlpha = IntArray(model.numFaces)
                val srcAlpha = src.faceAlpha
                if (srcAlpha != null) {
                    for (f in 0 until model.numFaces) model.faceAlpha!![f] = srcAlpha[f]
                }
            }

            model.vertexLabel = src.vertexLabel
            model.faceLabel = src.faceLabel
            model.faceRenderType = src.faceRenderType
            model.faceVertexA = src.faceVertexA
            model.faceVertexB = src.faceVertexB
            model.faceVertexC = src.faceVertexC
            model.facePriority = src.facePriority
            model.priority = src.priority
            model.faceTextureP = src.faceTextureP
            model.faceTextureM = src.faceTextureM
            model.faceTextureN = src.faceTextureN

            return model
        }

        /** TS `Model.hillSkewCopy` — shallow copy with optional Y/face copies. */
        fun hillSkewCopy(src: Model, copyVertexY: Boolean, copyFaces: Boolean): Model {
            val model = Model()

            model.numPoints = src.numPoints
            model.numFaces = src.numFaces
            model.numT = src.numT

            if (copyVertexY) {
                model.pointY = IntArray(model.numPoints)
                for (v in 0 until model.numPoints) model.pointY[v] = src.pointY[v]
            } else {
                model.pointY = src.pointY
            }

            if (copyFaces) {
                model.faceColourA = IntArray(model.numFaces)
                model.faceColourB = IntArray(model.numFaces)
                model.faceColourC = IntArray(model.numFaces)
                for (f in 0 until model.numFaces) {
                    model.faceColourA!![f] = src.faceColourA!![f]
                    model.faceColourB!![f] = src.faceColourB!![f]
                    model.faceColourC!![f] = src.faceColourC!![f]
                }

                model.faceRenderType = IntArray(model.numFaces)
                src.faceRenderType?.let { rt ->
                    for (f in 0 until model.numFaces) model.faceRenderType!![f] = rt[f]
                }

                // v0.31.41 hardening: a sharelight/hill-skew loc cached without
                // vertex normals (engine-377 loc data; TS would throw here and
                // freeze the whole frame forever) — copy without them instead of
                // killing the render loop (device 2026-12-13 Edgeville respawn).
                val srcNormals = src.pointNormal
                if (srcNormals == null) {
                    if (!skippedNormalsNoPn) {
                        skippedNormalsNoPn = true
                        android.util.Log.w("LC377", "hillSkewCopy: src has no pointNormal, skipping vertex-normal copy")
                    }
                    model.sharedPointNormal = src.sharedPointNormal
                } else {
                    model.pointNormal = arrayOfNulls(model.numPoints)
                    for (v in 0 until model.numPoints) {
                        val normal = PointNormal().also { model.pointNormal!![v] = it }
                        val original = srcNormals[v] ?: PointNormal()
                        normal.x = original.x
                        normal.y = original.y
                        normal.z = original.z
                        normal.w = original.w
                    }
                    model.sharedPointNormal = src.sharedPointNormal
                }
            } else {
                model.faceColourA = src.faceColourA
                model.faceColourB = src.faceColourB
                model.faceColourC = src.faceColourC
                model.faceRenderType = src.faceRenderType
            }

            model.pointX = src.pointX
            model.pointZ = src.pointZ
            model.faceColour = src.faceColour
            model.faceAlpha = src.faceAlpha
            model.facePriority = src.facePriority
            model.priority = src.priority
            model.faceVertexA = src.faceVertexA
            model.faceVertexB = src.faceVertexB
            model.faceVertexC = src.faceVertexC
            model.faceTextureP = src.faceTextureP
            model.faceTextureM = src.faceTextureM
            model.faceTextureN = src.faceTextureN

            model.minY = src.minY
            model.maxY = src.maxY
            model.radius = src.radius
            model.minDepth = src.minDepth
            model.maxDepth = src.maxDepth
            model.minX = src.minX
            model.maxZ = src.maxZ
            model.minZ = src.minZ
            model.maxX = src.maxX

            return model
        }

        /** TS `Model.combineForAnim` — union of several models (multiloc). */
        /**
         * TS `Model.combine` (used by spotanim/exactMove overlays, unlike
         * [combineForAnim] it copies the per-vertex colour triples and
         * [calcBoundingCylinder]s at the end). A spotanim model has no
         * `faceColour` table at all — only `faceColourA/B/C` — which is why
         * compositing one through [combineForAnim] silently colourlessed it
         * (and, pre-faceColour-guard, threw) — v0.31.26.
         */
        fun combine(models: Array<Model?>, count: Int): Model {
            val combined = Model()

            var copyRenderType = false
            var copyPriority = false
            var copyAlpha = false
            var copyColour = false

            combined.numPoints = 0
            combined.numFaces = 0
            combined.numT = 0
            combined.priority = -1

            for (i in 0 until count) {
                val model = models[i] ?: continue
                combined.numPoints += model.numPoints
                combined.numFaces += model.numFaces
                combined.numT += model.numT

                if (model.faceRenderType != null) copyRenderType = true

                if (model.facePriority == null) {
                    if (combined.priority == -1) combined.priority = model.priority
                    if (combined.priority != model.priority) copyPriority = true
                } else {
                    copyPriority = true
                }

                if (model.faceAlpha != null) copyAlpha = true
                if (model.faceColour != null) copyColour = true
            }

            combined.pointX = IntArray(combined.numPoints)
            combined.pointY = IntArray(combined.numPoints)
            combined.pointZ = IntArray(combined.numPoints)
            combined.faceVertexA = IntArray(combined.numFaces)
            combined.faceVertexB = IntArray(combined.numFaces)
            combined.faceVertexC = IntArray(combined.numFaces)
            combined.faceColourA = IntArray(combined.numFaces)
            combined.faceColourB = IntArray(combined.numFaces)
            combined.faceColourC = IntArray(combined.numFaces)
            combined.faceTextureP = IntArray(combined.numT)
            combined.faceTextureM = IntArray(combined.numT)
            combined.faceTextureN = IntArray(combined.numT)
            if (copyRenderType) combined.faceRenderType = IntArray(combined.numFaces)
            if (copyPriority) combined.facePriority = IntArray(combined.numFaces)
            if (copyAlpha) combined.faceAlpha = IntArray(combined.numFaces)
            if (copyColour) combined.faceColour = IntArray(combined.numFaces)

            combined.numPoints = 0
            combined.numFaces = 0
            combined.numT = 0

            for (i in 0 until count) {
                val model = models[i] ?: continue
                val numPoints = combined.numPoints
                val numT = combined.numT

                for (v in 0 until model.numPoints) {
                    combined.pointX[combined.numPoints] = model.pointX[v]
                    combined.pointY[combined.numPoints] = model.pointY[v]
                    combined.pointZ[combined.numPoints] = model.pointZ[v]
                    combined.numPoints++
                }

                for (f in 0 until model.numFaces) {
                    combined.faceVertexA[combined.numFaces] = model.faceVertexA[f] + numPoints
                    combined.faceVertexB[combined.numFaces] = model.faceVertexB[f] + numPoints
                    combined.faceVertexC[combined.numFaces] = model.faceVertexC[f] + numPoints

                    combined.faceColourA!![combined.numFaces] = model.faceColourA?.getOrNull(f) ?: 0
                    combined.faceColourB!![combined.numFaces] = model.faceColourB?.getOrNull(f) ?: 0
                    combined.faceColourC!![combined.numFaces] = model.faceColourC?.getOrNull(f) ?: 0

                    if (copyRenderType) {
                        val rt = model.faceRenderType
                        if (rt != null) {
                            var type = rt[f]
                            if (type and 0x2 == 0x2) type += numT shl 2
                            combined.faceRenderType!![combined.numFaces] = type
                        } // else: TS writes 0 into a freshly-zeroed slot — no-op
                    }

                    if (copyPriority) {
                        combined.facePriority!![combined.numFaces] =
                            model.facePriority?.get(f) ?: model.priority
                    }

                    if (copyAlpha) {
                        combined.faceAlpha!![combined.numFaces] = model.faceAlpha?.get(f) ?: 0
                    }

                    if (copyColour && model.faceColour != null) {
                        combined.faceColour!![combined.numFaces] = model.faceColour!![f]
                    }

                    combined.numFaces++
                }

                for (f in 0 until model.numT) {
                    combined.faceTextureP[combined.numT] = model.faceTextureP[f] + numPoints
                    combined.faceTextureM[combined.numT] = model.faceTextureM[f] + numPoints
                    combined.faceTextureN[combined.numT] = model.faceTextureN[f] + numPoints
                    combined.numT++
                }
            }

            combined.calcBoundingCylinder()
            return combined
        }

        fun combineForAnim(models: Array<Model?>, count: Int): Model {
            val combined = Model()

            var copyRenderType = false
            var copyPriority = false
            var copyAlpha = false
            var copyLabels = false

            combined.numPoints = 0
            combined.numFaces = 0
            combined.numT = 0
            combined.priority = -1

            for (i in 0 until count) {
                val model = models[i] ?: continue
                combined.numPoints += model.numPoints
                combined.numFaces += model.numFaces
                combined.numT += model.numT

                if (model.faceRenderType != null) copyRenderType = true

                if (model.facePriority == null) {
                    if (combined.priority == -1) combined.priority = model.priority
                    if (combined.priority != model.priority) copyPriority = true
                } else {
                    copyPriority = true
                }

                if (model.faceAlpha != null) copyAlpha = true
                if (model.faceLabel != null) copyLabels = true
            }

            combined.pointX = IntArray(combined.numPoints)
            combined.pointY = IntArray(combined.numPoints)
            combined.pointZ = IntArray(combined.numPoints)
            combined.vertexLabel = IntArray(combined.numPoints)
            combined.faceVertexA = IntArray(combined.numFaces)
            combined.faceVertexB = IntArray(combined.numFaces)
            combined.faceVertexC = IntArray(combined.numFaces)
            combined.faceTextureP = IntArray(combined.numT)
            combined.faceTextureM = IntArray(combined.numT)
            combined.faceTextureN = IntArray(combined.numT)
            if (copyRenderType) combined.faceRenderType = IntArray(combined.numFaces)
            if (copyPriority) combined.facePriority = IntArray(combined.numFaces)
            if (copyAlpha) combined.faceAlpha = IntArray(combined.numFaces)
            if (copyLabels) combined.faceLabel = IntArray(combined.numFaces)
            combined.faceColour = IntArray(combined.numFaces)

            combined.numPoints = 0
            combined.numFaces = 0
            combined.numT = 0

            for (i in 0 until count) {
                val model = models[i] ?: continue
                val numT = combined.numT

                for (f in 0 until model.numFaces) {
                    if (copyRenderType) {
                        val rt = model.faceRenderType
                        if (rt != null) {
                            var type = rt[f]
                            if (type and 0x2 == 0x2) type += numT shl 2
                            combined.faceRenderType!![combined.numFaces] = type
                        }
                    }

                    if (copyPriority) {
                        combined.facePriority!![combined.numFaces] =
                            model.facePriority?.get(f) ?: model.priority
                    }

                    if (copyAlpha) {
                        combined.faceAlpha!![combined.numFaces] = model.faceAlpha?.get(f) ?: 0
                    }

                    if (copyLabels) {
                        model.faceLabel?.let { combined.faceLabel!![combined.numFaces] = it[f] }
                    }

                    // TS tolerate: models without a faceColour table (spotanim
                    // models) read `undefined` per face and combine as 0; the
                    // `!!` here used to throw and the render tile's catch hid
                    // the whole player while a spotanim ran (v0.31.26 fix).
                    combined.faceColour!![combined.numFaces] = model.faceColour?.getOrNull(f) ?: 0
                    combined.faceVertexA[combined.numFaces] = combined.addPoint(model, model.faceVertexA[f])
                    combined.faceVertexB[combined.numFaces] = combined.addPoint(model, model.faceVertexB[f])
                    combined.faceVertexC[combined.numFaces] = combined.addPoint(model, model.faceVertexC[f])
                    combined.numFaces++
                }

                for (f in 0 until model.numT) {
                    combined.faceTextureP[combined.numT] = combined.addPoint(model, model.faceTextureP[f])
                    combined.faceTextureM[combined.numT] = combined.addPoint(model, model.faceTextureM[f])
                    combined.faceTextureN[combined.numT] = combined.addPoint(model, model.faceTextureN[f])
                    combined.numT++
                }
            }

            // TS `combineForAnim` ends with this: head models (chat heads,
            // v0.31.16) skip the entity-path `calcBoundingCylinder`, so the
            // bucketing in `render2` needs minDepth/maxDepth computed here —
            // without it `depthAverage` goes negative and objRender's silent
            // catch drops the whole model (head invisible in dialogue).
            combined.calcBoundingCylinder()
            return combined
        }

        fun unpack(id: Int, src: ByteArray?) {
            if (src == null) {
                val empty = ModelMetadata().also { meta[id] = it }
                empty.numPoints = 0
                empty.numFaces = 0
                empty.numT = 0
                return
            }

            val trailer = Packet(src)
            trailer.pos = src.size - 18

            val m = ModelMetadata().also { meta[id] = it }
            m.src = src
            m.numPoints = trailer.g2()
            m.numFaces = trailer.g2()
            m.numT = trailer.g1()

            val hasRenderType = trailer.g1()
            val priority = trailer.g1()
            val hasAlpha = trailer.g1()
            val hasFaceLabels = trailer.g1()
            val hasVertexLabels = trailer.g1()

            val dataLengthX = trailer.g2()
            val dataLengthY = trailer.g2()
            val dataLengthZ = trailer.g2()
            val dataLengthFaceIndex = trailer.g2()

            var pos = 0
            m.vertexOrderOffset = pos
            pos += m.numPoints

            m.faceIndexOrderOffset = pos
            pos += m.numFaces

            m.facePriorityOffset = pos
            if (priority == 255) {
                pos += m.numFaces
            } else {
                m.facePriorityOffset = -priority - 1
            }

            m.faceLabelOffset = pos
            if (hasFaceLabels == 1) {
                pos += m.numFaces
            } else {
                m.faceLabelOffset = -1
            }

            m.faceRenderTypeOffset = pos
            if (hasRenderType == 1) {
                pos += m.numFaces
            } else {
                m.faceRenderTypeOffset = -1
            }

            m.vertexLabelOffset = pos
            if (hasVertexLabels == 1) {
                pos += m.numPoints
            } else {
                m.vertexLabelOffset = -1
            }

            m.faceAlphaOffset = pos
            if (hasAlpha == 1) {
                pos += m.numFaces
            } else {
                m.faceAlphaOffset = -1
            }

            m.faceIndexOffset = pos
            pos += dataLengthFaceIndex

            m.faceColourOffset = pos
            pos += m.numFaces * 2

            m.faceTextureAxisOffset = pos
            pos += m.numT * 6

            m.vertexXOffset = pos
            pos += dataLengthX

            m.vertexYOffset = pos
            pos += dataLengthY

            m.vertexZOffset = pos
            pos += dataLengthZ
        }

        var provider: OnDemandProvider? = null

        /** TS `Model.init`: size the meta table from the archive file count. */
        fun init(total: Int, provider: OnDemandProvider) {
            meta = arrayOfNulls(total)
            this.provider = provider
        }

        /**
         * Decode half of TS `Model.load`; a meta miss goes through
         * [provider] (absent provider = capture parity mode: silent null).
         */
        /** TS `Model.requestDownload`: true when the meta is present, else request it and return false. */
        fun requestDownload(id: Int): Boolean {
            if (meta.getOrNull(id) == null) {
                provider?.requestModel(id)
                return false
            }
            return true
        }

        fun loadModel(id: Int): Model? {
            val m = meta.getOrNull(id)
            if (m == null) {
                provider?.requestModel(id)
                return null
            }

            val model = Model()
            model.numPoints = m.numPoints
            model.numFaces = m.numFaces
            model.numT = m.numT

            model.pointX = IntArray(model.numPoints)
            model.pointY = IntArray(model.numPoints)
            model.pointZ = IntArray(model.numPoints)

            model.faceVertexA = IntArray(model.numFaces)
            model.faceVertexB = IntArray(model.numFaces)
            model.faceVertexC = IntArray(model.numFaces)

            model.faceTextureP = IntArray(model.numT)
            model.faceTextureM = IntArray(model.numT)
            model.faceTextureN = IntArray(model.numT)

            if (m.vertexLabelOffset >= 0) model.vertexLabel = IntArray(model.numPoints)
            if (m.faceRenderTypeOffset >= 0) model.faceRenderType = IntArray(model.numFaces)
            if (m.facePriorityOffset >= 0) {
                model.facePriority = IntArray(model.numFaces)
            } else {
                model.priority = -m.facePriorityOffset - 1
            }
            if (m.faceAlphaOffset >= 0) model.faceAlpha = IntArray(model.numFaces)
            if (m.faceLabelOffset >= 0) model.faceLabel = IntArray(model.numFaces)

            model.faceColour = IntArray(model.numFaces)

            val src: ByteArray = m.src ?: ByteArray(0)
            val point1 = Packet(src).also { it.pos = m.vertexOrderOffset }
            val point2 = Packet(src).also { it.pos = m.vertexXOffset }
            val point3 = Packet(src).also { it.pos = m.vertexYOffset }
            val point4 = Packet(src).also { it.pos = m.vertexZOffset }
            val point5 = Packet(src).also { it.pos = m.vertexLabelOffset }

            var dx = 0
            var dy = 0
            var dz = 0
            for (v in 0 until model.numPoints) {
                val order = point1.g1()

                var x = 0
                if (order and 0x1 != 0) x = point2.gsmarts()

                var y = 0
                if (order and 0x2 != 0) y = point3.gsmarts()

                var z = 0
                if (order and 0x4 != 0) z = point4.gsmarts()

                model.pointX[v] = dx + x
                model.pointY[v] = dy + y
                model.pointZ[v] = dz + z

                dx = model.pointX[v]
                dy = model.pointY[v]
                dz = model.pointZ[v]

                model.vertexLabel?.set(v, point5.g1())
            }

            val face1 = Packet(src).also { it.pos = m.faceColourOffset }
            val face2 = Packet(src).also { it.pos = m.faceRenderTypeOffset }
            val face3 = Packet(src).also { it.pos = m.facePriorityOffset }
            val face4 = Packet(src).also { it.pos = m.faceAlphaOffset }
            val face5 = Packet(src).also { it.pos = m.faceLabelOffset }

            for (f in 0 until model.numFaces) {
                model.faceColour!![f] = face1.g2()
                model.faceRenderType?.set(f, face2.g1())
                model.facePriority?.set(f, face3.g1())
                model.faceAlpha?.set(f, face4.g1())
                model.faceLabel?.set(f, face5.g1())
            }

            val vertex1 = Packet(src).also { it.pos = m.faceIndexOffset }
            val vertex2 = Packet(src).also { it.pos = m.faceIndexOrderOffset }

            var a = 0
            var b = 0
            var c = 0
            var last = 0
            for (f in 0 until model.numFaces) {
                val order = vertex2.g1()

                when (order) {
                    1 -> {
                        a = vertex1.gsmarts() + last
                        b = vertex1.gsmarts() + a
                        c = vertex1.gsmarts() + b
                        last = c
                    }
                    2 -> {
                        b = c
                        c = vertex1.gsmarts() + last
                        last = c
                    }
                    3 -> {
                        a = c
                        c = vertex1.gsmarts() + last
                        last = c
                    }
                    4 -> {
                        val tmp = a
                        a = b
                        b = tmp
                        c = vertex1.gsmarts() + last
                        last = c
                    }
                }

                model.faceVertexA[f] = a
                model.faceVertexB[f] = b
                model.faceVertexC[f] = c
            }

            val axis = Packet(src).also { it.pos = m.faceTextureAxisOffset }
            for (f in 0 until model.numT) {
                model.faceTextureP[f] = axis.g2()
                model.faceTextureM[f] = axis.g2()
                model.faceTextureN[f] = axis.g2()
            }

            return model
        }
    }
}

/**
 * JS `expr | 0` (ToInt32): NaN/±Infinity → 0, finite doubles truncate toward
 * zero then wrap modulo 2^32. Needed wherever the TS divides (double result)
 * and truncates, since a division by zero yields Infinity there instead of a
 * throw.
 */
internal fun toInt32(d: Double): Int {
    if (d.isNaN() || d.isInfinite()) {
        return 0
    }
    val l = d.toLong()
    return ((l % 4294967296L) + 4294967296L).toInt() and -1
}

/** TS `OnDemandProvider` — [Model.loadModel] asks it for absent meta. */
interface OnDemandProvider {
    fun requestModel(id: Int)
}
