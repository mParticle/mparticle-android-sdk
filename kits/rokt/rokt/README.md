# Rokt Kit Integration

This directory contains the [Rokt](https://docs.rokt.com/) integration for the [mParticle Android SDK](https://github.com/mParticle/mparticle-android-sdk).

## Adding the integration

1. Add the kit dependency to your app's build.gradle:

    ```groovy
    dependencies {
        implementation 'com.mparticle:android-rokt-kit:6.0.0'
    }
    ```

2. Follow the mParticle Android SDK [quick-start](https://github.com/mParticle/mparticle-android-sdk), then rebuild and launch your app, and verify that you see `"Rokt detected"` in the output of `adb logcat`.
3. Reference mParticle's integration docs below to enable the integration.

## Usage

Kotlin consumers can access the Rokt Kit facade from the mParticle instance:

```kotlin
import com.mparticle.MParticle
import com.mparticle.kits.rokt

MParticle.getInstance()?.rokt?.selectPlacements(
    identifier = "RoktExperience",
    attributes = attributes,
)
```

Java consumers can use the kit helper:

```java
MParticleRokt.Rokt().selectPlacements("RoktExperience", attributes);
```

### Session handoff

Use a token-backed session to preserve Rokt continuity when moving between native and non-native experiences. Both the session ID and token are required; expiry is optional.

Kotlin:

```kotlin
import com.mparticle.MParticle
import com.mparticle.kits.rokt
import com.mparticle.rokt.RoktSession

MParticle.getInstance()?.rokt?.setSession(
    RoktSession(
        sessionId = sessionId,
        sessionToken = sessionToken,
        expiresAt = expiresAt,
    ),
)

val currentSession = MParticle.getInstance()?.rokt?.getSession()
```

Java:

```java
import com.mparticle.rokt.RoktSession;

MParticleRokt.Rokt().setSession(new RoktSession(sessionId, sessionToken, expiresAt));
RoktSession currentSession = MParticleRokt.Rokt().getSession();
```

Pass `expiresAt` as Unix epoch milliseconds when the value is available, or use the two-argument constructor to omit it. When expiry is omitted or already in the past, Rokt Android SDK 6.1.1 applies its standard 30-minute session expiry. Blank session IDs or tokens are ignored.

### Shoppable Ads

Add the optional Rokt payment extension dependency in your app, then register the extension after mParticle starts. The Rokt kit reads `stripePublishableKey` from the mParticle dashboard configuration and forwards it to the Rokt SDK during registration.

Kotlin:

```kotlin
import com.mparticle.MParticle
import com.mparticle.kits.rokt
import com.rokt.payment.extension.RoktPaymentExtension

MParticle.getInstance()?.rokt?.registerPaymentExtension(RoktPaymentExtension())
MParticle.getInstance()?.rokt?.selectShoppableAds(
    identifier = "RoktShoppableExperience",
    attributes = attributes,
)
```

Java:

```java
MParticleRokt.Rokt().registerPaymentExtension(new RoktPaymentExtension());
MParticleRokt.Rokt().selectShoppableAds("RoktShoppableExperience", attributes);
```

Compose integrations can receive native Rokt SDK events from `RoktLayout`:

```kotlin
RoktLayout(
    sdkTriggered = true,
    identifier = "RoktExperience",
    attributes = attributes,
    location = "RoktEmbedded1",
    onEvent = { event ->
        // Handle RoktEvent
    },
)
```

To render fonts your app already bundles, pass their PostScript names in `RoktOptions(fontPostScriptNames = ...)` to `MParticle.start`, then pass the `Typeface`s to `RoktLayout`. Keep the `Typeface`s reachable while placements can render; only weak references are held.

```kotlin
RoktLayout(
    sdkTriggered = true,
    identifier = "RoktExperience",
    attributes = attributes,
    location = "RoktEmbedded1",
    fontTypefaces = mapOf("BrandSans-Bold" to WeakReference(brandSansBold)),
)
```

### Cold-start behavior

If `selectPlacements`, `selectShoppableAds`, or `events` is called before the Rokt kit finishes
loading (for example, in the first Activity's `onCreate`), the kit holds the call for up to
3 seconds (counted from when the app makes the call) and forwards it once kits finish loading.
If the active `Activity` is known at call time and differs from the captured `Activity` (or has
finished or been destroyed) when kits finish loading, or if the mParticle user changed before load,
the held call is dropped. A temporarily paused `Activity` that has not finished or been destroyed
(for example, during a permission prompt) is kept. If the `Activity` is unknown at call time, the
call is kept up to the 3-second limit. Any second placement call while one is already held (on an
active `Activity`) is dropped rather than showing two offers. Each dropped or timed-out placement
call emits the existing `RoktEvent.PlacementFailure` once on `events()` (buffered failures expire
after 3 seconds). Subscribing to `events()` alone does not emit `PlacementFailure` if no placement
call was made. Calling `clearSession` cancels any held placement call, clears pending cold-start
failures, and defers the native session reset until kits load.

`registerPaymentExtension` is synchronous and returns `false` if called before the Rokt kit is
active. Register it after kits are initialized or check the return value. Earlier releases of this
kit dropped early placement and event calls immediately without waiting.

### Placement analytics

Placement requests log `selectPlacements` or `selectShoppableAds` events with type
`Other`. These events contain no custom attributes, so Rokt-visible identities,
user attributes, and caller-supplied placement attributes are not copied into
analytics events forwarded to other kits. The attributes sent directly to Rokt
are unaffected. This also applies to `RoktLayout`.

### Privacy attribute precedence

Privacy attributes (`noTargeting`, `noFunctional`, `doNotShareOrSell`, and `gpcEnabled`) are merged
with opt-out precedence across profile attributes, per-call placement attributes, and mapped GDPR
consent. A stored profile `noTargeting="true"` takes precedence over a per-call `noTargeting="false"`
so a per-call default cannot weaken an active profile-level opt-out. If a user opted out under an
older SDK version that persisted `noTargeting="true"` on the user profile and later opts back in,
remove the stored profile attribute with `user.removeUserAttribute("noTargeting")`. The kit
recalculates `$NoTargeting` on the next placement request. A per-call opt-out or mapped consent
decline can still keep it set.

## Documentation

[Rokt integration](https://docs.rokt.com/developers/integration-guides/android/overview)

## License

[Apache License 2.0](http://www.apache.org/licenses/LICENSE-2.0)
