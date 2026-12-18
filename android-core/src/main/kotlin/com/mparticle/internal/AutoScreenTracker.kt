package com.mparticle.internal

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    private var pendingConfigUpdateRunnable: Runnable? = null
    private val autoLoggedVisits: MutableList<AutoActivityVisit> = ArrayList()
    private val bridgeOwnedClaims: MutableList<BridgeActivityClaim> = ArrayList()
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

    private class PendingNavigationDestination(
        val activityRef: WeakReference<Activity>,
        val controllerId: Int,
        val screenName: String,
        val destinationIdentity: String,
        val onLogged: (() -> Unit)? = null,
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

    private fun isActivitySkipped(activity: Activity): Boolean = appStateManager.isOverlayOrNestedOverlayForAutoTracking(activity) ||
        AutoScreenSkipList.shouldSkipActivity(activity)

    private fun getActiveAutoLoggedVisitLocked(activity: Activity): AutoActivityVisit? {
        val visit = getAutoLoggedVisitLocked(activity) ?: return null
        return if (appStateManager.getBoundScreenViewIdForActivity(activity) == visit.screenViewId) visit else null
    }

    private fun clearAutoBoundVisitLocked(activity: Activity, controllerId: Int = 0) {
        val activeVisit = getActiveAutoLoggedVisitLocked(activity)
        val ownsActiveVisit = activeVisit != null && (controllerId == 0 || activeVisit.controllerId == controllerId)
        if (ownsActiveVisit) {
            removeAutoLoggedVisitLocked(activity, controllerId)
            appStateManager.clearBoundScreenViewIdForActivity(activity)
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
        val controllerState = if (configManager.isAutoLogPageViewEnabled) {
            querySingleNavigationController(activity)
        } else {
            SingleControllerState.None
        }
        var clearNavEntries = false
        var navToLog: PendingNavigationDestination? = null
        var carriedOverNavCallback: (() -> Unit)? = null
        var fallbackDelayMs = ONE_FRAME_DELAY_MS
        val runnableToSchedule: Runnable? = synchronized(this) {
            cancelPendingConfigUpdateLocked()
            if (!configManager.isAutoLogPageViewEnabled) {
                cancelPendingActivityLocked()
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                clearAllAutoBoundVisitsLocked()
                pruneStaleBridgeClaimsLocked()
                pendingNavigationDestinations.clear()
                clearNavEntries = true
                return@synchronized null
            }
            ensureManualLatchSynced()
            cancelPendingActivityLocked()
            if (isActivitySkipped(activity)) {
                if (isTrackingPermitted() && !manualScreenLoggingDetected) {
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
                        if (
                            configChange.destinationIdentity != null &&
                            currentNavIdentity == null &&
                            queuedNav == null &&
                            controllerState is SingleControllerState.None
                        ) {
                            // Compose Navigation creates and tracks its NavController during the first
                            // traversal after onActivityResumed; retain the pending visit until TTL so
                            // onNavigationDestinationChanged can carry it over, and schedule the
                            // Activity fallback right after TTL in case no controller attaches.
                            configChange.resumedActivityRef = WeakReference(activity)
                            fallbackDelayMs = CONFIG_CHANGE_TTL_MS + 1L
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
                                val carriedControllerId = queuedNav?.controllerId
                                    ?: (controllerState as? SingleControllerState.Destination)?.controllerId
                                    ?: configChange.controllerId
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
                                        queuedNav?.screenName ?: configChange.screenName,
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
                    val restoredControllerId = queuedNav?.controllerId
                        ?: (controllerState as? SingleControllerState.Destination)?.controllerId
                        ?: skippedReturn.controllerId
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
                            queuedNav?.screenName ?: skippedReturn.screenName,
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

            if (queuedNav != null) {
                if (AutoScreenSkipList.isRouteExcluded(queuedNav.screenName)) {
                    clearAutoBoundVisitLocked(activity)
                } else {
                    navToLog = queuedNav
                }
                return@synchronized null
            }

            val activeVisit = getActiveAutoLoggedVisitLocked(activity)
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
            if (isActivitySkipped(act) || getActiveAutoLoggedVisitLocked(act) != null || hasActiveBridgeClaimLocked(act)) {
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

    private fun logAutoScreenEvent(screenName: String, adoptPending: Boolean = true): String? {
        val instance = MParticle.getInstance() ?: return null
        if (instance.Internal().autoScreenTracker !== this) {
            return null
        }
        val attrs = HashMap<String, String>(1)
        attrs[IS_AUTO_PAGE_VIEW_KEY] = IS_AUTO_PAGE_VIEW_VALUE
        return instance.Internal().logAutoScreen(screenName, attrs, adoptPending)
    }

    fun onActivityPaused(activity: Activity?) {
        if (activity == null) {
            return
        }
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
    fun onNativeManualScreenLogged(screenName: String?, callerScreenViewId: String?, willBindScreenViewId: Boolean = true): String? =
        synchronized(this) {
            ensureManualLatchSynced()
            cancelPendingActivityLocked()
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

    /**
     * Called when a WebView bridge page view runs. Cancels any pending 1-frame Activity claim
     * without setting the native manual latch.
     */
    @JvmOverloads
    fun onBridgeScreenLogged(willBindScreenViewId: Boolean = true) {
        synchronized(this) {
            cancelPendingActivityLocked()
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
        synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
        }
    }

    internal fun onNavigationControllerUntracked(activity: Activity?, controllerId: Int) {
        synchronized(this) {
            clearPendingNavigationForLocked(activity, controllerId)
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
    internal fun onNavigationDestinationSuppressed(activity: Activity?, controllerId: Int = 0, clearOnlyOwnVisit: Boolean = false): Boolean =
        synchronized(this) {
            if (activity == null) {
                return@synchronized false
            }
            clearPendingNavigationForLocked(activity, controllerId)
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
     * - `true`: screen view was logged (or intentionally excluded while tracking is enabled),
     *   so the bridge should advance `lastBackStackEntryId`.
     * - `false`: tracking is off, manual-latched, or host Activity is not yet resumed (a deferred
     *   start destination invokes `onLogged` once resumed and logged).
     */
    internal fun onNavigationDestinationChanged(
        activity: Activity?,
        screenName: String?,
        destinationIdentity: String,
        controllerId: Int = 0,
        deferredPriorBridgeClaimId: String? = null,
        isDeferredReplay: Boolean = false,
        onLogged: (() -> Unit)? = null,
    ): Boolean {
        if (screenName.isNullOrBlank() || destinationIdentity.isBlank()) {
            return false
        }
        if (screenName.length > Constants.LIMIT_ATTR_KEY) {
            return onNavigationDestinationSuppressed(activity, controllerId)
        }
        val target: Activity? = synchronized(this) {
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
            invalidateBridgeClaimForDestinationChangeLocked(resolved, destinationIdentity)
            ensureManualLatchSynced()
            if (!isTrackingPermitted() || manualScreenLoggingDetected) {
                return@synchronized null
            }
            cancelPendingActivityLocked(onlyForActivity = resolved)
            if (isActivitySkipped(resolved) || AutoScreenSkipList.isRouteExcluded(screenName)) {
                clearPendingConfigChangeForActivityLocked(resolved)
                clearAutoBoundVisitLocked(resolved)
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
            resolved
        }
        if (target == null) {
            return false
        }
        val screenViewId = logAutoScreenEvent(screenName, adoptPending = false)
        if (screenViewId != null) {
            synchronized(this) {
                putAutoLoggedVisitLocked(
                    AutoActivityVisit(WeakReference(target), screenViewId, destinationIdentity, screenName, controllerId),
                )
            }
            return true
        }
        return false
    }

    internal fun onExclusionsUpdated() {
        synchronized(this) {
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
                val routeExcluded = visit.destinationIdentity != null && AutoScreenSkipList.isRouteExcluded(visit.screenName)
                if (isActivitySkipped(act) || routeExcluded) {
                    clearAutoBoundVisitLocked(act)
                }
            }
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
                pendingConfigChangeVisit = null
                lastPausedActiveVisit = null
                skippedInterstitialReturnVisit = null
                clearAllAutoBoundVisitsLocked()
                pruneStaleBridgeClaimsLocked()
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
                autoLoggedVisits.clear()
                pruneStaleBridgeClaimsLocked()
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
            autoLoggedVisits.clear()
            bridgeOwnedClaims.clear()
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
        private const val DECOR_ATTACH_FALLBACK_MS: Long = 500L
        private const val CONFIG_CHANGE_TTL_MS: Long = 5000L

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
