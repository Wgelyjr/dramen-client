package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/Linkable2.ts` — second list membership (model caches). */
open class Linkable2 : Linkable() {
    var next2: Linkable2? = null
    var prev2: Linkable2? = null

    fun unlink2() {
        val p = prev2 ?: return
        p.next2 = next2
        next2?.prev2 = p
        next2 = null
        prev2 = null
    }
}
