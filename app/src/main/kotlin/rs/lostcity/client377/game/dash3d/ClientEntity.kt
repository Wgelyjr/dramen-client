package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.SeqType

/**
 * Shared animated-entity state (port of `dash3d/ClientEntity.ts`): route
 * queue, bone-animation cursors, hitmarks, chat bubble. Concrete entities
 * provide the display model via [getModels] through [ModelSource].
 */
abstract class ClientEntity : ModelSource() {
    var x: Int = 0
    var z: Int = 0
    var yaw: Int = 0
    var needsForwardDrawPadding: Boolean = false
    var size: Int = 1
    var readyanim: Int = -1
    var turnanim: Int = -1
    var walkanim: Int = -1
    var walkanim_b: Int = -1
    var walkanim_l: Int = -1
    var walkanim_r: Int = -1
    var runanim: Int = -1
    var chatMessage: String? = null
    var chatTimer: Int = 100
    var chatColour: Int = 0
    var chatEffect: Int = 0
    var combatCycle: Int = -1000
    var damageValues: IntArray = IntArray(4)
    var damageTypes: IntArray = IntArray(4)
    var damageCycles: IntArray = IntArray(4)
    var health: Int = 0
    var totalHealth: Int = 0
    var faceEntity: Int = -1
    var faceSquareX: Int = 0
    var faceSquareZ: Int = 0
    var secondaryAnim: Int = -1
    var secondaryAnimFrame: Int = 0
    var secondaryAnimCycle: Int = 0
    var primaryAnim: Int = -1
    var primaryAnimFrame: Int = 0
    var primaryAnimCycle: Int = 0
    var primaryAnimDelay: Int = 0
    var primaryAnimLoop: Int = 0
    var spotanimId: Int = -1
    var spotanimFrame: Int = 0
    var spotanimCycle: Int = 0
    var spotanimLastCycle: Int = 0
    var spotanimHeight: Int = 0
    var exactStartX: Int = 0
    var exactEndX: Int = 0
    var exactStartZ: Int = 0
    var exactEndZ: Int = 0
    var exactMoveEnd: Int = 0
    var exactMoveStart: Int = 0
    var exactMoveFacing: Int = 0
    var cycle: Int = 0
    var height: Int = 200
    var dstYaw: Int = 0
    var routeLength: Int = 0
    var routeX: IntArray = IntArray(10)
    var routeZ: IntArray = IntArray(10)
    var routeRun: BooleanArray = BooleanArray(10)
    var animDelayMove: Int = 0
    var preanimRouteLength: Int = 0
    var turnspeed: Int = 32

    abstract fun isReady(): Boolean

    fun teleport(jump: Boolean, x: Int, z: Int) {
        if (primaryAnim != -1 && SeqType.list[primaryAnim].postanimMove == SeqType.Companion.PostanimMove.ABORTANIM) {
            primaryAnim = -1
        }

        if (!jump) {
            val dx = x - routeX[0]
            val dz = z - routeZ[0]

            if (dx >= -8 && dx <= 8 && dz >= -8 && dz <= 8) {
                if (routeLength < 9) {
                    routeLength++
                }

                for (i in routeLength downTo 1) {
                    routeX[i] = routeX[i - 1]
                    routeZ[i] = routeZ[i - 1]
                    routeRun[i] = routeRun[i - 1]
                }

                routeX[0] = x
                routeZ[0] = z
                routeRun[0] = false
                return
            }
        }

        routeLength = 0
        preanimRouteLength = 0
        animDelayMove = 0
        routeX[0] = x
        routeZ[0] = z
        this.x = routeX[0] * 128 + size * 64
        this.z = routeZ[0] * 128 + size * 64
    }

    fun moveCode(running: Boolean, direction: Int) {
        var nextX = routeX[0]
        var nextZ = routeZ[0]

        when (direction) {
            0 -> { nextX--; nextZ++ }
            1 -> nextZ++
            2 -> { nextX++; nextZ++ }
            3 -> nextX--
            4 -> nextX++
            5 -> { nextX--; nextZ-- }
            6 -> nextZ--
            7 -> { nextX++; nextZ-- }
        }

        if (primaryAnim != -1 && SeqType.list[primaryAnim].postanimMove == SeqType.Companion.PostanimMove.ABORTANIM) {
            primaryAnim = -1
        }

        if (routeLength < 9) {
            routeLength++
        }

        for (i in routeLength downTo 1) {
            routeX[i] = routeX[i - 1]
            routeZ[i] = routeZ[i - 1]
            routeRun[i] = routeRun[i - 1]
        }

        routeX[0] = nextX
        routeZ[0] = nextZ
        routeRun[0] = running
    }

    fun abortRoute() {
        routeLength = 0
        preanimRouteLength = 0
    }

    fun addHitmark(loopCycle: Int, type: Int, value: Int) {
        for (i in 0 until 4) {
            if (damageCycles[i] <= loopCycle) {
                damageValues[i] = value
                damageTypes[i] = type
                damageCycles[i] = loopCycle + 70
                return
            }
        }
    }
}
