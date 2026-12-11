package rs.lostcity.client377.shell.fold

import android.app.Activity
import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

data class FoldState(
    val posture: PostureInfo = PostureInfo(),
    /** Hinge bounds in window coordinates, when folded (exclusion rect source). */
    val hingeBounds: Rect? = null,
)

/**
 * Live fold posture from Jetpack WindowManager (plan K11 / §5.3). On a
 * non-folding device this stays [PostureInfo] with [HingeAxis.NONE] forever.
 */
@Suppress("DEPRECATION")
fun foldStateFlow(activity: Activity): Flow<FoldState> =
    WindowInfoTracker.getOrCreate(activity)
        .windowLayoutInfo(activity)
        .map { info ->
            val feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            FoldState(posture = feature.toPosture(), hingeBounds = feature?.bounds)
        }
        .catch { emit(FoldState()) }

private fun FoldingFeature?.toPosture(): PostureInfo {
    if (this == null || state == FoldingFeature.State.FLAT) return PostureInfo()
    val axis = when (orientation) {
        FoldingFeature.Orientation.HORIZONTAL -> HingeAxis.HORIZONTAL
        else -> HingeAxis.VERTICAL
    }
    return PostureInfo(hinge = axis, halfOpen = state == FoldingFeature.State.HALF_OPENED)
}
