package com.mparticle.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.mparticle.MParticle
import com.mparticle.internal.AutoScreenTracker

internal val LocalScreenTrackingExcluded = compositionLocalOf { false }

/**
 * Suppresses automatic screen tracking for the hosting [Activity] while composed, including the
 * Activity fallback, tracked AndroidX Navigation destinations, and nested [TrackScreen] claims
 * within [content].
 *
 * This matches iOS `.mpNoTrack()` semantics: exclusions are reference-counted per host Activity,
 * survive [MParticle.start] and SDK resets / workspace switches while composed, and do not block
 * manual [MParticle.logScreen] calls. A placement requested while an excluded screen is visible
 * receives a fresh `screen_view_id` that no automatic screen view carries, and the next automatic
 * screen does not adopt that placement ID.
 */
@Composable
fun ExcludeFromScreenTracking(content: @Composable () -> Unit) {
    val activity = findActivity(LocalContext.current)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(activity, lifecycleOwner) {
        val exclusionToken = Any()
        AutoScreenTracker.registerComposeScreenExclusion(
            activity = activity,
            exclusionToken = exclusionToken,
            owner = lifecycleOwner,
        )
        onDispose {
            AutoScreenTracker.unregisterComposeScreenExclusion(
                activity = activity,
                exclusionToken = exclusionToken,
            )
        }
    }
    CompositionLocalProvider(
        LocalScreenTrackingExcluded provides true,
        content = content,
    )
}

/**
 * Claims the visible Compose screen and logs a named screen view without `is_auto_page_view`,
 * releasing the claim when this composable leaves composition.
 *
 * Recomposition with the same [name] and [id] does not log another screen view; pass a distinct
 * [id] (for example an item identifier) to log a new visit for the same screen [name]. Claims
 * registered before [MParticle.start] are retained while composed and adopted when the tracker
 * initializes; SDK resets and workspace switches clear previously registered claims so prior
 * workspace attributes are not carried over. The latest [attributes] value is read whenever the
 * screen logs (including on resume or hand-back).
 *
 * Calling [TrackScreen] omits `is_auto_page_view`, never sets the native manual screen-logging
 * switch-off latch, and never loads AndroidX Navigation classes. Turning the server-controlled
 * `AutoLogPageView` flag off does not stop [TrackScreen] claim views, and a prior manual
 * [MParticle.logScreen] call does not stop them either; claim views still respect SDK opt-out.
 *
 * @param name the screen name to log
 * @param attributes optional custom string attributes attached to the screen view
 * @param id optional key identifying a distinct visit for the same screen [name]
 */
@Composable
fun TrackScreen(name: String, attributes: Map<String, String>? = null, id: Any? = null) {
    val isExcluded = LocalScreenTrackingExcluded.current
    val context = LocalContext.current
    val activity = findActivity(context)
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentAttributes = rememberUpdatedState(attributes)

    DisposableEffect(activity, lifecycleOwner, name, id, isExcluded) {
        if (isExcluded || name.isBlank()) {
            onDispose {}
        } else {
            val claimToken = Any()
            AutoScreenTracker.registerComposeScreenClaim(
                activity = activity,
                claimToken = claimToken,
                screenName = name,
                attributesProvider = { currentAttributes.value },
                id = id,
                owner = lifecycleOwner,
            )
            onDispose {
                AutoScreenTracker.unregisterComposeScreenClaim(
                    activity = activity,
                    claimToken = claimToken,
                )
            }
        }
    }
}

private fun findActivity(context: Context?): Activity? {
    var current = context
    while (current is ContextWrapper) {
        if (current is Activity) {
            return current
        }
        current = current.baseContext
    }
    return current as? Activity
}
