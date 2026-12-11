package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/LinkList2.ts` — list over the second (next2/prev2) links. */
class LinkList2<T : Linkable2> {

    val sentinel = Linkable2()
    var cursor: Linkable2? = null

    init {
        sentinel.next2 = sentinel
        sentinel.prev2 = sentinel
    }

    fun push(node: T) {
        if (node.prev2 != null) {
            node.unlink2()
        }

        node.prev2 = sentinel.prev2
        node.next2 = sentinel
        node.prev2?.next2 = node
        node.next2?.prev2 = node
    }

    fun popFront(): T? {
        val node = sentinel.next2 ?: sentinel
        if (node === sentinel) {
            return null
        }
        node.unlink2()
        return node.asT()
    }

    fun head(): T? {
        val node = sentinel.next2 ?: sentinel
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.next2
        return node.asT()
    }

    fun next(): T? {
        val node = cursor ?: return null
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.next2
        return node.asT()
    }

    fun size(): Int {
        var count = 0
        var node = sentinel.next2
        while (node != null && node !== sentinel) {
            count++
            node = node.next2
        }
        return count
    }

    @Suppress("UNCHECKED_CAST")
    private fun Linkable2.asT(): T = this as T
}
