package com.mparticle.internal

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import androidx.annotation.RestrictTo
import com.mparticle.MParticle
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
class AutoScreenTracker(context: Context, private val configManager: ConfigManager, private val appStateManager: AppStateManager) {
    private val appContext: Context = context.applicationContext ?: context
    private val preferences: SharedPreferences = appContext.getSharedPreferences(MANUAL_LATCH_PREFS_FILE, Context.MODE_PRIVATE)

    @Volatile
    private var manualScreenLoggingDetected: Boolean = false

    private var pendingActivityRunnable: Runnable? = null
    private var pendingActivityRef: WeakReference<Activity>? = null
    private var pendingActivityIsDelayedRetry: Boolean = false
    private var pendingFragmentCandidateRef: WeakReference<Any>? = null
    private var pendingFragmentRetryIndex: Int = 0
    private var pendingDecorViewRef: WeakReference<View>? = null
    private var pendingDecorGateRunnable: Runnable? = null
    private var pendingNavLogRunnable: Runnable? = null
    private var pendingNavChoreographerCallback: Choreographer.FrameCallback? = null
    private var pendingNavHopRunnable: Runnable? = null
    private val pendingNavLogs: MutableList<PendingNavLog> = ArrayList()
    private var pendingConfigUpdateRunnable: Runnable? = null
    private val autoLoggedVisits: MutableList<AutoActivityVisit> = ArrayList()
    private val bridgeOwnedClaims: MutableList<BridgeActivityClaim> = ArrayList()
    private val composeScreenClaims: MutableList<ComposeScreenClaim> = ArrayList()
    private val composeScreenExclusions: MutableList<ComposeScreenExclusion> = ArrayList()
    private val composeExclusionStates: MutableList<ComposeExclusionState> = ArrayList()
    private val excludedNavRouteMarks: MutableList<ExcludedNavRouteMark> = ArrayList()
    private val wrapperHostRoutes: MutableList<WrapperHostRoute> = ArrayList()
    private val wrapperRouteScreenViewIds: LinkedHashMap<String, WrapperRouteScreenViewId> = LinkedHashMap()
    private val destroyedActivities: MutableList<WeakReference<Activity>> = ArrayList()
    private var pendingConfigChangeWrapperRoute: PendingConfigChangeWrapperRoute? = null
    private val autoScreenEnabledListeners: MutableList<MParticle.AutoScreenEnabledListener> = ArrayList()
    private var lastNotifiedAutoScreenActive: Boolean? = null
    private var notifyingAutoScreenListeners: Boolean = false
    private var wrapperManualLatchWarningLogged: Boolean = false
    private var wrapperMissingRouteWarningLogged: Boolean = false
    private var pendingWrapperMissingRouteRunnable: Runnable? = null
    private var pendingWrapperMissingRouteHostRef: WeakReference<Activity>? = null
    private val pendingNavigationDestinations: MutableList<PendingNavigationDestination> = ArrayList()
    private var nextComposeSequence: Long = 0L
    private var pendingConfigChangeVisit: PendingConfigChangeVisit? = null
    private var lastPausedActiveVisit: SkippedInterstitialReturnVisit? = null
    private var skippedInterstitialReturnVisit: SkippedInterstitialReturnVisit? = null

    @Volatile
    private var appVersionChecked: Boolean = false

    @Volatile
    private var hasFragmentCallbacks: Boolean = false

    @Volatile
    internal var mainHandler: Handler? = null
    internal var mainThreadPoster: ((Runnable) -> Unit)? = null
    internal var mainThreadCanceller: ((Runnable) -> Unit)? = null
    internal var delayedMainThreadPoster: ((Runnable, Long) -> Unit)? = null
    internal var delayedMainThreadCanceller: ((Runnable) -> Unit)? = null
    internal var frameScheduler: ((Runnable) -> Unit)? = null
    internal var frameCanceller: ((Runnable) -> Unit)? = null
    internal var choreographerProvider: (() -> Choreographer?)? = null
    internal var clockOverrideMs: (() -> Long)? = null
    internal var appVersionProvider: (() -> String?)? = null
    internal var wrapperMissingRouteWarningDelayMs: Long = WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS

    internal sealed class FragmentScreenState {
        object None : FragmentScreenState()

        object TrackedByNavigation : FragmentScreenState()

        class Found(val screenName: String, val identity: String, val slot: String? = null) : FragmentScreenState()
    }

    internal sealed class IncomingFragmentPlacementState {
        object None : IncomingFragmentPlacementState()

        object Unread : IncomingFragmentPlacementState()

        class Reserve(val fragmentIdentity: String, val isResumed: Boolean) : IncomingFragmentPlacementState()
    }

    internal sealed class SingleControllerState {
        object None : SingleControllerState()

        object Multiple : SingleControllerState()

        class Suppressed(val controllerId: Int, val isExcludedRoute: Boolean = false) : SingleControllerState()

        class Destination(val controllerId: Int, val screenName: String, val destinationIdentity: String, val onLogged: () -> Unit) :
            SingleControllerState()
    }

    internal class ExcludedNavigationSnapshot(
        val controllerId: Int,
        val destinationOwner: Any? = null,
        val requiresExactDestinationOwner: Boolean = true,
        val destinationEntryId: String? = null,
        val destinationController: Any? = null,
        val destinationClassName: String? = null,
        val isDialogDestination: Boolean = false,
    )

    private class AutoActivityVisit(
        val activityRef: WeakReference<Activity>,
        val screenViewId: String,
        val destinationIdentity: String?,
        val screenName: String,
        val controllerId: Int = 0,
        val fragmentSlot: String? = null,
    )

    private class BridgeActivityClaim(
        val activityRef: WeakReference<Activity>,
        val screenViewId: String,
        val destinationIdentity: String? = null,
        val controllerId: Int = 0,
    )

    private class ComposeScreenClaim(
        val claimToken: Any,
        val controllerId: Int,
        val activityRef: WeakReference<Activity>?,
        val screenName: String,
        val attributesProvider: () -> Map<String, String>?,
        val claimIdentity: String,
        val ownerRef: WeakReference<Any>? = null,
        val sequence: Long = 0L,
        var logged: Boolean = false,
        var screenViewId: String? = null,
        var supersededControllerId: Int = 0,
        var supersededNavVisit: Boolean = false,
        var supersededByManualScreen: Boolean = false,
        var rejectedForExcludedNavRoute: Boolean = false,
    ) {
        fun readAttributes(): Map<String, String>? = attributesProvider()?.takeIf { it.isNotEmpty() }?.let { HashMap(it) }
    }

    private class ComposeScreenExclusion(val exclusionToken: Any, val activityRef: WeakReference<Activity>?)

    private class ComposeExclusionState(
        val activityRef: WeakReference<Activity>,
        val startSequence: Long,
        val priorPendingScreenViewId: String? = null,
        var suspendedBoundScreenViewId: String? = null,
        var suspendedBoundPlacementMinted: Boolean = false,
        var suspendedBoundFromExcludedRoute: Boolean = false,
        var suspendedPendingScreenViewId: String? = null,
        var suspendedPendingMintedAtMs: Long = 0L,
        var suspendedPendingWasBound: Boolean = false,
        var suspendedPendingSessionId: String? = null,
        var suspendedPendingOwnerControllerId: Int = 0,
        var suspendedPendingOwnerDestinationIdentity: String? = null,
        var suspendedPendingFromExcludedRoute: Boolean = false,
        var hadManualOrBridgeScreenDuringExclusion: Boolean = false,
        var outgoingReservationClearedForIncomingClaim: Boolean = false,
    )

    private class ExcludedNavRouteMark(
        val activityRef: WeakReference<Activity>,
        val controllerId: Int,
        val destinationOwnerRef: WeakReference<Any>? = null,
        val requiresExactDestinationOwner: Boolean = true,
        val destinationEntryId: String? = null,
        val destinationControllerRef: WeakReference<Any>? = null,
        val destinationClassName: String? = null,
        val isDialogDestination: Boolean = false,
        var priorPendingScreenViewId: String? = null,
        var suspendedBoundScreenViewId: String? = null,
        var suspendedBoundPlacementMinted: Boolean = false,
        var suspendedPendingScreenViewId: String? = null,
        var suspendedPendingMintedAtMs: Long = 0L,
        var suspendedPendingWasBound: Boolean = false,
        var suspendedPendingSessionId: String? = null,
        var suspendedPendingOwnerControllerId: Int = 0,
        var suspendedPendingOwnerDestinationIdentity: String? = null,
        var suspendedPendingFromExcludedRoute: Boolean = false,
        var hadManualOrBridgeScreenDuringExclusion: Boolean = false,
    )

    private class PoppedPendingNavLogs(val earlier: List<PendingNavLog>, val onLogged: (() -> Unit)?, val controllerId: Int = 0)

    private class WrapperHostRoute(
        val activityRef: WeakReference<Activity>,
        var screenName: String,
        var routeKey: String?,
        var attributes: Map<String, String>?,
        var lastEmittedRouteKey: String? = null,
        var lastEmittedScreenName: String? = null,
        var lastEmittedScreenViewId: String? = null,
        var suppressedByExcludedNavRoute: Boolean = false,
    )

    private class WrapperRouteScreenViewId(val screenViewId: String, val sessionId: String?, val ownerHostRef: WeakReference<Activity>? = null)

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    data class WrapperRouteScreenViewIdResult(val status: Status, val screenViewId: String? = null) {
        @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
        enum class Status {
            RESOLVED,
            UNKNOWN_ROUTE_KEY,
            FALLBACK_ALLOWED,
            OPTED_OUT,
        }
    }

    private class PendingConfigChangeWrapperRoute(
        val activityClassName: String,
        val taskId: Int,
        var screenName: String,
        var routeKey: String?,
        var attributes: Map<String, String>?,
        var lastEmittedRouteKey: String?,
        var lastEmittedScreenName: String?,
        var lastEmittedScreenViewId: String?,
        val capturedAtMs: Long,
        val sourceActivityRef: WeakReference<Activity>? = null,
        var routeChangedDuringConfigChange: Boolean = false,
    )

    private class WrapperRouteEmission(
        val entry: WrapperHostRoute,
        val screenName: String,
        val routeKey: String?,
        val attributes: Map<String, String>?,
        val adoptPending: Boolean,
    )

    init {
        adoptRegisteredComposeState()
    }

    private class PendingNavigationDestination(
        val activityRef: WeakReference<Activity>,
        val controllerId: Int,
        val screenName: String,
        val destinationIdentity: String,
        val onLogged: (() -> Unit)? = null,
    )

    private class PendingNavLog(
        val activityRef: WeakReference<Activity>,
        val controllerId: Int,
        val screenName: String,
        val destinationIdentity: String,
        val onLogged: (() -> Unit)? = null,
        val destinationOwnerRef: WeakReference<Any>? = null,
        val requiresExactDestinationOwner: Boolean = true,
        val destinationEntryId: String? = null,
        val destinationControllerRef: WeakReference<Any>? = null,
        val destinationClassName: String? = null,
        val isDialogDestination: Boolean = false,
        val displacedVisit: AutoActivityVisit? = null,
        val displacedBridgeClaim: BridgeActivityClaim? = null,
        val initialFrames: Int = 1,
        var remainingFrames: Int = initialFrames,
        var capturedPendingScreenViewId: String? = null,
    )

    private class CancelledNavLogs(
        val callbacks: List<() -> Unit>,
        val displacedVisit: AutoActivityVisit?,
        val displacedBridgeClaim: BridgeActivityClaim?,
        val removedAny: Boolean = false,
    )

    private class PendingConfigChangeVisit(
        val activityClassName: String,
        val taskId: Int,
        val screenViewId: String,
        val destinationIdentity: String?,
        val screenName: String,
        val controllerId: Int,
        val capturedAtMs: Long,
        val isBridgeClaim: Boolean = false,
        var resumedActivityRef: WeakReference<Activity>? = null,
        val fragmentSlot: String? = null,
    )

    private class SkippedInterstitialReturnVisit(
        val activityRef: WeakReference<Activity>,
        val activityClassName: String,
        val taskId: Int,
        val screenViewId: String,
        val destinationIdentity: String?,
        val screenName: String,
        val controllerId: Int,
        val sessionId: String?,
        val isBridgeClaim: Boolean = false,
        var destroyedForConfigChange: Boolean = false,
        val fragmentSlot: String? = null,
    )

    private val nowMs: Long
        get() = clockOverrideMs?.invoke() ?: SystemClock.elapsedRealtime()

    private fun currentActiveSessionId(): String? = appStateManager.fetchSession().mSessionID
        ?.takeIf { it.isNotBlank() && it != Constants.NO_SESSION_ID }

    internal fun onScreenViewIdsCleared() {
        var warningToSchedule: Runnable? = null
        var warningDelayMs = WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS
        synchronized(this) {
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
            for (state in composeExclusionStates) {
                state.suspendedBoundScreenViewId = null
                state.suspendedBoundPlacementMinted = false
                state.suspendedBoundFromExcludedRoute = false
                state.suspendedPendingScreenViewId = null
            }
            for (mark in excludedNavRouteMarks) {
                mark.suspendedBoundScreenViewId = null
                mark.suspendedBoundPlacementMinted = false
                mark.suspendedPendingScreenViewId = null
                mark.hadManualOrBridgeScreenDuringExclusion = false
            }
            resetWrapperRouteEmittedStateLocked()
            cancelPendingWrapperMissingRouteWarningLocked()
            wrapperMissingRouteWarningLogged = false
            appStateManager.currentActivity?.get()?.let { current ->
                scheduleWrapperMissingRouteWarningLocked(current)
            }?.let { (runnable, delayMs) ->
                warningToSchedule = runnable
                warningDelayMs = delayMs
            }
        }
        warningToSchedule?.let { runnable ->
            val stillPending = synchronized(this) { pendingWrapperMissingRouteRunnable === runnable }
            if (stillPending) {
                postDelayedToMainThread(runnable, warningDelayMs)
            }
        }
    }

    private fun isTrackingPermitted(): Boolean = configManager.isAutoLogPageViewEnabled && configManager.isEnabled && !configManager.optedOut

    private fun isComposeClaimPermitted(): Boolean = configManager.isEnabled && !configManager.optedOut

    private fun isComposeVisit(destinationIdentity: String?): Boolean =
        destinationIdentity != null && destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX)

    private fun isFragmentVisit(destinationIdentity: String?): Boolean =
        destinationIdentity != null && destinationIdentity.startsWith(FRAGMENT_IDENTITY_PREFIX)

    private fun isWrapperVisit(destinationIdentity: String?): Boolean =
        destinationIdentity != null && destinationIdentity.startsWith(WRAPPER_IDENTITY_PREFIX)

    private fun fragmentClassNameFromIdentity(destinationIdentity: String?): String? {
        if (destinationIdentity == null || !destinationIdentity.startsWith(FRAGMENT_IDENTITY_PREFIX)) {
            return null
        }
        val rest = destinationIdentity.substring(FRAGMENT_IDENTITY_PREFIX.length)
        val sep = rest.lastIndexOf(':')
        return if (sep > 0) rest.substring(0, sep) else rest.takeIf { it.isNotEmpty() }
    }

    private fun isPendingFragmentConfigChangeForActivityLocked(activity: Activity): Boolean {
        val pending = pendingConfigChangeVisit ?: return false
        return pending.resumedActivityRef?.get() === activity &&
            isFragmentVisit(pending.destinationIdentity) &&
            (nowMs - pending.capturedAtMs) in 0L..CONFIG_CHANGE_TTL_MS
    }

    private fun isContentLayoutReady(activity: Activity): Boolean = try {
        FragmentScreenBridge.isContentLayoutReady(activity)
    } catch (_: LinkageError) {
        false
    }

    private fun isFragmentMounted(activity: Activity, fragmentIdentity: String): Boolean = try {
        FragmentScreenBridge.hasMountedFragmentIdentity(activity, fragmentIdentity)
    } catch (_: LinkageError) {
        false
    }

    private fun isFragmentOnTop(activity: Activity, fragmentIdentity: String): Boolean = try {
        FragmentScreenBridge.isFragmentOnTop(activity, fragmentIdentity)
    } catch (_: LinkageError) {
        false
    }

    private fun isFragmentPendingFullScreen(activity: Activity, fragment: Any?): Boolean {
        if (fragment == null || !hasFragmentCallbacks) {
            return false
        }
        return try {
            FragmentScreenBridge.isFragmentPendingFullScreen(activity, fragment)
        } catch (_: LinkageError) {
            false
        }
    }

    private fun shouldDeferForPendingFragment(activity: Activity, pendingFragment: Any?, foundIdentity: String): Boolean {
        if (pendingFragment == null || !isFragmentPendingFullScreen(activity, pendingFragment)) {
            return false
        }
        return try {
            FragmentScreenBridge.isAncestorIdentityOf(foundIdentity, pendingFragment)
        } catch (_: LinkageError) {
            false
        }
    }

    private fun scheduleFragmentSettleRetry(activity: Activity, pendingFragment: Any?, nextRetryIndex: Int, isFragmentTransition: Boolean): Boolean {
        if (nextRetryIndex >= FRAGMENT_SETTLE_RETRY_DELAYS_MS.size) {
            return false
        }
        val delayMs = FRAGMENT_SETTLE_RETRY_DELAYS_MS[nextRetryIndex]
        val runnableToSchedule: Runnable? = synchronized(this) {
            ensureManualLatchSynced()
            if (
                !isTrackingPermitted() ||
                manualScreenLoggingDetected ||
                activity.isFinishing ||
                appStateManager.currentActivity?.get() !== activity ||
                isActivitySkipped(activity) ||
                hasWrapperHostRouteLocked(activity) ||
                hasActiveBridgeClaimLocked(activity) ||
                hasActiveComposeClaimForActivityLocked(activity) ||
                pendingActivityRunnable != null
            ) {
                return@synchronized null
            }
            val activityRef = WeakReference(activity)
            lateinit var runnable: Runnable
            runnable = Runnable { evaluatePendingActivity(activityRef, runnable, isFragmentTransition = isFragmentTransition) }
            pendingActivityRunnable = runnable
            pendingActivityRef = activityRef
            pendingActivityIsDelayedRetry = true
            pendingFragmentCandidateRef = pendingFragment?.let { WeakReference(it) }
            pendingFragmentRetryIndex = nextRetryIndex + 1
            runnable
        }
        if (runnableToSchedule != null) {
            postDelayedToMainThread(runnableToSchedule, delayMs)
            return true
        }
        return false
    }

    private fun registerFragmentCallbacksIfPermitted(activity: Activity) {
        try {
            if (FragmentScreenBridge.register(activity, this)) {
                hasFragmentCallbacks = true
            }
        } catch (_: LinkageError) {
            // Optional compileOnly dependency: ignore when androidx.fragment is absent at runtime.
        }
    }

    private fun unregisterFragmentCallbacks(activity: Activity) {
        if (!hasFragmentCallbacks) {
            return
        }
        try {
            if (FragmentScreenBridge.unregister(activity, this) == 0) {
                hasFragmentCallbacks = false
            }
        } catch (_: LinkageError) {
            hasFragmentCallbacks = false
        }
    }

    private fun unregisterAllFragmentCallbacks() {
        if (!hasFragmentCallbacks) {
            return
        }
        try {
            FragmentScreenBridge.unregisterAll(this)
        } catch (_: LinkageError) {
            // Optional compileOnly dependency: ignore when androidx.fragment is absent at runtime.
        } finally {
            hasFragmentCallbacks = false
        }
    }

    private fun queryTopFragment(activity: Activity): FragmentScreenState {
        if (!hasFragmentCallbacks) {
            return FragmentScreenState.None
        }
        return try {
            FragmentScreenBridge.findTopFullScreenResumedFragment(activity)
        } catch (_: LinkageError) {
            FragmentScreenState.None
        }
    }

    internal fun onFragmentResumed(activity: Activity?, fragment: Any) {
        if (activity == null || !configManager.isAutoLogPageViewEnabled) {
            return
        }
        val shouldHandle = try {
            FragmentScreenBridge.shouldHandleFragmentResume(fragment)
        } catch (_: LinkageError) {
            false
        }
        if (!shouldHandle) {
            return
        }
        val runnableToSchedule: Runnable? = synchronized(this) {
            ensureManualLatchSynced()
            if (
                !isTrackingPermitted() ||
                manualScreenLoggingDetected ||
                activity.isFinishing ||
                appStateManager.currentActivity?.get() !== activity ||
                isActivitySkipped(activity) ||
                hasWrapperHostRouteLocked(activity) ||
                hasActiveBridgeClaimLocked(activity) ||
                hasActiveComposeClaimForActivityLocked(activity)
            ) {
                return@synchronized null
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
            if (activeVisit != null && (activeVisit.controllerId != 0 || isComposeVisit(activeVisit.destinationIdentity))) {
                return@synchronized null
            }
            val incomingIsCandidate = isFragmentPendingFullScreen(activity, fragment)
            if (pendingActivityRunnable != null && pendingActivityRef?.get() === activity) {
                if (pendingActivityIsDelayedRetry) {
                    if (!incomingIsCandidate) {
                        return@synchronized null
                    }
                    cancelPendingActivityLocked(onlyForActivity = activity)
                } else {
                    if (incomingIsCandidate || pendingFragmentCandidateRef == null) {
                        pendingFragmentCandidateRef = WeakReference(fragment)
                    }
                    return@synchronized null
                }
            }
            val isFragmentTransition = !isPendingFragmentConfigChangeForActivityLocked(activity)
            val activityRef = WeakReference(activity)
            lateinit var runnable: Runnable
            runnable = Runnable { evaluatePendingActivity(activityRef, runnable, isFragmentTransition = isFragmentTransition) }
            pendingActivityRunnable = runnable
            pendingActivityRef = activityRef
            pendingActivityIsDelayedRetry = false
            pendingFragmentCandidateRef = if (incomingIsCandidate) WeakReference(fragment) else null
            pendingFragmentRetryIndex = 0
            runnable
        }
        if (runnableToSchedule != null) {
            postNextFrame(activity, runnableToSchedule, ONE_FRAME_DELAY_MS)
        }
    }

    internal fun onFragmentViewDestroyed(activity: Activity?, fragment: Any) {
        if (activity == null) {
            return
        }
        if (!configManager.isAutoLogPageViewEnabled) {
            appStateManager.clearPendingScreenViewIdForFragment(activity, buildFragmentIdentity(fragment))
            return
        }
        val shouldHandle = try {
            FragmentScreenBridge.shouldHandleFragmentViewDestroyed(fragment)
        } catch (_: LinkageError) {
            false
        }
        if (!shouldHandle) {
            return
        }
        appStateManager.clearPendingScreenViewIdForFragment(activity, buildFragmentIdentity(fragment))
        val runnableToSchedule: Runnable? = synchronized(this) {
            ensureManualLatchSynced()
            if (
                !isTrackingPermitted() ||
                manualScreenLoggingDetected ||
                activity.isFinishing ||
                activity.isChangingConfigurations ||
                appStateManager.currentActivity?.get() !== activity ||
                isActivitySkipped(activity) ||
                hasWrapperHostRouteLocked(activity) ||
                hasActiveBridgeClaimLocked(activity) ||
                hasActiveComposeClaimForActivityLocked(activity)
            ) {
                return@synchronized null
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
            if (activeVisit == null || activeVisit.controllerId != 0 || !isFragmentVisit(activeVisit.destinationIdentity)) {
                return@synchronized null
            }
            if (pendingActivityRunnable != null && pendingActivityRef?.get() === activity) {
                return@synchronized null
            }
            val activityRef = WeakReference(activity)
            lateinit var runnable: Runnable
            runnable = Runnable { evaluatePendingActivity(activityRef, runnable, isFragmentTransition = true) }
            pendingActivityRunnable = runnable
            pendingActivityRef = activityRef
            pendingActivityIsDelayedRetry = false
            pendingFragmentCandidateRef = null
            pendingFragmentRetryIndex = 0
            runnable
        }
        if (runnableToSchedule != null) {
            postNextFrame(activity, runnableToSchedule, ONE_FRAME_DELAY_MS)
        }
    }

    private fun getOrCreateHandler(): Handler {
        mainHandler?.let { return it }
        val created = Handler(Looper.getMainLooper())
        mainHandler = created
        return created
    }

    @Suppress("DEPRECATION")
    private fun resolveAppVersion(): String? {
        appVersionProvider?.let { return it() }
        return try {
            val pm = appContext.packageManager ?: return null
            val pkgName = appContext.packageName ?: return null
            val info = pm.getPackageInfo(pkgName, 0)
            val versionName = info.versionName ?: ""
            val versionCode = info.versionCode
            if (versionName.isNotEmpty()) "$versionName($versionCode)" else versionCode.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureManualLatchSynced() {
        if (appVersionChecked) {
            return
        }
        val currentVersion = resolveAppVersion()
        if (currentVersion != null) {
            appVersionChecked = true
        }
        val storedVersion = preferences.getString(KEY_MANUAL_LATCH_APP_VERSION, null)
        val storedManual = preferences.getBoolean(KEY_HAS_MANUAL_SCREEN_VIEWS, false)
        if (currentVersion != null && storedVersion != null && storedVersion != currentVersion) {
            manualScreenLoggingDetected = false
            wrapperManualLatchWarningLogged = false
            preferences
                .edit()
                .remove(KEY_HAS_MANUAL_SCREEN_VIEWS)
                .putString(KEY_MANUAL_LATCH_APP_VERSION, currentVersion)
                .apply()
        } else {
            manualScreenLoggingDetected = storedManual
            if (storedManual && storedVersion == null && currentVersion != null) {
                preferences.edit().putString(KEY_MANUAL_LATCH_APP_VERSION, currentVersion).apply()
            }
        }
    }

    internal fun isManualScreenLoggingDetected(): Boolean = synchronized(this) {
        ensureManualLatchSynced()
        manualScreenLoggingDetected
    }

    private fun putAutoLoggedVisitLocked(visit: AutoActivityVisit) {
        val target = visit.activityRef.get() ?: return
        removeBridgeClaimLocked(target)
        val iterator = autoLoggedVisits.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().activityRef.get()
            if (existing == null || existing === target) {
                iterator.remove()
            }
        }
        autoLoggedVisits.add(visit)
    }

    private fun putBridgeClaimLocked(activity: Activity, screenViewId: String, destinationIdentity: String? = null, controllerId: Int = 0) {
        removeBridgeClaimLocked(activity)
        bridgeOwnedClaims.add(BridgeActivityClaim(WeakReference(activity), screenViewId, destinationIdentity, controllerId))
    }

    private fun removeBridgeClaimLocked(activity: Activity) {
        val iterator = bridgeOwnedClaims.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().activityRef.get()
            if (existing == null || existing === activity) {
                iterator.remove()
            }
        }
    }

    private fun adoptRegisteredComposeState() {
        val (claimsSnapshot, exclusionsSnapshot) = snapshotRegisteredComposeState()
        if (claimsSnapshot.isEmpty() && exclusionsSnapshot.isEmpty()) {
            return
        }
        synchronized(this) {
            for (entry in exclusionsSnapshot) {
                if (composeScreenExclusions.none { it.exclusionToken === entry.exclusionToken }) {
                    composeScreenExclusions.add(
                        ComposeScreenExclusion(
                            exclusionToken = entry.exclusionToken,
                            activityRef = entry.activityRef,
                        ),
                    )
                    val act = entry.activityRef?.get()
                    if (act != null && getComposeExclusionStateLocked(act) == null) {
                        val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
                        val suspendedPending = if (!act.isChangingConfigurations && !autoTrackingActive) {
                            appStateManager.suspendPendingScreenViewIdForActivity(act)
                        } else {
                            null
                        }
                        val priorPendingId = if (suspendedPending == null) {
                            appStateManager.peekPendingScreenViewIdForActivity(act)
                        } else {
                            null
                        }
                        val suspendedBound = if (
                            !act.isChangingConfigurations &&
                            !autoTrackingActive &&
                            suspendedPending == null &&
                            priorPendingId == null &&
                            getActiveAutoLoggedVisitLocked(act) == null
                        ) {
                            appStateManager.suspendBoundScreenViewIdForActivity(act)
                        } else {
                            null
                        }
                        val validSuspendedPending = suspendedPending?.takeIf { !it.fromExcludedRoute }
                        composeExclusionStates.add(
                            ComposeExclusionState(
                                activityRef = WeakReference(act),
                                startSequence = ++nextComposeSequence,
                                priorPendingScreenViewId = priorPendingId,
                                suspendedBoundScreenViewId = suspendedBound?.id,
                                suspendedBoundPlacementMinted = suspendedBound?.placementMinted ?: false,
                                suspendedBoundFromExcludedRoute = suspendedBound?.fromExcludedRoute ?: false,
                                suspendedPendingScreenViewId = validSuspendedPending?.id,
                                suspendedPendingMintedAtMs = validSuspendedPending?.mintedAtElapsedRealtimeMs ?: 0L,
                                suspendedPendingWasBound = validSuspendedPending?.wasBound ?: false,
                                suspendedPendingSessionId = if (validSuspendedPending != null) currentActiveSessionId() else null,
                                suspendedPendingOwnerControllerId = validSuspendedPending?.ownerControllerId ?: 0,
                                suspendedPendingOwnerDestinationIdentity = validSuspendedPending?.ownerDestinationIdentity,
                                suspendedPendingFromExcludedRoute = false,
                            ),
                        )
                    }
                }
            }
            for (entry in claimsSnapshot) {
                if (composeScreenClaims.none { it.claimToken === entry.claimToken }) {
                    composeScreenClaims.add(
                        ComposeScreenClaim(
                            claimToken = entry.claimToken,
                            controllerId = entry.controllerId,
                            activityRef = entry.activityRef,
                            screenName = entry.screenName,
                            attributesProvider = entry.attributesProvider,
                            claimIdentity = entry.claimIdentity,
                            ownerRef = entry.ownerRef,
                            sequence = ++nextComposeSequence,
                        ),
                    )
                }
            }
        }
    }

    private fun pruneComposeClaimsLocked() {
        val iterator = composeScreenClaims.iterator()
        while (iterator.hasNext()) {
            val claim = iterator.next()
            if (claim.activityRef != null && claim.activityRef.get() == null) {
                iterator.remove()
            }
        }
    }

    private fun pruneComposeExclusionsLocked() {
        val iterator = composeScreenExclusions.iterator()
        while (iterator.hasNext()) {
            val exclusion = iterator.next()
            if (exclusion.activityRef != null && exclusion.activityRef.get() == null) {
                iterator.remove()
            }
        }
    }

    private fun hasActiveComposeExclusionForActivityLocked(activity: Activity): Boolean {
        pruneComposeExclusionsLocked()
        return composeScreenExclusions.any { it.activityRef?.get() === activity }
    }

    private fun removeComposeExclusionsForActivityLocked(activity: Activity) {
        val iterator = composeScreenExclusions.iterator()
        while (iterator.hasNext()) {
            val ref = iterator.next().activityRef
            if (ref != null && (ref.get() == null || ref.get() === activity)) {
                iterator.remove()
            }
        }
        removeComposeExclusionStateLocked(activity)
    }

    private fun getComposeExclusionStateLocked(activity: Activity): ComposeExclusionState? {
        var found: ComposeExclusionState? = null
        val iterator = composeExclusionStates.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                found = entry
            }
        }
        return found
    }

    private fun removeComposeExclusionStateLocked(activity: Activity): ComposeExclusionState? {
        var removed: ComposeExclusionState? = null
        val iterator = composeExclusionStates.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                removed = entry
                iterator.remove()
            }
        }
        return removed
    }

    private fun hasUnloggedComposeClaimSinceExclusionLocked(activity: Activity, startSequence: Long): Boolean {
        pruneComposeClaimsLocked()
        return composeScreenClaims.any { it.activityRef?.get() === activity && !it.logged && it.sequence > startSequence }
    }

    private fun findExcludedNavRouteMarkLocked(activity: Activity, controllerId: Int): ExcludedNavRouteMark? {
        var found: ExcludedNavRouteMark? = null
        val iterator = excludedNavRouteMarks.iterator()
        while (iterator.hasNext()) {
            val mark = iterator.next()
            val existing = mark.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity && mark.controllerId == controllerId) {
                found = mark
            }
        }
        return found
    }

    private fun hasActiveExcludedNavRouteForActivityLocked(activity: Activity): Boolean {
        var found = false
        val iterator = excludedNavRouteMarks.iterator()
        while (iterator.hasNext()) {
            val mark = iterator.next()
            val existing = mark.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                found = true
            }
        }
        return found
    }

    private fun markActivityOnExcludedNavRouteLocked(
        activity: Activity,
        controllerId: Int,
        destinationOwner: Any? = null,
        requiresExactDestinationOwner: Boolean = true,
        destinationEntryId: String? = null,
        destinationController: Any? = null,
        destinationClassName: String? = null,
        isDialogDestination: Boolean = false,
        priorPendingScreenViewId: String? = null,
        suspendedBoundScreenViewId: String? = null,
        suspendedBoundPlacementMinted: Boolean = false,
        suspendedPendingScreenViewId: String? = null,
        suspendedPendingMintedAtMs: Long = 0L,
        suspendedPendingWasBound: Boolean = false,
        suspendedPendingSessionId: String? = null,
        hadManualOrBridgeScreenDuringExclusion: Boolean = false,
    ) {
        var existingMark: ExcludedNavRouteMark? = null
        val iterator = excludedNavRouteMarks.iterator()
        while (iterator.hasNext()) {
            val mark = iterator.next()
            val existing = mark.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity && mark.controllerId == controllerId) {
                existingMark = mark
                iterator.remove()
            }
        }
        val hadManualOrBridge = existingMark?.hadManualOrBridgeScreenDuringExclusion ?: hadManualOrBridgeScreenDuringExclusion
        excludedNavRouteMarks.add(
            ExcludedNavRouteMark(
                activityRef = WeakReference(activity),
                controllerId = controllerId,
                destinationOwnerRef = destinationOwner?.let { WeakReference(it) },
                requiresExactDestinationOwner = requiresExactDestinationOwner,
                destinationEntryId = destinationEntryId,
                destinationControllerRef = destinationController?.let { WeakReference(it) },
                destinationClassName = destinationClassName,
                isDialogDestination = isDialogDestination,
                priorPendingScreenViewId = existingMark?.priorPendingScreenViewId ?: priorPendingScreenViewId,
                suspendedBoundScreenViewId = existingMark?.suspendedBoundScreenViewId ?: suspendedBoundScreenViewId,
                suspendedBoundPlacementMinted = if (existingMark?.suspendedBoundScreenViewId != null) {
                    existingMark.suspendedBoundPlacementMinted
                } else {
                    suspendedBoundPlacementMinted
                },
                suspendedPendingScreenViewId = existingMark?.suspendedPendingScreenViewId ?: suspendedPendingScreenViewId,
                suspendedPendingMintedAtMs = if (existingMark != null) existingMark.suspendedPendingMintedAtMs else suspendedPendingMintedAtMs,
                suspendedPendingWasBound = if (existingMark != null) existingMark.suspendedPendingWasBound else suspendedPendingWasBound,
                suspendedPendingSessionId = existingMark?.suspendedPendingSessionId ?: suspendedPendingSessionId,
                suspendedPendingOwnerControllerId = existingMark?.suspendedPendingOwnerControllerId ?: 0,
                suspendedPendingOwnerDestinationIdentity = existingMark?.suspendedPendingOwnerDestinationIdentity,
                suspendedPendingFromExcludedRoute = existingMark?.suspendedPendingFromExcludedRoute ?: false,
                hadManualOrBridgeScreenDuringExclusion = hadManualOrBridge,
            ),
        )
    }

    private fun removeActivityExcludedNavRouteMarksLocked(activity: Activity, controllerId: Int = 0): List<ExcludedNavRouteMark> {
        val removed = ArrayList<ExcludedNavRouteMark>()
        val iterator = excludedNavRouteMarks.iterator()
        while (iterator.hasNext()) {
            val mark = iterator.next()
            val existing = mark.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity && (controllerId == 0 || mark.controllerId == controllerId)) {
                removed.add(mark)
                iterator.remove()
            }
        }
        return removed
    }

    private fun clearActivityExcludedNavRouteLocked(activity: Activity, controllerId: Int = 0): Boolean =
        removeActivityExcludedNavRouteMarksLocked(activity, controllerId).isNotEmpty()

    private fun clearExcludedRoutePlacementBindingLocked(activity: Activity, priorPendingId: String?, onlyFromExcludedRoute: Boolean = false) {
        val currentPendingId = appStateManager.peekPendingScreenViewIdForActivity(activity)
        val pendingMatchesFilter = !onlyFromExcludedRoute ||
            appStateManager.peekPendingScreenViewIdOwnerForActivity(activity)?.fromExcludedRoute == true
        if (currentPendingId != null && currentPendingId != priorPendingId && pendingMatchesFilter) {
            val excludedPendingId = appStateManager.takePendingScreenViewIdForActivity(activity)
            if (excludedPendingId != null && appStateManager.getBoundScreenViewIdForActivity(activity) == excludedPendingId) {
                appStateManager.clearBoundScreenViewIdForActivity(activity)
            }
        }
        val residualBoundId = appStateManager.getBoundScreenViewIdForActivity(activity)
        if (
            residualBoundId != null &&
            residualBoundId != priorPendingId &&
            appStateManager.isPlacementMintedBoundScreenViewIdForActivity(
                activity = activity,
                screenViewId = residualBoundId,
                requireFromExcludedRoute = onlyFromExcludedRoute,
            )
        ) {
            appStateManager.clearBoundScreenViewIdForActivity(activity)
        }
    }

    private fun clearExcludedNavRouteAndRestoreSuspendedLocked(activity: Activity, controllerId: Int = 0): Boolean {
        val removedMarks = removeActivityExcludedNavRouteMarksLocked(activity, controllerId)
        if (removedMarks.isEmpty()) {
            return false
        }
        val priorPendingId = removedMarks.firstNotNullOfOrNull { it.priorPendingScreenViewId }
        val hadManualOrBridge = removedMarks.any { it.hadManualOrBridgeScreenDuringExclusion }
        val stillHasExcluded = hasActiveExcludedNavRouteForActivityLocked(activity)
        val hasComposeExclusion = hasActiveComposeExclusionForActivityLocked(activity)
        val suspendedBoundMark = removedMarks.firstOrNull { it.suspendedBoundScreenViewId != null }
            ?.takeIf { !activity.isChangingConfigurations && !hadManualOrBridge }
        val suspendedBoundId = suspendedBoundMark?.suspendedBoundScreenViewId
        val boundTargetMark = if (suspendedBoundId != null && stillHasExcluded) {
            excludedNavRouteMarks.firstOrNull {
                it.activityRef.get() === activity && it.suspendedBoundScreenViewId == null && !it.hadManualOrBridgeScreenDuringExclusion
            }
        } else {
            null
        }
        val boundTargetCompose = if (suspendedBoundId != null && boundTargetMark == null && hasComposeExclusion) {
            getComposeExclusionStateLocked(activity)?.takeIf {
                (it.suspendedBoundScreenViewId == null || it.suspendedBoundFromExcludedRoute) &&
                    !it.hadManualOrBridgeScreenDuringExclusion
            }
        } else {
            null
        }
        val suspendedPendingMark = removedMarks.firstOrNull {
            it.suspendedPendingScreenViewId != null && !it.suspendedPendingFromExcludedRoute
        }?.takeIf { !activity.isChangingConfigurations && !hadManualOrBridge }
        val suspendedPendingId = suspendedPendingMark?.suspendedPendingScreenViewId
        val pendingTargetMark = if (suspendedPendingId != null && stillHasExcluded) {
            excludedNavRouteMarks.firstOrNull {
                it.activityRef.get() === activity && it.suspendedPendingScreenViewId == null && !it.hadManualOrBridgeScreenDuringExclusion
            }
        } else {
            null
        }
        val pendingTargetCompose = if (suspendedPendingId != null && pendingTargetMark == null && hasComposeExclusion) {
            getComposeExclusionStateLocked(activity)?.takeIf {
                it.suspendedPendingScreenViewId == null && !it.hadManualOrBridgeScreenDuringExclusion
            }
        } else {
            null
        }
        val hasBlockingNavExclusion = excludedNavRouteMarks.any {
            it.activityRef.get() === activity && !it.hadManualOrBridgeScreenDuringExclusion
        }
        val hasBlockingComposeExclusion = hasComposeExclusion &&
            (getComposeExclusionStateLocked(activity)?.let { !it.hadManualOrBridgeScreenDuringExclusion } ?: false)
        val restoreBoundDirectly = suspendedBoundId != null &&
            boundTargetMark == null &&
            boundTargetCompose == null &&
            !hasBlockingNavExclusion &&
            !hasBlockingComposeExclusion
        val restorePendingDirectly = suspendedPendingId != null &&
            pendingTargetMark == null &&
            pendingTargetCompose == null &&
            !hasBlockingNavExclusion &&
            !hasBlockingComposeExclusion
        if (!hadManualOrBridge && ((!stillHasExcluded && !hasComposeExclusion) || restoreBoundDirectly || restorePendingDirectly)) {
            clearExcludedRoutePlacementBindingLocked(
                activity = activity,
                priorPendingId = priorPendingId,
                onlyFromExcludedRoute = true,
            )
        }
        if (suspendedBoundId != null && suspendedBoundMark != null) {
            if (boundTargetMark != null) {
                boundTargetMark.suspendedBoundScreenViewId = suspendedBoundId
                boundTargetMark.suspendedBoundPlacementMinted = suspendedBoundMark.suspendedBoundPlacementMinted
            } else if (boundTargetCompose != null) {
                boundTargetCompose.suspendedBoundScreenViewId = suspendedBoundId
                boundTargetCompose.suspendedBoundPlacementMinted = suspendedBoundMark.suspendedBoundPlacementMinted
                boundTargetCompose.suspendedBoundFromExcludedRoute = false
            } else if (restoreBoundDirectly) {
                appStateManager.restoreBoundScreenViewIdForActivity(
                    activity = activity,
                    screenViewId = suspendedBoundId,
                    placementMinted = suspendedBoundMark.suspendedBoundPlacementMinted,
                )
            }
        }
        if (suspendedPendingMark != null && suspendedPendingId != null) {
            if (pendingTargetMark != null) {
                pendingTargetMark.suspendedPendingScreenViewId = suspendedPendingId
                pendingTargetMark.suspendedPendingMintedAtMs = suspendedPendingMark.suspendedPendingMintedAtMs
                pendingTargetMark.suspendedPendingWasBound = suspendedPendingMark.suspendedPendingWasBound
                pendingTargetMark.suspendedPendingSessionId = suspendedPendingMark.suspendedPendingSessionId
                pendingTargetMark.suspendedPendingOwnerControllerId = suspendedPendingMark.suspendedPendingOwnerControllerId
                pendingTargetMark.suspendedPendingOwnerDestinationIdentity = suspendedPendingMark.suspendedPendingOwnerDestinationIdentity
                pendingTargetMark.suspendedPendingFromExcludedRoute = suspendedPendingMark.suspendedPendingFromExcludedRoute
            } else if (pendingTargetCompose != null) {
                pendingTargetCompose.suspendedPendingScreenViewId = suspendedPendingId
                pendingTargetCompose.suspendedPendingMintedAtMs = suspendedPendingMark.suspendedPendingMintedAtMs
                pendingTargetCompose.suspendedPendingWasBound = suspendedPendingMark.suspendedPendingWasBound
                pendingTargetCompose.suspendedPendingSessionId = suspendedPendingMark.suspendedPendingSessionId
                pendingTargetCompose.suspendedPendingOwnerControllerId = suspendedPendingMark.suspendedPendingOwnerControllerId
                pendingTargetCompose.suspendedPendingOwnerDestinationIdentity = suspendedPendingMark.suspendedPendingOwnerDestinationIdentity
                pendingTargetCompose.suspendedPendingFromExcludedRoute = suspendedPendingMark.suspendedPendingFromExcludedRoute
            } else if (
                restorePendingDirectly &&
                !configManager.optedOut &&
                configManager.isEnabled &&
                suspendedPendingMark.suspendedPendingSessionId == currentActiveSessionId()
            ) {
                appStateManager.restorePendingScreenViewIdForActivity(
                    activity = activity,
                    screenViewId = suspendedPendingId,
                    mintedAtElapsedRealtimeMs = suspendedPendingMark.suspendedPendingMintedAtMs,
                    restoreBinding = suspendedPendingMark.suspendedPendingWasBound,
                    ownerControllerId = suspendedPendingMark.suspendedPendingOwnerControllerId,
                    fromExcludedRoute = suspendedPendingMark.suspendedPendingFromExcludedRoute,
                    ownerDestinationIdentity = suspendedPendingMark.suspendedPendingOwnerDestinationIdentity,
                )
            }
        }
        return true
    }

    private fun shouldReevaluateMountedComposeClaimLocked(activity: Activity): Boolean = !activity.isChangingConfigurations &&
        !activity.isFinishing &&
        isComposeClaimPermitted() &&
        hasActiveComposeClaimForActivityLocked(activity) &&
        !isActivitySkipped(activity) &&
        appStateManager.currentActivity?.get() === activity &&
        !hasActiveBridgeClaimLocked(activity) &&
        getActiveAutoLoggedVisitLocked(activity) == null

    private fun scheduleMountedComposeClaimReevaluation(activity: Activity) {
        val targetRef = WeakReference(activity)
        postToMainThread {
            val liveTarget = targetRef.get() ?: return@postToMainThread
            val shouldReevaluate = synchronized(this) {
                shouldReevaluateMountedComposeClaimLocked(liveTarget)
            }
            if (shouldReevaluate) {
                onActivityResumed(liveTarget)
            }
        }
    }

    private fun establishExcludedNavRouteLocked(
        resolved: Activity,
        controllerId: Int,
        destinationOwner: Any?,
        requiresExactDestinationOwner: Boolean,
        destinationEntryId: String?,
        destinationController: Any?,
        destinationClassName: String?,
        isDialogDestination: Boolean,
        allowLooseFragmentOwner: Boolean,
    ) {
        val existingMark = findExcludedNavRouteMarkLocked(resolved, controllerId)
        val isSameExcludedEntry = existingMark != null &&
            destinationEntryId != null &&
            existingMark.destinationEntryId == destinationEntryId
        val pendingOwner = appStateManager.peekPendingScreenViewIdOwnerForActivity(resolved)
        val canDetachPending = !isSameExcludedEntry &&
            (
                pendingOwner == null ||
                    pendingOwner.controllerId == 0 ||
                    pendingOwner.controllerId == controllerId ||
                    pendingOwner.fromExcludedRoute
                )
        if (canDetachPending && (existingMark == null || !existingMark.hadManualOrBridgeScreenDuringExclusion)) {
            clearExcludedRoutePlacementBindingLocked(resolved, existingMark?.priorPendingScreenViewId)
        }
        if (
            isComposeVisit(pendingConfigChangeVisit?.destinationIdentity) &&
            pendingConfigChangeVisit?.resumedActivityRef?.get() === resolved
        ) {
            pendingConfigChangeVisit = null
        }
        if (
            isComposeVisit(lastPausedActiveVisit?.destinationIdentity) &&
            (lastPausedActiveVisit?.activityRef?.get() === resolved || appStateManager.currentActivity?.get() === resolved)
        ) {
            lastPausedActiveVisit = null
        }
        if (
            isComposeVisit(skippedInterstitialReturnVisit?.destinationIdentity) &&
            (skippedInterstitialReturnVisit?.activityRef?.get() === resolved || appStateManager.currentActivity?.get() === resolved)
        ) {
            skippedInterstitialReturnVisit = null
        }
        markActivityOnExcludedNavRouteLocked(
            resolved,
            controllerId,
            destinationOwner,
            requiresExactDestinationOwner,
            destinationEntryId,
            destinationController,
            destinationClassName,
            isDialogDestination,
        )
        markClaimsOwnedByExcludedNavRouteLocked(resolved)
        val newMark = findExcludedNavRouteMarkLocked(resolved, controllerId)
        val activeVisit = getActiveAutoLoggedVisitLocked(resolved)
        if (activeVisit != null) {
            val clearActive = allowLooseFragmentOwner ||
                activeVisit.controllerId == controllerId ||
                isVisitOwnedByExcludedRouteLocked(resolved, activeVisit, allowLooseFragmentOwner)
            if (clearActive) {
                clearAutoBoundVisitLocked(resolved, activeVisit.controllerId)
            }
        }
        if (canDetachPending) {
            val pendingId = appStateManager.takePendingScreenViewIdForActivity(resolved)
            if (pendingId != null && appStateManager.getBoundScreenViewIdForActivity(resolved) == pendingId) {
                appStateManager.clearBoundScreenViewIdForActivity(resolved)
            }
        }
        val shouldSuspendManual = !isSameExcludedEntry &&
            !resolved.isChangingConfigurations &&
            getActiveAutoLoggedVisitLocked(resolved) == null &&
            (
                existingMark == null ||
                    existingMark.hadManualOrBridgeScreenDuringExclusion ||
                    existingMark.suspendedBoundScreenViewId == null
                )
        if (shouldSuspendManual && newMark != null) {
            val currentBound = appStateManager.getBoundScreenViewIdForActivity(resolved)
            if (
                currentBound != null &&
                !appStateManager.isPlacementMintedBoundScreenViewIdForActivity(resolved, currentBound)
            ) {
                val suspended = appStateManager.suspendBoundScreenViewIdForActivity(resolved)
                if (suspended != null) {
                    newMark.suspendedBoundScreenViewId = suspended.id
                    newMark.suspendedBoundPlacementMinted = suspended.placementMinted
                    newMark.hadManualOrBridgeScreenDuringExclusion = false
                }
            }
        }
    }

    private fun refreshExcludedNavRouteMarksFromBridge(activity: Activity, reevaluateOnRemoval: Boolean = false) {
        val (trackedIds, excludedSnapshots) = queryExcludedDestinations(activity)
        if (trackedIds.isEmpty() && excludedSnapshots.isEmpty()) {
            return
        }
        val liveControllerState = querySingleNavigationController(activity)
        val allowLooseFragmentOwner = allowsLooseFragmentOwner(activity, liveControllerState)
        val excludedByController = HashMap<Int, ExcludedNavigationSnapshot>(excludedSnapshots.size)
        for (snapshot in excludedSnapshots) {
            excludedByController[snapshot.controllerId] = snapshot
        }
        var reevaluateTarget: Activity? = null
        synchronized(this) {
            ensureManualLatchSynced()
            val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
            var removedAny = false
            for (controllerId in trackedIds) {
                if (!excludedByController.containsKey(controllerId)) {
                    if (clearExcludedNavRouteAndRestoreSuspendedLocked(activity, controllerId)) {
                        removedAny = true
                    }
                }
            }
            for (snapshot in excludedSnapshots) {
                val existing = findExcludedNavRouteMarkLocked(activity, snapshot.controllerId)
                val ownerChanged = existing != null &&
                    (
                        existing.destinationEntryId != snapshot.destinationEntryId ||
                            existing.destinationOwnerRef?.get() !== snapshot.destinationOwner
                        )
                if (existing == null || ownerChanged) {
                    if (!autoTrackingActive) {
                        establishExcludedNavRouteLocked(
                            resolved = activity,
                            controllerId = snapshot.controllerId,
                            destinationOwner = snapshot.destinationOwner,
                            requiresExactDestinationOwner = snapshot.requiresExactDestinationOwner,
                            destinationEntryId = snapshot.destinationEntryId,
                            destinationController = snapshot.destinationController,
                            destinationClassName = snapshot.destinationClassName,
                            isDialogDestination = snapshot.isDialogDestination,
                            allowLooseFragmentOwner = allowLooseFragmentOwner,
                        )
                    } else {
                        markActivityOnExcludedNavRouteLocked(
                            activity = activity,
                            controllerId = snapshot.controllerId,
                            destinationOwner = snapshot.destinationOwner,
                            requiresExactDestinationOwner = snapshot.requiresExactDestinationOwner,
                            destinationEntryId = snapshot.destinationEntryId,
                            destinationController = snapshot.destinationController,
                            destinationClassName = snapshot.destinationClassName,
                            isDialogDestination = snapshot.isDialogDestination,
                        )
                        markClaimsOwnedByExcludedNavRouteLocked(activity)
                        val activeVisit = getActiveAutoLoggedVisitLocked(activity)
                        if (activeVisit != null) {
                            val clearActive = allowLooseFragmentOwner ||
                                activeVisit.controllerId == snapshot.controllerId ||
                                isVisitOwnedByExcludedRouteLocked(activity, activeVisit, allowLooseFragmentOwner)
                            if (clearActive) {
                                clearAutoBoundVisitLocked(activity, activeVisit.controllerId)
                            }
                        }
                    }
                }
            }
            if (reevaluateOnRemoval && !autoTrackingActive && removedAny && shouldReevaluateMountedComposeClaimLocked(activity)) {
                reevaluateTarget = activity
            }
        }
        reevaluateTarget?.let { scheduleMountedComposeClaimReevaluation(it) }
    }

    internal fun resolveIncomingPlainFragmentForPlacement(activity: Activity): IncomingFragmentPlacementState {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            return IncomingFragmentPlacementState.Unread
        }
        val activeVisitIdentity: String?
        val activePendingFragmentIdentity: String?
        val allowAlreadyResumed: Boolean
        synchronized(this) {
            ensureManualLatchSynced()
            if (
                !hasFragmentCallbacks ||
                !isTrackingPermitted() ||
                manualScreenLoggingDetected ||
                activity.isFinishing ||
                appStateManager.currentActivity?.get() !== activity ||
                isActivitySkipped(activity) ||
                hasWrapperHostRouteLocked(activity) ||
                hasActiveBridgeClaimLocked(activity) ||
                hasActiveComposeClaimForActivityLocked(activity) ||
                hasActiveExcludedNavRouteForActivityLocked(activity) ||
                hasMultipleNavigationControllers(activity)
            ) {
                return IncomingFragmentPlacementState.Unread
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
            if (activeVisit != null && (activeVisit.controllerId != 0 || isComposeVisit(activeVisit.destinationIdentity))) {
                return IncomingFragmentPlacementState.Unread
            }
            activeVisitIdentity = activeVisit?.destinationIdentity
            activePendingFragmentIdentity = appStateManager.peekActiveFragmentReservationIdentity(activity)
            allowAlreadyResumed = pendingActivityRunnable != null && pendingActivityRef?.get() === activity
        }
        return try {
            FragmentScreenBridge.findIncomingPlainFragment(
                activity = activity,
                activeVisitIdentity = activeVisitIdentity,
                activePendingFragmentIdentity = activePendingFragmentIdentity,
                allowAlreadyResumed = allowAlreadyResumed,
            )
        } catch (_: LinkageError) {
            IncomingFragmentPlacementState.Unread
        }
    }

    internal fun resolvePlacementReservationOwner(activity: Activity): AppStateManager.PendingReservationOwner {
        val settledState = querySingleNavigationController(activity)
        val activeControllerId = synchronized(this) { getActiveAutoLoggedVisitLocked(activity)?.controllerId }
        val returningState = if (settledState is SingleControllerState.Destination && activeControllerId == settledState.controllerId) {
            queryReturningPreviousNavigationController(activity, settledState.controllerId) { controller ->
                findPrimaryNavigationFragmentTag(activity, controller)
            }
        } else {
            null
        }
        val placementState = when {
            returningState != null -> returningState
            settledState === SingleControllerState.None -> queryPlacementNavigationController(activity)
            else -> settledState
        }
        return synchronized(this) {
            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
            // A CREATED entry is on its way back only while a page of the same controller is showing. Otherwise its
            // host is in the background, for example a detached tab, and the page on screen owns the reservation.
            val placementControllerId = when (placementState) {
                is SingleControllerState.Destination -> placementState.controllerId
                is SingleControllerState.Suppressed -> placementState.controllerId
                else -> 0
            }
            val controllerState = if (
                (settledState === SingleControllerState.None || returningState != null) &&
                activeVisit != null &&
                activeVisit.controllerId != placementControllerId
            ) {
                if (returningState != null) settledState else SingleControllerState.None
            } else {
                placementState
            }
            if (controllerState is SingleControllerState.Suppressed && controllerState.isExcludedRoute) {
                return@synchronized AppStateManager.PendingReservationOwner(
                    controllerId = controllerState.controllerId,
                    fromExcludedRoute = true,
                )
            }
            val latestPending = pendingNavLogs.lastOrNull { it.activityRef.get() === activity }
            if (latestPending != null) {
                val fromExcluded = findExcludedNavRouteMarkLocked(activity, latestPending.controllerId) != null ||
                    AutoScreenSkipList.isRouteExcluded(latestPending.screenName) ||
                    (controllerState is SingleControllerState.Multiple && hasActiveExcludedNavRouteForActivityLocked(activity))
                val replacesBound = !fromExcluded &&
                    activeVisit != null &&
                    activeVisit.controllerId == latestPending.controllerId &&
                    activeVisit.destinationIdentity != latestPending.destinationIdentity
                return@synchronized AppStateManager.PendingReservationOwner(
                    controllerId = latestPending.controllerId,
                    fromExcludedRoute = fromExcluded,
                    destinationIdentity = latestPending.destinationIdentity,
                    replacesBoundVisit = replacesBound,
                )
            }
            when (controllerState) {
                is SingleControllerState.Suppressed -> AppStateManager.PendingReservationOwner(
                    controllerId = controllerState.controllerId,
                    fromExcludedRoute = controllerState.isExcludedRoute,
                )
                is SingleControllerState.Destination -> {
                    val fromExcluded = findExcludedNavRouteMarkLocked(activity, controllerState.controllerId) != null ||
                        AutoScreenSkipList.isRouteExcluded(controllerState.screenName)
                    val replacesBound = !fromExcluded &&
                        activeVisit != null &&
                        activeVisit.controllerId == controllerState.controllerId &&
                        activeVisit.destinationIdentity != controllerState.destinationIdentity
                    AppStateManager.PendingReservationOwner(
                        controllerId = controllerState.controllerId,
                        fromExcludedRoute = fromExcluded,
                        destinationIdentity = controllerState.destinationIdentity,
                        replacesBoundVisit = replacesBound,
                    )
                }
                SingleControllerState.Multiple, SingleControllerState.None -> AppStateManager.PendingReservationOwner(
                    controllerId = 0,
                    fromExcludedRoute = hasActiveExcludedNavRouteForActivityLocked(activity),
                )
            }
        }
    }

    private fun resolveNavControllerIdForClaim(activity: Activity, owner: Any?): Int {
        val matched = findNavigationControllerIdForOwner(activity, owner)
        if (matched != 0) {
            return matched
        }
        val state = querySingleNavigationController(activity)
        return if (state is SingleControllerState.Destination) state.controllerId else 0
    }

    private fun canAdoptPendingReservationLocked(
        activity: Activity,
        claimNavControllerId: Int,
        claimFragmentIdentity: String? = null,
        requireExactController: Boolean = false,
        claimDestinationIdentity: String? = null,
    ): Boolean {
        val owner = appStateManager.peekPendingScreenViewIdOwnerForActivity(activity) ?: return false
        if (owner.fromExcludedRoute) {
            return false
        }
        if (owner.fragmentIdentity != null && owner.fragmentIdentity != claimFragmentIdentity) {
            return false
        }
        if (requireExactController) {
            if (claimNavControllerId == 0 || owner.controllerId != claimNavControllerId) {
                return false
            }
            if (claimDestinationIdentity.isNullOrBlank() || owner.destinationIdentity != claimDestinationIdentity) {
                return false
            }
        } else if (
            owner.destinationIdentity != null &&
            claimDestinationIdentity != null &&
            owner.destinationIdentity != claimDestinationIdentity
        ) {
            return false
        }
        if (owner.controllerId != 0) {
            if (claimNavControllerId == 0) {
                if (hasActiveExcludedNavRouteForActivityLocked(activity)) {
                    return false
                }
            } else if (owner.controllerId != claimNavControllerId) {
                return false
            }
            if (findExcludedNavRouteMarkLocked(activity, owner.controllerId) != null) {
                return false
            }
            return true
        }
        return !hasActiveExcludedNavRouteForActivityLocked(activity)
    }

    private fun allowsLooseFragmentOwner(activity: Activity, liveControllerState: SingleControllerState? = null): Boolean {
        if (liveControllerState is SingleControllerState.Multiple) {
            return false
        }
        return !hasMultipleNavigationControllers(activity)
    }

    private fun readNavController(fragment: Any): Any? = try {
        fragment.javaClass.getMethod("getNavController").invoke(fragment)
    } catch (_: Throwable) {
        null
    }

    private fun fragmentMatchesClaimOwner(rootFragment: Any, claimOwner: Any, markController: Any? = null): Boolean {
        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val queue = ArrayDeque<Any>()
        queue.add(rootFragment)
        while (queue.isNotEmpty()) {
            val fragment = queue.removeFirst()
            if (!visited.add(fragment)) {
                continue
            }
            if (fragment === claimOwner) {
                return true
            }
            val viewOwner = try {
                fragment.javaClass.getMethod("getViewLifecycleOwner").invoke(fragment)
            } catch (_: Throwable) {
                null
            }
            if (viewOwner === claimOwner) {
                return true
            }
            val childManager = readChildFragmentManager(fragment) ?: continue
            val children = readFragmentsFromManager(childManager) ?: continue
            for (child in children) {
                if (child == null) {
                    continue
                }
                val childController = readNavController(child)
                if (childController != null && childController !== markController && isNavigationControllerTracked(childController)) {
                    continue
                }
                queue.addLast(child)
            }
        }
        return false
    }

    private fun readFragmentsFromManager(fragmentManager: Any): List<*>? = try {
        fragmentManager.javaClass.getMethod("getFragments").invoke(fragmentManager) as? List<*>
    } catch (_: Throwable) {
        null
    }

    private fun readChildFragmentManager(fragment: Any): Any? = try {
        fragment.javaClass.getMethod("getChildFragmentManager").invoke(fragment)
    } catch (_: Throwable) {
        null
    }

    private fun findNavHostChildFragmentManager(rootManager: Any, controller: Any): Any? {
        val visitedManagers = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val visitedFragments = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val queue = ArrayDeque<Any>()
        queue.add(rootManager)
        while (queue.isNotEmpty()) {
            val fragmentManager = queue.removeFirst()
            if (!visitedManagers.add(fragmentManager)) {
                continue
            }
            val fragments = readFragmentsFromManager(fragmentManager) ?: continue
            for (fragment in fragments) {
                if (fragment == null || !visitedFragments.add(fragment)) {
                    continue
                }
                if (readNavController(fragment) === controller) {
                    return readChildFragmentManager(fragment)
                }
                val childManager = readChildFragmentManager(fragment)
                if (childManager != null) {
                    queue.addLast(childManager)
                }
            }
        }
        return null
    }

    private fun findPrimaryNavigationFragmentTag(activity: Activity, controller: Any): String? {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            return null
        }
        val rootManager = try {
            activity.javaClass.getMethod("getSupportFragmentManager").invoke(activity)
        } catch (_: Throwable) {
            null
        } ?: return null
        val hostChildManager = findNavHostChildFragmentManager(rootManager, controller) ?: return null
        val primary = try {
            hostChildManager.javaClass.getMethod("getPrimaryNavigationFragment").invoke(hostChildManager)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            val isAdded = primary.javaClass.getMethod("isAdded").invoke(primary) as? Boolean ?: return null
            val isRemoving = primary.javaClass.getMethod("isRemoving").invoke(primary) as? Boolean ?: return null
            val isDetached = primary.javaClass.getMethod("isDetached").invoke(primary) as? Boolean ?: return null
            val isHidden = primary.javaClass.getMethod("isHidden").invoke(primary) as? Boolean ?: return null
            if (!isAdded || isRemoving || isDetached || isHidden) {
                null
            } else {
                primary.javaClass.getMethod("getTag").invoke(primary) as? String
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun matchesDestinationClassName(fragment: Any, destinationClassName: String): Boolean {
        val actual = fragment.javaClass.name
        return actual == destinationClassName || (destinationClassName.startsWith(".") && actual.endsWith(destinationClassName))
    }

    private fun matchesFragmentDestinationOwner(
        activity: Activity,
        mark: ExcludedNavRouteMark,
        claimOwner: Any,
        allowUnmatchedTagFallback: Boolean = true,
    ): Boolean {
        val rootManager = try {
            activity.javaClass.getMethod("getSupportFragmentManager").invoke(activity)
        } catch (_: Throwable) {
            null
        } ?: return false
        val entryId = mark.destinationEntryId
        val controller = mark.destinationControllerRef?.get()
        if (controller != null) {
            val hostChildManager = findNavHostChildFragmentManager(rootManager, controller)
            if (hostChildManager != null) {
                val fragments = readFragmentsFromManager(hostChildManager)
                if (entryId != null && fragments != null) {
                    for (fragment in fragments) {
                        if (fragment == null) {
                            continue
                        }
                        val tag = try {
                            fragment.javaClass.getMethod("getTag").invoke(fragment) as? String
                        } catch (_: Throwable) {
                            null
                        }
                        if (tag == entryId) {
                            return fragmentMatchesClaimOwner(fragment, claimOwner, controller)
                        }
                    }
                }
                if (!allowUnmatchedTagFallback) {
                    return false
                }
                if (!mark.isDialogDestination) {
                    val primary = try {
                        hostChildManager.javaClass.getMethod("getPrimaryNavigationFragment").invoke(hostChildManager)
                    } catch (_: Throwable) {
                        null
                    }
                    if (primary != null && fragmentMatchesClaimOwner(primary, claimOwner, controller)) {
                        return true
                    }
                }
                val destinationClassName = mark.destinationClassName
                if (destinationClassName != null && fragments != null) {
                    for (fragment in fragments) {
                        if (
                            fragment != null &&
                            matchesDestinationClassName(fragment, destinationClassName) &&
                            fragmentMatchesClaimOwner(fragment, claimOwner, controller)
                        ) {
                            return true
                        }
                    }
                }
                return false
            }
        }
        return entryId != null && findFragmentWithTagMatchesOwner(rootManager, entryId, claimOwner, controller)
    }

    private fun findFragmentWithTagMatchesOwner(rootManager: Any, entryId: String, claimOwner: Any, markController: Any?): Boolean {
        val visitedManagers = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val visitedFragments = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val queue = ArrayDeque<Any>()
        queue.add(rootManager)
        while (queue.isNotEmpty()) {
            val fragmentManager = queue.removeFirst()
            if (!visitedManagers.add(fragmentManager)) {
                continue
            }
            val fragments = readFragmentsFromManager(fragmentManager) ?: continue
            for (fragment in fragments) {
                if (fragment == null || !visitedFragments.add(fragment)) {
                    continue
                }
                val tag = try {
                    fragment.javaClass.getMethod("getTag").invoke(fragment) as? String
                } catch (_: Throwable) {
                    null
                }
                if (tag == entryId && fragmentMatchesClaimOwner(fragment, claimOwner, markController)) {
                    return true
                }
                val childManager = readChildFragmentManager(fragment)
                if (childManager != null) {
                    queue.addLast(childManager)
                }
            }
        }
        return false
    }

    private fun matchingExcludedNavMarksLocked(
        activity: Activity,
        claimOwner: Any?,
        allowLooseFragmentOwner: Boolean = true,
        includeCovered: Boolean = true,
        allowUnmatchedFragmentTagFallback: Boolean = true,
    ): List<ExcludedNavRouteMark> {
        val matched = ArrayList<ExcludedNavRouteMark>()
        val iterator = excludedNavRouteMarks.iterator()
        while (iterator.hasNext()) {
            val mark = iterator.next()
            val existing = mark.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                val markOwner = mark.destinationOwnerRef?.get()
                val markController = mark.destinationControllerRef?.get()
                val ownerMatches = when {
                    claimOwner == null -> includeCovered
                    markOwner == null ->
                        if (includeCovered) {
                            true
                        } else if (mark.requiresExactDestinationOwner || claimOwner === activity) {
                            false
                        } else {
                            matchesFragmentDestinationOwner(activity, mark, claimOwner, allowUnmatchedFragmentTagFallback)
                        }
                    markOwner === claimOwner -> true
                    includeCovered &&
                        markController != null &&
                        isNavigationEntryCoveredByExcludedDestination(markController, markOwner, claimOwner) -> true
                    mark.requiresExactDestinationOwner || claimOwner === activity -> false
                    markOwner.javaClass != Any::class.java && markOwner.javaClass.isInstance(claimOwner) -> false
                    !allowLooseFragmentOwner -> matchesFragmentDestinationOwner(activity, mark, claimOwner, allowUnmatchedFragmentTagFallback)
                    else -> true
                }
                if (ownerMatches) {
                    matched.add(mark)
                }
            }
        }
        return matched
    }

    private fun matchingExcludedNavControllerIdsLocked(
        activity: Activity,
        claimOwner: Any?,
        allowLooseFragmentOwner: Boolean = true,
        includeCovered: Boolean = true,
        allowUnmatchedFragmentTagFallback: Boolean = true,
    ): Set<Int> = matchingExcludedNavMarksLocked(
        activity = activity,
        claimOwner = claimOwner,
        allowLooseFragmentOwner = allowLooseFragmentOwner,
        includeCovered = includeCovered,
        allowUnmatchedFragmentTagFallback = allowUnmatchedFragmentTagFallback,
    ).mapTo(HashSet()) { it.controllerId }

    private fun isComposeClaimOnExcludedNavRouteLocked(activity: Activity, claimOwner: Any?, allowLooseFragmentOwner: Boolean = true): Boolean =
        matchingExcludedNavControllerIdsLocked(activity, claimOwner, allowLooseFragmentOwner).isNotEmpty()

    private fun isComposeClaimOwnedByExcludedNavRouteLocked(
        activity: Activity,
        claimOwner: Any?,
        allowUnmatchedFragmentTagFallback: Boolean = true,
    ): Boolean {
        if (claimOwner == null) {
            return false
        }
        return matchingExcludedNavControllerIdsLocked(
            activity = activity,
            claimOwner = claimOwner,
            allowLooseFragmentOwner = false,
            includeCovered = false,
            allowUnmatchedFragmentTagFallback = allowUnmatchedFragmentTagFallback,
        ).isNotEmpty()
    }

    private fun markClaimsOwnedByExcludedNavRouteLocked(activity: Activity) {
        for (existingClaim in composeScreenClaims) {
            if (existingClaim.activityRef?.get() !== activity) {
                continue
            }
            val claimOwner = existingClaim.ownerRef?.get() ?: continue
            if (isComposeClaimOwnedByExcludedNavRouteLocked(activity, claimOwner, allowUnmatchedFragmentTagFallback = false)) {
                existingClaim.rejectedForExcludedNavRoute = true
            }
        }
    }

    private fun matchesComposeClaimDestinationOwnerLocked(
        activity: Activity,
        claimOwner: Any,
        destinationOwner: Any,
        requiresExactDestinationOwner: Boolean,
        destinationEntryId: String?,
        destinationController: Any?,
        destinationClassName: String?,
        isDialogDestination: Boolean,
    ): Boolean {
        if (claimOwner === destinationOwner) {
            return true
        }
        if (requiresExactDestinationOwner || claimOwner === activity) {
            return false
        }
        if (destinationOwner.javaClass != Any::class.java && destinationOwner.javaClass.isInstance(claimOwner)) {
            return false
        }
        val tempMark = ExcludedNavRouteMark(
            activityRef = WeakReference(activity),
            controllerId = 0,
            destinationOwnerRef = WeakReference(destinationOwner),
            requiresExactDestinationOwner = false,
            destinationEntryId = destinationEntryId,
            destinationControllerRef = destinationController?.let { WeakReference(it) },
            destinationClassName = destinationClassName,
            isDialogDestination = isDialogDestination,
        )
        return matchesFragmentDestinationOwner(
            activity = activity,
            mark = tempMark,
            claimOwner = claimOwner,
            allowUnmatchedTagFallback = false,
        )
    }

    private fun findMatchingMountedComposeClaimForDestinationLocked(
        activity: Activity,
        destinationOwner: Any?,
        requiresExactDestinationOwner: Boolean,
        destinationEntryId: String?,
        destinationController: Any?,
        destinationClassName: String?,
        isDialogDestination: Boolean,
        onlyClaimControllerId: Int = 0,
    ): ComposeScreenClaim? {
        pruneComposeClaimsLocked()
        val entryOwner = destinationOwner ?: return null
        var found: ComposeScreenClaim? = null
        for (claim in composeScreenClaims) {
            if (claim.activityRef?.get() !== activity || claim.rejectedForExcludedNavRoute) {
                continue
            }
            if (onlyClaimControllerId != 0 && claim.controllerId != onlyClaimControllerId) {
                continue
            }
            val claimOwner = claim.ownerRef?.get() ?: continue
            if (isComposeClaimOnExcludedNavRouteLocked(activity, claimOwner, allowLooseFragmentOwner = false)) {
                continue
            }
            if (
                matchesComposeClaimDestinationOwnerLocked(
                    activity = activity,
                    claimOwner = claimOwner,
                    destinationOwner = entryOwner,
                    requiresExactDestinationOwner = requiresExactDestinationOwner,
                    destinationEntryId = destinationEntryId,
                    destinationController = destinationController,
                    destinationClassName = destinationClassName,
                    isDialogDestination = isDialogDestination,
                )
            ) {
                found = claim
            }
        }
        return found
    }

    private fun isVisitOwnedByExcludedRouteLocked(
        activity: Activity,
        visit: AutoActivityVisit,
        allowLooseFragmentOwner: Boolean,
        excludedControllerIds: Set<Int> = emptySet(),
    ): Boolean {
        if (visit.controllerId != 0 && excludedControllerIds.contains(visit.controllerId)) {
            return true
        }
        if (isComposeVisit(visit.destinationIdentity)) {
            val visitClaim = composeScreenClaims.lastOrNull {
                it.activityRef?.get() === activity && it.controllerId == visit.controllerId
            }
            if (visitClaim != null) {
                return isComposeClaimOnExcludedNavRouteLocked(activity, visitClaim.ownerRef?.get(), allowLooseFragmentOwner)
            }
        }
        return false
    }

    private fun clearExcludedOwnerVisitLocked(
        activity: Activity,
        claimOwner: Any?,
        allowLooseFragmentOwner: Boolean,
        rejectedClaimControllerId: Int = 0,
    ) {
        val matchedControllerIds = matchingExcludedNavControllerIdsLocked(activity, claimOwner, allowLooseFragmentOwner)
        for (excludedControllerId in matchedControllerIds) {
            if (excludedControllerId != 0) {
                cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = excludedControllerId)
                clearAutoBoundVisitLocked(activity, excludedControllerId)
            }
        }
        if (rejectedClaimControllerId != 0) {
            clearAutoBoundVisitLocked(activity, rejectedClaimControllerId)
        }
        val activeVisit = getActiveAutoLoggedVisitLocked(activity)
        if (activeVisit != null && isVisitOwnedByExcludedRouteLocked(activity, activeVisit, allowLooseFragmentOwner, matchedControllerIds)) {
            clearAutoBoundVisitLocked(activity, activeVisit.controllerId)
        }
        val pendingConfig = pendingConfigChangeVisit
        if (
            pendingConfig != null &&
            pendingConfig.resumedActivityRef?.get() === activity &&
            (
                matchedControllerIds.contains(pendingConfig.controllerId) ||
                    (rejectedClaimControllerId != 0 && pendingConfig.controllerId == rejectedClaimControllerId)
                )
        ) {
            pendingConfigChangeVisit = null
        }
    }

    private fun findEligibleComposeClaimForActivityLocked(activity: Activity, allowLooseFragmentOwner: Boolean): ComposeScreenClaim? {
        pruneComposeClaimsLocked()
        var found: ComposeScreenClaim? = null
        for (claim in composeScreenClaims) {
            if (
                claim.activityRef?.get() === activity &&
                !claim.rejectedForExcludedNavRoute &&
                !isComposeClaimOnExcludedNavRouteLocked(activity, claim.ownerRef?.get(), allowLooseFragmentOwner)
            ) {
                found = claim
            }
        }
        return found
    }

    private fun findActiveComposeClaimForActivityLocked(activity: Activity): ComposeScreenClaim? {
        pruneComposeClaimsLocked()
        var found: ComposeScreenClaim? = null
        for (claim in composeScreenClaims) {
            if (claim.activityRef?.get() === activity && !claim.rejectedForExcludedNavRoute) {
                found = claim
            }
        }
        return found
    }

    private fun hasActiveComposeClaimForActivityLocked(activity: Activity): Boolean = findActiveComposeClaimForActivityLocked(activity) != null

    private fun removeComposeClaimsForActivityLocked(activity: Activity) {
        val iterator = composeScreenClaims.iterator()
        while (iterator.hasNext()) {
            val ref = iterator.next().activityRef
            if (ref != null && (ref.get() == null || ref.get() === activity)) {
                iterator.remove()
            }
        }
    }

    private fun resetComposeClaimLoggedStateLocked() {
        pruneComposeClaimsLocked()
        for (claim in composeScreenClaims) {
            claim.logged = false
            claim.screenViewId = null
            claim.supersededControllerId = 0
            claim.supersededNavVisit = false
            claim.supersededByManualScreen = false
        }
    }

    private fun pruneWrapperHostRoutesLocked() {
        val iterator = wrapperHostRoutes.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().activityRef.get() == null) {
                iterator.remove()
            }
        }
    }

    private fun findWrapperHostRouteLocked(activity: Activity): WrapperHostRoute? {
        pruneWrapperHostRoutesLocked()
        for (route in wrapperHostRoutes) {
            if (route.activityRef.get() === activity) {
                return route
            }
        }
        return null
    }

    private fun hasWrapperHostRouteLocked(activity: Activity): Boolean = findWrapperHostRouteLocked(activity) != null

    private fun putOrUpdateWrapperHostRouteLocked(
        activity: Activity,
        screenName: String,
        routeKey: String?,
        attributes: Map<String, String>?,
    ): WrapperHostRoute {
        val existing = findWrapperHostRouteLocked(activity)
        if (existing != null) {
            if (existing.screenName != screenName || existing.routeKey != routeKey) {
                existing.suppressedByExcludedNavRoute = false
            }
            existing.screenName = screenName
            existing.routeKey = routeKey
            existing.attributes = attributes
            return existing
        }
        val created = WrapperHostRoute(
            activityRef = WeakReference(activity),
            screenName = screenName,
            routeKey = routeKey,
            attributes = attributes,
        )
        wrapperHostRoutes.add(created)
        return created
    }

    private fun removeWrapperHostRouteForActivityLocked(activity: Activity) {
        val iterator = wrapperHostRoutes.iterator()
        while (iterator.hasNext()) {
            val target = iterator.next().activityRef.get()
            if (target == null || target === activity) {
                iterator.remove()
            }
        }
    }

    private fun resetWrapperRouteEmittedStateLocked() {
        pruneWrapperHostRoutesLocked()
        wrapperRouteScreenViewIds.clear()
        for (route in wrapperHostRoutes) {
            route.lastEmittedRouteKey = null
            route.lastEmittedScreenName = null
            route.lastEmittedScreenViewId = null
        }
        pendingConfigChangeWrapperRoute?.let { pending ->
            pending.lastEmittedRouteKey = null
            pending.lastEmittedScreenName = null
            pending.lastEmittedScreenViewId = null
        }
    }

    private fun recordWrapperRouteScreenViewIdLocked(routeKey: String?, screenViewId: String, ownerHost: Activity? = null) {
        if (routeKey.isNullOrBlank() || screenViewId.isBlank()) {
            return
        }
        wrapperRouteScreenViewIds.remove(routeKey)
        wrapperRouteScreenViewIds[routeKey] = WrapperRouteScreenViewId(
            screenViewId = screenViewId,
            sessionId = currentActiveSessionId(),
            ownerHostRef = ownerHost?.let { WeakReference(it) },
        )
        while (wrapperRouteScreenViewIds.size > MAX_WRAPPER_ROUTE_SCREEN_VIEW_IDS) {
            val oldestKey = wrapperRouteScreenViewIds.entries.iterator().next().key
            wrapperRouteScreenViewIds.remove(oldestKey)
        }
    }

    private fun transferWrapperRouteScreenViewIdOwnerLocked(routeKey: String?, screenViewId: String?, fromHost: Activity?, toHost: Activity) {
        if (routeKey.isNullOrBlank() || screenViewId.isNullOrBlank()) {
            return
        }
        val cached = wrapperRouteScreenViewIds[routeKey] ?: return
        if (cached.screenViewId != screenViewId || cached.sessionId != currentActiveSessionId()) {
            return
        }
        val cachedOwner = cached.ownerHostRef?.get()
        val ownerTransferAllowed = cachedOwner == null ||
            cachedOwner === fromHost ||
            cachedOwner === toHost ||
            cachedOwner.isFinishing ||
            isActivityDestroyedNoPruneLocked(cachedOwner)
        if (!ownerTransferAllowed) {
            return
        }
        if (cachedOwner !== toHost) {
            wrapperRouteScreenViewIds[routeKey] = WrapperRouteScreenViewId(
                screenViewId = cached.screenViewId,
                sessionId = cached.sessionId,
                ownerHostRef = WeakReference(toHost),
            )
        }
    }

    private fun isPendingConfigChangeOwnerLocked(cachedOwner: Activity, routeKey: String, screenViewId: String): Boolean {
        val pending = pendingConfigChangeWrapperRoute ?: return false
        val elapsed = nowMs - pending.capturedAtMs
        return !cachedOwner.isFinishing &&
            elapsed in 0L..CONFIG_CHANGE_TTL_MS &&
            pending.sourceActivityRef?.get() === cachedOwner &&
            pending.lastEmittedRouteKey == routeKey &&
            pending.lastEmittedScreenViewId == screenViewId
    }

    private fun removeWrapperRouteScreenViewIdForHostLocked(
        routeKey: String?,
        ownerHost: Activity?,
        allowStaleForeignOwnerRemoval: Boolean = false,
    ) {
        if (routeKey.isNullOrBlank()) {
            return
        }
        val cached = wrapperRouteScreenViewIds[routeKey]
        if (cached != null) {
            val cachedOwner = cached.ownerHostRef?.get()
            if (cachedOwner != null && cachedOwner !== ownerHost) {
                if (!allowStaleForeignOwnerRemoval || ownerHost == null) {
                    return
                }
                val ownerLive = !cachedOwner.isFinishing && !isActivityDestroyedNoPruneLocked(cachedOwner)
                if (ownerLive || isPendingConfigChangeOwnerLocked(cachedOwner, routeKey, cached.screenViewId)) {
                    return
                }
            }
            wrapperRouteScreenViewIds.remove(routeKey)
        }
        if (ownerHost != null) {
            for (route in wrapperHostRoutes) {
                if (route.activityRef.get() === ownerHost && route.lastEmittedRouteKey == routeKey) {
                    route.lastEmittedRouteKey = null
                    route.lastEmittedScreenName = null
                    route.lastEmittedScreenViewId = null
                }
            }
        }
    }

    fun resolveWrapperRouteScreenViewIdResult(routeKey: String?): WrapperRouteScreenViewIdResult {
        if (routeKey.isNullOrBlank()) {
            return WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED)
        }
        return synchronized(this) {
            ensureManualLatchSynced()
            if (configManager.optedOut) {
                return@synchronized WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.OPTED_OUT)
            }
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED)
            }
            val entry = wrapperRouteScreenViewIds[routeKey]
                ?: return@synchronized WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY)
            if (entry.sessionId != currentActiveSessionId()) {
                return@synchronized WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY)
            }
            WrapperRouteScreenViewIdResult(WrapperRouteScreenViewIdResult.Status.RESOLVED, entry.screenViewId)
        }
    }

    fun resolveWrapperRouteScreenViewId(routeKey: String?): String? = resolveWrapperRouteScreenViewIdResult(routeKey).screenViewId

    private fun isWrapperHostActivityExcludedLocked(activity: Activity): Boolean =
        appStateManager.isOverlayOrNestedOverlayForAutoTracking(activity) ||
            hasActiveComposeExclusionForActivityLocked(activity) ||
            AutoScreenSkipList.isActivityExcludedOrManifestUnverified(activity)

    private fun isWrapperActivityBlockedLocked(activity: Activity): Boolean =
        hasActiveBridgeClaimLocked(activity) || isWrapperHostActivityExcludedLocked(activity)

    private fun pruneDestroyedActivitiesLocked() {
        val iterator = destroyedActivities.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().get() == null) {
                iterator.remove()
            }
        }
    }

    private fun markActivityDestroyedLocked(activity: Activity) {
        pruneDestroyedActivitiesLocked()
        if (destroyedActivities.none { it.get() === activity }) {
            destroyedActivities.add(WeakReference(activity))
        }
    }

    private fun isActivityDestroyedNoPruneLocked(activity: Activity): Boolean = destroyedActivities.any { it.get() === activity } ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed)

    private fun isActivityDestroyedLocked(activity: Activity): Boolean {
        pruneDestroyedActivitiesLocked()
        return isActivityDestroyedNoPruneLocked(activity)
    }

    private fun isLiveWrapperCandidateLocked(activity: Activity): Boolean = !activity.isFinishing &&
        !isActivityDestroyedLocked(activity) &&
        !appStateManager.isOverlayOrNestedOverlayForAutoTracking(activity)

    private fun snapshotAutoScreenListenerNotificationLocked(): Pair<Boolean, List<MParticle.AutoScreenEnabledListener>>? {
        ensureManualLatchSynced()
        val active = isTrackingPermitted() && !manualScreenLoggingDetected
        if (lastNotifiedAutoScreenActive == active) {
            return null
        }
        lastNotifiedAutoScreenActive = active
        if (autoScreenEnabledListeners.isEmpty()) {
            return null
        }
        return active to ArrayList(autoScreenEnabledListeners)
    }

    private fun notifyAutoScreenEnabledListenersIfChanged() {
        synchronized(this) {
            if (notifyingAutoScreenListeners) {
                return
            }
            notifyingAutoScreenListeners = true
        }
        var clearedUnderLock = false
        try {
            var iterations = 0
            while (iterations++ < 16) {
                val notification = synchronized(this) {
                    val next = snapshotAutoScreenListenerNotificationLocked()
                    if (next == null) {
                        notifyingAutoScreenListeners = false
                        clearedUnderLock = true
                    }
                    next
                } ?: return
                val (active, listeners) = notification
                for (listener in listeners) {
                    val stillRegistered = synchronized(this) {
                        autoScreenEnabledListeners.any { it === listener }
                    }
                    if (!stillRegistered) {
                        continue
                    }
                    try {
                        listener.onAutoScreenEnabledChanged(active)
                    } catch (e: Exception) {
                        Logger.warning(e, "AutoScreenEnabledListener threw an exception")
                    }
                }
            }
        } finally {
            if (!clearedUnderLock) {
                synchronized(this) {
                    notifyingAutoScreenListeners = false
                }
            }
        }
    }

    fun isAutoScreenTrackingActive(): Boolean = synchronized(this) {
        ensureManualLatchSynced()
        isTrackingPermitted() && !manualScreenLoggingDetected
    }

    fun addAutoScreenEnabledListener(listener: MParticle.AutoScreenEnabledListener) {
        synchronized(this) {
            ensureManualLatchSynced()
            if (autoScreenEnabledListeners.none { it === listener }) {
                if (autoScreenEnabledListeners.isEmpty()) {
                    lastNotifiedAutoScreenActive = isTrackingPermitted() && !manualScreenLoggingDetected
                }
                autoScreenEnabledListeners.add(listener)
            }
        }
    }

    fun removeAutoScreenEnabledListener(listener: MParticle.AutoScreenEnabledListener) {
        synchronized(this) {
            autoScreenEnabledListeners.removeAll { it === listener }
            if (autoScreenEnabledListeners.isEmpty()) {
                lastNotifiedAutoScreenActive = null
            }
        }
    }

    private fun pruneStaleBridgeClaimsLocked() {
        val iterator = bridgeOwnedClaims.iterator()
        while (iterator.hasNext()) {
            val claim = iterator.next()
            val existing = claim.activityRef.get()
            if (existing == null || appStateManager.getBoundScreenViewIdForActivity(existing) != claim.screenViewId) {
                iterator.remove()
            }
        }
    }

    private fun getActiveBridgeClaimLocked(activity: Activity): BridgeActivityClaim? {
        val boundId = appStateManager.getBoundScreenViewIdForActivity(activity)
        var found: BridgeActivityClaim? = null
        val iterator = bridgeOwnedClaims.iterator()
        while (iterator.hasNext()) {
            val claim = iterator.next()
            val existing = claim.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                if (boundId != null && boundId == claim.screenViewId) {
                    found = claim
                } else {
                    iterator.remove()
                }
            }
        }
        return found
    }

    private fun hasActiveBridgeClaimLocked(activity: Activity, destinationIdentity: String? = null): Boolean {
        val claim = getActiveBridgeClaimLocked(activity) ?: return false
        return destinationIdentity == null || claim.destinationIdentity == null || claim.destinationIdentity == destinationIdentity
    }

    private fun invalidateBridgeClaimForDestinationChangeLocked(activity: Activity, destinationIdentity: String) {
        val claim = getActiveBridgeClaimLocked(activity) ?: return
        if (claim.destinationIdentity == null || claim.destinationIdentity != destinationIdentity) {
            removeBridgeClaimLocked(activity)
        }
    }

    private fun getAutoLoggedVisitLocked(activity: Activity): AutoActivityVisit? {
        var found: AutoActivityVisit? = null
        val iterator = autoLoggedVisits.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val existing = item.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                found = item
            }
        }
        return found
    }

    private fun removeAutoLoggedVisitLocked(activity: Activity, controllerId: Int = 0): Boolean {
        var removed = false
        val iterator = autoLoggedVisits.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val existing = item.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity && (controllerId == 0 || item.controllerId == controllerId)) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    private fun putPendingNavigationLocked(entry: PendingNavigationDestination) {
        val target = entry.activityRef.get() ?: return
        clearPendingNavigationForLocked(target, entry.controllerId)
        pendingNavigationDestinations.add(entry)
    }

    private fun clearPendingNavigationForLocked(activity: Activity?, controllerId: Int) {
        val iterator = pendingNavigationDestinations.iterator()
        while (iterator.hasNext()) {
            val pending = iterator.next()
            val existing = pending.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (
                (activity == null || existing === activity) &&
                (controllerId == 0 || pending.controllerId == 0 || pending.controllerId == controllerId)
            ) {
                iterator.remove()
            }
        }
    }

    private fun drainPendingNavigationForActivityLocked(activity: Activity): List<PendingNavigationDestination> {
        val drained = ArrayList<PendingNavigationDestination>()
        val iterator = pendingNavigationDestinations.iterator()
        while (iterator.hasNext()) {
            val pending = iterator.next()
            val existing = pending.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                drained.add(pending)
                iterator.remove()
            }
        }
        return drained
    }

    private fun cancelPendingActivityLocked(onlyForActivity: Activity? = null) {
        val pending = pendingActivityRunnable ?: return
        if (onlyForActivity != null && pendingActivityRef?.get() !== onlyForActivity) {
            return
        }
        pendingActivityRunnable = null
        pendingActivityRef = null
        val wasDelayedRetry = pendingActivityIsDelayedRetry
        pendingActivityIsDelayedRetry = false
        pendingFragmentCandidateRef = null
        pendingFragmentRetryIndex = 0
        val decorGate = pendingDecorGateRunnable
        val decorView = pendingDecorViewRef?.get()
        pendingDecorGateRunnable = null
        pendingDecorViewRef = null
        if (decorGate != null && decorView != null) {
            try {
                decorView.removeCallbacks(decorGate)
            } catch (_: RuntimeException) {
                // Ignore mocked or detached view errors during cancellation.
            }
        }
        if (wasDelayedRetry) {
            val canceller = delayedMainThreadCanceller
            if (canceller != null) {
                canceller(pending)
            } else {
                mainHandler?.removeCallbacks(pending)
            }
        } else {
            val canceller = frameCanceller
            if (canceller != null) {
                canceller(pending)
            } else {
                mainHandler?.removeCallbacks(pending)
            }
        }
    }

    private fun hasPendingNavLogForActivityLocked(activity: Activity): Boolean = pendingNavLogs.any { it.activityRef.get() === activity }

    private fun cancelPendingNavScheduleLocked(pending: Runnable) {
        val choreographerCallback = pendingNavChoreographerCallback
        pendingNavChoreographerCallback = null
        if (choreographerCallback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            try {
                resolveChoreographer()?.removeFrameCallback(choreographerCallback)
            } catch (_: RuntimeException) {
                // Ignore when called off a Looper thread or in JVM unit tests.
            }
        }
        val hopRunnable = pendingNavHopRunnable
        pendingNavHopRunnable = null
        if (hopRunnable != null) {
            mainHandler?.removeCallbacks(hopRunnable)
        }
        val canceller = frameCanceller
        if (canceller != null) {
            canceller(pending)
        } else {
            mainHandler?.removeCallbacks(pending)
        }
    }

    private fun cancelPendingNavLogLocked(onlyForActivity: Activity? = null, onlyForControllerId: Int = 0): CancelledNavLogs {
        if (pendingNavLogs.isEmpty() && pendingNavLogRunnable == null) {
            return CancelledNavLogs(emptyList(), null, null)
        }
        val callbacks = ArrayList<() -> Unit>()
        var displacedVisit: AutoActivityVisit? = null
        var displacedBridgeClaim: BridgeActivityClaim? = null
        var removedAny = false
        val iterator = pendingNavLogs.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val entryActivity = entry.activityRef.get()
            val matchesActivity = onlyForActivity == null || entryActivity == null || entryActivity === onlyForActivity
            val matchesController = onlyForControllerId == 0 || entry.controllerId == onlyForControllerId
            if (matchesActivity && matchesController) {
                if (entryActivity != null) {
                    removedAny = true
                    entry.onLogged?.let { callbacks.add(it) }
                    if (displacedVisit == null && entry.displacedVisit != null) {
                        displacedVisit = entry.displacedVisit
                    }
                    if (displacedBridgeClaim == null && entry.displacedBridgeClaim != null) {
                        displacedBridgeClaim = entry.displacedBridgeClaim
                    }
                }
                iterator.remove()
            }
        }
        if (pendingNavLogs.isEmpty()) {
            val pending = pendingNavLogRunnable
            if (pending != null) {
                pendingNavLogRunnable = null
                cancelPendingNavScheduleLocked(pending)
            }
        }
        return CancelledNavLogs(callbacks, displacedVisit, displacedBridgeClaim, removedAny)
    }

    private fun drainPendingNavLogsLocked(onlyForActivity: Activity? = null, onlyForControllerId: Int = 0): List<PendingNavLog> {
        if (pendingNavLogs.isEmpty()) {
            return emptyList()
        }
        val drained = ArrayList<PendingNavLog>()
        val iterator = pendingNavLogs.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val entryActivity = entry.activityRef.get()
            val matchesActivity = onlyForActivity == null || entryActivity == null || entryActivity === onlyForActivity
            val matchesController = onlyForControllerId == 0 || entry.controllerId == onlyForControllerId
            if (matchesActivity && matchesController) {
                if (entryActivity != null) {
                    drained.add(entry)
                }
                iterator.remove()
            }
        }
        if (pendingNavLogs.isEmpty()) {
            val pending = pendingNavLogRunnable
            if (pending != null) {
                pendingNavLogRunnable = null
                cancelPendingNavScheduleLocked(pending)
            }
        }
        return drained
    }

    internal fun flushPendingNavLogsForActivity(activity: Activity?) {
        if (activity != null) {
            flushPendingNavLogs(onlyForActivity = activity, allowFinishing = true)
        }
    }

    private fun flushPendingNavLogs(onlyForActivity: Activity? = null, onlyForControllerId: Int = 0, allowFinishing: Boolean = false) {
        val (drained, hasRemainingForActivity) = synchronized(this) {
            val list = drainPendingNavLogsLocked(onlyForActivity = onlyForActivity, onlyForControllerId = onlyForControllerId)
            val remaining = onlyForActivity != null && hasPendingNavLogForActivityLocked(onlyForActivity)
            list to remaining
        }
        if (drained.isNotEmpty()) {
            flushPendingNavLogEntries(
                drained,
                allowAdoptPendingOnLast = !hasRemainingForActivity,
                allowFinishing = allowFinishing,
                preservePendingOnNonAdopt = true,
            )
        }
    }

    private fun matchesPendingNavOwner(activity: Activity, entry: PendingNavLog, owner: Any?): Boolean {
        val ownerRef = entry.destinationOwnerRef
        if (ownerRef == null) {
            return owner == null
        }
        val entryOwner = ownerRef.get() ?: return false
        if (owner == null) {
            return false
        }
        if (entryOwner === owner) {
            return true
        }
        if (entry.requiresExactDestinationOwner || owner === activity) {
            return false
        }
        // Fragment-backed destinations (FragmentNavigator / DialogFragmentNavigator) do not install
        // the NavBackStackEntry as LocalLifecycleOwner; inside a Fragment's ComposeView the owner
        // is FragmentViewLifecycleOwner. Reject another NavBackStackEntry while letting a
        // Fragment/view LifecycleOwner supersede the queued route.
        if (entryOwner.javaClass != Any::class.java && entryOwner.javaClass.isInstance(owner)) {
            return false
        }
        return true
    }

    private fun popPendingNavLogsForComposeLocked(activity: Activity, owner: Any?): PoppedPendingNavLogs {
        var lastIndex = -1
        for (i in pendingNavLogs.indices) {
            if (pendingNavLogs[i].activityRef.get() === activity) {
                lastIndex = i
            }
        }
        if (lastIndex < 0) {
            return PoppedPendingNavLogs(emptyList(), null, 0)
        }
        if (!matchesPendingNavOwner(activity, pendingNavLogs[lastIndex], owner)) {
            return PoppedPendingNavLogs(emptyList(), null, 0)
        }
        val popped = pendingNavLogs.removeAt(lastIndex)
        val supersededOnLogged = popped.onLogged
        val supersededControllerId = popped.controllerId
        val toFlush = ArrayList<PendingNavLog>()
        val iterator = pendingNavLogs.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.activityRef.get() === activity) {
                toFlush.add(entry)
                iterator.remove()
            }
        }
        if (pendingNavLogs.isEmpty()) {
            val pending = pendingNavLogRunnable
            if (pending != null) {
                pendingNavLogRunnable = null
                cancelPendingNavScheduleLocked(pending)
            }
        }
        return PoppedPendingNavLogs(toFlush, supersededOnLogged, supersededControllerId)
    }

    private fun resolveChoreographer(): Choreographer? {
        val provider = choreographerProvider
        if (provider != null) {
            return provider()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN) {
            return null
        }
        val mainLooper = Looper.getMainLooper() ?: return null
        if (Looper.myLooper() !== mainLooper) {
            return null
        }
        return Choreographer.getInstance()
    }

    private fun scheduleNavChoreographer(runnable: Runnable): Boolean {
        val choreographer = try {
            resolveChoreographer()
        } catch (_: RuntimeException) {
            null
        } ?: return false
        lateinit var callback: Choreographer.FrameCallback
        callback = Choreographer.FrameCallback {
            val shouldPost = synchronized(this) {
                if (pendingNavChoreographerCallback === callback) {
                    pendingNavChoreographerCallback = null
                }
                pendingNavLogRunnable === runnable
            }
            if (shouldPost) {
                getOrCreateHandler().post(runnable)
            }
        }
        val shouldSchedule = synchronized(this) {
            if (pendingNavLogRunnable !== runnable) {
                false
            } else {
                pendingNavChoreographerCallback = callback
                true
            }
        }
        if (!shouldSchedule) {
            return true
        }
        return try {
            postChoreographerFrameCallback(choreographer, callback)
            true
        } catch (_: RuntimeException) {
            synchronized(this) {
                if (pendingNavChoreographerCallback === callback) {
                    pendingNavChoreographerCallback = null
                }
            }
            false
        }
    }

    // Production callers only obtain a Choreographer via resolveChoreographer() on API 16+;
    // JVM unit tests inject choreographerProvider while Build.VERSION.SDK_INT == 0.
    @SuppressLint("NewApi")
    private fun postChoreographerFrameCallback(choreographer: Choreographer, callback: Choreographer.FrameCallback) {
        choreographer.postFrameCallback(callback)
    }

    private fun postNavNextFrame(runnable: Runnable) {
        val scheduler = frameScheduler
        if (scheduler != null) {
            scheduler(runnable)
            return
        }
        if (scheduleNavChoreographer(runnable)) {
            return
        }
        val mainLooper = try {
            Looper.getMainLooper()
        } catch (_: RuntimeException) {
            null
        }
        if (choreographerProvider == null && mainLooper != null && Looper.myLooper() !== mainLooper) {
            lateinit var hop: Runnable
            hop = Runnable {
                val stillPending = synchronized(this) {
                    if (pendingNavHopRunnable === hop) {
                        pendingNavHopRunnable = null
                    }
                    pendingNavLogRunnable === runnable
                }
                if (stillPending && !scheduleNavChoreographer(runnable)) {
                    getOrCreateHandler().postDelayed(runnable, ONE_FRAME_DELAY_MS)
                }
            }
            val shouldHop = synchronized(this) {
                if (pendingNavLogRunnable !== runnable) {
                    false
                } else {
                    pendingNavHopRunnable = hop
                    true
                }
            }
            if (shouldHop) {
                getOrCreateHandler().post(hop)
            }
            return
        }
        val stillPending = synchronized(this) { pendingNavLogRunnable === runnable }
        if (!stillPending) {
            return
        }
        getOrCreateHandler().postDelayed(runnable, ONE_FRAME_DELAY_MS)
    }

    private fun cancelPendingConfigUpdateLocked() {
        val pending = pendingConfigUpdateRunnable ?: return
        pendingConfigUpdateRunnable = null
        val canceller = mainThreadCanceller
        if (canceller != null) {
            canceller(pending)
        } else {
            mainHandler?.removeCallbacks(pending)
        }
    }

    private fun postToMainThread(runnable: Runnable) {
        val poster = mainThreadPoster
        if (poster != null) {
            poster(runnable)
        } else {
            getOrCreateHandler().post(runnable)
        }
    }

    private fun cancelPendingWrapperMissingRouteWarningLocked() {
        val pending = pendingWrapperMissingRouteRunnable ?: return
        pendingWrapperMissingRouteRunnable = null
        pendingWrapperMissingRouteHostRef = null
        val canceller = delayedMainThreadCanceller
        if (canceller != null) {
            canceller(pending)
        } else {
            mainHandler?.removeCallbacks(pending)
        }
    }

    private fun postDelayedToMainThread(runnable: Runnable, delayMs: Long) {
        val poster = delayedMainThreadPoster
        if (poster != null) {
            poster(runnable, delayMs)
        } else {
            getOrCreateHandler().postDelayed(runnable, delayMs)
        }
    }

    private fun scheduleWrapperMissingRouteWarningLocked(activity: Activity): Pair<Runnable, Long>? {
        if (
            wrapperMissingRouteWarningLogged ||
            !isTrackingPermitted() ||
            manualScreenLoggingDetected ||
            activity.isFinishing ||
            isActivityDestroyedLocked(activity) ||
            appStateManager.currentActivity?.get() !== activity ||
            findWrapperHostRouteLocked(activity) != null ||
            hasActiveBridgeClaimLocked(activity) ||
            isWrapperHostActivityExcludedLocked(activity) ||
            !AutoScreenSkipList.isWrapperHostActivity(activity)
        ) {
            return null
        }
        if (pendingWrapperMissingRouteRunnable != null && pendingWrapperMissingRouteHostRef?.get() === activity) {
            return null
        }
        cancelPendingWrapperMissingRouteWarningLocked()
        val activityRef = WeakReference(activity)
        lateinit var warningRunnable: Runnable
        warningRunnable = Runnable { evaluateMissingWrapperRouteWarning(activityRef, warningRunnable) }
        pendingWrapperMissingRouteRunnable = warningRunnable
        pendingWrapperMissingRouteHostRef = activityRef
        return warningRunnable to wrapperMissingRouteWarningDelayMs
    }

    private fun evaluateMissingWrapperRouteWarning(activityRef: WeakReference<Activity>, expectedRunnable: Runnable) {
        val shouldLog = synchronized(this) {
            if (pendingWrapperMissingRouteRunnable !== expectedRunnable) {
                return
            }
            pendingWrapperMissingRouteRunnable = null
            pendingWrapperMissingRouteHostRef = null
            ensureManualLatchSynced()
            if (wrapperMissingRouteWarningLogged || !isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized false
            }
            val act = activityRef.get() ?: return@synchronized false
            if (
                act.isFinishing ||
                isActivityDestroyedLocked(act) ||
                appStateManager.currentActivity?.get() !== act
            ) {
                return@synchronized false
            }
            if (
                findWrapperHostRouteLocked(act) != null ||
                hasActiveBridgeClaimLocked(act) ||
                isWrapperHostActivityExcludedLocked(act) ||
                !AutoScreenSkipList.isWrapperHostActivity(act)
            ) {
                return@synchronized false
            }
            if (Logger.getMinLogLevel().logLevel > MParticle.LogLevel.DEBUG.logLevel) {
                return@synchronized false
            }
            wrapperMissingRouteWarningLogged = true
            true
        }
        if (shouldLog) {
            Logger.debug(WRAPPER_MISSING_ROUTE_WARNING)
        }
    }

    private fun postNextFrame(activity: Activity, runnable: Runnable, delayMs: Long = ONE_FRAME_DELAY_MS) {
        val scheduler = frameScheduler
        if (scheduler != null) {
            scheduler(runnable)
            return
        }
        val decorView = if (delayMs == ONE_FRAME_DELAY_MS) {
            try {
                activity.window?.decorView
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }
        if (decorView != null) {
            lateinit var gateRunnable: Runnable
            gateRunnable = Runnable {
                val stillPending = synchronized(this) {
                    if (pendingDecorGateRunnable === gateRunnable) {
                        pendingDecorGateRunnable = null
                        pendingDecorViewRef = null
                    }
                    pendingActivityRunnable === runnable
                }
                if (stillPending) {
                    val handler = getOrCreateHandler()
                    handler.removeCallbacks(runnable)
                    handler.postDelayed(runnable, delayMs)
                }
            }
            val shouldPost = synchronized(this) {
                if (pendingActivityRunnable !== runnable) {
                    false
                } else {
                    pendingDecorViewRef = WeakReference(decorView)
                    pendingDecorGateRunnable = gateRunnable
                    true
                }
            }
            if (!shouldPost) {
                return
            }
            val posted = try {
                decorView.post(gateRunnable)
            } catch (_: RuntimeException) {
                false
            }
            if (posted) {
                // Safety ceiling so a resumed Activity whose decor never attaches still logs.
                getOrCreateHandler().postDelayed(runnable, DECOR_ATTACH_FALLBACK_MS)
                return
            }
            synchronized(this) {
                if (pendingDecorGateRunnable === gateRunnable) {
                    pendingDecorGateRunnable = null
                    pendingDecorViewRef = null
                }
                if (pendingActivityRunnable !== runnable) {
                    return
                }
            }
        } else {
            val stillPending = synchronized(this) { pendingActivityRunnable === runnable }
            if (!stillPending) {
                return
            }
        }
        getOrCreateHandler().postDelayed(runnable, delayMs)
    }

    private fun clearPendingConfigChangeForActivityLocked(activity: Activity) {
        val pending = pendingConfigChangeVisit ?: return
        if (pending.resumedActivityRef?.get() === activity) {
            pendingConfigChangeVisit = null
        }
    }

    private fun tryCarryOverNavigationConfigChangeLocked(
        activity: Activity,
        destinationIdentity: String,
        screenName: String,
        controllerId: Int,
    ): Boolean {
        val configChange = pendingConfigChangeVisit ?: return false
        val elapsed = nowMs - configChange.capturedAtMs
        if (elapsed < 0L || elapsed > CONFIG_CHANGE_TTL_MS) {
            pendingConfigChangeVisit = null
            return false
        }
        val matchesActivity =
            configChange.resumedActivityRef?.get() === activity ||
                (
                    configChange.resumedActivityRef == null &&
                        configChange.activityClassName == activity.javaClass.name &&
                        configChange.taskId == activity.taskId &&
                        appStateManager.wasLastResumedActivityRecreated(activity)
                    )
        if (!matchesActivity) {
            return false
        }
        pendingConfigChangeVisit = null
        val alreadyBound = appStateManager.getBoundScreenViewIdForActivity(activity) != null
        val hasEarlyManual = appStateManager.isEarlyManualLogRecordedForActivity(activity)
        if (
            alreadyBound ||
            hasEarlyManual ||
            configChange.destinationIdentity == null ||
            configChange.destinationIdentity != destinationIdentity
        ) {
            return false
        }
        appStateManager.carryOverConfigChangeScreenViewId(activity, configChange.screenViewId)
        val carriedControllerId = if (controllerId != 0) controllerId else configChange.controllerId
        if (configChange.isBridgeClaim) {
            putBridgeClaimLocked(
                activity,
                configChange.screenViewId,
                configChange.destinationIdentity,
                carriedControllerId,
            )
        } else {
            val visit = AutoActivityVisit(
                WeakReference(activity),
                configChange.screenViewId,
                configChange.destinationIdentity,
                screenName,
                carriedControllerId,
            )
            putAutoLoggedVisitLocked(visit)
        }
        return true
    }

    private fun tryCarryOverFragmentConfigChangeLocked(
        activity: Activity,
        fragmentIdentity: String,
        fragmentScreenName: String,
        fragmentSlot: String?,
    ): Boolean {
        val configChange = pendingConfigChangeVisit ?: return false
        if (!isFragmentVisit(configChange.destinationIdentity)) {
            return false
        }
        val elapsed = nowMs - configChange.capturedAtMs
        if (elapsed < 0L || elapsed > CONFIG_CHANGE_TTL_MS) {
            pendingConfigChangeVisit = null
            return false
        }
        val matchesActivity =
            configChange.resumedActivityRef?.get() === activity ||
                (
                    configChange.resumedActivityRef == null &&
                        configChange.activityClassName == activity.javaClass.name &&
                        configChange.taskId == activity.taskId &&
                        appStateManager.wasLastResumedActivityRecreated(activity)
                    )
        if (!matchesActivity) {
            return false
        }
        pendingConfigChangeVisit = null
        val alreadyBound = appStateManager.getBoundScreenViewIdForActivity(activity) != null
        val hasEarlyManual = appStateManager.isEarlyManualLogRecordedForActivity(activity)
        val previousClassName = fragmentClassNameFromIdentity(configChange.destinationIdentity)
        val currentClassName = fragmentClassNameFromIdentity(fragmentIdentity)
        val slotMatches = configChange.fragmentSlot != null && configChange.fragmentSlot == fragmentSlot
        if (alreadyBound || hasEarlyManual || previousClassName == null || previousClassName != currentClassName || !slotMatches) {
            return false
        }
        appStateManager.carryOverConfigChangeScreenViewId(activity, configChange.screenViewId)
        putAutoLoggedVisitLocked(
            AutoActivityVisit(
                WeakReference(activity),
                configChange.screenViewId,
                fragmentIdentity,
                fragmentScreenName,
                0,
                fragmentSlot,
            ),
        )
        return true
    }

    private fun classifyActivitySkipLocked(activity: Activity): AutoScreenSkipList.ActivitySkipReason {
        if (
            hasActiveComposeExclusionForActivityLocked(activity) ||
            AutoScreenSkipList.isExplicitlyExcludedActivity(activity)
        ) {
            return AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
        }
        if (appStateManager.isOverlayOrNestedOverlayForAutoTracking(activity)) {
            return AutoScreenSkipList.ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL
        }
        return AutoScreenSkipList.classifyActivitySkip(activity)
    }

    private fun clearExcludedActivityAndPartnersLocked(activity: Activity) {
        val overlayPartner = appStateManager.getOverlayPartnerForAutoTracking(activity)
        val pausedPartner = lastPausedActiveVisit?.takeIf { it.taskId == activity.taskId }?.activityRef?.get()
        val returnPartner = skippedInterstitialReturnVisit?.takeIf { it.taskId == activity.taskId }?.activityRef?.get()
        clearAutoBoundVisitLocked(activity)
        if (overlayPartner != null) {
            appStateManager.clearBoundScreenViewIdForActivity(activity)
            if (overlayPartner !== activity) {
                clearAutoBoundVisitLocked(overlayPartner, removePartnerOverlayBindings = false)
                appStateManager.clearBoundScreenViewIdForActivity(overlayPartner, removePartnerOverlayBindings = false)
            }
        }
        if (pausedPartner != null && pausedPartner !== activity && pausedPartner !== overlayPartner) {
            clearAutoBoundVisitLocked(pausedPartner, removePartnerOverlayBindings = false)
        }
        if (
            returnPartner != null &&
            returnPartner !== activity &&
            returnPartner !== overlayPartner &&
            returnPartner !== pausedPartner
        ) {
            clearAutoBoundVisitLocked(returnPartner, removePartnerOverlayBindings = false)
        }
    }

    private fun clearExcludedComposeActivityAndPartnersLocked(activity: Activity) {
        val overlayPartner = appStateManager.getOverlayPartnerForAutoTracking(activity)
        val pausedPartner = lastPausedActiveVisit?.takeIf { it.taskId == activity.taskId }?.activityRef?.get()
        val returnPartner = skippedInterstitialReturnVisit?.takeIf { it.taskId == activity.taskId }?.activityRef?.get()
        if (isComposeVisit(getActiveAutoLoggedVisitLocked(activity)?.destinationIdentity)) {
            clearAutoBoundVisitLocked(activity)
        }
        if (overlayPartner != null && overlayPartner !== activity) {
            if (isComposeVisit(getActiveAutoLoggedVisitLocked(overlayPartner)?.destinationIdentity)) {
                clearAutoBoundVisitLocked(overlayPartner, removePartnerOverlayBindings = false)
            }
        }
        if (pausedPartner != null && pausedPartner !== activity && pausedPartner !== overlayPartner) {
            if (isComposeVisit(getActiveAutoLoggedVisitLocked(pausedPartner)?.destinationIdentity)) {
                clearAutoBoundVisitLocked(pausedPartner, removePartnerOverlayBindings = false)
            }
        }
        if (
            returnPartner != null &&
            returnPartner !== activity &&
            returnPartner !== overlayPartner &&
            returnPartner !== pausedPartner
        ) {
            if (isComposeVisit(getActiveAutoLoggedVisitLocked(returnPartner)?.destinationIdentity)) {
                clearAutoBoundVisitLocked(returnPartner, removePartnerOverlayBindings = false)
            }
        }
    }

    private fun isActivitySkipped(activity: Activity): Boolean = classifyActivitySkipLocked(activity) != AutoScreenSkipList.ActivitySkipReason.NONE

    private fun isReturnVisitExcludedLocked(visit: SkippedInterstitialReturnVisit?): Boolean {
        if (visit == null) {
            return false
        }
        val act = visit.activityRef.get()
        val isWrapperVisit = visit.destinationIdentity?.startsWith(WRAPPER_IDENTITY_PREFIX) == true
        if (isWrapperVisit) {
            if (act != null && isWrapperHostActivityExcludedLocked(act)) {
                return true
            }
            return AutoScreenSkipList.isRouteExcluded(visit.screenName)
        }
        if (act != null && isActivitySkipped(act)) {
            return true
        }
        val isNavVisit = visit.destinationIdentity != null &&
            !visit.destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX) &&
            !isFragmentVisit(visit.destinationIdentity)
        return isNavVisit && AutoScreenSkipList.isRouteExcluded(visit.screenName)
    }

    private fun getActiveAutoLoggedVisitLocked(activity: Activity): AutoActivityVisit? {
        val visit = getAutoLoggedVisitLocked(activity) ?: return null
        return if (appStateManager.getBoundScreenViewIdForActivity(activity) == visit.screenViewId) visit else null
    }

    private fun clearAutoBoundVisitLocked(activity: Activity, controllerId: Int = 0, removePartnerOverlayBindings: Boolean = true) {
        val activeVisit = getActiveAutoLoggedVisitLocked(activity)
        val ownsActiveVisit = activeVisit != null && (controllerId == 0 || activeVisit.controllerId == controllerId)
        if (ownsActiveVisit) {
            removeAutoLoggedVisitLocked(activity, controllerId)
            appStateManager.clearBoundScreenViewIdForActivity(activity, removePartnerOverlayBindings)
        } else if (activeVisit == null) {
            removeAutoLoggedVisitLocked(activity, controllerId)
        }
    }

    internal fun isActivityResumed(activity: Activity): Boolean = appStateManager.currentActivity?.get() === activity

    private fun clearAllAutoBoundVisitsLocked(excludeActivity: Activity? = null, keepComposeVisits: Boolean = false) {
        val iterator = autoLoggedVisits.iterator()
        while (iterator.hasNext()) {
            val visit = iterator.next()
            val act = visit.activityRef.get()
            if (act == null) {
                iterator.remove()
            } else if (
                (excludeActivity == null || act !== excludeActivity) &&
                (!keepComposeVisits || !isComposeVisit(visit.destinationIdentity))
            ) {
                iterator.remove()
                if (appStateManager.getBoundScreenViewIdForActivity(act) == visit.screenViewId) {
                    appStateManager.clearBoundScreenViewIdForActivity(act)
                }
            }
        }
    }

    fun onActivityResumed(activity: Activity?) {
        if (activity == null) {
            return
        }
        if (configManager.isAutoLogPageViewEnabled) {
            flushPendingNavLogs(onlyForActivity = activity)
        }
        if (isComposeClaimPermitted()) {
            refreshExcludedNavRouteMarksFromBridge(activity)
        }
        val liveControllerState = querySingleNavigationController(activity)
        val allowLooseFragmentOwner = allowsLooseFragmentOwner(activity, liveControllerState)
        val skippedFragmentIdentity = if (configManager.isAutoLogPageViewEnabled) {
            synchronized(this) {
                skippedInterstitialReturnVisit
                    ?.takeIf { !it.destroyedForConfigChange && it.activityRef.get() === activity && isFragmentVisit(it.destinationIdentity) }
                    ?.destinationIdentity
            }
        } else {
            null
        }
        val skippedFragmentStillOnTop = if (skippedFragmentIdentity != null) {
            isFragmentOnTop(activity, skippedFragmentIdentity)
        } else {
            false
        }
        val activeFragmentIdentity = if (configManager.isAutoLogPageViewEnabled) {
            synchronized(this) {
                getActiveAutoLoggedVisitLocked(activity)
                    ?.takeIf { it.controllerId == 0 && isFragmentVisit(it.destinationIdentity) }
                    ?.destinationIdentity
            }
        } else {
            null
        }
        val activeFragmentStillMounted = if (activeFragmentIdentity != null) {
            isFragmentMounted(activity, activeFragmentIdentity)
        } else {
            false
        }
        var clearNavEntries = false
        var navToLog: PendingNavigationDestination? = null
        var composeClaimToLog: ComposeScreenClaim? = null
        var wrapperRouteToLog: WrapperRouteEmission? = null
        var carriedOverNavCallback: (() -> Unit)? = null
        var fallbackDelayMs = ONE_FRAME_DELAY_MS
        var wrapperWarningToSchedule: Runnable? = null
        var wrapperWarningDelayMs = WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS
        val runnableToSchedule: Runnable? = synchronized(this) {
            cancelPendingConfigUpdateLocked()
            if (pendingWrapperMissingRouteHostRef?.get() !== activity) {
                cancelPendingWrapperMissingRouteWarningLocked()
            }
            ensureManualLatchSynced()
            val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
            val controllerState = if (autoTrackingActive) liveControllerState else SingleControllerState.None
            val composeClaimActive = isComposeClaimPermitted()
            if (!composeClaimActive) {
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                cancelPendingWrapperMissingRouteWarningLocked()
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                clearAllAutoBoundVisitsLocked()
                pruneStaleBridgeClaimsLocked()
                resetComposeClaimLoggedStateLocked()
                resetWrapperRouteEmittedStateLocked()
                pendingNavigationDestinations.clear()
                clearNavEntries = !configManager.isAutoLogPageViewEnabled
                return@synchronized null
            }
            if (!configManager.isAutoLogPageViewEnabled) {
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                cancelPendingWrapperMissingRouteWarningLocked()
                if (!isComposeVisit(pendingConfigChangeVisit?.destinationIdentity)) {
                    pendingConfigChangeVisit = null
                }
                if (!isComposeVisit(lastPausedActiveVisit?.destinationIdentity)) {
                    lastPausedActiveVisit = null
                }
                if (!isComposeVisit(skippedInterstitialReturnVisit?.destinationIdentity)) {
                    skippedInterstitialReturnVisit = null
                }
                clearAllAutoBoundVisitsLocked(keepComposeVisits = true)
                pruneStaleBridgeClaimsLocked()
                resetWrapperRouteEmittedStateLocked()
                pendingNavigationDestinations.clear()
                clearNavEntries = true
            } else {
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked(onlyForActivity = activity)
                var wrapperRouteChangedBeforeResume =
                    findWrapperHostRouteLocked(activity)?.let { it.lastEmittedScreenViewId == null } == true
                var wrapperRouteWasRecreated = false
                val pendingWrapper = pendingConfigChangeWrapperRoute
                if (pendingWrapper != null) {
                    val elapsed = nowMs - pendingWrapper.capturedAtMs
                    if (elapsed < 0L || elapsed > CONFIG_CHANGE_TTL_MS) {
                        pendingConfigChangeWrapperRoute = null
                    } else if (
                        pendingWrapper.activityClassName == activity.javaClass.name &&
                        pendingWrapper.taskId == activity.taskId &&
                        appStateManager.wasLastResumedActivityRecreated(activity)
                    ) {
                        pendingConfigChangeWrapperRoute = null
                        wrapperRouteWasRecreated = true
                        val existingForReplacement = findWrapperHostRouteLocked(activity)
                        wrapperRouteChangedBeforeResume = if (existingForReplacement != null) {
                            existingForReplacement.routeKey != pendingWrapper.lastEmittedRouteKey ||
                                existingForReplacement.screenName != pendingWrapper.lastEmittedScreenName
                        } else {
                            pendingWrapper.routeChangedDuringConfigChange ||
                                pendingWrapper.routeKey != pendingWrapper.lastEmittedRouteKey ||
                                pendingWrapper.screenName != pendingWrapper.lastEmittedScreenName
                        }
                        val transferredFromPending = existingForReplacement == null || existingForReplacement.lastEmittedScreenViewId == null
                        val transferred = if (existingForReplacement != null) {
                            if (existingForReplacement.lastEmittedScreenViewId == null && !wrapperRouteChangedBeforeResume) {
                                existingForReplacement.lastEmittedRouteKey = pendingWrapper.lastEmittedRouteKey
                                existingForReplacement.lastEmittedScreenName = pendingWrapper.lastEmittedScreenName
                                existingForReplacement.lastEmittedScreenViewId = pendingWrapper.lastEmittedScreenViewId
                            }
                            existingForReplacement
                        } else {
                            val merged = WrapperHostRoute(
                                activityRef = WeakReference(activity),
                                screenName = pendingWrapper.screenName,
                                routeKey = pendingWrapper.routeKey,
                                attributes = pendingWrapper.attributes?.let { HashMap(it) },
                                lastEmittedRouteKey = if (wrapperRouteChangedBeforeResume) null else pendingWrapper.lastEmittedRouteKey,
                                lastEmittedScreenName = if (wrapperRouteChangedBeforeResume) null else pendingWrapper.lastEmittedScreenName,
                                lastEmittedScreenViewId = if (wrapperRouteChangedBeforeResume) null else pendingWrapper.lastEmittedScreenViewId,
                            )
                            removeWrapperHostRouteForActivityLocked(activity)
                            wrapperHostRoutes.add(merged)
                            merged
                        }
                        val configChange = pendingConfigChangeVisit
                        val isExcludedNavDestination =
                            controllerState is SingleControllerState.Suppressed && controllerState.isExcludedRoute
                        if (
                            configChange != null &&
                            !configChange.isBridgeClaim &&
                            configChange.activityClassName == activity.javaClass.name &&
                            configChange.taskId == activity.taskId &&
                            (nowMs - configChange.capturedAtMs) in 0L..CONFIG_CHANGE_TTL_MS &&
                            autoTrackingActive &&
                            !isWrapperActivityBlockedLocked(activity) &&
                            !AutoScreenSkipList.isRouteExcluded(transferred.screenName) &&
                            !isExcludedNavDestination &&
                            appStateManager.getBoundScreenViewIdForActivity(activity) == null &&
                            !appStateManager.isEarlyManualLogRecordedForActivity(activity) &&
                            transferred.lastEmittedScreenViewId != null &&
                            configChange.screenViewId == transferred.lastEmittedScreenViewId &&
                            transferred.lastEmittedRouteKey == transferred.routeKey &&
                            transferred.lastEmittedScreenName == transferred.screenName
                        ) {
                            pendingConfigChangeVisit = null
                            if (transferredFromPending) {
                                transferWrapperRouteScreenViewIdOwnerLocked(
                                    routeKey = transferred.lastEmittedRouteKey,
                                    screenViewId = transferred.lastEmittedScreenViewId,
                                    fromHost = pendingWrapper.sourceActivityRef?.get(),
                                    toHost = activity,
                                )
                            }
                            appStateManager.carryOverConfigChangeScreenViewId(activity, configChange.screenViewId)
                            putAutoLoggedVisitLocked(
                                AutoActivityVisit(
                                    WeakReference(activity),
                                    configChange.screenViewId,
                                    buildWrapperRouteIdentity(transferred.routeKey, transferred.screenName),
                                    transferred.screenName,
                                    0,
                                ),
                            )
                        } else if (
                            configChange != null &&
                            !configChange.isBridgeClaim &&
                            configChange.activityClassName == activity.javaClass.name &&
                            configChange.taskId == activity.taskId &&
                            (
                                wrapperRouteChangedBeforeResume ||
                                    isExcludedNavDestination ||
                                    transferred.lastEmittedRouteKey != transferred.routeKey ||
                                    transferred.lastEmittedScreenName != transferred.screenName
                                )
                        ) {
                            pendingConfigChangeVisit = null
                        }
                    }
                }
                val activeWrapperRoute = findWrapperHostRouteLocked(activity)
                if (
                    activeWrapperRoute != null &&
                    !isWrapperHostActivityExcludedLocked(activity) &&
                    autoTrackingActive
                ) {
                    cancelPendingWrapperMissingRouteWarningLocked()
                    val skippedWrapperReturn = skippedInterstitialReturnVisit
                    lastPausedActiveVisit = null
                    skippedInterstitialReturnVisit = null
                    val isExcludedNavDestination =
                        controllerState is SingleControllerState.Suppressed && controllerState.isExcludedRoute
                    if (!isExcludedNavDestination || wrapperRouteChangedBeforeResume) {
                        activeWrapperRoute.suppressedByExcludedNavRoute = false
                    }
                    val pendingBridge = pendingConfigChangeVisit
                    if (pendingBridge != null && pendingBridge.isBridgeClaim) {
                        val elapsed = nowMs - pendingBridge.capturedAtMs
                        if (elapsed < 0L || elapsed > CONFIG_CHANGE_TTL_MS) {
                            pendingConfigChangeVisit = null
                        } else if (
                            pendingBridge.activityClassName == activity.javaClass.name &&
                            pendingBridge.taskId == activity.taskId &&
                            appStateManager.wasLastResumedActivityRecreated(activity)
                        ) {
                            val queuedList = drainPendingNavigationForActivityLocked(activity)
                            val rawQueued = if (queuedList.size == 1) queuedList[0] else null
                            val queuedNav = when (controllerState) {
                                is SingleControllerState.Suppressed, SingleControllerState.Multiple -> null
                                is SingleControllerState.Destination ->
                                    rawQueued?.takeIf { it.controllerId == 0 || it.controllerId == controllerState.controllerId }
                                SingleControllerState.None -> rawQueued?.takeIf { it.controllerId == 0 }
                            }
                            val activeComposeClaim = findActiveComposeClaimForActivityLocked(activity)
                            val alreadyBound = appStateManager.getBoundScreenViewIdForActivity(activity) != null
                            val hasEarlyManual = appStateManager.isEarlyManualLogRecordedForActivity(activity)
                            val eligibleForCarryOver =
                                !alreadyBound &&
                                    !hasEarlyManual &&
                                    controllerState !is SingleControllerState.Suppressed &&
                                    controllerState !is SingleControllerState.Multiple &&
                                    queuedList.size <= 1
                            var suppressWrapperReplay = false
                            if (!eligibleForCarryOver) {
                                pendingConfigChangeVisit = null
                                suppressWrapperReplay =
                                    (controllerState is SingleControllerState.Suppressed && controllerState.isExcludedRoute) ||
                                    alreadyBound ||
                                    hasEarlyManual
                            } else {
                                val currentNavIdentity = queuedNav?.destinationIdentity
                                    ?: (controllerState as? SingleControllerState.Destination)?.destinationIdentity
                                    ?: activeComposeClaim?.claimIdentity
                                if (
                                    pendingBridge.destinationIdentity != null &&
                                    currentNavIdentity == null &&
                                    queuedNav == null &&
                                    controllerState is SingleControllerState.None
                                ) {
                                    pendingBridge.resumedActivityRef = WeakReference(activity)
                                    fallbackDelayMs = (CONFIG_CHANGE_TTL_MS - elapsed).coerceAtLeast(0L) + 2L
                                    val activityRef = WeakReference(activity)
                                    lateinit var runnable: Runnable
                                    runnable = Runnable { evaluatePendingActivity(activityRef, runnable) }
                                    pendingActivityRunnable = runnable
                                    pendingActivityRef = activityRef
                                    return@synchronized runnable
                                }
                                pendingConfigChangeVisit = null
                                val canCarryOver = when {
                                    queuedNav != null ->
                                        pendingBridge.destinationIdentity != null &&
                                            pendingBridge.destinationIdentity == queuedNav.destinationIdentity
                                    pendingBridge.destinationIdentity != null ->
                                        currentNavIdentity == pendingBridge.destinationIdentity
                                    else -> !wrapperRouteChangedBeforeResume && currentNavIdentity == null && queuedList.isEmpty()
                                }
                                if (canCarryOver) {
                                    carriedOverNavCallback = queuedNav?.onLogged
                                        ?: (controllerState as? SingleControllerState.Destination)?.onLogged
                                    appStateManager.carryOverConfigChangeScreenViewId(activity, pendingBridge.screenViewId)
                                    val composeMatched =
                                        queuedNav == null &&
                                            controllerState !is SingleControllerState.Destination &&
                                            activeComposeClaim != null &&
                                            activeComposeClaim.claimIdentity == pendingBridge.destinationIdentity
                                    val carriedControllerId = queuedNav?.controllerId
                                        ?: (controllerState as? SingleControllerState.Destination)?.controllerId
                                        ?: (if (composeMatched) activeComposeClaim?.controllerId else null)
                                        ?: pendingBridge.controllerId
                                    putBridgeClaimLocked(
                                        activity,
                                        pendingBridge.screenViewId,
                                        pendingBridge.destinationIdentity,
                                        carriedControllerId,
                                    )
                                    return@synchronized null
                                }
                            }
                            if (queuedNav != null) {
                                if (AutoScreenSkipList.isRouteExcluded(queuedNav.screenName)) {
                                    clearAutoBoundVisitLocked(activity)
                                } else {
                                    navToLog = queuedNav
                                }
                                return@synchronized null
                            }
                            if (controllerState is SingleControllerState.Destination) {
                                if (hasActiveBridgeClaimLocked(activity, controllerState.destinationIdentity)) {
                                    return@synchronized null
                                }
                                if (AutoScreenSkipList.isRouteExcluded(controllerState.screenName)) {
                                    clearAutoBoundVisitLocked(activity)
                                } else {
                                    navToLog = PendingNavigationDestination(
                                        WeakReference(activity),
                                        controllerState.controllerId,
                                        controllerState.screenName,
                                        controllerState.destinationIdentity,
                                        controllerState.onLogged,
                                    )
                                }
                                return@synchronized null
                            }
                            if (suppressWrapperReplay && !wrapperRouteChangedBeforeResume) {
                                if (isExcludedNavDestination) {
                                    activeWrapperRoute.suppressedByExcludedNavRoute = true
                                }
                                return@synchronized null
                            }
                        } else if (pendingBridge.resumedActivityRef != null && pendingBridge.resumedActivityRef?.get() !== activity) {
                            pendingConfigChangeVisit = null
                        }
                    }
                    if (hasActiveBridgeClaimLocked(activity)) {
                        return@synchronized null
                    }
                    if (
                        isExcludedNavDestination &&
                        !wrapperRouteChangedBeforeResume &&
                        (wrapperRouteWasRecreated || activeWrapperRoute.suppressedByExcludedNavRoute)
                    ) {
                        activeWrapperRoute.suppressedByExcludedNavRoute = true
                        return@synchronized null
                    }
                    if (AutoScreenSkipList.isRouteExcluded(activeWrapperRoute.screenName)) {
                        clearAutoBoundVisitLocked(activity)
                        return@synchronized null
                    }
                    if (
                        skippedWrapperReturn != null &&
                        !skippedWrapperReturn.isBridgeClaim &&
                        skippedWrapperReturn.activityRef.get() === activity &&
                        skippedWrapperReturn.sessionId != null &&
                        skippedWrapperReturn.sessionId == currentActiveSessionId() &&
                        skippedWrapperReturn.screenViewId == activeWrapperRoute.lastEmittedScreenViewId &&
                        activeWrapperRoute.lastEmittedRouteKey == activeWrapperRoute.routeKey &&
                        activeWrapperRoute.lastEmittedScreenName == activeWrapperRoute.screenName &&
                        !isExcludedNavDestination &&
                        controllerState !is SingleControllerState.Multiple &&
                        appStateManager.getBoundScreenViewIdForActivity(activity) == null &&
                        !appStateManager.isEarlyManualLogRecordedForActivity(activity)
                    ) {
                        appStateManager.carryOverConfigChangeScreenViewId(activity, skippedWrapperReturn.screenViewId)
                        putAutoLoggedVisitLocked(
                            AutoActivityVisit(
                                WeakReference(activity),
                                skippedWrapperReturn.screenViewId,
                                skippedWrapperReturn.destinationIdentity,
                                skippedWrapperReturn.screenName,
                                0,
                            ),
                        )
                    }
                    val liveBoundId = appStateManager.getBoundScreenViewIdForActivity(activity)
                    val stillBound = activeWrapperRoute.lastEmittedScreenViewId != null &&
                        liveBoundId == activeWrapperRoute.lastEmittedScreenViewId &&
                        activeWrapperRoute.lastEmittedRouteKey == activeWrapperRoute.routeKey &&
                        activeWrapperRoute.lastEmittedScreenName == activeWrapperRoute.screenName
                    if (stillBound) {
                        return@synchronized null
                    }
                    wrapperRouteToLog = WrapperRouteEmission(
                        entry = activeWrapperRoute,
                        screenName = activeWrapperRoute.screenName,
                        routeKey = activeWrapperRoute.routeKey,
                        attributes = activeWrapperRoute.attributes?.let { HashMap(it) },
                        adoptPending = getActiveAutoLoggedVisitLocked(activity) == null,
                    )
                    return@synchronized null
                }
            }
            val skipReason = classifyActivitySkipLocked(activity)
            if (skipReason != AutoScreenSkipList.ActivitySkipReason.NONE) {
                if (skipReason == AutoScreenSkipList.ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL) {
                    cancelPendingWrapperMissingRouteWarningLocked()
                    val paused = lastPausedActiveVisit
                    if (
                        (autoTrackingActive || isComposeVisit(paused?.destinationIdentity)) &&
                        paused != null &&
                        paused.taskId == activity.taskId &&
                        paused.activityRef.get() !== null &&
                        paused.activityRef.get() !== activity
                    ) {
                        skippedInterstitialReturnVisit = paused
                    }
                    lastPausedActiveVisit = null
                    clearAutoBoundVisitLocked(activity)
                } else {
                    if (pendingConfigChangeVisit?.taskId == activity.taskId) {
                        pendingConfigChangeVisit = null
                    }
                    if (autoTrackingActive) {
                        clearExcludedActivityAndPartnersLocked(activity)
                    } else {
                        clearExcludedComposeActivityAndPartnersLocked(activity)
                    }
                    lastPausedActiveVisit = null
                    skippedInterstitialReturnVisit = null
                    scheduleWrapperMissingRouteWarningLocked(activity)?.let { (warningRunnable, delayMs) ->
                        wrapperWarningToSchedule = warningRunnable
                        wrapperWarningDelayMs = delayMs
                    }
                }
                return@synchronized null
            }
            lastPausedActiveVisit = null
            val skippedReturn = skippedInterstitialReturnVisit
            skippedInterstitialReturnVisit = null

            val queuedList = drainPendingNavigationForActivityLocked(activity)
            val effectiveQueuedList = if (autoTrackingActive) queuedList else emptyList()
            val rawQueued = if (effectiveQueuedList.size == 1) effectiveQueuedList[0] else null
            val queuedNav = when (controllerState) {
                is SingleControllerState.Suppressed, SingleControllerState.Multiple -> null
                is SingleControllerState.Destination ->
                    rawQueued?.takeIf { it.controllerId == 0 || it.controllerId == controllerState.controllerId }
                SingleControllerState.None -> rawQueued?.takeIf { it.controllerId == 0 }
            }

            val activeComposeClaim = findActiveComposeClaimForActivityLocked(activity)

            // Configuration-change carry-over: keep visit ID only when tracking is permitted for
            // this visit (auto-tracking or Compose claim) and the restored destination matches.
            val configChange = pendingConfigChangeVisit
            if (configChange != null) {
                val elapsed = nowMs - configChange.capturedAtMs
                if (elapsed < 0L || elapsed > CONFIG_CHANGE_TTL_MS) {
                    pendingConfigChangeVisit = null
                } else if (
                    configChange.activityClassName == activity.javaClass.name &&
                    configChange.taskId == activity.taskId &&
                    appStateManager.wasLastResumedActivityRecreated(activity)
                ) {
                    val alreadyBound = appStateManager.getBoundScreenViewIdForActivity(activity) != null
                    val hasEarlyManual = appStateManager.isEarlyManualLogRecordedForActivity(activity)
                    val configVisitPermitted = autoTrackingActive || isComposeVisit(configChange.destinationIdentity)
                    val eligibleForCarryOver =
                        configVisitPermitted &&
                            !alreadyBound &&
                            !hasEarlyManual &&
                            controllerState !is SingleControllerState.Suppressed &&
                            controllerState !is SingleControllerState.Multiple &&
                            effectiveQueuedList.size <= 1
                    if (!eligibleForCarryOver) {
                        pendingConfigChangeVisit = null
                    } else {
                        val currentNavIdentity = queuedNav?.destinationIdentity
                            ?: (controllerState as? SingleControllerState.Destination)?.destinationIdentity
                            ?: activeComposeClaim?.claimIdentity
                        if (
                            configChange.destinationIdentity != null &&
                            currentNavIdentity == null &&
                            queuedNav == null &&
                            controllerState is SingleControllerState.None
                        ) {
                            // Compose Navigation or TrackScreen may claim during the first traversal
                            // after onActivityResumed; retain the pending visit until TTL and schedule
                            // a bounded fallback for the remaining TTL + 1 ms if auto-tracking is active.
                            // Plain Fragment visits check after one frame so they do not stall onActivityResumed.
                            configChange.resumedActivityRef = WeakReference(activity)
                            if (autoTrackingActive) {
                                fallbackDelayMs = if (isFragmentVisit(configChange.destinationIdentity)) {
                                    ONE_FRAME_DELAY_MS
                                } else {
                                    (CONFIG_CHANGE_TTL_MS - elapsed).coerceAtLeast(0L) + 2L
                                }
                            }
                        } else {
                            pendingConfigChangeVisit = null
                            val canCarryOver = when {
                                queuedNav != null ->
                                    configChange.destinationIdentity != null &&
                                        configChange.destinationIdentity == queuedNav.destinationIdentity
                                configChange.destinationIdentity != null ->
                                    currentNavIdentity == configChange.destinationIdentity
                                else -> currentNavIdentity == null
                            }
                            if (canCarryOver) {
                                carriedOverNavCallback = queuedNav?.onLogged
                                    ?: (controllerState as? SingleControllerState.Destination)?.onLogged
                                appStateManager.carryOverConfigChangeScreenViewId(activity, configChange.screenViewId)
                                val composeMatched =
                                    queuedNav == null &&
                                        controllerState !is SingleControllerState.Destination &&
                                        activeComposeClaim != null &&
                                        activeComposeClaim.claimIdentity == configChange.destinationIdentity
                                val carriedControllerId = queuedNav?.controllerId
                                    ?: (controllerState as? SingleControllerState.Destination)?.controllerId
                                    ?: (if (composeMatched) activeComposeClaim?.controllerId else null)
                                    ?: configChange.controllerId
                                if (composeMatched) {
                                    activeComposeClaim?.logged = true
                                    activeComposeClaim?.screenViewId = configChange.screenViewId
                                }
                                if (configChange.isBridgeClaim) {
                                    putBridgeClaimLocked(
                                        activity,
                                        configChange.screenViewId,
                                        configChange.destinationIdentity,
                                        carriedControllerId,
                                    )
                                } else {
                                    val visit = AutoActivityVisit(
                                        WeakReference(activity),
                                        configChange.screenViewId,
                                        configChange.destinationIdentity,
                                        queuedNav?.screenName
                                            ?: (if (composeMatched) activeComposeClaim?.screenName else null)
                                            ?: configChange.screenName,
                                        carriedControllerId,
                                    )
                                    putAutoLoggedVisitLocked(visit)
                                }
                                return@synchronized null
                            }
                        }
                    }
                } else if (configChange.resumedActivityRef != null && configChange.resumedActivityRef?.get() !== activity) {
                    pendingConfigChangeVisit = null
                }
            }

            val currentSessionId = currentActiveSessionId()
            val matchesSkippedReturnActivity = when {
                skippedReturn == null -> false
                skippedReturn.activityRef.get() === activity -> true
                else ->
                    skippedReturn.destroyedForConfigChange &&
                        skippedReturn.activityClassName == activity.javaClass.name &&
                        skippedReturn.taskId == activity.taskId &&
                        appStateManager.wasLastResumedActivityRecreated(activity)
            }
            val matchesSkippedReturnSession = skippedReturn != null &&
                skippedReturn.sessionId != null &&
                skippedReturn.sessionId == currentSessionId
            val skippedReturnPermitted = skippedReturn != null &&
                (autoTrackingActive || isComposeVisit(skippedReturn.destinationIdentity))
            if (
                skippedReturnPermitted &&
                matchesSkippedReturnActivity &&
                matchesSkippedReturnSession &&
                appStateManager.getBoundScreenViewIdForActivity(activity) == null &&
                !appStateManager.isEarlyManualLogRecordedForActivity(activity) &&
                controllerState !is SingleControllerState.Suppressed &&
                controllerState !is SingleControllerState.Multiple &&
                effectiveQueuedList.size <= 1
            ) {
                val currentNavIdentity = queuedNav?.destinationIdentity
                    ?: (controllerState as? SingleControllerState.Destination)?.destinationIdentity
                    ?: activeComposeClaim?.claimIdentity
                val canRestoreSkippedReturn = when {
                    queuedNav != null ->
                        skippedReturn.destinationIdentity != null &&
                            skippedReturn.destinationIdentity == queuedNav.destinationIdentity
                    isFragmentVisit(skippedReturn.destinationIdentity) ->
                        !skippedReturn.destroyedForConfigChange &&
                            currentNavIdentity == null &&
                            skippedReturn.destinationIdentity == skippedFragmentIdentity &&
                            skippedFragmentStillOnTop
                    skippedReturn.destinationIdentity != null ->
                        currentNavIdentity == skippedReturn.destinationIdentity
                    else -> currentNavIdentity == null
                }
                if (canRestoreSkippedReturn) {
                    carriedOverNavCallback = queuedNav?.onLogged
                        ?: (controllerState as? SingleControllerState.Destination)?.onLogged
                    appStateManager.carryOverConfigChangeScreenViewId(activity, skippedReturn.screenViewId)
                    val composeMatched =
                        queuedNav == null &&
                            controllerState !is SingleControllerState.Destination &&
                            activeComposeClaim != null &&
                            activeComposeClaim.claimIdentity == skippedReturn.destinationIdentity
                    val restoredControllerId = queuedNav?.controllerId
                        ?: (controllerState as? SingleControllerState.Destination)?.controllerId
                        ?: (if (composeMatched) activeComposeClaim?.controllerId else null)
                        ?: skippedReturn.controllerId
                    if (composeMatched) {
                        activeComposeClaim?.logged = true
                        activeComposeClaim?.screenViewId = skippedReturn.screenViewId
                    }
                    if (skippedReturn.isBridgeClaim) {
                        putBridgeClaimLocked(
                            activity,
                            skippedReturn.screenViewId,
                            skippedReturn.destinationIdentity,
                            restoredControllerId,
                        )
                    } else {
                        val visit = AutoActivityVisit(
                            WeakReference(activity),
                            skippedReturn.screenViewId,
                            skippedReturn.destinationIdentity,
                            queuedNav?.screenName
                                ?: (if (composeMatched) activeComposeClaim?.screenName else null)
                                ?: skippedReturn.screenName,
                            restoredControllerId,
                            skippedReturn.fragmentSlot,
                        )
                        putAutoLoggedVisitLocked(visit)
                    }
                    return@synchronized null
                } else if (
                    skippedReturn.destroyedForConfigChange &&
                    skippedReturn.destinationIdentity != null &&
                    currentNavIdentity == null &&
                    queuedNav == null &&
                    controllerState is SingleControllerState.None
                ) {
                    pendingConfigChangeVisit = PendingConfigChangeVisit(
                        activityClassName = skippedReturn.activityClassName,
                        taskId = skippedReturn.taskId,
                        screenViewId = skippedReturn.screenViewId,
                        destinationIdentity = skippedReturn.destinationIdentity,
                        screenName = skippedReturn.screenName,
                        controllerId = skippedReturn.controllerId,
                        capturedAtMs = nowMs,
                        isBridgeClaim = skippedReturn.isBridgeClaim,
                        resumedActivityRef = WeakReference(activity),
                        fragmentSlot = skippedReturn.fragmentSlot,
                    )
                    if (autoTrackingActive) {
                        fallbackDelayMs = if (isFragmentVisit(skippedReturn.destinationIdentity)) {
                            ONE_FRAME_DELAY_MS
                        } else {
                            CONFIG_CHANGE_TTL_MS + 1L
                        }
                    }
                }
            }

            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
            val navOwnsActiveVisit = activeComposeClaim != null &&
                activeComposeClaim.logged &&
                activeVisit != null &&
                activeVisit.controllerId != activeComposeClaim.controllerId &&
                activeVisit.controllerId != 0 &&
                (queuedNav != null || controllerState is SingleControllerState.Destination)

            if (activeComposeClaim != null && !navOwnsActiveVisit) {
                val eligibleClaim = if (
                    isComposeClaimOnExcludedNavRouteLocked(
                        activity,
                        activeComposeClaim.ownerRef?.get(),
                        allowLooseFragmentOwner = allowLooseFragmentOwner,
                    )
                ) {
                    findEligibleComposeClaimForActivityLocked(activity, allowLooseFragmentOwner)
                } else {
                    activeComposeClaim
                }
                if (eligibleClaim == null) {
                    clearExcludedOwnerVisitLocked(activity, activeComposeClaim.ownerRef?.get(), allowLooseFragmentOwner)
                    return@synchronized null
                }
                if (autoTrackingActive && controllerState is SingleControllerState.Suppressed) {
                    clearAutoBoundVisitLocked(activity)
                    return@synchronized null
                }
                if (hasActiveBridgeClaimLocked(activity)) {
                    return@synchronized null
                }
                val liveBoundId = appStateManager.getBoundScreenViewIdForActivity(activity)
                val stillBound = eligibleClaim.logged &&
                    (
                        (eligibleClaim.screenViewId != null && liveBoundId == eligibleClaim.screenViewId) ||
                            (
                                eligibleClaim.supersededByManualScreen &&
                                    liveBoundId != null &&
                                    appStateManager.peekPendingScreenViewIdForActivity(activity) == null
                                )
                        )
                if (stillBound) {
                    return@synchronized null
                }
                composeClaimToLog = eligibleClaim
                return@synchronized null
            }

            if (!autoTrackingActive) {
                return@synchronized null
            }

            if (queuedNav != null) {
                if (AutoScreenSkipList.isRouteExcluded(queuedNav.screenName)) {
                    clearAutoBoundVisitLocked(activity)
                } else {
                    navToLog = queuedNav
                }
                return@synchronized null
            }

            var unmountedActiveFragmentVisit = false
            when (controllerState) {
                is SingleControllerState.Suppressed -> {
                    clearAutoBoundVisitLocked(activity)
                    return@synchronized null
                }
                is SingleControllerState.Destination -> {
                    if (
                        (activeVisit != null && activeVisit.destinationIdentity == controllerState.destinationIdentity) ||
                        hasActiveBridgeClaimLocked(activity, controllerState.destinationIdentity)
                    ) {
                        return@synchronized null
                    }
                    if (AutoScreenSkipList.isRouteExcluded(controllerState.screenName)) {
                        clearAutoBoundVisitLocked(activity)
                    } else {
                        navToLog = PendingNavigationDestination(
                            WeakReference(activity),
                            controllerState.controllerId,
                            controllerState.screenName,
                            controllerState.destinationIdentity,
                            controllerState.onLogged,
                        )
                    }
                    return@synchronized null
                }
                SingleControllerState.Multiple -> return@synchronized null
                SingleControllerState.None -> {
                    if (hasActiveBridgeClaimLocked(activity)) {
                        return@synchronized null
                    }
                    unmountedActiveFragmentVisit = activeFragmentIdentity != null &&
                        !activeFragmentStillMounted &&
                        activeVisit != null &&
                        activeVisit.controllerId == 0 &&
                        activeVisit.destinationIdentity == activeFragmentIdentity
                    if (activeVisit != null && !unmountedActiveFragmentVisit) {
                        return@synchronized null
                    }
                }
            }

            val activityRef = WeakReference(activity)
            lateinit var runnable: Runnable
            runnable = Runnable { evaluatePendingActivity(activityRef, runnable, isFragmentTransition = unmountedActiveFragmentVisit) }
            pendingActivityRunnable = runnable
            pendingActivityRef = activityRef
            pendingActivityIsDelayedRetry = false
            pendingFragmentCandidateRef = null
            pendingFragmentRetryIndex = 0
            runnable
        }

        if (clearNavEntries) {
            clearNavigationEntryState()
        }

        val shouldRegisterFragments = synchronized(this) {
            isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
                classifyActivitySkipLocked(activity) == AutoScreenSkipList.ActivitySkipReason.NONE &&
                !hasWrapperHostRouteLocked(activity)
        }
        if (shouldRegisterFragments) {
            registerFragmentCallbacksIfPermitted(activity)
        } else if (hasFragmentCallbacks) {
            unregisterFragmentCallbacks(activity)
        }

        wrapperWarningToSchedule?.let { runnable ->
            val stillPending = synchronized(this) { pendingWrapperMissingRouteRunnable === runnable }
            if (stillPending) {
                postDelayedToMainThread(runnable, wrapperWarningDelayMs)
            }
        }

        carriedOverNavCallback?.invoke()

        wrapperRouteToLog?.let { emission ->
            emitWrapperRoute(emission)
            return
        }

        composeClaimToLog?.let { claim ->
            val claimNavControllerId = resolveNavControllerIdForClaim(activity, claim.ownerRef?.get())
            val adoptPending = synchronized(this) {
                getActiveAutoLoggedVisitLocked(activity) == null &&
                    canAdoptPendingReservationLocked(activity, claimNavControllerId)
            }
            logComposeClaimNow(activity, claim, adoptPending = adoptPending)
            return
        }

        navToLog?.let { nav ->
            val screenViewId = logAutoScreenEvent(nav.screenName, adoptPending = false)
            if (screenViewId != null) {
                synchronized(this) {
                    val visit = AutoActivityVisit(
                        WeakReference(activity),
                        screenViewId,
                        nav.destinationIdentity,
                        nav.screenName,
                        nav.controllerId,
                    )
                    putAutoLoggedVisitLocked(visit)
                }
                nav.onLogged?.invoke()
            }
            return
        }

        if (runnableToSchedule != null) {
            postNextFrame(activity, runnableToSchedule, fallbackDelayMs)
        }
    }

    private fun evaluatePendingActivity(activityRef: WeakReference<Activity>, expectedRunnable: Runnable, isFragmentTransition: Boolean = false) {
        val retryIndex: Int
        val pendingFragment: Any?
        val candidate = synchronized(this) {
            if (pendingActivityRunnable !== expectedRunnable) {
                return
            }
            pendingActivityRunnable = null
            pendingActivityRef = null
            pendingActivityIsDelayedRetry = false
            retryIndex = pendingFragmentRetryIndex
            pendingFragment = pendingFragmentCandidateRef?.get()
            pendingFragmentCandidateRef = null
            pendingFragmentRetryIndex = 0
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return
            }
            val act = activityRef.get() ?: return
            if (act.isFinishing || appStateManager.currentActivity?.get() !== act) {
                return
            }
            val hasWrapperRoute = hasWrapperHostRouteLocked(act)
            val skippedOrExcluded = if (hasWrapperRoute) {
                isWrapperHostActivityExcludedLocked(act)
            } else {
                isActivitySkipped(act)
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(act)
            val blockedByVisit = if (isFragmentTransition) {
                activeVisit != null && (activeVisit.controllerId != 0 || isComposeVisit(activeVisit.destinationIdentity))
            } else {
                activeVisit != null
            }
            if (
                skippedOrExcluded ||
                blockedByVisit ||
                hasActiveBridgeClaimLocked(act) ||
                hasActiveComposeClaimForActivityLocked(act)
            ) {
                return
            }
            act
        }

        val postState = querySingleNavigationController(candidate)
        when (postState) {
            is SingleControllerState.Suppressed -> {
                synchronized(this) {
                    clearPendingConfigChangeForActivityLocked(candidate)
                    clearAutoBoundVisitLocked(candidate)
                }
                return
            }
            is SingleControllerState.Destination -> {
                if (AutoScreenSkipList.isRouteExcluded(postState.screenName)) {
                    synchronized(this) {
                        clearPendingConfigChangeForActivityLocked(candidate)
                        clearAutoBoundVisitLocked(candidate)
                    }
                    return
                }
                val carriedOver = synchronized(this) {
                    ensureManualLatchSynced()
                    if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                        return
                    }
                    tryCarryOverNavigationConfigChangeLocked(
                        candidate,
                        postState.destinationIdentity,
                        postState.screenName,
                        postState.controllerId,
                    )
                }
                if (carriedOver) {
                    postState.onLogged()
                    return
                }
                val adoptPending = synchronized(this) {
                    canAdoptPendingReservationLocked(
                        candidate,
                        postState.controllerId,
                        requireExactController = true,
                        claimDestinationIdentity = postState.destinationIdentity,
                    )
                }
                val navScreenViewId = logAutoScreenEvent(postState.screenName, adoptPending = adoptPending)
                if (navScreenViewId != null) {
                    synchronized(this) {
                        putAutoLoggedVisitLocked(
                            AutoActivityVisit(
                                WeakReference(candidate),
                                navScreenViewId,
                                postState.destinationIdentity,
                                postState.screenName,
                                postState.controllerId,
                            ),
                        )
                    }
                    postState.onLogged()
                }
                return
            }
            SingleControllerState.Multiple -> {
                synchronized(this) {
                    clearPendingConfigChangeForActivityLocked(candidate)
                }
                return
            }
            SingleControllerState.None -> {
                val pendingNavStillValid = synchronized(this) {
                    val pending = pendingConfigChangeVisit
                    pending != null &&
                        pending.resumedActivityRef?.get() === candidate &&
                        pending.destinationIdentity != null &&
                        !isFragmentVisit(pending.destinationIdentity) &&
                        nowMs - pending.capturedAtMs in 0L..CONFIG_CHANGE_TTL_MS
                }
                if (pendingNavStillValid) {
                    return
                }
                val wrapperFallback = synchronized(this) {
                    val wrapperRoute = findWrapperHostRouteLocked(candidate) ?: return@synchronized null
                    wrapperRoute.suppressedByExcludedNavRoute = false
                    clearPendingConfigChangeForActivityLocked(candidate)
                    if (isWrapperActivityBlockedLocked(candidate)) {
                        removeWrapperRouteScreenViewIdForHostLocked(wrapperRoute.routeKey, candidate)
                        return@synchronized null
                    }
                    if (AutoScreenSkipList.isRouteExcluded(wrapperRoute.screenName)) {
                        clearAutoBoundVisitLocked(candidate)
                        removeWrapperRouteScreenViewIdForHostLocked(wrapperRoute.routeKey, candidate)
                        return@synchronized null
                    }
                    val liveBoundId = appStateManager.getBoundScreenViewIdForActivity(candidate)
                    val stillBound = wrapperRoute.lastEmittedScreenViewId != null &&
                        liveBoundId == wrapperRoute.lastEmittedScreenViewId &&
                        wrapperRoute.lastEmittedRouteKey == wrapperRoute.routeKey &&
                        wrapperRoute.lastEmittedScreenName == wrapperRoute.screenName
                    if (stillBound) {
                        return@synchronized null
                    }
                    WrapperRouteEmission(
                        entry = wrapperRoute,
                        screenName = wrapperRoute.screenName,
                        routeKey = wrapperRoute.routeKey,
                        attributes = wrapperRoute.attributes?.let { HashMap(it) },
                        adoptPending = getActiveAutoLoggedVisitLocked(candidate) == null,
                    )
                }
                if (wrapperFallback != null) {
                    emitWrapperRoute(wrapperFallback)
                    return
                }
                if (synchronized(this) { hasWrapperHostRouteLocked(candidate) }) {
                    return
                }
                when (val fragmentState = queryTopFragment(candidate)) {
                    FragmentScreenState.TrackedByNavigation -> {
                        synchronized(this) {
                            clearPendingConfigChangeForActivityLocked(candidate)
                        }
                        return
                    }
                    is FragmentScreenState.Found -> {
                        if (
                            shouldDeferForPendingFragment(candidate, pendingFragment, fragmentState.identity) &&
                            scheduleFragmentSettleRetry(candidate, pendingFragment, retryIndex, isFragmentTransition)
                        ) {
                            return
                        }
                        var carriedOver = false
                        var matchedFragmentPendingId: String? = null
                        var preserveOtherFragmentPending = false
                        val adoptPending = synchronized(this) {
                            val activeVisit = getActiveAutoLoggedVisitLocked(candidate)
                            if (activeVisit != null && activeVisit.destinationIdentity == fragmentState.identity) {
                                return@synchronized null
                            }
                            if (activeVisit != null && (activeVisit.controllerId != 0 || isComposeVisit(activeVisit.destinationIdentity))) {
                                return@synchronized null
                            }
                            val carried = tryCarryOverFragmentConfigChangeLocked(
                                candidate,
                                fragmentState.identity,
                                fragmentState.screenName,
                                fragmentState.slot,
                            )
                            if (carried) {
                                carriedOver = true
                                return@synchronized null
                            }
                            if (!hasActiveExcludedNavRouteForActivityLocked(candidate)) {
                                val canLogNow = MParticle.getInstance()?.Internal()?.autoScreenTracker === this &&
                                    configManager.isEnabled &&
                                    !configManager.optedOut
                                val fragmentPendingId = if (canLogNow) {
                                    appStateManager.peekPendingScreenViewIdForFragment(candidate, fragmentState.identity)
                                } else {
                                    null
                                }
                                if (fragmentPendingId != null) {
                                    matchedFragmentPendingId = fragmentPendingId
                                    return@synchronized false
                                }
                            }
                            val pendingOwner = appStateManager.peekPendingScreenViewIdOwnerForActivity(candidate)
                            if (pendingOwner?.fragmentIdentity != null && pendingOwner.fragmentIdentity != fragmentState.identity) {
                                preserveOtherFragmentPending = true
                                return@synchronized false
                            }
                            canAdoptPendingReservationLocked(candidate, 0, fragmentState.identity)
                        }
                        if (carriedOver || adoptPending == null) {
                            return
                        }
                        val screenViewId = logAutoScreenEvent(
                            fragmentState.screenName,
                            adoptPending = adoptPending,
                            targetActivity = if (matchedFragmentPendingId != null) candidate else null,
                            preservePending = preserveOtherFragmentPending,
                            explicitScreenViewId = matchedFragmentPendingId,
                        )
                        synchronized(this) {
                            clearPendingConfigChangeForActivityLocked(candidate)
                            if (screenViewId != null) {
                                putAutoLoggedVisitLocked(
                                    AutoActivityVisit(
                                        WeakReference(candidate),
                                        screenViewId,
                                        fragmentState.identity,
                                        fragmentState.screenName,
                                        0,
                                        fragmentState.slot,
                                    ),
                                )
                            }
                        }
                        return
                    }
                    FragmentScreenState.None -> {
                        val pendingFragConfigValid = synchronized(this) {
                            isPendingFragmentConfigChangeForActivityLocked(candidate)
                        }
                        if (
                            (pendingFragConfigValid || (isFragmentTransition && isFragmentPendingFullScreen(candidate, pendingFragment))) &&
                            scheduleFragmentSettleRetry(candidate, pendingFragment, retryIndex, isFragmentTransition)
                        ) {
                            return
                        }
                        if (isFragmentTransition) {
                            val activeFragmentIdentity = synchronized(this) {
                                getActiveAutoLoggedVisitLocked(candidate)
                                    ?.takeIf { it.controllerId == 0 && isFragmentVisit(it.destinationIdentity) }
                                    ?.destinationIdentity
                            }
                            if (activeFragmentIdentity == null) {
                                return
                            }
                            if (isContentLayoutReady(candidate) && isFragmentMounted(candidate, activeFragmentIdentity)) {
                                return
                            }
                            if (scheduleFragmentSettleRetry(candidate, pendingFragment, retryIndex, isFragmentTransition)) {
                                return
                            }
                            if (!isContentLayoutReady(candidate) || isFragmentMounted(candidate, activeFragmentIdentity)) {
                                return
                            }
                            val fellBackToActivity = synchronized(this) {
                                ensureManualLatchSynced()
                                if (
                                    !isTrackingPermitted() ||
                                    manualScreenLoggingDetected ||
                                    candidate.isFinishing ||
                                    appStateManager.currentActivity?.get() !== candidate ||
                                    isActivitySkipped(candidate) ||
                                    hasWrapperHostRouteLocked(candidate) ||
                                    hasActiveBridgeClaimLocked(candidate) ||
                                    hasActiveComposeClaimForActivityLocked(candidate)
                                ) {
                                    return@synchronized false
                                }
                                val activeVisit = getActiveAutoLoggedVisitLocked(candidate)
                                if (activeVisit != null && activeVisit.destinationIdentity == activeFragmentIdentity) {
                                    clearAutoBoundVisitLocked(candidate)
                                    true
                                } else {
                                    false
                                }
                            }
                            if (!fellBackToActivity) {
                                return
                            }
                        }
                    }
                }
            }
        }

        val screenName = candidate.javaClass.simpleName
        if (screenName.isNullOrBlank()) {
            return
        }
        val (adoptPending, preserveFragmentPending) = synchronized(this) {
            val hasTaggedFragmentPending = appStateManager.peekActiveFragmentReservationIdentity(candidate) != null
            if (hasTaggedFragmentPending) {
                false to true
            } else {
                canAdoptPendingReservationLocked(candidate, 0) to false
            }
        }
        val screenViewId = logAutoScreenEvent(screenName, adoptPending = adoptPending, preservePending = preserveFragmentPending)
        synchronized(this) {
            clearPendingConfigChangeForActivityLocked(candidate)
            if (screenViewId != null) {
                putAutoLoggedVisitLocked(AutoActivityVisit(WeakReference(candidate), screenViewId, null, screenName, 0))
            }
        }
    }

    private fun logAutoScreenEvent(
        screenName: String,
        adoptPending: Boolean = true,
        customAttributes: Map<String, String>? = null,
        includeAutoPageViewAttribute: Boolean = true,
        targetActivity: Activity? = null,
        preservePending: Boolean = false,
        explicitScreenViewId: String? = null,
        bindToActivity: Boolean = true,
    ): String? {
        val instance = MParticle.getInstance() ?: return null
        if (instance.Internal().autoScreenTracker !== this) {
            return null
        }
        val attrs: MutableMap<String, String>? = if (includeAutoPageViewAttribute) {
            HashMap<String, String>((customAttributes?.size ?: 0) + 1).apply {
                if (customAttributes != null) {
                    putAll(customAttributes)
                }
                this[IS_AUTO_PAGE_VIEW_KEY] = IS_AUTO_PAGE_VIEW_VALUE
            }
        } else {
            customAttributes
                ?.filterKeys { it != IS_AUTO_PAGE_VIEW_KEY }
                ?.takeIf { it.isNotEmpty() }
                ?.let { HashMap(it) }
        }
        return if (explicitScreenViewId != null || !bindToActivity) {
            instance.Internal().logAutoScreen(
                screenName,
                attrs,
                adoptPending,
                targetActivity,
                preservePending,
                explicitScreenViewId,
                bindToActivity,
            )
        } else if (targetActivity != null || preservePending) {
            instance.Internal().logAutoScreen(screenName, attrs, adoptPending, targetActivity, preservePending)
        } else {
            instance.Internal().logAutoScreen(screenName, attrs, adoptPending)
        }
    }

    private fun logWrapperScreenEvent(
        screenName: String,
        adoptPending: Boolean,
        customAttributes: Map<String, String>?,
        targetActivity: Activity,
    ): String? {
        val instance = MParticle.getInstance() ?: return null
        if (instance.Internal().autoScreenTracker !== this) {
            return null
        }
        val attrs = HashMap<String, String>((customAttributes?.size ?: 0) + 1).apply {
            if (customAttributes != null) {
                for ((key, value) in customAttributes) {
                    if (key != "screen_view_id") {
                        this[key] = value
                    }
                }
            }
            this[IS_AUTO_PAGE_VIEW_KEY] = IS_AUTO_PAGE_VIEW_VALUE
        }
        return instance.Internal().logWrapperScreen(
            screenName,
            attrs,
            adoptPending,
            targetActivity,
            false,
        )
    }

    fun onWrapperContextInvalidated(hostActivity: Activity?) {
        if (hostActivity == null) {
            return
        }
        synchronized(this) {
            pruneWrapperHostRoutesLocked()
            val keysToClear = HashSet<String>()
            val pendingWrapper = pendingConfigChangeWrapperRoute
            val matchesPendingWrapper = pendingWrapper != null &&
                pendingWrapper.sourceActivityRef?.get() === hostActivity
            if (matchesPendingWrapper && pendingWrapper != null) {
                pendingWrapper.routeKey?.takeIf { it.isNotBlank() }?.let { keysToClear.add(it) }
                pendingWrapper.lastEmittedRouteKey?.takeIf { it.isNotBlank() }?.let { keysToClear.add(it) }
                pendingConfigChangeWrapperRoute = null
            }
            var hadEmittedHostWrapperRoute = false
            for (route in wrapperHostRoutes) {
                if (route.activityRef.get() === hostActivity) {
                    if (route.lastEmittedScreenViewId != null) {
                        hadEmittedHostWrapperRoute = true
                    }
                    route.routeKey?.takeIf { it.isNotBlank() }?.let { keysToClear.add(it) }
                    route.lastEmittedRouteKey?.takeIf { it.isNotBlank() }?.let { keysToClear.add(it) }
                }
            }
            removeWrapperHostRouteForActivityLocked(hostActivity)
            val pendingVisit = pendingConfigChangeVisit
            if (
                pendingVisit != null &&
                !pendingVisit.isBridgeClaim &&
                isWrapperVisit(pendingVisit.destinationIdentity) &&
                (
                    pendingVisit.resumedActivityRef?.get() === hostActivity ||
                        (
                            pendingVisit.resumedActivityRef == null &&
                                matchesPendingWrapper &&
                                pendingWrapper != null &&
                                pendingVisit.screenViewId == pendingWrapper.lastEmittedScreenViewId &&
                                pendingVisit.activityClassName == pendingWrapper.activityClassName &&
                                pendingVisit.taskId == pendingWrapper.taskId
                            )
                    )
            ) {
                pendingConfigChangeVisit = null
            }
            val paused = lastPausedActiveVisit
            if (
                paused != null &&
                !paused.isBridgeClaim &&
                isWrapperVisit(paused.destinationIdentity) &&
                paused.activityRef.get() === hostActivity
            ) {
                lastPausedActiveVisit = null
            }
            val skipped = skippedInterstitialReturnVisit
            if (
                skipped != null &&
                !skipped.isBridgeClaim &&
                isWrapperVisit(skipped.destinationIdentity) &&
                skipped.activityRef.get() === hostActivity
            ) {
                skippedInterstitialReturnVisit = null
            }
            val idIterator = wrapperRouteScreenViewIds.entries.iterator()
            while (idIterator.hasNext()) {
                val (key, entry) = idIterator.next()
                val owner = entry.ownerHostRef?.get()
                val ownedByHost = owner === hostActivity
                val ownerDeadOrFinishing = owner == null || owner.isFinishing || isActivityDestroyedNoPruneLocked(owner)
                val protectedByPendingRotation = owner != null &&
                    isPendingConfigChangeOwnerLocked(owner, key, entry.screenViewId)
                val staleKeyOwner = key in keysToClear && ownerDeadOrFinishing && !protectedByPendingRotation
                if (ownedByHost || staleKeyOwner) {
                    idIterator.remove()
                }
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(hostActivity)
            val clearHostVisit = hadEmittedHostWrapperRoute ||
                matchesPendingWrapper ||
                isWrapperVisit(activeVisit?.destinationIdentity)
            if (clearHostVisit && !hasActiveBridgeClaimLocked(hostActivity) && !hasActiveComposeClaimForActivityLocked(hostActivity)) {
                removeAutoLoggedVisitLocked(hostActivity)
                appStateManager.clearBoundScreenViewIdForActivity(hostActivity)
            }
        }
    }

    fun onWrapperRouteReported(screenName: String?, routeKey: String?, attributes: Map<String, String>?, hostActivity: Activity?) {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            Logger.debug("Ignoring wrapper route report: must be called on the main thread.")
            return
        }
        if (hostActivity == null) {
            Logger.debug("Ignoring wrapper route report: host Activity is required.")
            synchronized(this) { removeWrapperRouteScreenViewIdForHostLocked(routeKey, null) }
            return
        }
        if (screenName.isNullOrBlank() || screenName.length > Constants.LIMIT_ATTR_KEY || configManager.optedOut) {
            synchronized(this) {
                removeWrapperRouteScreenViewIdForHostLocked(
                    routeKey,
                    hostActivity,
                    allowStaleForeignOwnerRemoval = screenName.isNullOrBlank(),
                )
            }
            return
        }
        val attrsCopy = attributes?.takeIf { it.isNotEmpty() }?.let { HashMap(it) }
        handleWrapperRouteOnMainThread(screenName, routeKey, attrsCopy, hostActivity)
    }

    private fun handleWrapperRouteOnMainThread(screenName: String, routeKey: String?, attributes: Map<String, String>?, targetHost: Activity) {
        var shouldLogManualLatchWarning = false
        val emission: WrapperRouteEmission? = synchronized(this) {
            ensureManualLatchSynced()
            if (configManager.optedOut) {
                removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                return@synchronized null
            }
            pruneWrapperHostRoutesLocked()
            if (!isLiveWrapperCandidateLocked(targetHost)) {
                var preservedForConfigChange = false
                if (
                    !targetHost.isFinishing &&
                    isActivityDestroyedNoPruneLocked(targetHost) &&
                    !isWrapperHostActivityExcludedLocked(targetHost)
                ) {
                    val pendingWrapper = pendingConfigChangeWrapperRoute
                    if (
                        pendingWrapper != null &&
                        pendingWrapper.sourceActivityRef?.get() === targetHost &&
                        pendingWrapper.activityClassName == targetHost.javaClass.name &&
                        pendingWrapper.taskId == targetHost.taskId &&
                        (nowMs - pendingWrapper.capturedAtMs) in 0L..CONFIG_CHANGE_TTL_MS
                    ) {
                        val routeChanged =
                            pendingWrapper.lastEmittedRouteKey != routeKey ||
                                pendingWrapper.lastEmittedScreenName != screenName
                        pendingWrapper.routeChangedDuringConfigChange = routeChanged
                        pendingWrapper.screenName = screenName
                        pendingWrapper.routeKey = routeKey
                        pendingWrapper.attributes = attributes
                        preservedForConfigChange = !routeChanged
                    }
                }
                if (!preservedForConfigChange) {
                    removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                }
                return@synchronized null
            }
            if (isWrapperActivityBlockedLocked(targetHost)) {
                removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                return@synchronized null
            }
            if (pendingWrapperMissingRouteHostRef?.get() === targetHost) {
                cancelPendingWrapperMissingRouteWarningLocked()
            }
            val activeActivity = appStateManager.currentActivity?.get()
            val awaitingLateBridgeCarryOver = pendingConfigChangeVisit?.let { pending ->
                pending.isBridgeClaim &&
                    (nowMs - pending.capturedAtMs) in 0L..CONFIG_CHANGE_TTL_MS &&
                    (
                        pending.resumedActivityRef?.get() === targetHost ||
                            (
                                pending.resumedActivityRef == null &&
                                    pending.destinationIdentity != null &&
                                    pending.activityClassName == targetHost.javaClass.name &&
                                    pending.taskId == targetHost.taskId &&
                                    appStateManager.wasLastResumedActivityRecreated(targetHost)
                                )
                        )
            } == true
            if (!awaitingLateBridgeCarryOver) {
                cancelPendingActivityLocked(onlyForActivity = targetHost)
                cancelPendingNavLogLocked(onlyForActivity = targetHost)
                clearPendingNavigationForLocked(targetHost, 0)
            }
            val entry = putOrUpdateWrapperHostRouteLocked(targetHost, screenName, routeKey, attributes)
            if (awaitingLateBridgeCarryOver) {
                removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                return@synchronized null
            }
            if (activeActivity !== targetHost) {
                val unchangedRoute =
                    entry.lastEmittedRouteKey == routeKey &&
                        entry.lastEmittedScreenName == screenName &&
                        entry.lastEmittedScreenViewId != null
                if (!unchangedRoute) {
                    removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                }
                return@synchronized null
            }
            if (!isTrackingPermitted()) {
                val unchangedRoute =
                    entry.lastEmittedRouteKey == routeKey &&
                        entry.lastEmittedScreenName == screenName &&
                        entry.lastEmittedScreenViewId != null
                if (!unchangedRoute) {
                    removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                }
                return@synchronized null
            }
            if (manualScreenLoggingDetected) {
                if (!wrapperManualLatchWarningLogged) {
                    wrapperManualLatchWarningLogged = true
                    shouldLogManualLatchWarning = true
                }
                removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                return@synchronized null
            }
            if (AutoScreenSkipList.isRouteExcluded(screenName)) {
                clearAutoBoundVisitLocked(targetHost)
                removeWrapperRouteScreenViewIdForHostLocked(routeKey, targetHost)
                return@synchronized null
            }
            val liveBoundId = appStateManager.getBoundScreenViewIdForActivity(targetHost)
            val isDuplicate = entry.lastEmittedScreenViewId != null &&
                liveBoundId == entry.lastEmittedScreenViewId &&
                entry.lastEmittedRouteKey == routeKey &&
                entry.lastEmittedScreenName == screenName
            if (isDuplicate) {
                return@synchronized null
            }
            val adoptPending = entry.lastEmittedScreenViewId == null && getActiveAutoLoggedVisitLocked(targetHost) == null
            WrapperRouteEmission(
                entry = entry,
                screenName = screenName,
                routeKey = routeKey,
                attributes = attributes,
                adoptPending = adoptPending,
            )
        }
        if (shouldLogManualLatchWarning) {
            Logger.debug(WRAPPER_MANUAL_LATCH_WARNING)
            return
        }
        emission?.let { emitWrapperRoute(it) }
    }

    private fun emitWrapperRoute(emission: WrapperRouteEmission) {
        val targetActivity = emission.entry.activityRef.get()
        if (targetActivity == null) {
            synchronized(this) { removeWrapperRouteScreenViewIdForHostLocked(emission.routeKey, null) }
            return
        }
        if (targetActivity.isFinishing || synchronized(this) { isActivityDestroyedLocked(targetActivity) }) {
            synchronized(this) { removeWrapperRouteScreenViewIdForHostLocked(emission.routeKey, targetActivity) }
            return
        }
        val stillCurrent = synchronized(this) {
            wrapperHostRoutes.any { it === emission.entry } &&
                emission.entry.screenName == emission.screenName &&
                emission.entry.routeKey == emission.routeKey
        }
        if (!stillCurrent) {
            return
        }
        val screenViewId = logWrapperScreenEvent(
            screenName = emission.screenName,
            adoptPending = emission.adoptPending,
            customAttributes = emission.attributes,
            targetActivity = targetActivity,
        )
        if (screenViewId == null) {
            synchronized(this) { removeWrapperRouteScreenViewIdForHostLocked(emission.routeKey, targetActivity) }
            return
        }
        synchronized(this) {
            if (
                wrapperHostRoutes.any { it === emission.entry } &&
                emission.entry.screenName == emission.screenName &&
                emission.entry.routeKey == emission.routeKey
            ) {
                emission.entry.lastEmittedRouteKey = emission.routeKey
                emission.entry.lastEmittedScreenName = emission.screenName
                emission.entry.lastEmittedScreenViewId = screenViewId
                recordWrapperRouteScreenViewIdLocked(emission.routeKey, screenViewId, targetActivity)
                putAutoLoggedVisitLocked(
                    AutoActivityVisit(
                        WeakReference(targetActivity),
                        screenViewId,
                        buildWrapperRouteIdentity(emission.routeKey, emission.screenName),
                        emission.screenName,
                        0,
                    ),
                )
            } else {
                val supersededByNewerEmissionForSameKey =
                    wrapperHostRoutes.any { it === emission.entry } &&
                        emission.entry.lastEmittedRouteKey == emission.routeKey &&
                        emission.entry.lastEmittedScreenViewId != null &&
                        emission.entry.lastEmittedScreenViewId != screenViewId
                if (!supersededByNewerEmissionForSameKey) {
                    removeWrapperRouteScreenViewIdForHostLocked(emission.routeKey, targetActivity)
                }
                if (
                    wrapperHostRoutes.none { it === emission.entry } &&
                    appStateManager.getBoundScreenViewIdForActivity(targetActivity) == screenViewId
                ) {
                    appStateManager.clearBoundScreenViewIdForActivity(targetActivity)
                }
            }
        }
    }

    private fun logComposeClaimNow(
        activity: Activity?,
        claim: ComposeScreenClaim,
        adoptPending: Boolean,
        preservePending: Boolean = false,
        targetActivity: Activity? = null,
        explicitScreenViewId: String? = null,
        bindToActivity: Boolean = true,
    ): Boolean {
        val supersededVisit = activity?.let { target ->
            synchronized(this) {
                getActiveAutoLoggedVisitLocked(target)?.takeIf { it.controllerId != claim.controllerId }
            }
        }
        val attrs = try {
            claim.readAttributes()
        } catch (e: Exception) {
            Logger.warning(e, "Failed to read screen attributes provider")
            return false
        }
        val screenViewId = logAutoScreenEvent(
            screenName = claim.screenName,
            adoptPending = adoptPending,
            customAttributes = attrs,
            includeAutoPageViewAttribute = false,
            targetActivity = targetActivity,
            preservePending = preservePending,
            explicitScreenViewId = explicitScreenViewId,
            bindToActivity = bindToActivity,
        )
        if (screenViewId != null) {
            synchronized(this) {
                if (bindToActivity && composeScreenClaims.any { it === claim }) {
                    if (supersededVisit != null) {
                        claim.supersededControllerId = supersededVisit.controllerId
                        claim.supersededNavVisit = supersededVisit.controllerId != 0 &&
                            supersededVisit.destinationIdentity != null &&
                            !supersededVisit.destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX)
                    } else {
                        claim.supersededControllerId = 0
                        claim.supersededNavVisit = false
                    }
                    claim.logged = true
                    claim.screenViewId = screenViewId
                    claim.supersededByManualScreen = false
                    activity?.let { target ->
                        putAutoLoggedVisitLocked(
                            AutoActivityVisit(
                                WeakReference(target),
                                screenViewId,
                                claim.claimIdentity,
                                claim.screenName,
                                claim.controllerId,
                            ),
                        )
                    }
                }
            }
            return true
        }
        return false
    }

    fun onActivityPaused(activity: Activity?) {
        if (activity == null) {
            return
        }
        flushPendingNavLogs(onlyForActivity = activity, allowFinishing = true)
        synchronized(this) {
            cancelPendingActivityLocked(onlyForActivity = activity)
            if (pendingWrapperMissingRouteHostRef?.get() === activity) {
                cancelPendingWrapperMissingRouteWarningLocked()
            }
            val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
            if (!activity.isChangingConfigurations || !autoTrackingActive) {
                clearPendingConfigChangeForActivityLocked(activity)
            }
            if (!isActivitySkipped(activity) || (hasWrapperHostRouteLocked(activity) && !isWrapperActivityBlockedLocked(activity))) {
                val logged = getActiveAutoLoggedVisitLocked(activity)
                val bridgeClaim = if (logged == null && autoTrackingActive) getActiveBridgeClaimLocked(activity) else null
                val activeSessionId = currentActiveSessionId()
                if (logged != null && (autoTrackingActive || (isComposeClaimPermitted() && isComposeVisit(logged.destinationIdentity)))) {
                    lastPausedActiveVisit = SkippedInterstitialReturnVisit(
                        activityRef = WeakReference(activity),
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = logged.screenViewId,
                        destinationIdentity = logged.destinationIdentity,
                        screenName = logged.screenName,
                        controllerId = logged.controllerId,
                        sessionId = activeSessionId,
                        fragmentSlot = logged.fragmentSlot,
                    )
                } else if (bridgeClaim != null) {
                    lastPausedActiveVisit = SkippedInterstitialReturnVisit(
                        activityRef = WeakReference(activity),
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = bridgeClaim.screenViewId,
                        destinationIdentity = bridgeClaim.destinationIdentity,
                        screenName = "",
                        controllerId = bridgeClaim.controllerId,
                        sessionId = activeSessionId,
                        isBridgeClaim = true,
                    )
                }
            }
        }
        unregisterFragmentCallbacks(activity)
    }

    fun onActivityDestroyed(activity: Activity?) {
        if (activity == null) {
            return
        }
        flushPendingNavLogs(onlyForActivity = activity, allowFinishing = true)
        synchronized(this) {
            cancelPendingActivityLocked(onlyForActivity = activity)
            if (pendingWrapperMissingRouteHostRef?.get() === activity) {
                cancelPendingWrapperMissingRouteWarningLocked()
            }
            val priorPendingConfigChange = pendingConfigChangeVisit?.takeIf { it.resumedActivityRef?.get() === activity }
            clearPendingConfigChangeForActivityLocked(activity)
            if (lastPausedActiveVisit?.activityRef?.get() === activity) {
                lastPausedActiveVisit = null
            }
            val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
            val skipped = skippedInterstitialReturnVisit
            if (skipped != null && skipped.activityRef.get() === activity) {
                val canCarrySkipped = activity.isChangingConfigurations &&
                    (autoTrackingActive || (isComposeClaimPermitted() && isComposeVisit(skipped.destinationIdentity)))
                if (canCarrySkipped) {
                    skipped.destroyedForConfigChange = true
                } else {
                    skippedInterstitialReturnVisit = null
                }
            }
            if (activity.isChangingConfigurations) {
                val logged = getActiveAutoLoggedVisitLocked(activity)
                val bridgeClaim = if (logged == null && autoTrackingActive) getActiveBridgeClaimLocked(activity) else null
                if (
                    logged != null &&
                    (autoTrackingActive || (isComposeClaimPermitted() && isComposeVisit(logged.destinationIdentity)))
                ) {
                    pendingConfigChangeVisit = PendingConfigChangeVisit(
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = logged.screenViewId,
                        destinationIdentity = logged.destinationIdentity,
                        screenName = logged.screenName,
                        controllerId = logged.controllerId,
                        capturedAtMs = nowMs,
                        fragmentSlot = logged.fragmentSlot,
                    )
                } else if (bridgeClaim != null) {
                    pendingConfigChangeVisit = PendingConfigChangeVisit(
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = bridgeClaim.screenViewId,
                        destinationIdentity = bridgeClaim.destinationIdentity,
                        screenName = "",
                        controllerId = bridgeClaim.controllerId,
                        capturedAtMs = nowMs,
                        isBridgeClaim = true,
                    )
                } else if (
                    priorPendingConfigChange != null &&
                    priorPendingConfigChange.activityClassName == activity.javaClass.name &&
                    priorPendingConfigChange.taskId == activity.taskId &&
                    (nowMs - priorPendingConfigChange.capturedAtMs) in 0L..CONFIG_CHANGE_TTL_MS &&
                    autoTrackingActive
                ) {
                    priorPendingConfigChange.resumedActivityRef = null
                    pendingConfigChangeVisit = priorPendingConfigChange
                }
            }
            if (activity.isChangingConfigurations && !configManager.optedOut) {
                val existingWrapperRoute = findWrapperHostRouteLocked(activity)
                if (existingWrapperRoute != null) {
                    pendingConfigChangeWrapperRoute = PendingConfigChangeWrapperRoute(
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenName = existingWrapperRoute.screenName,
                        routeKey = existingWrapperRoute.routeKey,
                        attributes = existingWrapperRoute.attributes?.let { HashMap(it) },
                        lastEmittedRouteKey = existingWrapperRoute.lastEmittedRouteKey,
                        lastEmittedScreenName = existingWrapperRoute.lastEmittedScreenName,
                        lastEmittedScreenViewId = existingWrapperRoute.lastEmittedScreenViewId,
                        capturedAtMs = nowMs,
                        sourceActivityRef = WeakReference(activity),
                    )
                }
            }
            markActivityDestroyedLocked(activity)
            removeAutoLoggedVisitLocked(activity)
            removeBridgeClaimLocked(activity)
            removeComposeClaimsForActivityLocked(activity)
            removeComposeExclusionsForActivityLocked(activity)
            clearActivityExcludedNavRouteLocked(activity)
            removeWrapperHostRouteForActivityLocked(activity)
            clearPendingNavigationForLocked(activity, 0)
        }
        unregisterFragmentCallbacks(activity)
    }

    /**
     * Called when a genuine native manual `logScreen` (or unmarked legacy wrapper call) runs.
     * Cancels any pending 1-frame Activity claim and latches `manualScreenLoggingDetected` for the
     * current app version unless the SDK is currently opted out. Returns `null` so the caller mints
     * a new `screen_view_id` (or adopts a Stage 1 placement-first pending ID when no screen view
     * has logged yet) rather than reusing an automatic visit ID.
     */
    @Suppress("UNUSED_PARAMETER")
    @JvmOverloads
    fun onNativeManualScreenLogged(screenName: String?, callerScreenViewId: String?, willBindScreenViewId: Boolean = true): String? {
        if (configManager.optedOut) {
            return null
        }
        flushPendingNavLogs()
        var shouldNotify = false
        synchronized(this) {
            if (configManager.optedOut) {
                return@synchronized
            }
            ensureManualLatchSynced()
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked()
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
            pendingNavigationDestinations.clear()
            val activeActivity = appStateManager.currentActivity?.get()
            clearAllAutoBoundVisitsLocked(excludeActivity = if (willBindScreenViewId) activeActivity else null)
            bridgeOwnedClaims.clear()
            pruneComposeClaimsLocked()
            for (claim in composeScreenClaims) {
                val onActiveActivity = willBindScreenViewId && activeActivity != null && claim.activityRef?.get() === activeActivity
                claim.logged = onActiveActivity
                claim.screenViewId = null
                claim.supersededControllerId = 0
                claim.supersededNavVisit = false
                claim.supersededByManualScreen = onActiveActivity
            }
            resetWrapperRouteEmittedStateLocked()
            if (willBindScreenViewId && activeActivity != null) {
                removeAutoLoggedVisitLocked(activeActivity)
                getComposeExclusionStateLocked(activeActivity)?.let { exclState ->
                    exclState.suspendedBoundScreenViewId = null
                    exclState.suspendedBoundPlacementMinted = false
                    exclState.suspendedBoundFromExcludedRoute = false
                    exclState.suspendedPendingScreenViewId = null
                    exclState.hadManualOrBridgeScreenDuringExclusion = true
                }
                for (mark in excludedNavRouteMarks) {
                    if (mark.activityRef.get() === activeActivity) {
                        mark.suspendedBoundScreenViewId = null
                        mark.suspendedBoundPlacementMinted = false
                        mark.suspendedPendingScreenViewId = null
                        mark.hadManualOrBridgeScreenDuringExclusion = true
                    }
                }
            }
            if (!manualScreenLoggingDetected) {
                manualScreenLoggingDetected = true
                val editor = preferences.edit().putBoolean(KEY_HAS_MANUAL_SCREEN_VIEWS, true)
                val currentVersion = resolveAppVersion()
                if (currentVersion != null) {
                    editor.putString(KEY_MANUAL_LATCH_APP_VERSION, currentVersion)
                }
                editor.apply()
            }
            shouldNotify = true
        }
        if (shouldNotify) {
            notifyAutoScreenEnabledListenersIfChanged()
        }
        return null
    }

    /**
     * Called when a WebView bridge page view runs. Cancels any pending 1-frame Activity claim
     * without setting the native manual latch.
     */
    @JvmOverloads
    fun onBridgeScreenLogged(willBindScreenViewId: Boolean = true) {
        flushPendingNavLogs()
        synchronized(this) {
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked()
            val activeActivity = appStateManager.currentActivity?.get()
            if (activeActivity != null) {
                clearPendingConfigChangeForActivityLocked(activeActivity)
                if (willBindScreenViewId) {
                    removeAutoLoggedVisitLocked(activeActivity)
                    getComposeExclusionStateLocked(activeActivity)?.let { exclState ->
                        exclState.suspendedBoundScreenViewId = null
                        exclState.suspendedBoundPlacementMinted = false
                        exclState.suspendedBoundFromExcludedRoute = false
                        exclState.suspendedPendingScreenViewId = null
                        exclState.hadManualOrBridgeScreenDuringExclusion = true
                    }
                    for (mark in excludedNavRouteMarks) {
                        if (mark.activityRef.get() === activeActivity) {
                            mark.suspendedBoundScreenViewId = null
                            mark.suspendedBoundPlacementMinted = false
                            mark.suspendedPendingScreenViewId = null
                            mark.hadManualOrBridgeScreenDuringExclusion = true
                        }
                    }
                } else {
                    clearAutoBoundVisitLocked(activeActivity)
                }
            }
        }
    }

    fun onBridgeScreenViewIdBound(screenViewId: String) {
        val activeActivity = appStateManager.currentActivity?.get() ?: return
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            val destState = querySingleNavigationController(activeActivity) as? SingleControllerState.Destination
            synchronized(this) {
                if (
                    appStateManager.currentActivity?.get() === activeActivity &&
                    appStateManager.getBoundScreenViewIdForActivity(activeActivity) == screenViewId
                ) {
                    putBridgeClaimLocked(
                        activeActivity,
                        screenViewId,
                        destState?.destinationIdentity,
                        destState?.controllerId ?: 0,
                    )
                }
            }
            return
        }
        var shouldRefineOnMainThread = false
        synchronized(this) {
            if (
                appStateManager.currentActivity?.get() === activeActivity &&
                appStateManager.getBoundScreenViewIdForActivity(activeActivity) == screenViewId
            ) {
                putBridgeClaimLocked(activeActivity, screenViewId, null, 0)
                shouldRefineOnMainThread = true
            }
        }
        if (shouldRefineOnMainThread) {
            val activityRef = WeakReference(activeActivity)
            postToMainThread(
                Runnable {
                    val target = activityRef.get() ?: return@Runnable
                    val destState = querySingleNavigationController(target) as? SingleControllerState.Destination
                    synchronized(this) {
                        if (
                            appStateManager.getBoundScreenViewIdForActivity(target) == screenViewId &&
                            getActiveBridgeClaimLocked(target)?.screenViewId == screenViewId
                        ) {
                            putBridgeClaimLocked(
                                target,
                                screenViewId,
                                destState?.destinationIdentity,
                                destState?.controllerId ?: 0,
                            )
                        }
                    }
                },
            )
        }
    }

    internal fun clearPendingNavigation(activity: Activity?, controllerId: Int) {
        var visitToRelog: AutoActivityVisit? = null
        var composeClaimToRelog: ComposeScreenClaim? = null
        val visibleEntriesToFlush = ArrayList<PendingNavLog>()
        synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
            val iterator = pendingNavLogs.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val entryActivity = entry.activityRef.get()
                val matchesActivity = activity == null || entryActivity == null || entryActivity === activity
                val matchesController = controllerId == 0 || entry.controllerId == controllerId
                if (matchesActivity && matchesController && entry.remainingFrames < entry.initialFrames) {
                    if (entryActivity != null) {
                        visibleEntriesToFlush.add(entry)
                    }
                    iterator.remove()
                }
            }
            if (pendingNavLogs.isEmpty()) {
                val pending = pendingNavLogRunnable
                if (pending != null) {
                    pendingNavLogRunnable = null
                    cancelPendingNavScheduleLocked(pending)
                }
            }
            val cancelled = cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = controllerId)
            val displaced = if (visibleEntriesToFlush.isNotEmpty()) {
                visibleEntriesToFlush.first().displacedVisit
            } else {
                cancelled.displacedVisit
            }
            val displacedBridge = if (visibleEntriesToFlush.isNotEmpty()) {
                visibleEntriesToFlush.first().displacedBridgeClaim
            } else {
                cancelled.displacedBridgeClaim
            }
            if (
                visibleEntriesToFlush.isEmpty() &&
                activity != null &&
                !activity.isFinishing &&
                isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
                !isActivitySkipped(activity) &&
                appStateManager.currentActivity?.get() === activity &&
                getActiveAutoLoggedVisitLocked(activity) == null &&
                !hasActiveBridgeClaimLocked(activity) &&
                !hasPendingNavLogForActivityLocked(activity)
            ) {
                if (displaced != null && displaced.activityRef.get() === activity) {
                    if (appStateManager.getBoundScreenViewIdForActivity(activity) == null) {
                        appStateManager.carryOverConfigChangeScreenViewId(activity, displaced.screenViewId)
                        putAutoLoggedVisitLocked(displaced)
                    } else {
                        visitToRelog = displaced
                        composeClaimToRelog = composeScreenClaims.firstOrNull { it.controllerId == displaced.controllerId }
                    }
                } else if (displacedBridge != null && displacedBridge.activityRef.get() === activity) {
                    if (appStateManager.getBoundScreenViewIdForActivity(activity) == null) {
                        appStateManager.carryOverConfigChangeScreenViewId(activity, displacedBridge.screenViewId)
                        putBridgeClaimLocked(
                            activity,
                            displacedBridge.screenViewId,
                            displacedBridge.destinationIdentity,
                            displacedBridge.controllerId,
                        )
                    }
                }
            } else if (
                visibleEntriesToFlush.isNotEmpty() &&
                activity != null &&
                !activity.isFinishing &&
                isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
                !isActivitySkipped(activity) &&
                appStateManager.currentActivity?.get() === activity &&
                displaced != null &&
                displaced.activityRef.get() === activity
            ) {
                visitToRelog = displaced
                composeClaimToRelog = composeScreenClaims.firstOrNull { it.controllerId == displaced.controllerId }
            }
        }
        if (visibleEntriesToFlush.isNotEmpty()) {
            flushPendingNavLogEntries(
                visibleEntriesToFlush,
                allowAdoptPendingOnLast = visitToRelog == null,
                allowFinishing = true,
                invokeOnLogged = visitToRelog == null,
            )
        }
        val relog = visitToRelog ?: return
        val target = activity ?: return
        val claim = composeClaimToRelog
        if (claim != null) {
            logComposeClaimNow(target, claim, adoptPending = true)
        } else {
            val isComposeVisit = relog.destinationIdentity?.startsWith(COMPOSE_IDENTITY_PREFIX) == true
            val screenViewId = logAutoScreenEvent(
                screenName = relog.screenName,
                adoptPending = true,
                includeAutoPageViewAttribute = !isComposeVisit,
            )
            if (screenViewId != null) {
                synchronized(this) {
                    putAutoLoggedVisitLocked(
                        AutoActivityVisit(
                            WeakReference(target),
                            screenViewId,
                            relog.destinationIdentity,
                            relog.screenName,
                            relog.controllerId,
                        ),
                    )
                }
            }
        }
    }

    internal fun onNavigationControllerUntracked(activity: Activity?, controllerId: Int) {
        if (activity != null) {
            flushPendingNavLogs(onlyForActivity = activity, onlyForControllerId = controllerId, allowFinishing = true)
        }
        var reevaluateTarget: Activity? = null
        synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
            cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = controllerId)
            if (activity != null) {
                ensureManualLatchSynced()
                val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
                val removedMark = clearExcludedNavRouteAndRestoreSuspendedLocked(activity, controllerId)
                if (!autoTrackingActive && removedMark && shouldReevaluateMountedComposeClaimLocked(activity)) {
                    reevaluateTarget = activity
                }
            }
            if (activity != null && !activity.isChangingConfigurations && isTrackingPermitted() && !manualScreenLoggingDetected) {
                clearAutoBoundVisitLocked(activity, controllerId)
            }
        }
        reevaluateTarget?.let { scheduleMountedComposeClaimReevaluation(it) }
    }

    /**
     * Called when a Navigation destination has no resolvable name or exceeds the screen name limit.
     * Returns `true` when tracking is active and suppression was applied (so the bridge can
     * advance `lastBackStackEntryId`), or `false` when tracking is off or manual-latched.
     */
    internal fun onNavigationDestinationSuppressed(activity: Activity?, controllerId: Int = 0, clearOnlyOwnVisit: Boolean = false): Boolean {
        if (activity == null) {
            return false
        }
        flushPendingNavLogs(onlyForActivity = activity)
        var reevaluateTarget: Activity? = null
        val suppressed = synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
            cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = controllerId)
            val removedMark = clearExcludedNavRouteAndRestoreSuspendedLocked(activity, controllerId)
            removeBridgeClaimLocked(activity)
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                if (removedMark && shouldReevaluateMountedComposeClaimLocked(activity)) {
                    reevaluateTarget = activity
                }
                return@synchronized false
            }
            clearPendingConfigChangeForActivityLocked(activity)
            cancelPendingActivityLocked(onlyForActivity = activity)
            clearAutoBoundVisitLocked(activity, if (clearOnlyOwnVisit) controllerId else 0)
            true
        }
        reevaluateTarget?.let { scheduleMountedComposeClaimReevaluation(it) }
        return suppressed
    }

    internal fun hasStaleExcludedNavRouteMark(activity: Activity?, controllerId: Int, entryId: String?, screenName: String?): Boolean {
        if (activity == null) {
            return false
        }
        val routeStillExcluded =
            !screenName.isNullOrBlank() &&
                screenName.length <= Constants.LIMIT_ATTR_KEY &&
                AutoScreenSkipList.isRouteExcluded(screenName)
        return synchronized(this) {
            val mark = findExcludedNavRouteMarkLocked(activity, controllerId) ?: return@synchronized false
            !routeStillExcluded || mark.destinationEntryId != entryId
        }
    }

    internal fun activeBridgeClaimId(activity: Activity?): String? {
        if (activity == null) {
            return null
        }
        return synchronized(this) {
            getActiveBridgeClaimLocked(activity)?.screenViewId
        }
    }

    /**
     * Outcome returned to `NavigationScreenBridge`:
     * - `true`: screen view was carried over or immediately suppressed/excluded while tracking is
     *   enabled, so the bridge should advance `lastBackStackEntryId`.
     * - `false`: tracking is off, manual-latched, host Activity is not yet resumed, or route
     *   logging was deferred (two Choreographer frames for Compose destinations, one frame for
     *   Fragment destinations) so destination-scoped Compose `TrackScreen` claims and
     *   `ExcludeFromScreenTracking` exclusions can take effect first (`onLogged` is invoked once
     *   the deferred destination is logged, superseded by a Compose claim, or suppressed).
     */
    internal fun onNavigationDestinationChanged(
        activity: Activity?,
        screenName: String?,
        destinationIdentity: String,
        controllerId: Int = 0,
        deferredPriorBridgeClaimId: String? = null,
        isDeferredReplay: Boolean = false,
        destinationOwner: Any? = null,
        requiresExactDestinationOwner: Boolean = true,
        destinationEntryId: String? = null,
        destinationController: Any? = null,
        destinationClassName: String? = null,
        isDialogDestination: Boolean = false,
        onLogged: (() -> Unit)? = null,
    ): Boolean {
        if (screenName.isNullOrBlank() || destinationIdentity.isBlank()) {
            return false
        }
        if (screenName.length > Constants.LIMIT_ATTR_KEY) {
            return onNavigationDestinationSuppressed(activity, controllerId)
        }
        if (activity != null && AutoScreenSkipList.isRouteExcluded(screenName)) {
            flushPendingNavLogs(onlyForActivity = activity)
        }
        val allowLooseFragmentOwner = activity?.let { allowsLooseFragmentOwner(it) } ?: true
        var reevaluateTarget: Activity? = null
        val runnableToSchedule: Runnable? = synchronized(this) {
            val resolved = activity ?: return@synchronized null
            clearPendingNavigationForLocked(resolved, controllerId)
            if (isDeferredReplay) {
                val activeClaim = getActiveBridgeClaimLocked(resolved)
                if (activeClaim != null &&
                    (
                        activeClaim.screenViewId != deferredPriorBridgeClaimId ||
                            activeClaim.destinationIdentity == destinationIdentity
                        )
                ) {
                    return true
                }
            }
            val displacedBridgeClaim = getActiveBridgeClaimLocked(resolved)?.takeIf {
                it.destinationIdentity != destinationIdentity
            }
            invalidateBridgeClaimForDestinationChangeLocked(resolved, destinationIdentity)
            ensureManualLatchSynced()
            val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
            val routeExcluded = AutoScreenSkipList.isRouteExcluded(screenName)
            if (!autoTrackingActive) {
                if (isComposeClaimPermitted()) {
                    if (routeExcluded) {
                        establishExcludedNavRouteLocked(
                            resolved = resolved,
                            controllerId = controllerId,
                            destinationOwner = destinationOwner,
                            requiresExactDestinationOwner = requiresExactDestinationOwner,
                            destinationEntryId = destinationEntryId,
                            destinationController = destinationController,
                            destinationClassName = destinationClassName,
                            isDialogDestination = isDialogDestination,
                            allowLooseFragmentOwner = allowLooseFragmentOwner,
                        )
                    } else {
                        val removedMark = clearExcludedNavRouteAndRestoreSuspendedLocked(resolved, controllerId)
                        if (removedMark && shouldReevaluateMountedComposeClaimLocked(resolved)) {
                            reevaluateTarget = resolved
                        }
                    }
                }
                return@synchronized null
            }
            cancelPendingActivityLocked(onlyForActivity = resolved)
            val skipReason = classifyActivitySkipLocked(resolved)
            if (skipReason != AutoScreenSkipList.ActivitySkipReason.NONE || routeExcluded) {
                if (routeExcluded) {
                    markActivityOnExcludedNavRouteLocked(
                        resolved,
                        controllerId,
                        destinationOwner,
                        requiresExactDestinationOwner,
                        destinationEntryId,
                        destinationController,
                        destinationClassName,
                        isDialogDestination,
                    )
                    markClaimsOwnedByExcludedNavRouteLocked(resolved)
                } else {
                    clearActivityExcludedNavRouteLocked(resolved, controllerId)
                }
                cancelPendingNavLogLocked(onlyForActivity = resolved)
                clearPendingConfigChangeForActivityLocked(resolved)
                val shouldClearReturnState =
                    skipReason == AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER ||
                        (skipReason == AutoScreenSkipList.ActivitySkipReason.NONE && routeExcluded)
                if (shouldClearReturnState) {
                    if (lastPausedActiveVisit?.activityRef?.get() === resolved || appStateManager.currentActivity?.get() === resolved) {
                        lastPausedActiveVisit = null
                    }
                    if (skippedInterstitialReturnVisit?.activityRef?.get() === resolved || appStateManager.currentActivity?.get() === resolved) {
                        skippedInterstitialReturnVisit = null
                    }
                }
                clearAutoBoundVisitLocked(resolved)
                if (shouldClearReturnState) {
                    appStateManager.clearBoundScreenViewIdForActivity(resolved)
                }
                return true
            }
            clearActivityExcludedNavRouteLocked(resolved, controllerId)
            if (appStateManager.currentActivity?.get() !== resolved) {
                putPendingNavigationLocked(
                    PendingNavigationDestination(
                        WeakReference(resolved),
                        controllerId,
                        screenName,
                        destinationIdentity,
                        onLogged,
                    ),
                )
                return false
            }
            if (tryCarryOverNavigationConfigChangeLocked(resolved, destinationIdentity, screenName, controllerId)) {
                return true
            }
            val activeVisit = getActiveAutoLoggedVisitLocked(resolved)
            val activeClaim = if (
                activeVisit != null &&
                isComposeVisit(activeVisit.destinationIdentity) &&
                pendingNavLogs.none { it.activityRef.get() === resolved }
            ) {
                findMatchingMountedComposeClaimForDestinationLocked(
                    activity = resolved,
                    destinationOwner = destinationOwner,
                    requiresExactDestinationOwner = requiresExactDestinationOwner,
                    destinationEntryId = destinationEntryId,
                    destinationController = destinationController,
                    destinationClassName = destinationClassName,
                    isDialogDestination = isDialogDestination,
                    onlyClaimControllerId = activeVisit.controllerId,
                )
            } else {
                null
            }
            if (
                activeClaim != null &&
                activeClaim.logged &&
                activeClaim.screenViewId == activeVisit?.screenViewId &&
                activeClaim.claimIdentity == activeVisit?.destinationIdentity
            ) {
                return true
            }
            val lastQueuedForController = pendingNavLogs.lastOrNull {
                it.activityRef.get() === resolved && it.controllerId == controllerId
            }
            if (lastQueuedForController != null && lastQueuedForController.destinationIdentity == destinationIdentity) {
                return false
            }
            // Preserve any placement ID minted for an earlier still-queued destination before
            // clearing the Activity's bound/pending ID for this new destination.
            val previousQueuedForActivity = pendingNavLogs.lastOrNull { it.activityRef.get() === resolved }
            if (
                previousQueuedForActivity != null &&
                previousQueuedForActivity.capturedPendingScreenViewId == null &&
                canAdoptPendingReservationLocked(
                    resolved,
                    previousQueuedForActivity.controllerId,
                    claimDestinationIdentity = previousQueuedForActivity.destinationIdentity,
                )
            ) {
                previousQueuedForActivity.capturedPendingScreenViewId =
                    appStateManager.takePendingScreenViewIdForActivity(resolved)
            }
            // Clear the previous route's bound ID and any stale pending placement ID now so a
            // placement requested immediately after navigate() mints a fresh pending ID that the
            // deferred destination (or its TrackScreen claim) adopts once settled.
            // Retain a pending reservation owned by this exact non-zero controller and destination
            // entry (for both deferred replays and FragmentManager-first system Back commits) by
            // checking it before clearAutoBoundVisitLocked clears pendingScreenViewId.
            // Save the displaced visit on the queued entry so an immediate same-frame popBackStack
            // back to the already-logged route can restore its binding without losing screen_view_id.
            val displacedVisit = getActiveAutoLoggedVisitLocked(resolved)
            val preserveExactReservation = canAdoptPendingReservationLocked(
                resolved,
                controllerId,
                requireExactController = true,
                claimDestinationIdentity = destinationIdentity,
            )
            if (preserveExactReservation) {
                removeAutoLoggedVisitLocked(resolved)
                appStateManager.clearBoundScreenViewIdForActivity(resolved, clearPending = false)
            } else {
                clearAutoBoundVisitLocked(resolved)
                appStateManager.clearBoundScreenViewIdForActivity(resolved)
            }
            val settleFrames = if (requiresExactDestinationOwner) {
                NAV_SETTLE_FRAMES
            } else {
                1
            }
            pendingNavLogs.add(
                PendingNavLog(
                    activityRef = WeakReference(resolved),
                    controllerId = controllerId,
                    screenName = screenName,
                    destinationIdentity = destinationIdentity,
                    onLogged = onLogged,
                    destinationOwnerRef = destinationOwner?.let { WeakReference(it) },
                    requiresExactDestinationOwner = requiresExactDestinationOwner,
                    destinationEntryId = destinationEntryId,
                    destinationControllerRef = destinationController?.let { WeakReference(it) },
                    destinationClassName = destinationClassName,
                    isDialogDestination = isDialogDestination,
                    displacedVisit = displacedVisit,
                    displacedBridgeClaim = displacedBridgeClaim,
                    initialFrames = settleFrames,
                ),
            )
            if (pendingNavLogRunnable != null) {
                null
            } else {
                lateinit var runnable: Runnable
                runnable = Runnable { evaluatePendingNavigationLogs(runnable) }
                pendingNavLogRunnable = runnable
                runnable
            }
        }
        reevaluateTarget?.let { scheduleMountedComposeClaimReevaluation(it) }
        if (runnableToSchedule != null) {
            postNavNextFrame(runnableToSchedule)
        }
        return false
    }

    private fun evaluatePendingNavigationLogs(expectedRunnable: Runnable) {
        var nextRunnable: Runnable? = null
        var hasRemainingForAny = false
        val entries: List<PendingNavLog> = synchronized(this) {
            if (pendingNavLogRunnable !== expectedRunnable) {
                return
            }
            pendingNavLogRunnable = null
            if (pendingNavLogs.isEmpty()) {
                return
            }
            val ready = ArrayList<PendingNavLog>()
            var blockedByUnready = false
            val iterator = pendingNavLogs.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!blockedByUnready && entry.remainingFrames <= 1) {
                    ready.add(entry)
                    iterator.remove()
                } else {
                    blockedByUnready = true
                    if (entry.remainingFrames > 1) {
                        entry.remainingFrames -= 1
                    }
                }
            }
            if (pendingNavLogs.isNotEmpty()) {
                hasRemainingForAny = true
                lateinit var runnable: Runnable
                runnable = Runnable { evaluatePendingNavigationLogs(runnable) }
                pendingNavLogRunnable = runnable
                nextRunnable = runnable
            }
            ready
        }
        if (nextRunnable != null) {
            postNavNextFrame(nextRunnable!!)
        }
        if (entries.isNotEmpty()) {
            flushPendingNavLogEntries(
                entries,
                allowAdoptPendingOnLast = !hasRemainingForAny,
                allowFinishing = true,
            )
        }
    }

    private fun flushPendingNavLogEntries(
        entries: List<PendingNavLog>,
        allowAdoptPendingOnLast: Boolean,
        allowFinishing: Boolean = false,
        preservePendingOnNonAdopt: Boolean = true,
        invokeOnLogged: Boolean = true,
    ) {
        for (i in entries.indices) {
            val entry = entries[i]
            val isLastForActivity = allowAdoptPendingOnLast &&
                (i == entries.lastIndex || entries.subList(i + 1, entries.size).none { it.activityRef.get() === entry.activityRef.get() })
            var shouldAdvanceOnly = false
            val target: Activity? = synchronized(this) {
                val candidate = entry.activityRef.get() ?: return@synchronized null
                if (!allowFinishing && candidate.isFinishing) {
                    return@synchronized null
                }
                ensureManualLatchSynced()
                if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                    return@synchronized null
                }
                if (!allowFinishing && appStateManager.currentActivity?.get() !== candidate) {
                    return@synchronized null
                }
                val skipReason = classifyActivitySkipLocked(candidate)
                val routeExcluded = AutoScreenSkipList.isRouteExcluded(entry.screenName)
                if (skipReason != AutoScreenSkipList.ActivitySkipReason.NONE || routeExcluded) {
                    clearPendingConfigChangeForActivityLocked(candidate)
                    val shouldClearReturnState =
                        skipReason == AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER ||
                            (skipReason == AutoScreenSkipList.ActivitySkipReason.NONE && routeExcluded)
                    if (shouldClearReturnState) {
                        if (lastPausedActiveVisit?.activityRef?.get() === candidate || appStateManager.currentActivity?.get() === candidate) {
                            lastPausedActiveVisit = null
                        }
                        if (
                            skippedInterstitialReturnVisit?.activityRef?.get() === candidate ||
                            appStateManager.currentActivity?.get() === candidate
                        ) {
                            skippedInterstitialReturnVisit = null
                        }
                    }
                    clearAutoBoundVisitLocked(candidate)
                    if (shouldClearReturnState) {
                        val isLastEntryForCandidate = i == entries.lastIndex ||
                            entries.subList(i + 1, entries.size).none { it.activityRef.get() === candidate }
                        val hasNewerQueuedForCandidate = pendingNavLogs.any { it.activityRef.get() === candidate }
                        if (isLastEntryForCandidate && !hasNewerQueuedForCandidate) {
                            appStateManager.clearBoundScreenViewIdForActivity(candidate)
                        }
                    }
                    shouldAdvanceOnly = true
                    return@synchronized null
                }
                if (hasActiveBridgeClaimLocked(candidate, entry.destinationIdentity)) {
                    shouldAdvanceOnly = true
                    return@synchronized null
                }
                if (getActiveAutoLoggedVisitLocked(candidate)?.destinationIdentity == entry.destinationIdentity) {
                    shouldAdvanceOnly = true
                    return@synchronized null
                }
                if (tryCarryOverNavigationConfigChangeLocked(candidate, entry.destinationIdentity, entry.screenName, entry.controllerId)) {
                    shouldAdvanceOnly = true
                    return@synchronized null
                }
                candidate
            }
            if (shouldAdvanceOnly) {
                if (invokeOnLogged) {
                    entry.onLogged?.invoke()
                }
                continue
            }
            if (target == null) {
                continue
            }
            val targetForBinding = if (appStateManager.currentActivity?.get() === target) null else target
            val capturedId = entry.capturedPendingScreenViewId
            val effectiveAdopt = capturedId == null &&
                isLastForActivity &&
                synchronized(this) {
                    canAdoptPendingReservationLocked(
                        target,
                        entry.controllerId,
                        claimDestinationIdentity = entry.destinationIdentity,
                    )
                }
            val matchingClaim = synchronized(this) {
                findMatchingMountedComposeClaimForDestinationLocked(
                    activity = target,
                    destinationOwner = entry.destinationOwnerRef?.get(),
                    requiresExactDestinationOwner = entry.requiresExactDestinationOwner,
                    destinationEntryId = entry.destinationEntryId,
                    destinationController = entry.destinationControllerRef?.get(),
                    destinationClassName = entry.destinationClassName,
                    isDialogDestination = entry.isDialogDestination,
                )
            }
            if (matchingClaim != null) {
                val logged = logComposeClaimNow(
                    activity = target,
                    claim = matchingClaim,
                    adoptPending = effectiveAdopt,
                    preservePending = preservePendingOnNonAdopt && !isLastForActivity,
                    targetActivity = targetForBinding,
                    explicitScreenViewId = capturedId,
                    bindToActivity = isLastForActivity,
                )
                if (logged) {
                    if (invokeOnLogged) {
                        entry.onLogged?.invoke()
                    }
                    continue
                }
            }
            val screenViewId = logAutoScreenEvent(
                screenName = entry.screenName,
                adoptPending = effectiveAdopt,
                targetActivity = targetForBinding,
                preservePending = preservePendingOnNonAdopt && !isLastForActivity,
                explicitScreenViewId = capturedId,
                bindToActivity = isLastForActivity,
            )
            if (screenViewId != null) {
                synchronized(this) {
                    putAutoLoggedVisitLocked(
                        AutoActivityVisit(
                            WeakReference(target),
                            screenViewId,
                            entry.destinationIdentity,
                            entry.screenName,
                            entry.controllerId,
                        ),
                    )
                }
                if (invokeOnLogged) {
                    entry.onLogged?.invoke()
                }
            }
        }
    }

    /**
     * Claims a visible Jetpack Compose screen surface without setting `manualScreenLoggingDetected`
     * or adding `is_auto_page_view=true`. Compose claims continue to log when `AutoLogPageView` is
     * off or after the manual switch-off latch is set, while still respecting SDK opt-out. Returns
     * `true` if a screen view was logged or carried over across a configuration change for this
     * claim.
     */
    fun onComposeScreenClaimed(
        activity: Activity?,
        claimToken: Any,
        screenName: String?,
        attributes: Map<String, String>? = null,
        id: Any? = null,
        attributesProvider: (() -> Map<String, String>?)? = null,
        owner: Any? = null,
    ): Boolean {
        if (screenName.isNullOrBlank() || screenName.length > Constants.LIMIT_ATTR_KEY) {
            return false
        }
        val attrsSnapshot = if (attributesProvider == null) {
            attributes?.takeIf { it.isNotEmpty() }?.let { HashMap(it) }
        } else {
            null
        }
        val effectiveProvider: () -> Map<String, String>? = attributesProvider ?: { attrsSnapshot }
        val claimIdentity = buildComposeClaimIdentity(screenName, id)
        val controllerId = nextComposeClaimControllerId()
        val preResolvedActivity = activity ?: appStateManager.currentActivity?.get()
        if (preResolvedActivity != null && isComposeClaimPermitted()) {
            refreshExcludedNavRouteMarksFromBridge(preResolvedActivity)
        }
        val allowLooseFragmentOwner = preResolvedActivity?.let { allowsLooseFragmentOwner(it) } ?: true
        val claimNavControllerId = preResolvedActivity?.let { resolveNavControllerIdForClaim(it, owner) } ?: 0
        var resolvedActivity: Activity? = null
        var adoptPending = false
        var preservePending = false
        var earlierPendingNavLogs: List<PendingNavLog> = emptyList()
        var supersededNavOnLogged: (() -> Unit)? = null
        var carriedOver = false
        lateinit var claim: ComposeScreenClaim
        val shouldLogNow: Boolean = synchronized(this) {
            pruneComposeClaimsLocked()
            resolvedActivity = activity ?: appStateManager.currentActivity?.get()
            val iterator = composeScreenClaims.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().claimToken === claimToken) {
                    iterator.remove()
                }
            }
            claim = ComposeScreenClaim(
                claimToken = claimToken,
                controllerId = controllerId,
                activityRef = resolvedActivity?.let { WeakReference(it) },
                screenName = screenName,
                attributesProvider = effectiveProvider,
                claimIdentity = claimIdentity,
                ownerRef = owner?.let { WeakReference(it) },
                sequence = ++nextComposeSequence,
            )
            composeScreenClaims.add(claim)
            val target = resolvedActivity
            if (target != null) {
                cancelPendingActivityLocked(onlyForActivity = target)
            }
            ensureManualLatchSynced()
            if (!isComposeClaimPermitted()) {
                if (target != null) {
                    cancelPendingNavLogLocked(onlyForActivity = target)
                }
                return@synchronized false
            }
            if (target != null) {
                if (target.isFinishing || isActivitySkipped(target)) {
                    if (hasActiveComposeExclusionForActivityLocked(target)) {
                        val exclState = getComposeExclusionStateLocked(target)
                        if (exclState != null && !exclState.outgoingReservationClearedForIncomingClaim) {
                            exclState.outgoingReservationClearedForIncomingClaim = true
                            val currentPendingId = appStateManager.peekPendingScreenViewIdForActivity(target)
                            if (currentPendingId != null && currentPendingId != exclState.priorPendingScreenViewId) {
                                val excludedPendingId = appStateManager.takePendingScreenViewIdForActivity(target)
                                if (excludedPendingId != null && appStateManager.getBoundScreenViewIdForActivity(target) == excludedPendingId) {
                                    appStateManager.clearBoundScreenViewIdForActivity(target)
                                }
                            } else if (
                                currentPendingId == null &&
                                !exclState.hadManualOrBridgeScreenDuringExclusion &&
                                getActiveAutoLoggedVisitLocked(target) == null
                            ) {
                                val residualBoundId = appStateManager.getBoundScreenViewIdForActivity(target)
                                if (residualBoundId != null && residualBoundId != exclState.priorPendingScreenViewId) {
                                    appStateManager.clearBoundScreenViewIdForActivity(target)
                                }
                            }
                        }
                    }
                    cancelPendingNavLogLocked(onlyForActivity = target)
                    clearPendingConfigChangeForActivityLocked(target)
                    clearAutoBoundVisitLocked(target)
                    return@synchronized false
                }
                if (isComposeClaimOnExcludedNavRouteLocked(target, owner, allowLooseFragmentOwner)) {
                    if (isComposeClaimOwnedByExcludedNavRouteLocked(target, owner, allowUnmatchedFragmentTagFallback = true)) {
                        claim.rejectedForExcludedNavRoute = true
                    }
                    clearExcludedOwnerVisitLocked(target, owner, allowLooseFragmentOwner, claim.controllerId)
                    return@synchronized false
                }
                if (appStateManager.currentActivity?.get() !== target) {
                    return@synchronized false
                }
                if (hasActiveBridgeClaimLocked(target)) {
                    return@synchronized false
                }
                val poppedNav = popPendingNavLogsForComposeLocked(
                    activity = target,
                    owner = owner,
                )
                earlierPendingNavLogs = poppedNav.earlier
                supersededNavOnLogged = poppedNav.onLogged
                val effectiveClaimNavControllerId = if (poppedNav.controllerId != 0) poppedNav.controllerId else claimNavControllerId
                val hasUnmatchedPendingNav = hasPendingNavLogForActivityLocked(target)
                if (tryCarryOverNavigationConfigChangeLocked(target, claimIdentity, screenName, controllerId)) {
                    claim.logged = true
                    claim.screenViewId = appStateManager.getBoundScreenViewIdForActivity(target)
                    carriedOver = true
                    return@synchronized false
                }
                clearPendingConfigChangeForActivityLocked(target)
                adoptPending = !hasUnmatchedPendingNav &&
                    getActiveAutoLoggedVisitLocked(target) == null &&
                    canAdoptPendingReservationLocked(target, effectiveClaimNavControllerId)
                preservePending = hasUnmatchedPendingNav
            }
            true
        }
        if (earlierPendingNavLogs.isNotEmpty()) {
            flushPendingNavLogEntries(
                earlierPendingNavLogs,
                allowAdoptPendingOnLast = false,
                preservePendingOnNonAdopt = true,
            )
        }
        if (carriedOver) {
            supersededNavOnLogged?.invoke()
            return true
        }
        if (!shouldLogNow) {
            return false
        }
        val logged = logComposeClaimNow(
            resolvedActivity,
            claim,
            adoptPending = adoptPending,
            preservePending = preservePending,
        )
        if (logged) {
            supersededNavOnLogged?.invoke()
        }
        return logged
    }

    /**
     * Releases a previously claimed Jetpack Compose screen surface on disposal. When the released
     * claim owned the active visit on the current Activity, defers hand-back to the main thread
     * so an immediate replacement claim in the same composition commit (such as an `id` change)
     * takes precedence without spuriously re-logging an underlying claim.
     */
    fun onComposeScreenReleased(activity: Activity?, claimToken: Any) {
        var handbackTarget: Activity? = null
        var preferNavHandback = false
        var preferredNavControllerId = 0
        synchronized(this) {
            pruneComposeClaimsLocked()
            var removed: ComposeScreenClaim? = null
            val iterator = composeScreenClaims.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.claimToken === claimToken) {
                    removed = entry
                    iterator.remove()
                    break
                }
            }
            val released = removed ?: return
            val target = activity ?: released.activityRef?.get()
            if (target != null && hasActiveComposeExclusionForActivityLocked(target)) {
                val exclState = getComposeExclusionStateLocked(target)
                if (exclState != null && !hasUnloggedComposeClaimSinceExclusionLocked(target, exclState.startSequence)) {
                    exclState.outgoingReservationClearedForIncomingClaim = false
                }
            }
            if (target != null && !target.isChangingConfigurations && isComposeClaimPermitted()) {
                val ownedActiveVisit = getActiveAutoLoggedVisitLocked(target)?.controllerId == released.controllerId
                clearAutoBoundVisitLocked(target, released.controllerId)
                if (
                    ownedActiveVisit &&
                    !target.isFinishing &&
                    !isActivitySkipped(target) &&
                    appStateManager.currentActivity?.get() === target &&
                    !hasActiveBridgeClaimLocked(target)
                ) {
                    handbackTarget = target
                    preferNavHandback = released.supersededNavVisit
                    preferredNavControllerId = released.supersededControllerId
                }
            }
        }
        val target = handbackTarget ?: return
        val targetRef = WeakReference(target)
        postToMainThread {
            val liveTarget = targetRef.get() ?: return@postToMainThread
            val liveControllerState = querySingleNavigationController(liveTarget)
            val allowLooseFragmentOwner = allowsLooseFragmentOwner(liveTarget, liveControllerState)
            var autoTrackingActive = false
            val remainingToLog: ComposeScreenClaim? = synchronized(this) {
                if (
                    liveTarget.isFinishing ||
                    !isComposeClaimPermitted() ||
                    isActivitySkipped(liveTarget) ||
                    appStateManager.currentActivity?.get() !== liveTarget ||
                    hasActiveBridgeClaimLocked(liveTarget) ||
                    getActiveAutoLoggedVisitLocked(liveTarget) != null ||
                    hasPendingNavLogForActivityLocked(liveTarget)
                ) {
                    return@postToMainThread
                }
                autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
                findEligibleComposeClaimForActivityLocked(liveTarget, allowLooseFragmentOwner)
            }
            val controllerState = if (autoTrackingActive) {
                liveControllerState
            } else {
                SingleControllerState.None
            }
            if (
                preferNavHandback &&
                controllerState is SingleControllerState.Destination &&
                (preferredNavControllerId == 0 || controllerState.controllerId == preferredNavControllerId)
            ) {
                if (!AutoScreenSkipList.isRouteExcluded(controllerState.screenName)) {
                    val canLogNav = synchronized(this) {
                        !liveTarget.isFinishing &&
                            isTrackingPermitted() &&
                            !manualScreenLoggingDetected &&
                            !isActivitySkipped(liveTarget) &&
                            appStateManager.currentActivity?.get() === liveTarget &&
                            !hasActiveBridgeClaimLocked(liveTarget) &&
                            getActiveAutoLoggedVisitLocked(liveTarget) == null &&
                            !hasPendingNavLogForActivityLocked(liveTarget)
                    }
                    if (canLogNav) {
                        val screenViewId = logAutoScreenEvent(controllerState.screenName, adoptPending = false)
                        if (screenViewId != null) {
                            synchronized(this) {
                                putAutoLoggedVisitLocked(
                                    AutoActivityVisit(
                                        WeakReference(liveTarget),
                                        screenViewId,
                                        controllerState.destinationIdentity,
                                        controllerState.screenName,
                                        controllerState.controllerId,
                                    ),
                                )
                            }
                            controllerState.onLogged()
                        }
                    }
                }
                return@postToMainThread
            }
            if (remainingToLog != null) {
                if (controllerState is SingleControllerState.Suppressed) {
                    return@postToMainThread
                }
                logComposeClaimNow(liveTarget, remainingToLog, adoptPending = false)
                return@postToMainThread
            }
            if (controllerState is SingleControllerState.Destination && !AutoScreenSkipList.isRouteExcluded(controllerState.screenName)) {
                val canLogNav = synchronized(this) {
                    !liveTarget.isFinishing &&
                        isTrackingPermitted() &&
                        !manualScreenLoggingDetected &&
                        !isActivitySkipped(liveTarget) &&
                        appStateManager.currentActivity?.get() === liveTarget &&
                        !hasActiveBridgeClaimLocked(liveTarget) &&
                        !hasActiveComposeClaimForActivityLocked(liveTarget) &&
                        getActiveAutoLoggedVisitLocked(liveTarget) == null &&
                        !hasPendingNavLogForActivityLocked(liveTarget)
                }
                if (canLogNav) {
                    val screenViewId = logAutoScreenEvent(controllerState.screenName, adoptPending = false)
                    if (screenViewId != null) {
                        synchronized(this) {
                            putAutoLoggedVisitLocked(
                                AutoActivityVisit(
                                    WeakReference(liveTarget),
                                    screenViewId,
                                    controllerState.destinationIdentity,
                                    controllerState.screenName,
                                    controllerState.controllerId,
                                ),
                            )
                        }
                        controllerState.onLogged()
                    }
                }
            }
        }
    }

    /**
     * Suppresses automatic screen tracking for the hosting [activity] while [exclusionToken] is
     * registered (matching iOS `.mpNoTrack()`). Reference-counted per Activity; manual `logScreen`
     * calls are unaffected.
     */
    @Suppress("UNUSED_PARAMETER")
    fun onComposeScreenExcluded(activity: Activity?, exclusionToken: Any, owner: Any? = null) {
        val suppressedNavCallbacks = ArrayList<() -> Unit>()
        var earlierPendingNavLogs: List<PendingNavLog> = emptyList()
        synchronized(this) {
            pruneComposeExclusionsLocked()
            val resolved = activity ?: appStateManager.currentActivity?.get()
            val iterator = composeScreenExclusions.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().exclusionToken === exclusionToken) {
                    iterator.remove()
                }
            }
            val hadActiveExclusion = resolved != null && hasActiveComposeExclusionForActivityLocked(resolved)
            composeScreenExclusions.add(
                ComposeScreenExclusion(
                    exclusionToken = exclusionToken,
                    activityRef = resolved?.let { WeakReference(it) },
                ),
            )
            if (resolved != null && !hadActiveExclusion) {
                ensureManualLatchSynced()
                val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
                val suspendedPending = if (!resolved.isChangingConfigurations && !autoTrackingActive) {
                    appStateManager.suspendPendingScreenViewIdForActivity(resolved)
                } else {
                    null
                }
                val priorPendingId = if (suspendedPending == null) {
                    appStateManager.peekPendingScreenViewIdForActivity(resolved)
                } else {
                    null
                }
                val suspendedBound = if (
                    !resolved.isChangingConfigurations &&
                    !autoTrackingActive &&
                    suspendedPending == null &&
                    priorPendingId == null &&
                    getActiveAutoLoggedVisitLocked(resolved) == null
                ) {
                    appStateManager.suspendBoundScreenViewIdForActivity(resolved)
                } else {
                    null
                }
                removeComposeExclusionStateLocked(resolved)
                val validSuspendedPending = suspendedPending?.takeIf { !it.fromExcludedRoute }
                composeExclusionStates.add(
                    ComposeExclusionState(
                        activityRef = WeakReference(resolved),
                        startSequence = ++nextComposeSequence,
                        priorPendingScreenViewId = priorPendingId,
                        suspendedBoundScreenViewId = suspendedBound?.id,
                        suspendedBoundPlacementMinted = suspendedBound?.placementMinted ?: false,
                        suspendedBoundFromExcludedRoute = suspendedBound?.fromExcludedRoute ?: false,
                        suspendedPendingScreenViewId = validSuspendedPending?.id,
                        suspendedPendingMintedAtMs = validSuspendedPending?.mintedAtElapsedRealtimeMs ?: 0L,
                        suspendedPendingWasBound = validSuspendedPending?.wasBound ?: false,
                        suspendedPendingSessionId = if (validSuspendedPending != null) currentActiveSessionId() else null,
                        suspendedPendingOwnerControllerId = validSuspendedPending?.ownerControllerId ?: 0,
                        suspendedPendingOwnerDestinationIdentity = validSuspendedPending?.ownerDestinationIdentity,
                        suspendedPendingFromExcludedRoute = false,
                    ),
                )
            }
            if (resolved != null) {
                cancelPendingActivityLocked(onlyForActivity = resolved)
                val poppedNav = if (owner != null) {
                    popPendingNavLogsForComposeLocked(activity = resolved, owner = owner)
                } else {
                    PoppedPendingNavLogs(emptyList(), null, 0)
                }
                earlierPendingNavLogs = poppedNav.earlier
                val latestCallback = poppedNav.onLogged
                val cancelled = if (latestCallback != null) {
                    CancelledNavLogs(listOf(latestCallback), null, null, removedAny = true)
                } else {
                    cancelPendingNavLogLocked(onlyForActivity = resolved)
                }
                if (!resolved.isChangingConfigurations) {
                    val autoTrackingActive = isTrackingPermitted() && !manualScreenLoggingDetected
                    if (autoTrackingActive) {
                        suppressedNavCallbacks.addAll(cancelled.callbacks)
                        clearPendingConfigChangeForActivityLocked(resolved)
                        if (
                            lastPausedActiveVisit?.activityRef?.get() === resolved ||
                            (appStateManager.currentActivity?.get() === resolved && lastPausedActiveVisit?.taskId == resolved.taskId)
                        ) {
                            lastPausedActiveVisit = null
                        }
                        if (
                            skippedInterstitialReturnVisit?.activityRef?.get() === resolved ||
                            (appStateManager.currentActivity?.get() === resolved && skippedInterstitialReturnVisit?.taskId == resolved.taskId)
                        ) {
                            skippedInterstitialReturnVisit = null
                        }
                        clearAutoBoundVisitLocked(resolved)
                        appStateManager.clearBoundScreenViewIdForActivity(resolved)
                    } else if (isComposeClaimPermitted()) {
                        if (
                            isComposeVisit(pendingConfigChangeVisit?.destinationIdentity) &&
                            pendingConfigChangeVisit?.resumedActivityRef?.get() === resolved
                        ) {
                            pendingConfigChangeVisit = null
                        }
                        if (
                            isComposeVisit(lastPausedActiveVisit?.destinationIdentity) &&
                            (
                                lastPausedActiveVisit?.activityRef?.get() === resolved ||
                                    (appStateManager.currentActivity?.get() === resolved && lastPausedActiveVisit?.taskId == resolved.taskId)
                                )
                        ) {
                            lastPausedActiveVisit = null
                        }
                        if (
                            isComposeVisit(skippedInterstitialReturnVisit?.destinationIdentity) &&
                            (
                                skippedInterstitialReturnVisit?.activityRef?.get() === resolved ||
                                    (appStateManager.currentActivity?.get() === resolved && skippedInterstitialReturnVisit?.taskId == resolved.taskId)
                                )
                        ) {
                            skippedInterstitialReturnVisit = null
                        }
                        if (isComposeVisit(getActiveAutoLoggedVisitLocked(resolved)?.destinationIdentity)) {
                            clearAutoBoundVisitLocked(resolved)
                        }
                    }
                }
            }
        }
        if (earlierPendingNavLogs.isNotEmpty()) {
            flushPendingNavLogEntries(
                earlierPendingNavLogs,
                allowAdoptPendingOnLast = false,
                preservePendingOnNonAdopt = true,
            )
        }
        for (callback in suppressedNavCallbacks) {
            callback()
        }
    }

    /**
     * Releases a previously registered Compose screen tracking exclusion token. When the final
     * exclusion on a resumed Activity is released, re-evaluates the visible screen (Compose claim,
     * Navigation destination, or Activity fallback).
     */
    fun onComposeScreenExclusionReleased(activity: Activity?, exclusionToken: Any) {
        var reevaluateTarget: Activity? = null
        synchronized(this) {
            pruneComposeExclusionsLocked()
            var removed: ComposeScreenExclusion? = null
            val iterator = composeScreenExclusions.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.exclusionToken === exclusionToken) {
                    removed = entry
                    iterator.remove()
                    break
                }
            }
            val released = removed ?: return
            val target = activity ?: released.activityRef?.get()
            if (target != null && !hasActiveComposeExclusionForActivityLocked(target)) {
                val exclusionState = removeComposeExclusionStateLocked(target)
                if (!target.isChangingConfigurations) {
                    val hasWaitingClaim = exclusionState != null &&
                        hasUnloggedComposeClaimSinceExclusionLocked(target, exclusionState.startSequence)
                    val stillHasNavExclusion = hasActiveExcludedNavRouteForActivityLocked(target)
                    if (!hasWaitingClaim) {
                        val suspendedBoundFromExcludedRoute = exclusionState?.suspendedBoundFromExcludedRoute ?: false
                        val suspendedBoundId = exclusionState?.suspendedBoundScreenViewId
                            ?.takeIf {
                                !exclusionState.hadManualOrBridgeScreenDuringExclusion &&
                                    (!suspendedBoundFromExcludedRoute || stillHasNavExclusion)
                            }
                        val boundTargetMark = if (
                            suspendedBoundId != null &&
                            !suspendedBoundFromExcludedRoute &&
                            stillHasNavExclusion
                        ) {
                            excludedNavRouteMarks.firstOrNull {
                                it.activityRef.get() === target &&
                                    it.suspendedBoundScreenViewId == null &&
                                    !it.hadManualOrBridgeScreenDuringExclusion
                            }
                        } else {
                            null
                        }
                        val suspendedPendingId = exclusionState?.suspendedPendingScreenViewId
                            ?.takeIf {
                                !exclusionState.hadManualOrBridgeScreenDuringExclusion &&
                                    !exclusionState.suspendedPendingFromExcludedRoute
                            }
                        val pendingTargetMark = if (suspendedPendingId != null && stillHasNavExclusion) {
                            excludedNavRouteMarks.firstOrNull {
                                it.activityRef.get() === target &&
                                    it.suspendedPendingScreenViewId == null &&
                                    !it.hadManualOrBridgeScreenDuringExclusion
                            }
                        } else {
                            null
                        }
                        val restoringDirectly =
                            (suspendedBoundId != null && boundTargetMark == null) ||
                                (suspendedPendingId != null && pendingTargetMark == null)
                        if (!stillHasNavExclusion || restoringDirectly) {
                            val currentPendingId = appStateManager.peekPendingScreenViewIdForActivity(target)
                            if (currentPendingId != null && currentPendingId != exclusionState?.priorPendingScreenViewId) {
                                val excludedPendingId = appStateManager.takePendingScreenViewIdForActivity(target)
                                if (excludedPendingId != null && appStateManager.getBoundScreenViewIdForActivity(target) == excludedPendingId) {
                                    appStateManager.clearBoundScreenViewIdForActivity(target)
                                }
                            } else if (
                                currentPendingId == null &&
                                exclusionState != null &&
                                !exclusionState.hadManualOrBridgeScreenDuringExclusion &&
                                getActiveAutoLoggedVisitLocked(target) == null
                            ) {
                                val residualBoundId = appStateManager.getBoundScreenViewIdForActivity(target)
                                if (residualBoundId != null && residualBoundId != exclusionState.priorPendingScreenViewId) {
                                    appStateManager.clearBoundScreenViewIdForActivity(target)
                                }
                            }
                        }
                        if (suspendedBoundId != null && exclusionState != null) {
                            if (boundTargetMark != null) {
                                boundTargetMark.suspendedBoundScreenViewId = suspendedBoundId
                                boundTargetMark.suspendedBoundPlacementMinted = exclusionState.suspendedBoundPlacementMinted
                            } else {
                                appStateManager.restoreBoundScreenViewIdForActivity(
                                    activity = target,
                                    screenViewId = suspendedBoundId,
                                    placementMinted = exclusionState.suspendedBoundPlacementMinted,
                                    fromExcludedRoute = exclusionState.suspendedBoundFromExcludedRoute,
                                )
                            }
                        }
                        if (suspendedPendingId != null && exclusionState != null) {
                            if (pendingTargetMark != null) {
                                pendingTargetMark.suspendedPendingScreenViewId = suspendedPendingId
                                pendingTargetMark.suspendedPendingMintedAtMs = exclusionState.suspendedPendingMintedAtMs
                                pendingTargetMark.suspendedPendingWasBound = exclusionState.suspendedPendingWasBound
                                pendingTargetMark.suspendedPendingSessionId = exclusionState.suspendedPendingSessionId
                                pendingTargetMark.suspendedPendingOwnerControllerId = exclusionState.suspendedPendingOwnerControllerId
                                pendingTargetMark.suspendedPendingOwnerDestinationIdentity = exclusionState.suspendedPendingOwnerDestinationIdentity
                                pendingTargetMark.suspendedPendingFromExcludedRoute = exclusionState.suspendedPendingFromExcludedRoute
                            } else if (
                                !configManager.optedOut &&
                                configManager.isEnabled &&
                                exclusionState.suspendedPendingSessionId == currentActiveSessionId()
                            ) {
                                appStateManager.restorePendingScreenViewIdForActivity(
                                    activity = target,
                                    screenViewId = suspendedPendingId,
                                    mintedAtElapsedRealtimeMs = exclusionState.suspendedPendingMintedAtMs,
                                    restoreBinding = exclusionState.suspendedPendingWasBound,
                                    ownerControllerId = exclusionState.suspendedPendingOwnerControllerId,
                                    fromExcludedRoute = exclusionState.suspendedPendingFromExcludedRoute,
                                    ownerDestinationIdentity = exclusionState.suspendedPendingOwnerDestinationIdentity,
                                )
                            }
                        }
                    }
                }
            }
            if (
                target != null &&
                !target.isChangingConfigurations &&
                !target.isFinishing &&
                (
                    (isTrackingPermitted() && !manualScreenLoggingDetected) ||
                        (isComposeClaimPermitted() && hasActiveComposeClaimForActivityLocked(target))
                    ) &&
                !isActivitySkipped(target) &&
                appStateManager.currentActivity?.get() === target &&
                !hasActiveBridgeClaimLocked(target) &&
                getActiveAutoLoggedVisitLocked(target) == null
            ) {
                reevaluateTarget = target
            }
        }
        val target = reevaluateTarget ?: return
        val targetRef = WeakReference(target)
        postToMainThread {
            val liveTarget = targetRef.get() ?: return@postToMainThread
            val shouldReevaluate = synchronized(this) {
                val trackingActive = (isTrackingPermitted() && !manualScreenLoggingDetected) ||
                    (isComposeClaimPermitted() && hasActiveComposeClaimForActivityLocked(liveTarget))
                !liveTarget.isFinishing &&
                    trackingActive &&
                    !isActivitySkipped(liveTarget) &&
                    appStateManager.currentActivity?.get() === liveTarget &&
                    !hasActiveBridgeClaimLocked(liveTarget) &&
                    getActiveAutoLoggedVisitLocked(liveTarget) == null
            }
            if (shouldReevaluate) {
                onActivityResumed(liveTarget)
            }
        }
    }

    internal fun onExclusionsUpdated() {
        val suppressedNavCallbacks = ArrayList<() -> Unit>()
        synchronized(this) {
            val navLogIter = pendingNavLogs.iterator()
            while (navLogIter.hasNext()) {
                val pending = navLogIter.next()
                val act = pending.activityRef.get()
                if (act == null || isActivitySkipped(act) || AutoScreenSkipList.isRouteExcluded(pending.screenName)) {
                    if (act != null && isTrackingPermitted() && !manualScreenLoggingDetected) {
                        pending.onLogged?.let { suppressedNavCallbacks.add(it) }
                    }
                    navLogIter.remove()
                }
            }
            if (pendingNavLogs.isEmpty()) {
                cancelPendingNavLogLocked()
            }
            val pendingIter = pendingNavigationDestinations.iterator()
            while (pendingIter.hasNext()) {
                val pending = pendingIter.next()
                val act = pending.activityRef.get()
                if (act == null || isActivitySkipped(act) || AutoScreenSkipList.isRouteExcluded(pending.screenName)) {
                    pendingIter.remove()
                }
            }
            val visits = ArrayList(autoLoggedVisits)
            for (visit in visits) {
                val act = visit.activityRef.get() ?: continue
                val isWrapperVisit = visit.destinationIdentity?.startsWith(WRAPPER_IDENTITY_PREFIX) == true
                if (isWrapperVisit) {
                    if (isWrapperHostActivityExcludedLocked(act) || AutoScreenSkipList.isRouteExcluded(visit.screenName)) {
                        clearAutoBoundVisitLocked(act)
                    }
                    continue
                }
                val isNavVisit = visit.destinationIdentity != null &&
                    !visit.destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX) &&
                    !isFragmentVisit(visit.destinationIdentity)
                val routeExcluded = isNavVisit && AutoScreenSkipList.isRouteExcluded(visit.screenName)
                if (isActivitySkipped(act) || routeExcluded) {
                    clearAutoBoundVisitLocked(act)
                }
            }
            val currentAct = appStateManager.currentActivity?.get()
            val currentWrapperRoute = currentAct?.let { findWrapperHostRouteLocked(it) }
            val currentActExcluded = when {
                currentAct == null -> false
                currentWrapperRoute != null -> isWrapperHostActivityExcludedLocked(currentAct)
                else -> classifyActivitySkipLocked(currentAct) == AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
            }
            if (
                currentAct != null &&
                isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
                currentActExcluded
            ) {
                clearExcludedActivityAndPartnersLocked(currentAct)
                if (lastPausedActiveVisit?.taskId == currentAct.taskId) {
                    lastPausedActiveVisit = null
                }
                if (skippedInterstitialReturnVisit?.taskId == currentAct.taskId) {
                    skippedInterstitialReturnVisit = null
                }
            }
            if (isReturnVisitExcludedLocked(lastPausedActiveVisit)) {
                lastPausedActiveVisit = null
            }
            if (isReturnVisitExcludedLocked(skippedInterstitialReturnVisit)) {
                skippedInterstitialReturnVisit = null
            }
        }
        for (callback in suppressedNavCallbacks) {
            callback()
        }
        if (isComposeClaimPermitted()) {
            appStateManager.currentActivity?.get()?.let {
                refreshExcludedNavRouteMarksFromBridge(it, reevaluateOnRemoval = true)
            }
        }
    }

    fun onConfigUpdated() {
        val enabledNow: Boolean
        var shouldUnregisterFragments = false
        val runnableToPost: Runnable? = synchronized(this) {
            ensureManualLatchSynced()
            cancelPendingConfigUpdateLocked()
            enabledNow = configManager.isAutoLogPageViewEnabled
            if (!enabledNow) {
                shouldUnregisterFragments = true
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                cancelPendingWrapperMissingRouteWarningLocked()
                if (!isComposeVisit(pendingConfigChangeVisit?.destinationIdentity)) {
                    pendingConfigChangeVisit = null
                }
                if (!isComposeVisit(lastPausedActiveVisit?.destinationIdentity)) {
                    lastPausedActiveVisit = null
                }
                if (!isComposeVisit(skippedInterstitialReturnVisit?.destinationIdentity)) {
                    skippedInterstitialReturnVisit = null
                }
                clearAllAutoBoundVisitsLocked(keepComposeVisits = true)
                pruneStaleBridgeClaimsLocked()
                resetWrapperRouteEmittedStateLocked()
                pendingNavigationDestinations.clear()
                return@synchronized null
            }
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                shouldUnregisterFragments = true
                cancelPendingWrapperMissingRouteWarningLocked()
                return@synchronized null
            }
            if (appStateManager.currentActivity?.get() == null) {
                return@synchronized null
            }
            lateinit var runnable: Runnable
            runnable = Runnable { evaluateConfigUpdateOnMainThread(runnable) }
            pendingConfigUpdateRunnable = runnable
            runnable
        }
        if (shouldUnregisterFragments) {
            unregisterAllFragmentCallbacks()
        }
        notifyAutoScreenEnabledListenersIfChanged()
        if (!enabledNow) {
            clearNavigationEntryState()
            return
        }
        if (runnableToPost != null) {
            postToMainThread(runnableToPost)
        }
    }

    private fun evaluateConfigUpdateOnMainThread(expectedRunnable: Runnable) {
        val currentActivity = synchronized(this) {
            if (pendingConfigUpdateRunnable !== expectedRunnable) {
                return
            }
            pendingConfigUpdateRunnable = null
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return
            }
            val instance = MParticle.getInstance()
            if (instance == null || instance.Internal().autoScreenTracker !== this) {
                return
            }
            appStateManager.currentActivity?.get()
        } ?: return
        if (!currentActivity.isFinishing) {
            onActivityResumed(currentActivity)
        }
    }

    fun onOptOutChanged(optedOut: Boolean) {
        if (optedOut) {
            synchronized(this) {
                cancelPendingConfigUpdateLocked()
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                cancelPendingWrapperMissingRouteWarningLocked()
                wrapperMissingRouteWarningLogged = false
                autoLoggedVisits.clear()
                pruneStaleBridgeClaimsLocked()
                resetComposeClaimLoggedStateLocked()
                wrapperHostRoutes.clear()
                wrapperRouteScreenViewIds.clear()
                pendingConfigChangeWrapperRoute = null
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                pendingNavigationDestinations.clear()
                for (state in composeExclusionStates) {
                    state.suspendedBoundScreenViewId = null
                    state.suspendedBoundPlacementMinted = false
                    state.suspendedBoundFromExcludedRoute = false
                    state.suspendedPendingScreenViewId = null
                }
                for (mark in excludedNavRouteMarks) {
                    mark.suspendedBoundScreenViewId = null
                    mark.suspendedBoundPlacementMinted = false
                    mark.suspendedPendingScreenViewId = null
                    mark.hadManualOrBridgeScreenDuringExclusion = false
                }
            }
            clearNavigationEntryState()
            unregisterAllFragmentCallbacks()
        } else {
            var warningToSchedule: Runnable? = null
            var warningDelayMs = WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS
            val currentActivity = appStateManager.currentActivity?.get()
            if (isComposeClaimPermitted()) {
                currentActivity?.let { refreshExcludedNavRouteMarksFromBridge(it) }
            }
            if (currentActivity != null) {
                synchronized(this) {
                    scheduleWrapperMissingRouteWarningLocked(currentActivity)?.let { (runnable, delayMs) ->
                        warningToSchedule = runnable
                        warningDelayMs = delayMs
                    }
                }
            }
            warningToSchedule?.let { runnable ->
                val stillPending = synchronized(this) { pendingWrapperMissingRouteRunnable === runnable }
                if (stillPending) {
                    postDelayedToMainThread(runnable, warningDelayMs)
                }
            }
        }
        notifyAutoScreenEnabledListenersIfChanged()
    }

    fun reset(clearLatch: Boolean = true) {
        synchronized(this) {
            cancelPendingConfigUpdateLocked()
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked()
            cancelPendingWrapperMissingRouteWarningLocked()
            wrapperMissingRouteWarningLogged = false
            autoLoggedVisits.clear()
            bridgeOwnedClaims.clear()
            composeScreenClaims.clear()
            composeScreenExclusions.clear()
            composeExclusionStates.clear()
            excludedNavRouteMarks.clear()
            wrapperHostRoutes.clear()
            wrapperRouteScreenViewIds.clear()
            destroyedActivities.clear()
            pendingConfigChangeWrapperRoute = null
            autoScreenEnabledListeners.clear()
            lastNotifiedAutoScreenActive = null
            pendingNavigationDestinations.clear()
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
            if (clearLatch) {
                manualScreenLoggingDetected = false
                wrapperManualLatchWarningLogged = false
                appVersionChecked = false
                preferences.edit().clear().commit()
            }
        }
        clearNavigationEntryState()
        clearRegisteredComposeClaims()
        unregisterAllFragmentCallbacks()
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    companion object {
        const val MANUAL_LATCH_PREFS_FILE: String = "mp_auto_screen_tracker"
        internal const val IS_AUTO_PAGE_VIEW_KEY: String = "is_auto_page_view"
        internal const val IS_AUTO_PAGE_VIEW_VALUE: String = "true"
        internal const val KEY_HAS_MANUAL_SCREEN_VIEWS: String = "mp_has_manual_screen_views"
        internal const val KEY_MANUAL_LATCH_APP_VERSION: String = "mp_has_manual_screen_views_app_version"
        internal const val OBFUSCATED_RESOURCE_NAME: String = "0_resource_name_obfuscated"
        private const val MAX_WRAPPER_ROUTE_SCREEN_VIEW_IDS: Int = 64
        private const val ONE_FRAME_DELAY_MS: Long = 16L

        // Covers ViewPager's 600ms max smooth-scroll settle duration when a tab resumes off screen.
        private val FRAGMENT_SETTLE_RETRY_DELAYS_MS: LongArray = longArrayOf(50L, 100L, 150L, 200L, 250L)

        // Two frames covers exactly one extra frame. navigation-compose 2.8+ composes the
        // destination one frame after NavHost sees the back stack (LaunchedEffect + animateTo).
        // The TrackScreen claim wins only because the settle check is Handler-posted after that
        // frame; a future Navigation change that delays destination composition further would
        // silently reintroduce double views.
        private const val NAV_SETTLE_FRAMES: Int = 2
        private const val DECOR_ATTACH_FALLBACK_MS: Long = 500L
        private const val CONFIG_CHANGE_TTL_MS: Long = 5000L
        private const val COMPOSE_IDENTITY_PREFIX: String = "compose:"
        private const val FRAGMENT_IDENTITY_PREFIX: String = "fragment:"
        private const val WRAPPER_IDENTITY_PREFIX: String = "wrapper:"
        internal const val WRAPPER_MANUAL_LATCH_WARNING: String =
            "Automatic wrapper screen tracking is suppressed because manual screen logging was detected for this app version."
        internal const val WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS: Long = 5000L
        internal const val WRAPPER_MISSING_ROUTE_WARNING: String =
            "Automatic screen tracking is enabled on a wrapper host, but no wrapper route has been reported. " +
                "Attach your wrapper SDK's navigation tracking helper (or call reportWrapperRoute) so screen views are logged."

        private val composeClaimIdSequence: java.util.concurrent.atomic.AtomicInteger =
            java.util.concurrent.atomic.AtomicInteger(0)

        private val composeRegistryLock = Any()

        private class RegisteredComposeClaim(
            val claimToken: Any,
            val controllerId: Int,
            val activityRef: WeakReference<Activity>?,
            val screenName: String,
            val attributesProvider: () -> Map<String, String>?,
            val claimIdentity: String,
            val ownerRef: WeakReference<Any>? = null,
        )

        private class RegisteredComposeExclusion(val exclusionToken: Any, val activityRef: WeakReference<Activity>?)

        private val registeredComposeClaims: MutableList<RegisteredComposeClaim> = ArrayList()
        private val registeredComposeExclusions: MutableList<RegisteredComposeExclusion> = ArrayList()

        private fun nextComposeClaimControllerId(): Int {
            while (true) {
                val next = composeClaimIdSequence.decrementAndGet()
                if (next != 0) {
                    return next
                }
            }
        }

        private fun pruneRegisteredComposeStateLocked() {
            val claimIter = registeredComposeClaims.iterator()
            while (claimIter.hasNext()) {
                val ref = claimIter.next().activityRef
                if (ref != null && ref.get() == null) {
                    claimIter.remove()
                }
            }
            val exclusionIter = registeredComposeExclusions.iterator()
            while (exclusionIter.hasNext()) {
                val ref = exclusionIter.next().activityRef
                if (ref != null && ref.get() == null) {
                    exclusionIter.remove()
                }
            }
        }

        private fun snapshotRegisteredComposeState(): Pair<List<RegisteredComposeClaim>, List<RegisteredComposeExclusion>> =
            synchronized(composeRegistryLock) {
                pruneRegisteredComposeStateLocked()
                ArrayList(registeredComposeClaims) to ArrayList(registeredComposeExclusions)
            }

        /**
         * Registers a Compose screen claim in the process-wide registry so claims composed before
         * [MParticle.start] are adopted when the tracker initializes, and forwards immediately if
         * a tracker is already active. Claims are cleared by [AutoScreenTracker.reset] so prior
         * workspace attributes are not leaked across workspace switches.
         */
        @JvmStatic
        @JvmOverloads
        fun registerComposeScreenClaim(
            activity: Activity?,
            claimToken: Any,
            screenName: String?,
            attributesProvider: () -> Map<String, String>?,
            id: Any? = null,
            owner: Any? = null,
        ) {
            if (screenName.isNullOrBlank() || screenName.length > Constants.LIMIT_ATTR_KEY) {
                return
            }
            val claimIdentity = buildComposeClaimIdentity(screenName, id)
            val controllerId = nextComposeClaimControllerId()
            synchronized(composeRegistryLock) {
                pruneRegisteredComposeStateLocked()
                val iterator = registeredComposeClaims.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().claimToken === claimToken) {
                        iterator.remove()
                    }
                }
                registeredComposeClaims.add(
                    RegisteredComposeClaim(
                        claimToken = claimToken,
                        controllerId = controllerId,
                        activityRef = activity?.let { WeakReference(it) },
                        screenName = screenName,
                        attributesProvider = attributesProvider,
                        claimIdentity = claimIdentity,
                        ownerRef = owner?.let { WeakReference(it) },
                    ),
                )
            }
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onComposeScreenClaimed(
                activity = activity,
                claimToken = claimToken,
                screenName = screenName,
                attributes = null,
                id = id,
                attributesProvider = attributesProvider,
                owner = owner,
            )
        }

        /**
         * Unregisters a Compose screen claim from the process-wide registry and releases it on the
         * active tracker if present.
         */
        @JvmStatic
        fun unregisterComposeScreenClaim(activity: Activity?, claimToken: Any) {
            synchronized(composeRegistryLock) {
                pruneRegisteredComposeStateLocked()
                val iterator = registeredComposeClaims.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().claimToken === claimToken) {
                        iterator.remove()
                        break
                    }
                }
            }
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onComposeScreenReleased(
                activity = activity,
                claimToken = claimToken,
            )
        }

        /**
         * Registers a Compose screen-tracking exclusion in the process-wide registry and applies it
         * to the active tracker if present.
         */
        @JvmStatic
        @JvmOverloads
        fun registerComposeScreenExclusion(activity: Activity?, exclusionToken: Any, owner: Any? = null) {
            synchronized(composeRegistryLock) {
                pruneRegisteredComposeStateLocked()
                val iterator = registeredComposeExclusions.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().exclusionToken === exclusionToken) {
                        iterator.remove()
                    }
                }
                registeredComposeExclusions.add(
                    RegisteredComposeExclusion(
                        exclusionToken = exclusionToken,
                        activityRef = activity?.let { WeakReference(it) },
                    ),
                )
            }
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onComposeScreenExcluded(
                activity = activity,
                exclusionToken = exclusionToken,
                owner = owner,
            )
        }

        /**
         * Unregisters a Compose screen-tracking exclusion from the process-wide registry and
         * releases it on the active tracker if present.
         */
        @JvmStatic
        fun unregisterComposeScreenExclusion(activity: Activity?, exclusionToken: Any) {
            synchronized(composeRegistryLock) {
                pruneRegisteredComposeStateLocked()
                val iterator = registeredComposeExclusions.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().exclusionToken === exclusionToken) {
                        iterator.remove()
                        break
                    }
                }
            }
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onComposeScreenExclusionReleased(
                activity = activity,
                exclusionToken = exclusionToken,
            )
        }

        /**
         * Clears registered Compose screen claims (for example on SDK reset or workspace switch)
         * while preserving live [ExcludeFromScreenTracking] exclusions for still-composed subtrees.
         */
        @JvmStatic
        fun clearRegisteredComposeClaims() {
            synchronized(composeRegistryLock) {
                registeredComposeClaims.clear()
            }
        }

        @JvmStatic
        fun resetComposeScreenRegistry() {
            synchronized(composeRegistryLock) {
                registeredComposeClaims.clear()
                registeredComposeExclusions.clear()
            }
        }

        private val navigationResetCallback: AtomicReference<Runnable?> = AtomicReference(null)
        private val navigationClearEntriesCallback: AtomicReference<Runnable?> = AtomicReference(null)
        private val navigationQueryCallback: AtomicReference<((Activity) -> SingleControllerState)?> = AtomicReference(null)
        private val navigationIsTrackedCallback: AtomicReference<((Any) -> Boolean)?> = AtomicReference(null)
        private val navigationHasMultipleControllersCallback: AtomicReference<((Activity) -> Boolean)?> = AtomicReference(null)
        private val navigationQueryExcludedDestinationsCallback:
            AtomicReference<((Activity) -> Pair<Set<Int>, List<ExcludedNavigationSnapshot>>)?> = AtomicReference(null)
        private val navigationIsEntryCoveredCallback: AtomicReference<((Any, Any?, Any) -> Boolean)?> = AtomicReference(null)
        private val navigationFindControllerIdForOwnerCallback: AtomicReference<((Activity, Any?) -> Int)?> = AtomicReference(null)
        private val navigationPlacementQueryCallback: AtomicReference<((Activity) -> SingleControllerState)?> = AtomicReference(null)
        private val navigationReturningPreviousQueryCallback:
            AtomicReference<((Activity, Int, (Any) -> String?) -> SingleControllerState?)?> = AtomicReference(null)

        internal fun registerNavigationCallbacks(
            resetCallback: Runnable,
            clearEntriesCallback: Runnable,
            queryCallback: (Activity) -> SingleControllerState,
            isTrackedCallback: ((Any) -> Boolean)? = null,
            hasMultipleControllersCallback: ((Activity) -> Boolean)? = null,
            queryExcludedDestinationsCallback: ((Activity) -> Pair<Set<Int>, List<ExcludedNavigationSnapshot>>)? = null,
            isEntryCoveredCallback: ((Any, Any?, Any) -> Boolean)? = null,
            findControllerIdForOwnerCallback: ((Activity, Any?) -> Int)? = null,
            queryPlacementControllerCallback: ((Activity) -> SingleControllerState)? = null,
            queryReturningPreviousControllerCallback: ((Activity, Int, (Any) -> String?) -> SingleControllerState?)? = null,
        ) {
            navigationResetCallback.set(resetCallback)
            navigationClearEntriesCallback.set(clearEntriesCallback)
            navigationQueryCallback.set(queryCallback)
            navigationIsTrackedCallback.set(isTrackedCallback)
            navigationHasMultipleControllersCallback.set(hasMultipleControllersCallback)
            navigationQueryExcludedDestinationsCallback.set(queryExcludedDestinationsCallback)
            navigationIsEntryCoveredCallback.set(isEntryCoveredCallback)
            navigationFindControllerIdForOwnerCallback.set(findControllerIdForOwnerCallback)
            navigationPlacementQueryCallback.set(queryPlacementControllerCallback)
            navigationReturningPreviousQueryCallback.set(queryReturningPreviousControllerCallback)
        }

        @JvmStatic
        fun resetNavigationListeners() {
            navigationResetCallback.getAndSet(null)?.run()
            navigationClearEntriesCallback.set(null)
            navigationQueryCallback.set(null)
            navigationIsTrackedCallback.set(null)
            navigationHasMultipleControllersCallback.set(null)
            navigationQueryExcludedDestinationsCallback.set(null)
            navigationIsEntryCoveredCallback.set(null)
            navigationFindControllerIdForOwnerCallback.set(null)
            navigationPlacementQueryCallback.set(null)
            navigationReturningPreviousQueryCallback.set(null)
        }

        @JvmStatic
        fun clearNavigationEntryState() {
            navigationClearEntriesCallback.get()?.run()
        }

        @JvmStatic
        fun isBlankScreenViewId(value: String?): Boolean = value.isNullOrBlank()

        private fun buildComposeClaimIdentity(screenName: String, id: Any?): String = if (id == null) {
            "$COMPOSE_IDENTITY_PREFIX$screenName"
        } else {
            "$COMPOSE_IDENTITY_PREFIX$screenName:${id.javaClass.name}:$id"
        }

        private fun buildWrapperRouteIdentity(routeKey: String?, screenName: String): String {
            val key = routeKey ?: ""
            return "$WRAPPER_IDENTITY_PREFIX$key:$screenName"
        }

        internal fun buildFragmentIdentity(fragment: Any): String =
            "$FRAGMENT_IDENTITY_PREFIX${fragment.javaClass.name}:${System.identityHashCode(fragment)}"

        internal fun querySingleNavigationController(activity: Activity): SingleControllerState = try {
            navigationQueryCallback.get()?.invoke(activity) ?: SingleControllerState.None
        } catch (_: LinkageError) {
            SingleControllerState.None
        }

        internal fun queryPlacementNavigationController(activity: Activity): SingleControllerState = try {
            val callback = navigationPlacementQueryCallback.get() ?: navigationQueryCallback.get()
            callback?.invoke(activity) ?: SingleControllerState.None
        } catch (_: LinkageError) {
            SingleControllerState.None
        }

        internal fun queryReturningPreviousNavigationController(
            activity: Activity,
            expectedControllerId: Int,
            findPrimaryNavFragmentTag: (Any) -> String?,
        ): SingleControllerState? = try {
            navigationReturningPreviousQueryCallback.get()?.invoke(activity, expectedControllerId, findPrimaryNavFragmentTag)
        } catch (_: LinkageError) {
            null
        }

        internal fun isNavigationControllerTracked(controller: Any): Boolean = try {
            navigationIsTrackedCallback.get()?.invoke(controller) ?: false
        } catch (_: LinkageError) {
            false
        }

        internal fun hasMultipleNavigationControllers(activity: Activity): Boolean = try {
            navigationHasMultipleControllersCallback.get()?.invoke(activity)
                ?: (querySingleNavigationController(activity) is SingleControllerState.Multiple)
        } catch (_: LinkageError) {
            false
        }

        internal fun queryExcludedDestinations(activity: Activity): Pair<Set<Int>, List<ExcludedNavigationSnapshot>> = try {
            navigationQueryExcludedDestinationsCallback.get()?.invoke(activity) ?: (emptySet<Int>() to emptyList())
        } catch (_: LinkageError) {
            emptySet<Int>() to emptyList()
        }

        internal fun isNavigationEntryCoveredByExcludedDestination(controller: Any, excludedOwner: Any?, claimOwner: Any): Boolean = try {
            navigationIsEntryCoveredCallback.get()?.invoke(controller, excludedOwner, claimOwner) ?: false
        } catch (_: LinkageError) {
            false
        }

        internal fun findNavigationControllerIdForOwner(activity: Activity, owner: Any?): Int = try {
            navigationFindControllerIdForOwnerCallback.get()?.invoke(activity, owner) ?: 0
        } catch (_: LinkageError) {
            0
        }

        internal fun resolveDestinationName(route: String?, resId: Int, label: CharSequence?, resolveResourceEntryName: (Int) -> String?): String? {
            val trimmedRoute = route?.trim()
            if (!trimmedRoute.isNullOrEmpty()) {
                return trimmedRoute
            }
            if (resId != 0) {
                val entryName = resolveResourceEntryName(resId)?.trim()
                if (!entryName.isNullOrEmpty() && entryName != OBFUSCATED_RESOURCE_NAME) {
                    return entryName
                }
            }
            val labelTemplate = label?.toString()?.trim()
            if (!labelTemplate.isNullOrEmpty()) {
                return labelTemplate
            }
            return null
        }
    }
}
