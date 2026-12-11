package rs.lostcity.client377.game.client

/**
 * Pure menu-entry permutations for [InterfaceState.itemMenuSwap] — the
 * touch-shell port of the reference QoL menu swapper
 * (`webclient289/src/client/qol/plugins/MenuSwapper.ts`). It reorders an
 * already-composed [ItemMenuEntry] list: since each entry carries its own
 * packet action + op, a permutation changes only what a pick DOES visually,
 * never how a pick dispatches. Nothing here touches packets or labels.
 *
 * Rule grammar mirrors the TS `menu.swapRules` bodies: [SwapRule.below]
 * `null` promotes the match to the menu top (TS `A^`), otherwise the match
 * ranks above the first entry matching [SwapRule.below] (TS `A<B`). The
 * target matcher and settings plumbing are intentionally absent — defaults
 * (no rules wired) leave menus in the TS-composed order untouched.
 */
object MenuSwapper {

    /** One `A^` (below null) or `A<B` rule; both sides match label substrings. */
    data class SwapRule(val contains: String, val below: String? = null)

    /**
     * Apply [rules] in order (later rules see earlier results). Matching is
     * case-insensitive on the raw RS-tagged label. A rule whose A or B is
     * absent — or already ordered correctly — changes nothing.
     */
    fun apply(entries: List<ItemMenuEntry>, rules: List<SwapRule>): List<ItemMenuEntry> {
        var out = entries
        for (rule in rules) {
            out = swap(out, rule)
        }
        return out
    }

    private fun swap(entries: List<ItemMenuEntry>, rule: SwapRule): List<ItemMenuEntry> {
        val ai = entries.indexOfFirst { it.label.contains(rule.contains, ignoreCase = true) }
        if (ai < 0) {
            return entries
        }
        if (rule.below == null) {
            // TS `A^`: promote to the menu top (index 0 of the display list).
            if (ai == 0) {
                return entries
            }
            return entries.toMutableList().also { it.add(0, it.removeAt(ai)) }
        }
        val bi = entries.indexOfFirst { it.label.contains(rule.below, ignoreCase = true) }
        if (bi < 0 || ai < bi) {
            return entries
        }
        return entries.toMutableList().also { it.add(bi, it.removeAt(ai)) }
    }
}
