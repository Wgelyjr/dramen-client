package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/LinkList.ts` — sentinel-circular doubly linked list. */
class LinkList<T : Linkable> {

    private val sentinel = Linkable()
    private var cursor: Linkable? = null

    init {
        sentinel.next = sentinel
        sentinel.prev = sentinel
    }

    fun clear() {
        while (true) {
            val node = sentinel.next ?: sentinel
            if (node === sentinel) {
                return
            }
            node.unlink()
        }
    }

    fun push(node: T) {
        if (node.prev != null) {
            node.unlink()
        }

        node.prev = sentinel.prev
        node.next = sentinel
        node.prev?.next = node
        node.next?.prev = node
    }

    fun pushFront(node: T) {
        if (node.prev != null) {
            node.unlink()
        }

        node.prev = sentinel
        node.next = sentinel.next
        node.prev?.next = node
        node.next?.prev = node
    }

    fun popFront(): T? {
        val node = sentinel.next ?: sentinel
        if (node === sentinel) {
            return null
        }
        node.unlink()
        return node.asT()
    }

    fun head(): T? {
        val node = sentinel.next ?: sentinel
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.next
        return node.asT()
    }

    fun tail(): T? {
        val node = sentinel.prev ?: sentinel
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.prev
        return node.asT()
    }

    fun next(): T? {
        val node = cursor ?: return null
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.next
        return node.asT()
    }

    fun prev(): T? {
        val node = cursor ?: return null
        if (node === sentinel) {
            cursor = null
            return null
        }
        cursor = node.prev
        return node.asT()
    }

    @Suppress("UNCHECKED_CAST")
    private fun Linkable.asT(): T = this as T
}
