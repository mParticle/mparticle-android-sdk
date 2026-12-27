package com.mparticle.internal

import android.annotation.TargetApi
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.Nullable
import androidx.annotation.RestrictTo
import com.mparticle.MParticle
import com.mparticle.identity.IdentityApi.SingleUserIdentificationCallback
import com.mparticle.identity.IdentityApiRequest
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.listeners.InternalListenerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * This class is responsible for maintaining the session state by listening to the Activity lifecycle.
 */
open class AppStateManager
@JvmOverloads
constructor(context: Context, unitTesting: Boolean = false) {
    // Not synchronized: coverage tools can turn monitors in our minified bytecode into ART VerifyErrors.
    private val lock = ReentrantLock()
    private var mConfigManager: ConfigManager? = null
    var mContext: Context
    private val mPreferences: SharedPreferences
    open var session: InternalSession = InternalSession()

    open var currentActivity: WeakReference<Activity?>? = null
        set

    var currentActivityName: String? = null
        private set
    var mLastStoppedTime: AtomicLong

    /**
     * it can take some time between when an activity stops and when a new one (or the same one on a configuration change/rotation)
     * starts again, so use this handler and ACTIVITY_DELAY to determine when we're *really" in the background
     */
    @JvmField
    var delayedBackgroundCheckHandler: Handler = Handler(Looper.getMainLooper())

    private var lifecycleCallbacks: Application.ActivityLifecycleCallbacks? = null

    /**
     * Some providers need to know for the given session, how many 'interruptions' there were - how many
     * times did the user leave and return prior to the session timing out.
     */
    var mInterruptionCount: AtomicInteger = AtomicInteger(0)

    /**
     * Important to determine foreground-time length for a given session.
     * Uses the system-uptime clock to avoid devices which wonky clocks, or clocks
     * that change while the app is running.
     */
    private var mLastForegroundTime: Long = 0

    var mUnitTesting: Boolean = false
    internal var clockOverrideMs: (() -> Long)? = null
    internal var overlayActivityPredicate: ((Activity) -> Boolean)? = null
    private var mAutoScreenTracker: AutoScreenTracker? = null
    private var mMessageManager: MessageManager? = null
    open var launchUri: Uri? = null
        set
    var launchAction: String? = null
        private set

    @Volatile
    private var pendingScreenViewId: PendingScreenViewId? = null

    private val boundScreenViewIds: MutableList<BoundScreenViewId> = ArrayList()
    private val lastPartnerActivityByTask: MutableMap<Int, WeakReference<Activity>> = HashMap()
    private val lastResumedActivityByTask: MutableMap<Int, WeakReference<Activity>> = HashMap()
    private var creatingActivity: WeakReference<Activity>? = null
    private var startingActivity: WeakReference<Activity>? = null
    private var pausedActivity: WeakReference<Activity>? = null
    private var pendingPausedExplicitScreenViewId: BoundScreenViewId? = null
    private val recreatedActivities: MutableList<WeakReference<Activity>> = ArrayList()
    private var lastResumedRecreatedActivityRef: WeakReference<Activity>? = null
    private val suppressedPlacementActivities: MutableList<WeakReference<Activity>> = ArrayList()
    private val earlyManualLogActivities: MutableList<WeakReference<Activity>> = ArrayList()
    private val overlayPartnerBindings: MutableList<OverlayPartnerBinding> = ArrayList()

    private class OverlayPartnerBinding(
        val overlayRef: WeakReference<Activity>,
        val partnerRef: WeakReference<Activity>,
        val visitId: String?,
        val isRecognizedOverlay: Boolean,
    )

    internal class PendingReservationOwner(
        val controllerId: Int = 0,
        val fromExcludedRoute: Boolean = false,
        val destinationIdentity: String? = null,
        val fragmentIdentity: String? = null,
        val replacesBoundVisit: Boolean = false,
    )

    internal class SuspendedPendingScreenViewId(
        val id: String,
        val mintedAtElapsedRealtimeMs: Long,
        val wasBound: Boolean,
        val ownerControllerId: Int = 0,
        val fromExcludedRoute: Boolean = false,
        val ownerDestinationIdentity: String? = null,
    )

    internal class SuspendedBoundScreenViewId(val id: String, val placementMinted: Boolean = false, val fromExcludedRoute: Boolean = false)

    private class BoundScreenViewId(
        val id: String,
        val activityRef: WeakReference<Activity>,
        val placementMinted: Boolean = false,
        val fromExcludedRoute: Boolean = false,
    )

    private class PendingScreenViewId(
        val id: String,
        val activityRef: WeakReference<Activity>,
        val mintedAtElapsedRealtimeMs: Long,
        val ownerControllerId: Int = 0,
        val fromExcludedRoute: Boolean = false,
        val ownerDestinationIdentity: String? = null,
        val fragmentIdentity: String? = null,
    )

    init {
        mUnitTesting = unitTesting
        mContext = context.applicationContext
        mLastStoppedTime = AtomicLong(time)
        mPreferences = context.getSharedPreferences(Constants.PREFS_FILE, Context.MODE_PRIVATE)
        ConfigManager.addMpIdChangeListener { newMpid, previousMpid ->
            if (session != null) {
                session.addMpid(newMpid)
            }
        }
    }

    fun init(apiVersion: Int) {
        if (apiVersion >= Build.VERSION_CODES.ICE_CREAM_SANDWICH) {
            setupLifecycleCallbacks()
        }
    }

    fun setConfigManager(manager: ConfigManager?) {
        mConfigManager = manager
    }

    fun setMessageManager(manager: MessageManager?) {
        mMessageManager = manager
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun setAutoScreenTracker(tracker: AutoScreenTracker?) {
        mAutoScreenTracker = tracker
    }

    internal fun getBoundScreenViewIdForActivity(activity: Activity): String? = lock.withLock {
        getBoundScreenViewId(activity)
    }

    internal fun isPlacementMintedBoundScreenViewIdForActivity(
        activity: Activity,
        screenViewId: String,
        requireFromExcludedRoute: Boolean = false,
    ): Boolean = lock.withLock {
        val iterator = boundScreenViewIds.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                return@withLock entry.id == screenViewId &&
                    entry.placementMinted &&
                    (!requireFromExcludedRoute || entry.fromExcludedRoute)
            }
        }
        false
    }

    internal fun suspendBoundScreenViewIdForActivity(activity: Activity): SuspendedBoundScreenViewId? = lock.withLock {
        val iterator = boundScreenViewIds.iterator()
        var currentBound: BoundScreenViewId? = null
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                currentBound = entry
                break
            }
        }
        val found = currentBound ?: return@withLock null
        if (pendingScreenViewId?.activityRef?.get() === activity && pendingScreenViewId?.id == found.id) {
            return@withLock null
        }
        removeBoundScreenViewId(activity)
        SuspendedBoundScreenViewId(
            id = found.id,
            placementMinted = found.placementMinted,
            fromExcludedRoute = found.fromExcludedRoute,
        )
    }

    internal fun restoreBoundScreenViewIdForActivity(
        activity: Activity,
        screenViewId: String,
        placementMinted: Boolean = false,
        fromExcludedRoute: Boolean = false,
    ): Boolean = lock.withLock {
        if (currentActivity?.get() !== activity || getBoundScreenViewId(activity) != null || pendingScreenViewId?.activityRef?.get() === activity) {
            return@withLock false
        }
        putBoundScreenViewId(
            activity = activity,
            id = screenViewId,
            placementMinted = placementMinted,
            fromExcludedRoute = fromExcludedRoute,
        )
        true
    }

    internal fun suspendPendingScreenViewIdForActivity(activity: Activity): SuspendedPendingScreenViewId? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity) {
            return@withLock null
        }
        val nowMs = time
        pendingScreenViewId = null
        if (pending.fragmentIdentity != null || !isPendingScreenViewIdValid(pending, activity, nowMs)) {
            return@withLock null
        }
        val wasBound = getBoundScreenViewId(activity) == pending.id
        if (wasBound) {
            removeBoundScreenViewId(activity)
        }
        SuspendedPendingScreenViewId(
            id = pending.id,
            mintedAtElapsedRealtimeMs = pending.mintedAtElapsedRealtimeMs,
            wasBound = wasBound,
            ownerControllerId = pending.ownerControllerId,
            fromExcludedRoute = pending.fromExcludedRoute,
            ownerDestinationIdentity = pending.ownerDestinationIdentity,
        )
    }

    internal fun restorePendingScreenViewIdForActivity(
        activity: Activity,
        screenViewId: String,
        mintedAtElapsedRealtimeMs: Long,
        restoreBinding: Boolean,
        ownerControllerId: Int = 0,
        fromExcludedRoute: Boolean = false,
        ownerDestinationIdentity: String? = null,
    ): Boolean = lock.withLock {
        if (
            isScreenViewIdBlockedByConfig() ||
            currentActivity?.get() !== activity ||
            getBoundScreenViewId(activity) != null ||
            pendingScreenViewId?.activityRef?.get() === activity
        ) {
            return@withLock false
        }
        val restored = PendingScreenViewId(
            id = screenViewId,
            activityRef = WeakReference(activity),
            mintedAtElapsedRealtimeMs = mintedAtElapsedRealtimeMs,
            ownerControllerId = ownerControllerId,
            fromExcludedRoute = fromExcludedRoute,
            ownerDestinationIdentity = ownerDestinationIdentity,
        )
        val nowMs = time
        val stillPending = isPendingScreenViewIdValid(restored, activity, nowMs)
        if (stillPending) {
            pendingScreenViewId = restored
        }
        if (restoreBinding) {
            putBoundScreenViewId(
                activity = activity,
                id = screenViewId,
                placementMinted = true,
                fromExcludedRoute = fromExcludedRoute,
            )
        }
        stillPending || restoreBinding
    }

    internal fun peekPendingScreenViewIdOwnerForActivity(activity: Activity): PendingReservationOwner? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity) {
            return@withLock null
        }
        val nowMs = time
        if (!isPendingScreenViewIdValid(pending, activity, nowMs)) {
            pendingScreenViewId = null
            if (getBoundScreenViewId(activity) == pending.id) {
                removeBoundScreenViewId(activity)
            }
            return@withLock null
        }
        PendingReservationOwner(
            pending.ownerControllerId,
            pending.fromExcludedRoute,
            pending.ownerDestinationIdentity,
            pending.fragmentIdentity,
        )
    }

    internal fun peekActiveFragmentReservationIdentity(activity: Activity): String? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity || pending.fragmentIdentity == null) {
            return@withLock null
        }
        if (!isPendingScreenViewIdValid(pending, activity, time)) {
            return@withLock null
        }
        pending.fragmentIdentity
    }

    internal fun peekPendingScreenViewIdForFragment(activity: Activity, fragmentIdentity: String): String? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity || pending.fragmentIdentity != fragmentIdentity) {
            return@withLock null
        }
        if (!isPendingScreenViewIdValid(pending, activity, time)) {
            pendingScreenViewId = null
            return@withLock null
        }
        pending.id
    }

    internal fun clearPendingScreenViewIdForFragment(activity: Activity, fragmentIdentity: String) {
        lock.withLock {
            val pending = pendingScreenViewId ?: return
            if (pending.activityRef.get() === activity && pending.fragmentIdentity == fragmentIdentity) {
                pendingScreenViewId = null
            }
        }
    }

    internal fun peekPendingScreenViewIdForActivity(activity: Activity): String? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity || pending.fragmentIdentity != null) {
            return@withLock null
        }
        val nowMs = time
        if (!isPendingScreenViewIdValid(pending, activity, nowMs)) {
            pendingScreenViewId = null
            if (getBoundScreenViewId(activity) == pending.id) {
                removeBoundScreenViewId(activity)
            }
            return@withLock null
        }
        pending.id
    }

    internal fun takePendingScreenViewIdForActivity(activity: Activity): String? = lock.withLock {
        val pending = pendingScreenViewId ?: return@withLock null
        if (pending.activityRef.get() !== activity || pending.fragmentIdentity != null) {
            return@withLock null
        }
        val nowMs = time
        pendingScreenViewId = null
        if (!isPendingScreenViewIdValid(pending, activity, nowMs)) {
            if (getBoundScreenViewId(activity) == pending.id) {
                removeBoundScreenViewId(activity)
            }
            return@withLock null
        }
        pending.id
    }

    internal fun clearBoundScreenViewIdForActivity(activity: Activity, removePartnerOverlayBindings: Boolean = true, clearPending: Boolean = true) {
        lock.withLock {
            removeBoundScreenViewId(activity)
            if (removePartnerOverlayBindings) {
                removeOverlayBindings(activity)
            } else {
                removeOverlayBindingForOverlay(activity)
            }
            if (clearPending && pendingScreenViewId?.activityRef?.get() === activity) {
                pendingScreenViewId = null
            }
            if (clearPending && pendingPausedExplicitScreenViewId?.activityRef?.get() === activity) {
                pendingPausedExplicitScreenViewId = null
            }
        }
    }

    internal fun isOverlayOrNestedOverlayForAutoTracking(activity: Activity): Boolean = lock.withLock {
        isOverlayOrNestedOverlay(activity)
    }

    internal fun getOverlayPartnerForAutoTracking(activity: Activity): Activity? = lock.withLock {
        lookupOverlayBinding(activity)?.partnerRef?.get()
    }

    internal fun isEarlyManualLogRecordedForActivity(activity: Activity): Boolean = lock.withLock {
        containsWeakActivity(earlyManualLogActivities, activity)
    }

    internal fun wasLastResumedActivityRecreated(activity: Activity): Boolean = lock.withLock {
        lastResumedRecreatedActivityRef?.get() === activity
    }

    internal fun carryOverConfigChangeScreenViewId(activity: Activity, screenViewId: String) {
        lock.withLock {
            removeWeakActivity(recreatedActivities, activity)
            removeWeakActivity(suppressedPlacementActivities, activity)
            lastPartnerActivityByTask[activity.taskId] = WeakReference(activity)
            putBoundScreenViewId(activity, screenViewId)
        }
    }

    private val time: Long
        get() =
            clockOverrideMs?.invoke()
                ?: if (mUnitTesting) {
                    System.currentTimeMillis()
                } else {
                    SystemClock.elapsedRealtime()
                }

    private fun isOverlayClassName(className: String): Boolean = className == "com.rokt.roktsdk.ui.overlay.RoktModalActivity" ||
        className == "com.rokt.roktsdk.payment.paypal.PayPalRedirectActivity" ||
        className == "com.rokt.payment.extension.RoktStripePaymentActivity" ||
        className.startsWith("com.rokt.roktsdk.") ||
        className.startsWith("com.rokt.payment.")

    internal fun isOverlayActivity(activity: Activity): Boolean {
        overlayActivityPredicate?.let { return it(activity) }
        return isOverlayClassName(activity.javaClass.name)
    }

    private fun isNestedOverlayFlowClassName(className: String): Boolean =
        className.startsWith("com.stripe.android.") || className.startsWith("com.google.android.gms.wallet.")

    private fun isLiveBoundOverlayClassNameForPartner(partner: Activity, className: String): Boolean {
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            val existingPartner = binding.partnerRef.get()
            if (existingOverlay == null || existingPartner == null) {
                iterator.remove()
            } else if (existingPartner === partner && !existingOverlay.isFinishing) {
                if (existingOverlay.javaClass.name == className || existingOverlay.componentName?.className == className) {
                    return true
                }
            }
        }
        return false
    }

    private fun isNestedOverlayFlowActivity(activity: Activity, partner: Activity): Boolean {
        if (isNestedOverlayFlowClassName(activity.javaClass.name)) {
            return true
        }
        val componentClassName = activity.componentName?.className?.takeIf { it.isNotBlank() }
        if (componentClassName != null && isNestedOverlayFlowClassName(componentClassName)) {
            return true
        }
        val callerClassName = activity.callingActivity?.className?.takeIf { it.isNotBlank() } ?: return false
        return isOverlayClassName(callerClassName) || isLiveBoundOverlayClassNameForPartner(partner, callerClassName)
    }

    private fun isPendingScreenViewIdValid(pending: PendingScreenViewId, activity: Activity, nowMs: Long): Boolean {
        val elapsedMs = nowMs - pending.mintedAtElapsedRealtimeMs
        if (elapsedMs < 0L || elapsedMs > PENDING_SCREEN_VIEW_ID_TTL_MS) {
            return false
        }
        return pending.activityRef.get() === activity
    }

    private fun addWeakActivity(list: MutableList<WeakReference<Activity>>, activity: Activity) {
        val iterator = list.iterator()
        var present = false
        while (iterator.hasNext()) {
            val existing = iterator.next().get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                present = true
            }
        }
        if (!present) {
            list.add(WeakReference(activity))
        }
    }

    private fun containsWeakActivity(list: MutableList<WeakReference<Activity>>, activity: Activity): Boolean {
        val iterator = list.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                return true
            }
        }
        return false
    }

    private fun removeWeakActivity(list: MutableList<WeakReference<Activity>>, activity: Activity): Boolean {
        val iterator = list.iterator()
        var removed = false
        while (iterator.hasNext()) {
            val existing = iterator.next().get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    private fun bindOverlayToPartner(overlay: Activity, partner: Activity, inheritedVisitId: String? = null) {
        val isRecognizedOverlay = isOverlayActivity(overlay)
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            if (existingOverlay == null) {
                iterator.remove()
            } else if (existingOverlay === overlay) {
                return
            }
        }
        val visitId = getBoundScreenViewId(partner) ?: inheritedVisitId
        overlayPartnerBindings.add(
            OverlayPartnerBinding(
                WeakReference(overlay),
                WeakReference(partner),
                visitId,
                isRecognizedOverlay,
            ),
        )
    }

    private fun lookupOverlayBinding(overlay: Activity): OverlayPartnerBinding? {
        var matched: OverlayPartnerBinding? = null
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            if (existingOverlay == null) {
                iterator.remove()
            } else if (existingOverlay === overlay) {
                matched = binding
            }
        }
        if (matched != null && !matched.isRecognizedOverlay) {
            val partner = matched.partnerRef.get()
            if (partner == null || !hasLiveRecognizedOverlayBindingForPartner(partner)) {
                removeOverlayBindingForOverlay(overlay)
                return null
            }
        }
        return matched
    }

    private fun hasLiveRecognizedOverlayBindingForPartner(partner: Activity): Boolean {
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            val existingPartner = binding.partnerRef.get()
            if (existingOverlay == null || existingPartner == null) {
                iterator.remove()
            } else if (existingPartner === partner && binding.isRecognizedOverlay && !existingOverlay.isFinishing) {
                return true
            }
        }
        return false
    }

    private fun pruneOrphanedInferredOverlayBindings() {
        val partnersWithRecognizedOverlay = IdentityHashMap<Activity, Boolean>()
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            val existingPartner = binding.partnerRef.get()
            if (existingOverlay == null || existingPartner == null) {
                iterator.remove()
            } else if (binding.isRecognizedOverlay && !existingOverlay.isFinishing) {
                partnersWithRecognizedOverlay[existingPartner] = true
            }
        }
        val pruneIterator = overlayPartnerBindings.iterator()
        while (pruneIterator.hasNext()) {
            val binding = pruneIterator.next()
            if (!binding.isRecognizedOverlay) {
                val existingPartner = binding.partnerRef.get()
                if (existingPartner == null || !partnersWithRecognizedOverlay.containsKey(existingPartner)) {
                    pruneIterator.remove()
                }
            }
        }
    }

    private fun removeOverlayBindingForOverlay(overlay: Activity) {
        var removedRecognizedOverlay = false
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            if (existingOverlay == null || existingOverlay === overlay) {
                if (binding.isRecognizedOverlay) {
                    removedRecognizedOverlay = true
                }
                iterator.remove()
            }
        }
        if (removedRecognizedOverlay) {
            pruneOrphanedInferredOverlayBindings()
        }
    }

    private fun removeOverlayBindings(activity: Activity) {
        var removedRecognizedOverlay = false
        val iterator = overlayPartnerBindings.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next()
            val existingOverlay = binding.overlayRef.get()
            val existingPartner = binding.partnerRef.get()
            if (existingOverlay == null || existingOverlay === activity || existingPartner == null || existingPartner === activity) {
                if (binding.isRecognizedOverlay) {
                    removedRecognizedOverlay = true
                }
                iterator.remove()
            }
        }
        if (removedRecognizedOverlay) {
            pruneOrphanedInferredOverlayBindings()
        }
    }

    private fun putBoundScreenViewId(activity: Activity, id: String, placementMinted: Boolean = false, fromExcludedRoute: Boolean = false) {
        val iterator = boundScreenViewIds.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().activityRef.get()
            if (existing == null || existing === activity) {
                iterator.remove()
            }
        }
        boundScreenViewIds.add(BoundScreenViewId(id, WeakReference(activity), placementMinted, fromExcludedRoute))
    }

    private fun getBoundScreenViewId(activity: Activity): String? {
        val iterator = boundScreenViewIds.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val existing = entry.activityRef.get()
            if (existing == null) {
                iterator.remove()
            } else if (existing === activity) {
                return entry.id
            }
        }
        return null
    }

    private fun removeBoundScreenViewId(activity: Activity) {
        val iterator = boundScreenViewIds.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().activityRef.get()
            if (existing == null || existing === activity) {
                iterator.remove()
            }
        }
    }

    private fun isOverlayOrNestedOverlay(activity: Activity): Boolean = isOverlayActivity(activity) || lookupOverlayBinding(activity) != null

    private fun removeLastPartnerActivity(activity: Activity) {
        val iterator = lastPartnerActivityByTask.entries.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().value.get()
            if (existing == null || existing === activity) {
                iterator.remove()
            }
        }
    }

    private fun removeLastResumedActivity(activity: Activity) {
        val iterator = lastResumedActivityByTask.entries.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().value.get()
            if (existing == null || existing === activity) {
                iterator.remove()
            }
        }
    }

    private fun isScreenViewIdBlockedByConfig(): Boolean = mConfigManager?.isEnabled == false || mConfigManager?.optedOut == true

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun clearScreenViewIds() {
        lock.withLock {
            boundScreenViewIds.clear()
            pendingScreenViewId = null
            pendingPausedExplicitScreenViewId = null
            overlayPartnerBindings.clear()
        }
        mAutoScreenTracker?.onScreenViewIdsCleared()
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun clearAllScreenViewState() {
        lock.withLock {
            boundScreenViewIds.clear()
            pendingScreenViewId = null
            lastPartnerActivityByTask.clear()
            lastResumedActivityByTask.clear()
            creatingActivity = null
            startingActivity = null
            pausedActivity = null
            pendingPausedExplicitScreenViewId = null
            recreatedActivities.clear()
            lastResumedRecreatedActivityRef = null
            suppressedPlacementActivities.clear()
            earlyManualLogActivities.clear()
            overlayPartnerBindings.clear()
        }
    }

    private fun clearScreenViewIdsOnSessionStart() {
        lock.withLock {
            val nowMs = time
            val activeActivity = currentActivity?.get()
            val pending = pendingScreenViewId
            if (pending != null && activeActivity != null && isPendingScreenViewIdValid(pending, activeActivity, nowMs)) {
                val activeBound = getBoundScreenViewId(activeActivity)
                boundScreenViewIds.clear()
                if (activeBound == pending.id) {
                    boundScreenViewIds.add(
                        BoundScreenViewId(
                            id = pending.id,
                            activityRef = WeakReference(activeActivity),
                            placementMinted = true,
                            fromExcludedRoute = pending.fromExcludedRoute,
                        ),
                    )
                }
            } else {
                boundScreenViewIds.clear()
                pendingScreenViewId = null
            }
        }
        mAutoScreenTracker?.onScreenViewIdsCleared()
    }

    private fun reconcileScreenViewIdsOnActivityResumed(activity: Activity?) {
        if (activity == null) {
            return
        }
        lock.withLock {
            if (creatingActivity?.get() === activity) {
                creatingActivity = null
            }
            if (startingActivity?.get() === activity) {
                startingActivity = null
            }
            pausedActivity = null
            val pendingPausedExplicit = pendingPausedExplicitScreenViewId
            pendingPausedExplicitScreenViewId = null
            if (pendingPausedExplicit != null && pendingPausedExplicit.activityRef.get() === activity && !isOverlayActivity(activity)) {
                removeOverlayBindingForOverlay(activity)
                if (pendingScreenViewId?.activityRef?.get() === activity) {
                    pendingScreenViewId = null
                }
                removeWeakActivity(suppressedPlacementActivities, activity)
                removeWeakActivity(recreatedActivities, activity)
                putBoundScreenViewId(activity, pendingPausedExplicit.id)
            }
            val nowMs = time
            val pending = pendingScreenViewId
            if (pending != null) {
                val elapsedMs = nowMs - pending.mintedAtElapsedRealtimeMs
                if (elapsedMs < 0L || elapsedMs > PENDING_SCREEN_VIEW_ID_TTL_MS || pending.activityRef.get() == null) {
                    pendingScreenViewId = null
                }
            }
            val previousPartner = lastPartnerActivityByTask[activity.taskId]?.get()
            val previousResumed = lastResumedActivityByTask[activity.taskId]?.get()
            val previousResumedOverlayBinding = previousResumed?.let { lookupOverlayBinding(it) }
            val overlayPartner = previousResumedOverlayBinding?.partnerRef?.get() ?: previousPartner
            val resumedFromOverlay =
                overlayPartner != null &&
                    hasLiveRecognizedOverlayBindingForPartner(overlayPartner) &&
                    activity !== overlayPartner &&
                    activity !== previousPartner &&
                    previousResumed !== overlayPartner &&
                    isNestedOverlayFlowActivity(activity, overlayPartner) &&
                    getBoundScreenViewId(activity) == null &&
                    !containsWeakActivity(suppressedPlacementActivities, activity)
            lastResumedActivityByTask[activity.taskId] = WeakReference(activity)
            if (isOverlayActivity(activity) || lookupOverlayBinding(activity) != null || resumedFromOverlay) {
                if (overlayPartner != null) {
                    bindOverlayToPartner(activity, overlayPartner, previousResumedOverlayBinding?.visitId)
                }
                return
            }
            if (previousPartner != null && previousPartner !== activity) {
                removeBoundScreenViewId(previousPartner)
                removeWeakActivity(suppressedPlacementActivities, previousPartner)
            }
            lastPartnerActivityByTask[activity.taskId] = WeakReference(activity)
            val isRecreated = removeWeakActivity(recreatedActivities, activity)
            lastResumedRecreatedActivityRef = if (isRecreated) WeakReference(activity) else null
            if (isRecreated) {
                addWeakActivity(suppressedPlacementActivities, activity)
            }
            val currentPending = pendingScreenViewId
            if (currentPending != null && currentPending.activityRef.get() !== activity) {
                pendingScreenViewId = null
            }
        }
    }

    /**
     * Returns the active per-screen visit identifier, or null when no screen is active.
     *
     * Supported ordering:
     * - Multi-Activity apps: placements called before or after `MParticle.logScreen` on the same
     *   resumed Activity instance share one `screen_view_id` within the 2,000 ms pending window.
     * - Single-Activity apps (Fragment or Compose navigation): every destination shares the
     *   Activity's binding, so the app-facing contract is to call `MParticle.logScreen` on every
     *   destination entry, including back navigation, before `selectPlacements`
     *   ([reservePendingScreenViewId] is an internal library-group hook for SDK navigation
     *   integrations).
     * - Early calls before an Activity is resumed and Activity recreations (rotation, theme, locale):
     *   unbound calls omit SDK-inferred IDs, and recreated Activity instances never inherit the
     *   previous instance's ID or mint a placement-only replacement until a positively identified
     *   screen entry occurs.
     */
    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    open fun getCurrentScreenViewId(): String? = lock.withLock {
        val activeActivity = currentActivity?.get() ?: return null
        getBoundScreenViewId(activeActivity)
    }

    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    open fun reservePendingScreenViewId(): String? {
        val activeActivitySnapshot = currentActivity?.get()
        val reservationOwner = activeActivitySnapshot?.let { mAutoScreenTracker?.resolvePlacementReservationOwner(it) }
        return lock.withLock {
            if (isScreenViewIdBlockedByConfig()) {
                return null
            }
            val activeActivity = currentActivity?.get() ?: return null
            if (isOverlayActivity(activeActivity)) {
                return null
            }
            removeOverlayBindingForOverlay(activeActivity)
            val previousPartner = lastPartnerActivityByTask[activeActivity.taskId]?.get()
            if (previousPartner != null && previousPartner !== activeActivity) {
                removeBoundScreenViewId(previousPartner)
                removeWeakActivity(suppressedPlacementActivities, previousPartner)
            }
            val nowMs = time
            lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
            removeWeakActivity(suppressedPlacementActivities, activeActivity)
            removeWeakActivity(recreatedActivities, activeActivity)
            val existing = pendingScreenViewId
            if (existing != null && existing.fragmentIdentity == null && isPendingScreenViewIdValid(existing, activeActivity, nowMs)) {
                return existing.id
            }
            val owner = if (activeActivity === activeActivitySnapshot) reservationOwner else null
            val minted = UUID.randomUUID().toString()
            pendingScreenViewId = PendingScreenViewId(
                id = minted,
                activityRef = WeakReference(activeActivity),
                mintedAtElapsedRealtimeMs = nowMs,
                ownerControllerId = owner?.controllerId ?: 0,
                fromExcludedRoute = owner?.fromExcludedRoute ?: false,
                ownerDestinationIdentity = owner?.destinationIdentity,
            )
            removeBoundScreenViewId(activeActivity)
            minted
        }
    }

    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    @JvmOverloads
    open fun mintOrAdoptScreenViewId(callerScreenViewId: String? = null): String? =
        mintOrAdoptScreenViewId(callerScreenViewId, adoptPending = true, targetActivity = null, preservePending = false)

    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    open fun mintOrAdoptScreenViewId(callerScreenViewId: String?, adoptPending: Boolean): String? =
        mintOrAdoptScreenViewId(callerScreenViewId, adoptPending, targetActivity = null, preservePending = false)

    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    @JvmOverloads
    open fun mintOrAdoptScreenViewId(
        callerScreenViewId: String?,
        adoptPending: Boolean,
        targetActivity: Activity?,
        preservePending: Boolean = false,
        bindToActivity: Boolean = true,
    ): String? = lock.withLock {
        if (isScreenViewIdBlockedByConfig()) {
            return null
        }
        val nowMs = time
        val nonBlankCallerId = callerScreenViewId?.takeIf {
            !AutoScreenTracker.isBlankScreenViewId(it) && it.length <= Constants.LIMIT_ATTR_VALUE
        }
        val activeActivity = targetActivity ?: currentActivity?.get()
        if (activeActivity == null) {
            val earlyActivity = startingActivity?.get() ?: creatingActivity?.get()
            if (earlyActivity != null) {
                if (!isOverlayActivity(earlyActivity)) {
                    addWeakActivity(earlyManualLogActivities, earlyActivity)
                    if (pendingScreenViewId?.activityRef?.get() === earlyActivity) {
                        pendingScreenViewId = null
                    }
                    if (nonBlankCallerId != null) {
                        removeWeakActivity(suppressedPlacementActivities, earlyActivity)
                        removeWeakActivity(recreatedActivities, earlyActivity)
                        putBoundScreenViewId(earlyActivity, nonBlankCallerId)
                    } else {
                        addWeakActivity(suppressedPlacementActivities, earlyActivity)
                        removeBoundScreenViewId(earlyActivity)
                    }
                }
            } else {
                val transitioningActivity = pausedActivity?.get()
                if (transitioningActivity != null && !transitioningActivity.isFinishing && !isOverlayActivity(transitioningActivity)) {
                    if (pendingScreenViewId?.activityRef?.get() === transitioningActivity) {
                        pendingScreenViewId = null
                    }
                    if (nonBlankCallerId != null) {
                        pendingPausedExplicitScreenViewId = BoundScreenViewId(nonBlankCallerId, WeakReference(transitioningActivity))
                    } else {
                        if (pendingPausedExplicitScreenViewId?.activityRef?.get() === transitioningActivity) {
                            pendingPausedExplicitScreenViewId = null
                        }
                        addWeakActivity(suppressedPlacementActivities, transitioningActivity)
                        removeBoundScreenViewId(transitioningActivity)
                    }
                }
            }
            return nonBlankCallerId
        }
        if (isOverlayActivity(activeActivity)) {
            return nonBlankCallerId
        }
        removeOverlayBindingForOverlay(activeActivity)
        val isTargetCurrent = targetActivity == null || currentActivity?.get() === activeActivity
        if (isTargetCurrent) {
            val previousPartner = lastPartnerActivityByTask[activeActivity.taskId]?.get()
            if (previousPartner != null && previousPartner !== activeActivity) {
                removeBoundScreenViewId(previousPartner)
                removeWeakActivity(suppressedPlacementActivities, previousPartner)
            }
        }
        val pending = pendingScreenViewId
        val clearsPending = (!preservePending || adoptPending || (bindToActivity && nonBlankCallerId != null)) &&
            (isTargetCurrent || pending?.activityRef?.get() === activeActivity)
        if (clearsPending) {
            pendingScreenViewId = null
        }
        if (isTargetCurrent) {
            lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
        }
        removeWeakActivity(suppressedPlacementActivities, activeActivity)
        removeWeakActivity(recreatedActivities, activeActivity)
        val resolved =
            if (nonBlankCallerId != null) {
                nonBlankCallerId
            } else if (
                adoptPending &&
                pending != null &&
                pending.fragmentIdentity == null &&
                isPendingScreenViewIdValid(pending, activeActivity, nowMs)
            ) {
                pending.id
            } else {
                UUID.randomUUID().toString()
            }
        if (bindToActivity) {
            putBoundScreenViewId(activeActivity, resolved)
        }
        resolved
    }

    /**
     * Returns the active Activity's `screen_view_id` for placement correlation, minting one if none
     * is bound yet. When `AutoLogPageView` is enabled and a plain full-screen Fragment is opening
     * or returning before its page view is logged, reserves and returns a Fragment-tagged ID
     * without overwriting the Activity's active binding. In manual-tracking apps or single-Activity
     * apps with `AutoLogPageView` off, every destination shares the Activity's binding; call
     * `MParticle.logScreen` on every destination entry, including back navigation, before
     * requesting placements.
     */
    @Nullable
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    open fun getOrCreateScreenViewIdForPlacement(): String? {
        val activeActivitySnapshot = currentActivity?.get()
        val reservationOwner = activeActivitySnapshot?.let { mAutoScreenTracker?.resolvePlacementReservationOwner(it) }
        val hasNavOwner = reservationOwner != null && (reservationOwner.controllerId != 0 || reservationOwner.fromExcludedRoute)
        val incomingFragment = if (activeActivitySnapshot != null && !hasNavOwner) {
            mAutoScreenTracker?.resolveIncomingPlainFragmentForPlacement(activeActivitySnapshot)
                ?: AutoScreenTracker.IncomingFragmentPlacementState.Unread
        } else {
            AutoScreenTracker.IncomingFragmentPlacementState.Unread
        }
        return lock.withLock {
            if (isScreenViewIdBlockedByConfig()) {
                return null
            }
            val nowMs = time
            val activeActivity = currentActivity?.get() ?: return null
            if (isOverlayOrNestedOverlay(activeActivity)) {
                return lookupOverlayBinding(activeActivity)?.visitId
            }
            if (containsWeakActivity(suppressedPlacementActivities, activeActivity)) {
                return null
            }
            if (removeWeakActivity(recreatedActivities, activeActivity)) {
                addWeakActivity(suppressedPlacementActivities, activeActivity)
                return null
            }
            val previousPartner = lastPartnerActivityByTask[activeActivity.taskId]?.get()
            if (previousPartner != null && previousPartner !== activeActivity) {
                removeBoundScreenViewId(previousPartner)
                removeWeakActivity(suppressedPlacementActivities, previousPartner)
            }
            val owner = if (activeActivity === activeActivitySnapshot) reservationOwner else null
            val currentPending = pendingScreenViewId
            val validPending = currentPending?.takeIf { isPendingScreenViewIdValid(it, activeActivity, nowMs) }
            val currentBound = getBoundScreenViewId(activeActivity)
            if (activeActivity === activeActivitySnapshot && !hasNavOwner) {
                when (incomingFragment) {
                    is AutoScreenTracker.IncomingFragmentPlacementState.Reserve -> {
                        val existingTaggedId = validPending?.takeIf {
                            it.fragmentIdentity == incomingFragment.fragmentIdentity
                        }?.id
                        if (existingTaggedId != null) {
                            return existingTaggedId
                        }
                        val existingUntagged = validPending?.takeIf {
                            it.fragmentIdentity == null &&
                                it.ownerControllerId == 0 &&
                                !it.fromExcludedRoute
                        }
                        if (existingUntagged != null && (incomingFragment.isResumed || currentBound == null || currentBound == existingUntagged.id)) {
                            lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                            putBoundScreenViewId(
                                activity = activeActivity,
                                id = existingUntagged.id,
                                placementMinted = true,
                                fromExcludedRoute = existingUntagged.fromExcludedRoute,
                            )
                            return existingUntagged.id
                        }
                        val minted = UUID.randomUUID().toString()
                        lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                        pendingScreenViewId = PendingScreenViewId(
                            id = minted,
                            activityRef = WeakReference(activeActivity),
                            mintedAtElapsedRealtimeMs = nowMs,
                            ownerControllerId = 0,
                            fromExcludedRoute = false,
                            fragmentIdentity = incomingFragment.fragmentIdentity,
                        )
                        return minted
                    }
                    AutoScreenTracker.IncomingFragmentPlacementState.None -> {
                        if (currentPending != null && currentPending.fragmentIdentity != null) {
                            pendingScreenViewId = null
                        }
                    }
                    AutoScreenTracker.IncomingFragmentPlacementState.Unread -> Unit
                }
            }
            val pending = pendingScreenViewId
            if (pending != null) {
                if (pending.fragmentIdentity == null && isPendingScreenViewIdValid(pending, activeActivity, nowMs)) {
                    val ownerMatches = owner == null ||
                        (
                            pending.fromExcludedRoute == owner.fromExcludedRoute &&
                                (pending.ownerControllerId == 0 || owner.controllerId == 0 || pending.ownerControllerId == owner.controllerId) &&
                                (
                                    pending.ownerDestinationIdentity == null ||
                                        owner.destinationIdentity == null ||
                                        pending.ownerDestinationIdentity == owner.destinationIdentity
                                    )
                            )
                    if (ownerMatches) {
                        lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                        if (owner?.replacesBoundVisit != true) {
                            putBoundScreenViewId(
                                activity = activeActivity,
                                id = pending.id,
                                placementMinted = true,
                                fromExcludedRoute = pending.fromExcludedRoute,
                            )
                        }
                        return pending.id
                    }
                    if (getBoundScreenViewId(activeActivity) == pending.id) {
                        removeBoundScreenViewId(activeActivity)
                    }
                }
                val preserveUnreadTagged = incomingFragment is AutoScreenTracker.IncomingFragmentPlacementState.Unread &&
                    pending.fragmentIdentity != null &&
                    isPendingScreenViewIdValid(pending, activeActivity, nowMs)
                if (preserveUnreadTagged) {
                    if (!hasNavOwner) {
                        getBoundScreenViewId(activeActivity)?.let {
                            lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                            return it
                        }
                        lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                        return pending.id
                    }
                } else {
                    pendingScreenViewId = null
                }
            }
            val activeBoundId = getBoundScreenViewId(activeActivity)
            if (activeBoundId != null && owner?.replacesBoundVisit != true) {
                lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
                return activeBoundId
            }
            val minted = UUID.randomUUID().toString()
            lastPartnerActivityByTask[activeActivity.taskId] = WeakReference(activeActivity)
            pendingScreenViewId = PendingScreenViewId(
                id = minted,
                activityRef = WeakReference(activeActivity),
                mintedAtElapsedRealtimeMs = nowMs,
                ownerControllerId = owner?.controllerId ?: 0,
                fromExcludedRoute = owner?.fromExcludedRoute ?: false,
                ownerDestinationIdentity = owner?.destinationIdentity,
            )
            if (owner?.replacesBoundVisit != true) {
                putBoundScreenViewId(
                    activity = activeActivity,
                    id = minted,
                    placementMinted = true,
                    fromExcludedRoute = owner?.fromExcludedRoute ?: false,
                )
            }
            minted
        }
    }

    fun onActivityResumed(activity: Activity?) {
        try {
            currentActivityName = getActivityName(activity)

            val interruptions = mInterruptionCount.get()
            if (!mInitialized || !session.isActive) {
                mInterruptionCount = AtomicInteger(0)
            }
            var previousSessionPackage: String? = null
            var previousSessionUri: String? = null
            var previousSessionParameters: String? = null
            if (activity != null) {
                val callingApplication = activity.callingActivity
                if (callingApplication != null) {
                    previousSessionPackage = callingApplication.packageName
                }
                if (activity.intent != null) {
                    previousSessionUri = activity.intent.dataString
                    if (launchUri == null) {
                        launchUri = activity.intent.data
                    }
                    if (launchAction == null) {
                        launchAction = activity.intent.action
                    }
                    if (activity.intent.extras?.getBundle(Constants.External.APPLINK_KEY) != null) {
                        val parameters = JSONObject()
                        try {
                            parameters.put(
                                Constants.External.APPLINK_KEY,
                                MPUtility.wrapExtras(
                                    activity.intent.extras?.getBundle(Constants.External.APPLINK_KEY),
                                ),
                            )
                        } catch (e: Exception) {
                            Logger.error("Exception on onActivityResumed ")
                        }
                        previousSessionParameters = parameters.toString()
                    }
                }
            }

            session.updateBackgroundTime(mLastStoppedTime, time)

            var isBackToForeground = false
            if (!mInitialized) {
                initialize(
                    currentActivityName,
                    previousSessionUri,
                    previousSessionParameters,
                    previousSessionPackage,
                )
            } else if (isBackgrounded() && mLastStoppedTime.get() > 0) {
                isBackToForeground = true
                mMessageManager?.postToMessageThread(CheckAdIdRunnable(mConfigManager))
                logStateTransition(
                    Constants.StateTransitionType.STATE_TRANS_FORE,
                    currentActivityName,
                    mLastStoppedTime.get() - mLastForegroundTime,
                    time - mLastStoppedTime.get(),
                    previousSessionUri,
                    previousSessionParameters,
                    previousSessionPackage,
                    interruptions,
                )
            }
            CoroutineScope(Dispatchers.IO).launch {
                mConfigManager?.setPreviousAdId()
            }
            mLastForegroundTime = time

            reconcileScreenViewIdsOnActivityResumed(activity)

            if (currentActivity != null) {
                currentActivity?.clear()
                currentActivity = null
            }
            currentActivity = WeakReference(activity)

            val instance = MParticle.getInstance()
            if (instance != null) {
                if (isBackToForeground) {
                    instance.Internal().kitManager.onApplicationForeground()
                    Logger.debug("App foregrounded.")
                }
                instance.Internal().kitManager.onActivityResumed(activity)
            }
            mAutoScreenTracker?.onActivityResumed(activity)
        } catch (e: Exception) {
            Logger.verbose("Failed while trying to track activity resume: " + e.message)
        }
    }

    fun onActivityPaused(activity: Activity) {
        try {
            mPreferences.edit().putBoolean(Constants.PrefKeys.CRASHED_IN_FOREGROUND, false).apply()
            mLastStoppedTime = AtomicLong(time)
            val wasCurrent = currentActivity != null && activity === currentActivity?.get()
            if (wasCurrent) {
                mAutoScreenTracker?.flushPendingNavLogsForActivity(activity)
                currentActivity?.clear()
                currentActivity = null
            }
            lock.withLock {
                if (wasCurrent) {
                    pausedActivity = WeakReference(activity)
                }
                if (activity.isFinishing) {
                    removeOverlayBindingForOverlay(activity)
                }
            }

            delayedBackgroundCheckHandler.postDelayed(
                {
                    try {
                        if (isBackgrounded()) {
                            checkSessionTimeout()
                            logBackgrounded()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                },
                ACTIVITY_DELAY,
            )

            mAutoScreenTracker?.onActivityPaused(activity)

            val instance = MParticle.getInstance()
            if (instance != null) {
                instance.Internal().kitManager.onActivityPaused(activity)
            }
        } catch (e: Exception) {
            Logger.verbose("Failed while trying to track activity pause: " + e.message)
        }
    }

    fun ensureActiveSession() {
        if (!mInitialized) {
            initialize(null, null, null, null)
        }
        session.mLastEventTime = System.currentTimeMillis()
        if (!session.isActive) {
            newSession()
        } else {
            mMessageManager?.updateSessionEnd(this.session)
        }
    }

    fun logStateTransition(
        transitionType: String?,
        currentActivity: String?,
        previousForegroundTime: Long,
        suspendedTime: Long,
        dataString: String?,
        launchParameters: String?,
        launchPackage: String?,
        interruptions: Int,
    ) {
        if (mConfigManager?.isEnabled == true) {
            ensureActiveSession()
            mMessageManager?.logStateTransition(
                transitionType,
                currentActivity,
                dataString,
                launchParameters,
                launchPackage,
                previousForegroundTime,
                suspendedTime,
                interruptions,
            )
        }
    }

    fun logStateTransition(transitionType: String?, currentActivity: String?) {
        logStateTransition(transitionType, currentActivity, 0, 0, null, null, null, 0)
    }

    /**
     * Creates a new session and generates the start-session message.
     */
    private fun newSession() {
        startSession()
        mMessageManager?.startSession(session)
        Logger.debug("Started new session")
        mMessageManager?.startUploadLoop()
        enableLocationTracking()
        checkSessionTimeout()
    }

    private fun enableLocationTracking() {
        if (mPreferences.contains(Constants.PrefKeys.LOCATION_PROVIDER)) {
            val provider = mPreferences.getString(Constants.PrefKeys.LOCATION_PROVIDER, null)
            val minTime = mPreferences.getLong(Constants.PrefKeys.LOCATION_MINTIME, 0)
            val minDistance = mPreferences.getLong(Constants.PrefKeys.LOCATION_MINDISTANCE, 0)
            if (provider != null && minTime > 0 && minDistance > 0) {
                val instance = MParticle.getInstance()
                instance?.enableLocationTracking(provider, minTime, minDistance)
            }
        }
    }

    fun shouldEndSession(): Boolean {
        val instance = MParticle.getInstance()
        return (
            0L != session?.mSessionStartTime &&
                isBackgrounded() &&
                mConfigManager?.sessionTimeout?.let { session.isTimedOut(it) } == true &&
                (instance == null || !instance.Media().audioPlaying)
            )
    }

    private val sessionTimeoutCheck =
        Runnable {
            if (shouldEndSession()) {
                Logger.debug("Session timed out")
                endSession()
            } else if ((isBackgrounded() || currentActivity == null) && session.isActive) {
                // Too early, for example because an event was logged in the background, or audio is playing.
                checkSessionTimeout()
            }
        }

    private fun checkSessionTimeout() {
        val timeout = mConfigManager?.sessionTimeout?.toLong() ?: return
        val remaining = session.mLastEventTime + timeout - System.currentTimeMillis()
        delayedBackgroundCheckHandler.removeCallbacks(sessionTimeoutCheck)
        // A session ends only after more than the timeout, so check 1 ms later.
        delayedBackgroundCheckHandler.postDelayed(sessionTimeoutCheck, (if (remaining in 0..timeout) remaining else timeout) + 1)
    }

    private fun initialize(
        currentActivityName: String?,
        previousSessionUri: String?,
        previousSessionParameters: String?,
        previousSessionPackage: String?,
    ) {
        mInitialized = true
        logStateTransition(
            Constants.StateTransitionType.STATE_TRANS_INIT,
            currentActivityName,
            0,
            0,
            previousSessionUri,
            previousSessionParameters,
            previousSessionPackage,
            0,
        )
    }

    fun onActivityCreated(activity: Activity?, savedInstanceState: Bundle?) {
        if (activity != null) {
            lock.withLock {
                creatingActivity = WeakReference(activity)
                startingActivity = null
                pausedActivity = null
                pendingPausedExplicitScreenViewId = null
                if (savedInstanceState != null) {
                    addWeakActivity(recreatedActivities, activity)
                    if (isOverlayActivity(activity)) {
                        val previousPartner = lastPartnerActivityByTask[activity.taskId]?.get()
                        if (previousPartner != null && previousPartner !== activity) {
                            bindOverlayToPartner(activity, previousPartner)
                        }
                    }
                }
            }
        }
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onActivityCreated(activity, savedInstanceState)
    }

    fun onActivityStarted(activity: Activity?) {
        if (activity != null) {
            lock.withLock {
                startingActivity = WeakReference(activity)
                creatingActivity = null
                pausedActivity = null
                pendingPausedExplicitScreenViewId = null
            }
        }
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onActivityStarted(activity)
    }

    fun onActivityStopped(activity: Activity?) {
        if (activity != null) {
            lock.withLock {
                if (pausedActivity?.get() === activity) {
                    pausedActivity = null
                }
                if (pendingPausedExplicitScreenViewId?.activityRef?.get() === activity) {
                    pendingPausedExplicitScreenViewId = null
                }
            }
        }
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onActivityStopped(activity)
    }

    private fun logBackgrounded() {
        val instance = MParticle.getInstance()
        if (instance != null) {
            lock.withLock {
                pendingScreenViewId = null
                pausedActivity = null
                pendingPausedExplicitScreenViewId = null
            }
            logStateTransition(Constants.StateTransitionType.STATE_TRANS_BG, currentActivityName)
            instance.Internal().kitManager.onApplicationBackground()
            currentActivityName = null
            Logger.debug("App backgrounded.")
            mInterruptionCount.incrementAndGet()
        }
    }

    @TargetApi(14)
    private fun setupLifecycleCallbacks() {
        lifecycleCallbacks =
            MPLifecycleCallbackDelegate(this).also {
                (mContext as Application).registerActivityLifecycleCallbacks(it)
            }
    }

    /**
     * Detaches this instance from the process, so that the next start of the SDK behaves like a new app launch.
     */
    fun shutdown() {
        lifecycleCallbacks?.let { (mContext as Application).unregisterActivityLifecycleCallbacks(it) }
        lifecycleCallbacks = null
        delayedBackgroundCheckHandler.removeCallbacksAndMessages(null)
        clearAllScreenViewState()
        mInitialized = false
    }

    open fun isBackgrounded(): Boolean = !mInitialized || (currentActivity == null && (time - mLastStoppedTime.get() >= ACTIVITY_DELAY))

    open fun fetchSession(): InternalSession = session

    fun endSession() {
        Logger.debug("Ended session")
        mMessageManager?.endSession(session)
        disableLocationTracking()
        session = InternalSession()
        clearScreenViewIds()
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onSessionEnd()
        InternalListenerManager.listener.onSessionUpdated(session)
    }

    private fun disableLocationTracking() {
        val editor = mPreferences.edit()
        editor
            .remove(Constants.PrefKeys.LOCATION_PROVIDER)
            .remove(Constants.PrefKeys.LOCATION_MINTIME)
            .remove(Constants.PrefKeys.LOCATION_MINDISTANCE)
            .apply()
        val instance = MParticle.getInstance()
        instance?.disableLocationTracking()
    }

    fun startSession() {
        session = InternalSession().start(mContext)
        clearScreenViewIdsOnSessionStart()
        mLastStoppedTime = AtomicLong(time)
        enableLocationTracking()
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onSessionStart()
    }

    fun onActivitySaveInstanceState(activity: Activity?, outState: Bundle?) {
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onActivitySaveInstanceState(activity, outState)
    }

    fun onActivityDestroyed(activity: Activity?) {
        mAutoScreenTracker?.onActivityDestroyed(activity)
        if (activity != null) {
            lock.withLock {
                if (creatingActivity?.get() === activity) {
                    creatingActivity = null
                }
                if (startingActivity?.get() === activity) {
                    startingActivity = null
                }
                if (pausedActivity?.get() === activity) {
                    pausedActivity = null
                }
                if (pendingPausedExplicitScreenViewId?.activityRef?.get() === activity) {
                    pendingPausedExplicitScreenViewId = null
                }
                removeWeakActivity(recreatedActivities, activity)
                removeWeakActivity(suppressedPlacementActivities, activity)
                removeWeakActivity(earlyManualLogActivities, activity)
                removeOverlayBindings(activity)
                removeLastPartnerActivity(activity)
                removeLastResumedActivity(activity)
                removeBoundScreenViewId(activity)
                if (pendingScreenViewId?.activityRef?.get() === activity) {
                    pendingScreenViewId = null
                }
            }
        }
        val instance = MParticle.getInstance()
        instance?.Internal()?.kitManager?.onActivityDestroyed(activity)
    }

    internal class CheckAdIdRunnable(var configManager: ConfigManager?) : Runnable {
        override fun run() {
            val adIdInfo =
                MPUtility.getAdIdInfo(
                    MParticle
                        .getInstance()
                        ?.Internal()
                        ?.appStateManager
                        ?.mContext,
                )
            val currentAdId =
                (if (adIdInfo == null) null else (if (adIdInfo.isLimitAdTrackingEnabled) null else adIdInfo.id))
            val previousAdId = configManager?.previousAdId
            if (currentAdId != null && currentAdId != previousAdId) {
                val instance = MParticle.getInstance()
                if (instance != null) {
                    val user = instance.Identity().currentUser
                    if (user != null) {
                        instance.Identity().modify(
                            Builder(user)
                                .googleAdId(currentAdId, previousAdId)
                                .build(),
                        )
                    } else {
                        instance
                            .Identity()
                            .addIdentityStateListener(
                                object : SingleUserIdentificationCallback() {
                                    override fun onUserFound(user: MParticleUser) {
                                        instance.Identity().modify(
                                            Builder(user)
                                                .googleAdId(currentAdId, previousAdId)
                                                .build(),
                                        )
                                    }
                                },
                            )
                    }
                }
            }
        }
    }

    internal class Builder : IdentityApiRequest.Builder {
        constructor(user: MParticleUser?) : super(user)

        constructor() : super()

        public override fun googleAdId(newGoogleAdId: String?, oldGoogleAdId: String?): IdentityApiRequest.Builder =
            super.googleAdId(newGoogleAdId, oldGoogleAdId)
    }

    companion object {
        /**
         * This boolean is important in determining if the app is running due to the user opening the app,
         * or if we're running due to the reception of a Intent such as an FCM message.
         */
        @JvmField
        var mInitialized: Boolean = false

        const val ACTIVITY_DELAY: Long = 1000

        /**
         * Constants used by the messaging/push framework to describe the app state when various
         * interactions occur (receive/show/tap).
         */
        const val APP_STATE_FOREGROUND: String = "foreground"
        const val APP_STATE_BACKGROUND: String = "background"
        const val APP_STATE_NOTRUNNING: String = "not_running"
        private const val PENDING_SCREEN_VIEW_ID_TTL_MS: Long = 2000L

        private fun getActivityName(activity: Activity?): String = activity?.javaClass?.canonicalName ?: ""
    }
}
