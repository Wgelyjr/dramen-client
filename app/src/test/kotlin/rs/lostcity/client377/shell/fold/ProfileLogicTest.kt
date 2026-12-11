package rs.lostcity.client377.shell.fold

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Size-class → layout-profile classification (plan §5.2), pinned to the
 * declared test targets: Pixel 10 (~411x921dp) and Pixel 10 Fold
 * (cover ~411x921dp, inner ~7-8in square-class).
 */
class ProfileLogicTest {

    @Test
    fun phonePortrait() {
        assertEquals(LayoutProfile.PHONE_PORTRAIT, ProfileLogic.compute(411f, 921f, PostureInfo()))
    }

    @Test
    fun phoneLandscapeNotMistakenForExpanded() {
        // A large phone in landscape is wide but short: rail layout, not split panes.
        assertEquals(LayoutProfile.PHONE_LANDSCAPE, ProfileLogic.compute(921f, 411f, PostureInfo()))
    }

    @Test
    fun foldInnerScreenExpanded() {
        // Pixel 10 Fold inner display, flat: split-pane layout.
        assertEquals(LayoutProfile.FOLD_EXPANDED, ProfileLogic.compute(1717f, 1832f, PostureInfo()))
        // A vertical hinge line while flat changes nothing.
        assertEquals(
            LayoutProfile.FOLD_EXPANDED,
            ProfileLogic.compute(1717f, 1832f, PostureInfo(hinge = HingeAxis.VERTICAL)),
        )
    }

    @Test
    fun tabletopBookWins() {
        assertEquals(
            LayoutProfile.FOLD_BOOK,
            ProfileLogic.compute(1717f, 1832f, PostureInfo(hinge = HingeAxis.HORIZONTAL, halfOpen = true)),
        )
    }

    @Test
    fun expandedNeedsBothDimensions() {
        // Wide but short windows (freeform/desktop-ish) fall back to landscape,
        // never the touch split-pane layout.
        assertEquals(LayoutProfile.PHONE_LANDSCAPE, ProfileLogic.compute(1000f, 400f, PostureInfo()))
    }
}
