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
import java.util.concurrent.atomic.AtomicReference

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
class AutoScreenTracker(context: Context, private val configManager: ConfigManager, private val appStateManager: AppStateManager) {
    private val appContext: Context = context.applicationContext ?: context
    private val preferences: SharedPreferences = appContext.getSharedPreferences(MANUAL_LATCH_PREFS_FILE, Context.MODE_PRIVATE)

    @Volatile
    private var manualScreenLoggingDetected: Boolean = false

    private var pendingActivityRunnable: Runnable? = null
    private var pendingActivityRef: WeakReference<Activity>? = null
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
    private val pendingNavigationDestinations: MutableList<PendingNavigationDestination> = ArrayList()
    private var pendingConfigChangeVisit: PendingConfigChangeVisit? = null
    private var lastPausedActiveVisit: SkippedInterstitialReturnVisit? = null
    private var skippedInterstitialReturnVisit: SkippedInterstitialReturnVisit? = null
    private var appVersionChecked: Boolean = false

    @Volatile
    internal var mainHandler: Handler? = null
    internal var mainThreadPoster: ((Runnable) -> Unit)? = null
    internal var mainThreadCanceller: ((Runnable) -> Unit)? = null
    internal var frameScheduler: ((Runnable) -> Unit)? = null
    internal var frameCanceller: ((Runnable) -> Unit)? = null
    internal var choreographerProvider: (() -> Choreographer?)? = null
    internal var clockOverrideMs: (() -> Long)? = null
    internal var appVersionProvider: (() -> String?)? = null

    internal sealed class SingleControllerState {
        object None : SingleControllerState()

        object Multiple : SingleControllerState()

        class Suppressed(val controllerId: Int) : SingleControllerState()

        class Destination(val controllerId: Int, val screenName: String, val destinationIdentity: String, val onLogged: () -> Unit) :
            SingleControllerState()
    }

    private class AutoActivityVisit(
        val activityRef: WeakReference<Activity>,
        val screenViewId: String,
        val destinationIdentity: String?,
        val screenName: String,
        val controllerId: Int = 0,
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
        var logged: Boolean = false,
        var screenViewId: String? = null,
        var supersededControllerId: Int = 0,
        var supersededNavVisit: Boolean = false,
    ) {
        fun readAttributes(): Map<String, String>? = attributesProvider()?.takeIf { it.isNotEmpty() }?.let { HashMap(it) }
    }

    private class ComposeScreenExclusion(val exclusionToken: Any, val activityRef: WeakReference<Activity>?)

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
    )

    private val nowMs: Long
        get() = clockOverrideMs?.invoke() ?: SystemClock.elapsedRealtime()

    private fun currentActiveSessionId(): String? = appStateManager.fetchSession().mSessionID
        ?.takeIf { it.isNotBlank() && it != Constants.NO_SESSION_ID }

    internal fun onScreenViewIdsCleared() {
        synchronized(this) {
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
        }
    }

    private fun isTrackingPermitted(): Boolean = configManager.isAutoLogPageViewEnabled && configManager.isEnabled && !configManager.optedOut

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
    }

    private fun findActiveComposeClaimForActivityLocked(activity: Activity): ComposeScreenClaim? {
        pruneComposeClaimsLocked()
        var found: ComposeScreenClaim? = null
        for (claim in composeScreenClaims) {
            if (claim.activityRef?.get() === activity) {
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
        val canceller = frameCanceller
        if (canceller != null) {
            canceller(pending)
        } else {
            mainHandler?.removeCallbacks(pending)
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

    private fun popPendingNavLogsForComposeLocked(activity: Activity, owner: Any?): Pair<List<PendingNavLog>, (() -> Unit)?> {
        var lastIndex = -1
        for (i in pendingNavLogs.indices) {
            if (pendingNavLogs[i].activityRef.get() === activity) {
                lastIndex = i
            }
        }
        if (lastIndex < 0) {
            return emptyList<PendingNavLog>() to null
        }
        if (!matchesPendingNavOwner(activity, pendingNavLogs[lastIndex], owner)) {
            return emptyList<PendingNavLog>() to null
        }
        val supersededOnLogged = pendingNavLogs.removeAt(lastIndex).onLogged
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
        return toFlush to supersededOnLogged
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

    private fun isActivitySkipped(activity: Activity): Boolean = classifyActivitySkipLocked(activity) != AutoScreenSkipList.ActivitySkipReason.NONE

    private fun isReturnVisitExcludedLocked(visit: SkippedInterstitialReturnVisit?): Boolean {
        if (visit == null) {
            return false
        }
        val act = visit.activityRef.get()
        if (act != null && isActivitySkipped(act)) {
            return true
        }
        val isNavVisit = visit.destinationIdentity != null &&
            !visit.destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX)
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

    private fun clearAllAutoBoundVisitsLocked(excludeActivity: Activity? = null) {
        val iterator = autoLoggedVisits.iterator()
        while (iterator.hasNext()) {
            val visit = iterator.next()
            val act = visit.activityRef.get()
            if (act == null) {
                iterator.remove()
            } else if (excludeActivity == null || act !== excludeActivity) {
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
        val controllerState = if (configManager.isAutoLogPageViewEnabled) {
            querySingleNavigationController(activity)
        } else {
            SingleControllerState.None
        }
        var clearNavEntries = false
        var navToLog: PendingNavigationDestination? = null
        var composeClaimToLog: ComposeScreenClaim? = null
        var carriedOverNavCallback: (() -> Unit)? = null
        var fallbackDelayMs = ONE_FRAME_DELAY_MS
        val runnableToSchedule: Runnable? = synchronized(this) {
            cancelPendingConfigUpdateLocked()
            if (!configManager.isAutoLogPageViewEnabled) {
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                clearAllAutoBoundVisitsLocked()
                pruneStaleBridgeClaimsLocked()
                resetComposeClaimLoggedStateLocked()
                pendingNavigationDestinations.clear()
                clearNavEntries = true
                return@synchronized null
            }
            ensureManualLatchSynced()
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked(onlyForActivity = activity)
            val skipReason = classifyActivitySkipLocked(activity)
            if (skipReason != AutoScreenSkipList.ActivitySkipReason.NONE) {
                if (
                    skipReason == AutoScreenSkipList.ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL &&
                    isTrackingPermitted() &&
                    !manualScreenLoggingDetected
                ) {
                    val paused = lastPausedActiveVisit
                    if (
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
                    if (isTrackingPermitted() && !manualScreenLoggingDetected) {
                        clearExcludedActivityAndPartnersLocked(activity)
                    }
                    lastPausedActiveVisit = null
                    skippedInterstitialReturnVisit = null
                }
                return@synchronized null
            }
            lastPausedActiveVisit = null
            val skippedReturn = skippedInterstitialReturnVisit
            skippedInterstitialReturnVisit = null

            val queuedList = drainPendingNavigationForActivityLocked(activity)
            val rawQueued = if (queuedList.size == 1) queuedList[0] else null
            val queuedNav = when (controllerState) {
                is SingleControllerState.Suppressed, SingleControllerState.Multiple -> null
                is SingleControllerState.Destination ->
                    rawQueued?.takeIf { it.controllerId == 0 || it.controllerId == controllerState.controllerId }
                SingleControllerState.None -> rawQueued?.takeIf { it.controllerId == 0 }
            }

            val activeComposeClaim = findActiveComposeClaimForActivityLocked(activity)

            // Configuration-change carry-over: keep visit ID only when auto-tracking is permitted,
            // manual latch is not set, and the restored destination matches.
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
                    val eligibleForCarryOver =
                        isTrackingPermitted() &&
                            !manualScreenLoggingDetected &&
                            !alreadyBound &&
                            !hasEarlyManual &&
                            controllerState !is SingleControllerState.Suppressed &&
                            controllerState !is SingleControllerState.Multiple &&
                            queuedList.size <= 1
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
                            // a bounded fallback for the remaining TTL + 1 ms if no claim arrives.
                            configChange.resumedActivityRef = WeakReference(activity)
                            fallbackDelayMs = (CONFIG_CHANGE_TTL_MS - elapsed).coerceAtLeast(0L) + 2L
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

            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized null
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
            if (
                matchesSkippedReturnActivity &&
                matchesSkippedReturnSession &&
                appStateManager.getBoundScreenViewIdForActivity(activity) == null &&
                !appStateManager.isEarlyManualLogRecordedForActivity(activity) &&
                controllerState !is SingleControllerState.Suppressed &&
                controllerState !is SingleControllerState.Multiple &&
                queuedList.size <= 1
            ) {
                val currentNavIdentity = queuedNav?.destinationIdentity
                    ?: (controllerState as? SingleControllerState.Destination)?.destinationIdentity
                    ?: activeComposeClaim?.claimIdentity
                val canRestoreSkippedReturn = when {
                    queuedNav != null ->
                        skippedReturn.destinationIdentity != null &&
                            skippedReturn.destinationIdentity == queuedNav.destinationIdentity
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
                    )
                    fallbackDelayMs = CONFIG_CHANGE_TTL_MS + 1L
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
                if (controllerState is SingleControllerState.Suppressed) {
                    clearAutoBoundVisitLocked(activity)
                    return@synchronized null
                }
                if (hasActiveBridgeClaimLocked(activity)) {
                    return@synchronized null
                }
                val liveBoundId = appStateManager.getBoundScreenViewIdForActivity(activity)
                val stillBound = activeComposeClaim.logged &&
                    activeComposeClaim.screenViewId != null &&
                    liveBoundId == activeComposeClaim.screenViewId
                if (stillBound) {
                    return@synchronized null
                }
                composeClaimToLog = activeComposeClaim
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
                    if (activeVisit != null || hasActiveBridgeClaimLocked(activity)) {
                        return@synchronized null
                    }
                }
            }

            val activityRef = WeakReference(activity)
            lateinit var runnable: Runnable
            runnable = Runnable { evaluatePendingActivity(activityRef, runnable) }
            pendingActivityRunnable = runnable
            pendingActivityRef = activityRef
            runnable
        }

        if (clearNavEntries) {
            clearNavigationEntryState()
            return
        }

        carriedOverNavCallback?.invoke()

        composeClaimToLog?.let { claim ->
            val adoptPending = synchronized(this) { getActiveAutoLoggedVisitLocked(activity) == null }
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

    private fun evaluatePendingActivity(activityRef: WeakReference<Activity>, expectedRunnable: Runnable) {
        val candidate = synchronized(this) {
            if (pendingActivityRunnable !== expectedRunnable) {
                return
            }
            pendingActivityRunnable = null
            pendingActivityRef = null
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return
            }
            val act = activityRef.get() ?: return
            if (act.isFinishing || appStateManager.currentActivity?.get() !== act) {
                return
            }
            if (
                isActivitySkipped(act) ||
                getActiveAutoLoggedVisitLocked(act) != null ||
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
                val navScreenViewId = logAutoScreenEvent(postState.screenName, adoptPending = false)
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
                        nowMs - pending.capturedAtMs in 0L..CONFIG_CHANGE_TTL_MS
                }
                if (pendingNavStillValid) {
                    return
                }
            }
        }

        val screenName = candidate.javaClass.simpleName
        if (screenName.isNullOrBlank()) {
            return
        }
        val screenViewId = logAutoScreenEvent(screenName, adoptPending = true)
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

    private fun logComposeClaimNow(
        activity: Activity?,
        claim: ComposeScreenClaim,
        adoptPending: Boolean,
        preservePending: Boolean = false,
    ): Boolean {
        val supersededVisit = activity?.let { target ->
            synchronized(this) {
                getActiveAutoLoggedVisitLocked(target)?.takeIf { it.controllerId != claim.controllerId }
            }
        }
        val attrs = claim.readAttributes()
        val screenViewId = logAutoScreenEvent(
            screenName = claim.screenName,
            adoptPending = adoptPending,
            customAttributes = attrs,
            includeAutoPageViewAttribute = false,
            preservePending = preservePending,
        )
        if (screenViewId != null) {
            synchronized(this) {
                if (composeScreenClaims.any { it === claim }) {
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
            clearPendingConfigChangeForActivityLocked(activity)
            if (isTrackingPermitted() && !manualScreenLoggingDetected && !isActivitySkipped(activity)) {
                val logged = getActiveAutoLoggedVisitLocked(activity)
                val bridgeClaim = if (logged == null) getActiveBridgeClaimLocked(activity) else null
                val activeSessionId = currentActiveSessionId()
                if (logged != null) {
                    lastPausedActiveVisit = SkippedInterstitialReturnVisit(
                        activityRef = WeakReference(activity),
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = logged.screenViewId,
                        destinationIdentity = logged.destinationIdentity,
                        screenName = logged.screenName,
                        controllerId = logged.controllerId,
                        sessionId = activeSessionId,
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
    }

    fun onActivityDestroyed(activity: Activity?) {
        if (activity == null) {
            return
        }
        flushPendingNavLogs(onlyForActivity = activity, allowFinishing = true)
        synchronized(this) {
            cancelPendingActivityLocked(onlyForActivity = activity)
            clearPendingConfigChangeForActivityLocked(activity)
            if (lastPausedActiveVisit?.activityRef?.get() === activity) {
                lastPausedActiveVisit = null
            }
            val skipped = skippedInterstitialReturnVisit
            if (skipped != null && skipped.activityRef.get() === activity) {
                if (isTrackingPermitted() && !manualScreenLoggingDetected && activity.isChangingConfigurations) {
                    skipped.destroyedForConfigChange = true
                } else {
                    skippedInterstitialReturnVisit = null
                }
            }
            if (isTrackingPermitted() && !manualScreenLoggingDetected && activity.isChangingConfigurations) {
                val logged = getActiveAutoLoggedVisitLocked(activity)
                val bridgeClaim = if (logged == null) getActiveBridgeClaimLocked(activity) else null
                if (logged != null) {
                    pendingConfigChangeVisit = PendingConfigChangeVisit(
                        activityClassName = activity.javaClass.name,
                        taskId = activity.taskId,
                        screenViewId = logged.screenViewId,
                        destinationIdentity = logged.destinationIdentity,
                        screenName = logged.screenName,
                        controllerId = logged.controllerId,
                        capturedAtMs = nowMs,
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
                }
            }
            removeAutoLoggedVisitLocked(activity)
            removeBridgeClaimLocked(activity)
            removeComposeClaimsForActivityLocked(activity)
            removeComposeExclusionsForActivityLocked(activity)
            clearPendingNavigationForLocked(activity, 0)
        }
    }

    /**
     * Called when a genuine native manual `logScreen` (or unmarked legacy wrapper call) runs.
     * Cancels any pending 1-frame Activity claim, latches `manualScreenLoggingDetected` for the
     * current app version, and returns the exact same-Activity automatic `screen_view_id` for
     * Rule 2 reuse on first-launch late manual calls whose screen name matches the automatic visit.
     */
    @JvmOverloads
    fun onNativeManualScreenLogged(screenName: String?, callerScreenViewId: String?, willBindScreenViewId: Boolean = true): String? {
        flushPendingNavLogs()
        return synchronized(this) {
            ensureManualLatchSynced()
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked()
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
            pendingNavigationDestinations.clear()
            val activeActivity = appStateManager.currentActivity?.get()
            val reusedId = if (
                willBindScreenViewId &&
                isBlankScreenViewId(callerScreenViewId) &&
                configManager.isAutoLogPageViewEnabled &&
                activeActivity != null &&
                !screenName.isNullOrBlank()
            ) {
                getActiveAutoLoggedVisitLocked(activeActivity)
                    ?.takeIf { it.screenName == screenName }
                    ?.screenViewId
            } else {
                null
            }
            clearAllAutoBoundVisitsLocked(excludeActivity = if (willBindScreenViewId) activeActivity else null)
            bridgeOwnedClaims.clear()
            resetComposeClaimLoggedStateLocked()
            if (willBindScreenViewId && activeActivity != null) {
                removeAutoLoggedVisitLocked(activeActivity)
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
            reusedId
        }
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
        synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
            cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = controllerId)
            if (activity != null && !activity.isChangingConfigurations && isTrackingPermitted() && !manualScreenLoggingDetected) {
                clearAutoBoundVisitLocked(activity, controllerId)
            }
        }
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
        return synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
            cancelPendingNavLogLocked(onlyForActivity = activity, onlyForControllerId = controllerId)
            clearPendingConfigChangeForActivityLocked(activity)
            removeBridgeClaimLocked(activity)
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized false
            }
            cancelPendingActivityLocked(onlyForActivity = activity)
            clearAutoBoundVisitLocked(activity, if (clearOnlyOwnVisit) controllerId else 0)
            true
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
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized null
            }
            cancelPendingActivityLocked(onlyForActivity = resolved)
            val skipReason = classifyActivitySkipLocked(resolved)
            val routeExcluded = AutoScreenSkipList.isRouteExcluded(screenName)
            if (skipReason != AutoScreenSkipList.ActivitySkipReason.NONE || routeExcluded) {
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
            val lastQueuedForController = pendingNavLogs.lastOrNull {
                it.activityRef.get() === resolved && it.controllerId == controllerId
            }
            if (lastQueuedForController != null && lastQueuedForController.destinationIdentity == destinationIdentity) {
                return false
            }
            // Preserve any placement ID minted for an earlier still-queued destination before
            // clearing the Activity's bound/pending ID for this new destination.
            val previousQueuedForActivity = pendingNavLogs.lastOrNull { it.activityRef.get() === resolved }
            if (previousQueuedForActivity != null && previousQueuedForActivity.capturedPendingScreenViewId == null) {
                previousQueuedForActivity.capturedPendingScreenViewId =
                    appStateManager.takePendingScreenViewIdForActivity(resolved)
            }
            // Clear the previous route's bound ID and any stale pending placement ID now so a
            // placement requested immediately after navigate() mints a fresh pending ID that the
            // deferred destination (or its TrackScreen claim) adopts once settled.
            // Save the displaced visit on the queued entry so an immediate same-frame popBackStack
            // back to the already-logged route can restore its binding without losing screen_view_id.
            val displacedVisit = getActiveAutoLoggedVisitLocked(resolved)
            clearAutoBoundVisitLocked(resolved)
            appStateManager.clearBoundScreenViewIdForActivity(resolved)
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
            val effectiveAdopt = capturedId == null && isLastForActivity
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
     * Claims a visible Jetpack Compose screen surface for automatic screen tracking without
     * setting `manualScreenLoggingDetected` or adding `is_auto_page_view=true`. Returns `true` if
     * a screen view was logged or carried over across a configuration change for this claim.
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
            )
            composeScreenClaims.add(claim)
            val target = resolvedActivity
            if (target != null) {
                cancelPendingActivityLocked(onlyForActivity = target)
            }
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                if (target != null) {
                    cancelPendingNavLogLocked(onlyForActivity = target)
                }
                return@synchronized false
            }
            if (target != null) {
                if (target.isFinishing || isActivitySkipped(target)) {
                    cancelPendingNavLogLocked(onlyForActivity = target)
                    clearPendingConfigChangeForActivityLocked(target)
                    clearAutoBoundVisitLocked(target)
                    return@synchronized false
                }
                if (appStateManager.currentActivity?.get() !== target) {
                    return@synchronized false
                }
                if (hasActiveBridgeClaimLocked(target)) {
                    return@synchronized false
                }
                val (earlier, latestCallback) = popPendingNavLogsForComposeLocked(
                    activity = target,
                    owner = owner,
                )
                earlierPendingNavLogs = earlier
                supersededNavOnLogged = latestCallback
                val hasUnmatchedPendingNav = hasPendingNavLogForActivityLocked(target)
                if (tryCarryOverNavigationConfigChangeLocked(target, claimIdentity, screenName, controllerId)) {
                    claim.logged = true
                    claim.screenViewId = appStateManager.getBoundScreenViewIdForActivity(target)
                    carriedOver = true
                    return@synchronized false
                }
                clearPendingConfigChangeForActivityLocked(target)
                adoptPending = !hasUnmatchedPendingNav && getActiveAutoLoggedVisitLocked(target) == null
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
            if (target != null && !target.isChangingConfigurations && isTrackingPermitted() && !manualScreenLoggingDetected) {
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
            val remainingToLog: ComposeScreenClaim? = synchronized(this) {
                if (
                    liveTarget.isFinishing ||
                    !isTrackingPermitted() ||
                    manualScreenLoggingDetected ||
                    isActivitySkipped(liveTarget) ||
                    appStateManager.currentActivity?.get() !== liveTarget ||
                    hasActiveBridgeClaimLocked(liveTarget) ||
                    getActiveAutoLoggedVisitLocked(liveTarget) != null ||
                    hasPendingNavLogForActivityLocked(liveTarget)
                ) {
                    return@postToMainThread
                }
                findActiveComposeClaimForActivityLocked(liveTarget)
            }
            val controllerState = querySingleNavigationController(liveTarget)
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
            composeScreenExclusions.add(
                ComposeScreenExclusion(
                    exclusionToken = exclusionToken,
                    activityRef = resolved?.let { WeakReference(it) },
                ),
            )
            if (resolved != null) {
                cancelPendingActivityLocked(onlyForActivity = resolved)
                val (earlier, latestCallback) = if (owner != null) {
                    popPendingNavLogsForComposeLocked(activity = resolved, owner = owner)
                } else {
                    emptyList<PendingNavLog>() to null
                }
                earlierPendingNavLogs = earlier
                val cancelled = if (latestCallback != null) {
                    CancelledNavLogs(listOf(latestCallback), null, null, removedAny = true)
                } else {
                    cancelPendingNavLogLocked(onlyForActivity = resolved)
                }
                if (!resolved.isChangingConfigurations && isTrackingPermitted() && !manualScreenLoggingDetected) {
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
            if (
                target != null &&
                !target.isChangingConfigurations &&
                !target.isFinishing &&
                isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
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
                !liveTarget.isFinishing &&
                    isTrackingPermitted() &&
                    !manualScreenLoggingDetected &&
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
                val isNavVisit = visit.destinationIdentity != null &&
                    !visit.destinationIdentity.startsWith(COMPOSE_IDENTITY_PREFIX)
                val routeExcluded = isNavVisit && AutoScreenSkipList.isRouteExcluded(visit.screenName)
                if (isActivitySkipped(act) || routeExcluded) {
                    clearAutoBoundVisitLocked(act)
                }
            }
            val currentAct = appStateManager.currentActivity?.get()
            if (
                currentAct != null &&
                isTrackingPermitted() &&
                !manualScreenLoggingDetected &&
                classifyActivitySkipLocked(currentAct) == AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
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
    }

    fun onConfigUpdated() {
        val enabledNow: Boolean
        val runnableToPost: Runnable? = synchronized(this) {
            ensureManualLatchSynced()
            cancelPendingConfigUpdateLocked()
            enabledNow = configManager.isAutoLogPageViewEnabled
            if (!enabledNow) {
                cancelPendingActivityLocked()
                cancelPendingNavLogLocked()
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                clearAllAutoBoundVisitsLocked()
                pruneStaleBridgeClaimsLocked()
                resetComposeClaimLoggedStateLocked()
                pendingNavigationDestinations.clear()
                return@synchronized null
            }
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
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
                autoLoggedVisits.clear()
                pruneStaleBridgeClaimsLocked()
                resetComposeClaimLoggedStateLocked()
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                pendingNavigationDestinations.clear()
            }
            clearNavigationEntryState()
        }
    }

    fun reset(clearLatch: Boolean = true) {
        synchronized(this) {
            cancelPendingConfigUpdateLocked()
            cancelPendingActivityLocked()
            cancelPendingNavLogLocked()
            autoLoggedVisits.clear()
            bridgeOwnedClaims.clear()
            composeScreenClaims.clear()
            composeScreenExclusions.clear()
            pendingNavigationDestinations.clear()
            pendingConfigChangeVisit = null
            lastPausedActiveVisit = null
            skippedInterstitialReturnVisit = null
            if (clearLatch) {
                manualScreenLoggingDetected = false
                appVersionChecked = false
                preferences.edit().clear().commit()
            }
        }
        clearNavigationEntryState()
        clearRegisteredComposeClaims()
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    companion object {
        const val MANUAL_LATCH_PREFS_FILE: String = "mp_auto_screen_tracker"
        internal const val IS_AUTO_PAGE_VIEW_KEY: String = "is_auto_page_view"
        internal const val IS_AUTO_PAGE_VIEW_VALUE: String = "true"
        internal const val KEY_HAS_MANUAL_SCREEN_VIEWS: String = "mp_has_manual_screen_views"
        internal const val KEY_MANUAL_LATCH_APP_VERSION: String = "mp_has_manual_screen_views_app_version"
        internal const val OBFUSCATED_RESOURCE_NAME: String = "0_resource_name_obfuscated"
        private const val ONE_FRAME_DELAY_MS: Long = 16L

        // Two frames covers exactly one extra frame. navigation-compose 2.8+ composes the
        // destination one frame after NavHost sees the back stack (LaunchedEffect + animateTo).
        // The TrackScreen claim wins only because the settle check is Handler-posted after that
        // frame; a future Navigation change that delays destination composition further would
        // silently reintroduce double views.
        private const val NAV_SETTLE_FRAMES: Int = 2
        private const val DECOR_ATTACH_FALLBACK_MS: Long = 500L
        private const val CONFIG_CHANGE_TTL_MS: Long = 5000L
        private const val COMPOSE_IDENTITY_PREFIX: String = "compose:"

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

        internal fun registerNavigationCallbacks(
            resetCallback: Runnable,
            clearEntriesCallback: Runnable,
            queryCallback: (Activity) -> SingleControllerState,
        ) {
            navigationResetCallback.set(resetCallback)
            navigationClearEntriesCallback.set(clearEntriesCallback)
            navigationQueryCallback.set(queryCallback)
        }

        @JvmStatic
        fun resetNavigationListeners() {
            navigationResetCallback.getAndSet(null)?.run()
            navigationClearEntriesCallback.set(null)
            navigationQueryCallback.set(null)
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

        internal fun querySingleNavigationController(activity: Activity): SingleControllerState = try {
            navigationQueryCallback.get()?.invoke(activity) ?: SingleControllerState.None
        } catch (_: LinkageError) {
            SingleControllerState.None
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
