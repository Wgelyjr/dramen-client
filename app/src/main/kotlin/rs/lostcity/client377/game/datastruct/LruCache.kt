package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/LruCache.ts` — hash table + LRU history over [Linkable2]. */
class LruCache<T : Linkable2>(val capacity: Int) {

    val table: HashTable<T> = HashTable(1024)
    val history: LinkList2<T> = LinkList2()
    var available: Int = capacity

    fun find(key: Long): T? {
        val node = table.find(key)
        if (node != null) {
            history.push(node)
        }
        return node
    }

    fun put(node: T, key: Long) {
        if (available == 0) {
            val first = history.popFront()
            first?.unlink()
            first?.unlink2()
        } else {
            available--
        }

        table.put(node, key)
        history.push(node)
    }

    fun clear() {
        while (true) {
            val node = history.popFront()
            if (node == null) {
                available = capacity
                return
            }
            node.unlink()
            node.unlink2()
        }
    }
}
