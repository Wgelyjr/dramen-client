package rs.lostcity.client377.game.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * MenuSwapper permutation semantics (pure logic — the TS `menu.swapRules`
 * bodies `A^` / `A<B`). Swaps must never disturb an entry's packet binding.
 */
class MenuSwapperTest {

    private fun e(label: String, action: ItemMenuAction = ItemMenuAction.OPHELD, op: Int = 0) =
        ItemMenuEntry(label, action, op)

    private val sword = listOf(
        e("Wield @lre@Bronze sword", ItemMenuAction.OPHELD, 2),
        e("Use @lre@Bronze sword", ItemMenuAction.USE_ARM),
        e("Drop @lre@Bronze sword", ItemMenuAction.OPHELD, 5),
        e("Examine @lre@Bronze sword", ItemMenuAction.EXAMINE),
    )

    @Test
    fun `no rules keeps the TS-composed order`() {
        assertSame(sword, MenuSwapper.apply(sword, emptyList()))
    }

    @Test
    fun `promote moves the match to the menu top`() {
        val out = MenuSwapper.apply(sword, listOf(MenuSwapper.SwapRule("Drop")))
        assertEquals(
            listOf("Drop @lre@Bronze sword", "Wield @lre@Bronze sword", "Use @lre@Bronze sword", "Examine @lre@Bronze sword"),
            out.map { it.label },
        )
        // the binding travels with the entry: Drop still rides OPHELD5
        assertEquals(5, out.first().op)
        assertEquals(ItemMenuAction.OPHELD, out.first().action)
    }

    @Test
    fun `pairwise rule ranks A above B`() {
        val out = MenuSwapper.apply(sword, listOf(MenuSwapper.SwapRule("Use", below = "Wield")))
        assertEquals(
            listOf("Use @lre@Bronze sword", "Wield @lre@Bronze sword", "Drop @lre@Bronze sword", "Examine @lre@Bronze sword"),
            out.map { it.label },
        )
    }

    @Test
    fun `already-ordered or unmatched rules change nothing`() {
        assertSame(sword, MenuSwapper.apply(sword, listOf(MenuSwapper.SwapRule("Wield", below = "Drop"))))
        assertSame(sword, MenuSwapper.apply(sword, listOf(MenuSwapper.SwapRule("Bury"))))
        assertSame(sword, MenuSwapper.apply(sword, listOf(MenuSwapper.SwapRule("Wield"))))
    }

    @Test
    fun `rules apply in sequence`() {
        val out = MenuSwapper.apply(
            sword,
            listOf(
                MenuSwapper.SwapRule("Examine", below = "Drop"),
                MenuSwapper.SwapRule("Drop"),
            ),
        )
        assertEquals(
            listOf("Drop @lre@Bronze sword", "Wield @lre@Bronze sword", "Use @lre@Bronze sword", "Examine @lre@Bronze sword"),
            out.map { it.label },
        )
    }
}
