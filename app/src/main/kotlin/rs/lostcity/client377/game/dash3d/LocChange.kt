package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.datastruct.Linkable

/** Port of `dash3d/LocChange.ts`: a queued loc add/change/delete. */
class LocChange : Linkable() {
    var level: Int = 0
    var x: Int = 0
    var z: Int = 0
    var layer: Int = 0

    var oldType: Int = 0
    var oldShape: Int = 0
    var oldAngle: Int = 0

    var newType: Int = 0
    var newShape: Int = 0
    var newAngle: Int = 0

    var startTime: Int = 0
    var endTime: Int = -1
}
