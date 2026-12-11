package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/Linkable.ts`. TS `key: bigint` → 56-bit positive [Long] (see [rs.lostcity.client377.game.datastruct.JString.hashCode]). */
open class Linkable {
    var key: Long = 0
    var next: Linkable? = null
    var prev: Linkable? = null

    fun unlink() {
        val p = prev ?: return
        p.next = next
        next?.prev = p
        next = null
        prev = null
    }
}
