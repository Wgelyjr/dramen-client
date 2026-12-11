package rs.lostcity.client377.shell.fold

/**
 * Size classes and layout profiles (plan §5.2). This file is deliberately
 * framework-free so the classification logic is unit-testable on the JVM.
 */
enum class LayoutProfile {
    /** Vanilla 765x503 desktop frame — the golden-diff baseline; not used on phones. */
    DESKTOP,

    /** Compact touch: viewport top, chat drawer + MobileBar bottom. */
    PHONE_PORTRAIT,

    /** Compact-wide touch: viewport left, interface rail right, collapsed chat. */
    PHONE_LANDSCAPE,

    /** Fold/tablet touch: split panes across the big inner screen. */
    FOLD_EXPANDED,

    /** Half-folded with a horizontal hinge (tabletop): viewport top, controls bottom. */
    FOLD_BOOK,
}

/** Direction of the fold line. VERTICAL = splits left/right (book). HORIZONTAL = top/bottom (tabletop). */
enum class HingeAxis { NONE, VERTICAL, HORIZONTAL }

data class PostureInfo(
    val hinge: HingeAxis = HingeAxis.NONE,
    val halfOpen: Boolean = false,
)

object ProfileLogic {

    /** ≥ 821dp wide and ≥ 550dp tall is treated as the "expanded" touch canvas (plan §5.2). */
    const val EXPANDED_MIN_WIDTH_DP = 821f
    const val EXPANDED_MIN_HEIGHT_DP = 550f

    fun compute(widthDp: Float, heightDp: Float, posture: PostureInfo): LayoutProfile = when {
        // Tabletop posture is an explicit intent to use the crease split.
        posture.hinge == HingeAxis.HORIZONTAL && posture.halfOpen -> LayoutProfile.FOLD_BOOK
        widthDp >= EXPANDED_MIN_WIDTH_DP && heightDp >= EXPANDED_MIN_HEIGHT_DP -> LayoutProfile.FOLD_EXPANDED
        widthDp > heightDp -> LayoutProfile.PHONE_LANDSCAPE
        else -> LayoutProfile.PHONE_PORTRAIT
    }
}
