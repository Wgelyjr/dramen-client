package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/HashTable.ts`. [bucketCount] must be a power of two (key masking). */
class HashTable<T : Linkable>(val bucketCount: Int) {

    val buckets: Array<Linkable>

    init {
        require(bucketCount and (bucketCount - 1) == 0) { "bucket count must be a power of two" }
        buckets = Array(bucketCount) {
            Linkable().also {
                it.next = it
                it.prev = it
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun find(key: Long): T? {
        val start = buckets[(key and (bucketCount - 1).toLong()).toInt()]
        var node = start.next
        while (node !== start && node != null) {
            if (node.key == key) {
                return node as T
            }
            node = node.next
        }
        return null
    }

    fun put(node: T, key: Long) {
        if (node.prev != null) {
            node.unlink()
        }

        val sentinel = buckets[(key and (bucketCount - 1).toLong()).toInt()]
        node.prev = sentinel.prev
        node.next = sentinel
        node.prev?.next = node
        node.next?.prev = node
        node.key = key
    }
}
