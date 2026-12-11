package rs.lostcity.client377.game.datastruct

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Vectors pinned from `webclient289` (`bun`, 2026-12-08) — JString + collections. */
class DataStructParityTest {

    @Test
    fun userhashVectors() {
        val vectors = mapOf(
            "levi" to 615504L,
            "Zezon_519" to 91866900516734L,
            "a" to 1L,
            "lost city" to 43623867450003L,
            "Mr Ras" to 935231037L,
            "99" to 1368L,
            "_" to 0L,
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789" to 187939216216112118L,
            "a]b" to 1371L,
        )
        for ((name, expected) in vectors) {
            assertEquals(name, expected, JString.toUserhash(name))
        }
    }

    @Test
    fun rawUsernameVectors() {
        assertEquals("a15ki9", JString.toRawUsername(123456789L))
        assertEquals("zezon_519", JString.toRawUsername(JString.toUserhash("Zezon_519")))
        assertEquals("invalid_name", JString.toRawUsername(0L))
        assertEquals("invalid_name", JString.toRawUsername(37L))
        assertEquals("invalid_name", JString.toRawUsername(-1L))
    }

    @Test
    fun sentenceCaseAndScreenName() {
        assertEquals("Hello world. My name is test! Please wave.", JString.toSentenceCase("hello world. my name is test! please wave."))
        assertEquals("A.B!C", JString.toSentenceCase("a.B!c"))
        assertEquals("", JString.toSentenceCase(""))
        assertEquals("...X", JString.toSentenceCase("...x"))

        assertEquals("Zezon 519", JString.toScreenName("zezon_519"))
        assertEquals("A B", JString.toScreenName("a_b"))
        assertEquals(" ", JString.toScreenName("_"))
        assertEquals("Mr RAs", JString.toScreenName("Mr_rAs"))
        assertEquals("   ", JString.toScreenName("___"))
    }

    @Test
    fun hashCodeVectors() {
        val vectors = mapOf(
            "levi" to 10128176L,
            "Zezon_519" to 11238334167801852L,
            "a" to 33L,
            "lost city" to 8585502151373539L,
            "lost_city" to 8585503023661522L,
            "an_item_name_9" to 25519720901935604L,
            "ZZZ" to 219414L,
        )
        for ((s, expected) in vectors) {
            assertEquals(s, expected, JString.hashCode(s))
        }
    }

    @Test
    fun miscStringHelpers() {
        assertEquals("255.255.255.255", JString.formatIPv4(-1))
        assertEquals("127.0.0.1", JString.formatIPv4(0x7f000001))
        assertEquals("0.0.0.0", JString.formatIPv4(0))
        assertEquals("***", JString.getRepeatedCharacter("abc"))
    }

    @Test
    fun linkListOrderAndIteration() {
        class N(val id: Int) : Linkable()
        val list = LinkList<N>()
        val a = N(1)
        val b = N(2)
        val c = N(3)
        list.push(a); list.push(b); list.push(c)
        // push appends (before the sentinel); head→next walks insertion order
        assertEquals(a, list.head())
        assertEquals(b, list.next())
        assertEquals(c, list.next())
        assertNull(list.next())
        // pushFront puts at head (already there: order unchanged)
        list.pushFront(a)
        assertEquals(a, list.head())
        assertEquals(b, list.next())
        // re-push moves to the back, never duplicates
        list.push(a) // order: b, c, a
        var count = 0
        for (n in listOfNotNull(list.head()).plus(list.generateSequence { next() })) count++
        assertEquals(3, count)
        assertEquals(a, list.tail())
        // popFront unlinks
        val popped = list.popFront()
        assertSame(b, popped)
        assertNull(b.next)
        assertNull(b.prev)
        assertSame(c, list.popFront())
        assertSame(a, list.popFront())
        assertNull(list.popFront())
    }

    @Test
    fun hashTablePutFindAndRehashMove() {
        class N(val id: Int) : Linkable()
        val table = HashTable<N>(64)
        val keyA = JString.hashCode("a")
        val keyB = JString.hashCode("bb")
        val a = N(1)
        val b = N(2)
        table.put(a, keyA)
        table.put(b, keyB)
        assertSame(a, table.find(keyA))
        assertSame(b, table.find(keyB))
        assertNull(table.find(12345L))
        // re-put under a new key removes from the old bucket
        table.put(a, keyB)
        assertNull(table.find(keyA))
        assertSame(b, table.find(keyB)) // find walks the chain oldest-first
    }

    @Test
    fun lruCacheEvictsOldest() {
        class N(val id: Int) : Linkable2()
        val cache = LruCache<N>(2)
        val a = N(1)
        val b = N(2)
        val c = N(3)
        cache.put(a, 1L)
        cache.put(b, 2L)
        assertEquals(0, cache.available)
        assertSame(a, cache.find(1L)) // touches a → history: b, a
        cache.put(c, 3L) // evicts b
        assertSame(a, cache.find(1L))
        assertSame(c, cache.find(3L))
        assertNull(cache.find(2L))
        cache.clear()
        assertEquals(2, cache.available)
        assertNull(cache.find(1L))
    }

    private fun <T : Linkable> LinkList<T>.generateSequence(nextFn: LinkList<T>.() -> T?): List<T> {
        val out = ArrayList<T>()
        while (true) {
            val n = nextFn() ?: break
            out.add(n)
        }
        return out
    }
}
