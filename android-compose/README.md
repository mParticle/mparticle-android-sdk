# android-compose

Optional Jetpack Compose screen-tracking helpers for the mParticle Android SDK. Core
`android-core` never imports Jetpack Compose; add `android-compose` only when you want explicit
Compose screen naming, Compose Navigation tracking, or per-screen automatic-tracking opt-out.
Compose screens are not tracked automatically. Use one of the helpers below. See
[Automatic Screen Tracking](../README.md#automatic-screen-tracking) for the full scope and opt-out
rules.

## Usage

### `TrackScreen(name, attributes, id)`

Call `TrackScreen` inside a composable screen to claim the visible screen and log a named screen
view when the composable enters composition or when its `id` changes while visible.

```kotlin
import androidx.compose.runtime.Composable
import com.mparticle.compose.TrackScreen

@Composable
fun ProductDetailScreen(productId: String) {
    TrackScreen(
        name = "ProductDetail",
        attributes = mapOf("source" to "catalog"),
        id = productId,
    )
    // Screen UI...
}
```

- Screen views logged by `TrackScreen` omit `is_auto_page_view` and never set the native manual
  screen-logging switch-off latch.
- Turning the server-controlled `AutoLogPageView` flag off does not stop `TrackScreen` claim views,
  and calling `MParticle.logScreen` manually does not stop them either. Claim views still respect
  SDK opt-out (`MParticle.getInstance()?.setOptOut(true)`).
- Recomposition with the same `name` and `id` does not emit a duplicate screen view. Changing `id`
  while the composable remains visible logs a new visit with a fresh `screen_view_id` (unless the
  caller supplies an explicit non-blank `screen_view_id` attribute).
- When placed inside a tracked AndroidX Navigation Compose destination and composed within the
  navigation settle window, `TrackScreen` supersedes the queued route name so only one screen view
  is logged.
- `TrackScreen` never loads AndroidX Navigation classes.

### `ExcludeFromScreenTracking`

Wrap a composable subtree in `ExcludeFromScreenTracking` to suppress automatic screen tracking for
the hosting `Activity` while composed, including the Activity fallback, tracked AndroidX Navigation
destinations, and nested `TrackScreen` claims.

```kotlin
import androidx.compose.runtime.Composable
import com.mparticle.compose.ExcludeFromScreenTracking

@Composable
fun InternalSheet() {
    ExcludeFromScreenTracking {
        // Content excluded from automatic screen tracking
    }
}
```

- Exclusions are reference-counted per host `Activity`, survive `MParticle.start` and SDK resets /
  workspace switches while composed, and do not block manual `MParticle.logScreen` calls.
- **Placement IDs on excluded screens:** a placement requested while an excluded screen is visible
  (whether via `ExcludeFromScreenTracking`, `MParticle.Navigation.excludeActivities`,
  `MParticle.Navigation.excludeRoutes`, or `com.mparticle.NO_TRACK`) still receives a fresh
  `screen_view_id` that no automatic screen view carries. Leaving an excluded screen does not pass
  that excluded-screen placement ID to the next automatic screen, which logs its own fresh
  `screen_view_id` (explicit manual `MParticle.logScreen` calls remain unaffected).

### `rememberTrackedNavController`

Use `rememberTrackedNavController` in place of `rememberNavController` to register the
`NavHostController` with `MParticle.Navigation.track` and unregister it on disposal. This helper
lives in its own source file so apps that use `TrackScreen` without
`androidx.navigation:navigation-compose` never load Navigation classes.

- **Offers and predictive back gestures:** during a back gesture, Android builds the previous
  destination when the swipe starts, before the transition commits (and the gesture can still be
  cancelled). Wait until the destination's lifecycle reaches `RESUMED` before requesting offers,
  rather than requesting inside an immediate `LaunchedEffect`, so the offer is not sent with the
  departing screen's `screen_view_id`.
