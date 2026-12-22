package com.mparticle.internal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import com.mparticle.MParticle
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal object NavigationScreenBridge {
    private const val FRAGMENT_DESTINATION_CLASS = "androidx.navigation.fragment.FragmentNavigator\$Destination"
    private const val DIALOG_FRAGMENT_DESTINATION_CLASS = "androidx.navigation.fragment.DialogFragmentNavigator\$Destination"

    // Not synchronized: coverage tools can turn monitors in our minified bytecode into ART VerifyErrors.
    private val lock = ReentrantLock()
    private val dispatchSequence = java.util.concurrent.atomic.AtomicLong(0L)
    private val trackedControllers: WeakHashMap<NavController, TrackedController> = WeakHashMap()

    private class TrackedController(
        val listener: NavController.OnDestinationChangedListener,
        var hostActivityRef: WeakReference<Activity>? = null,
        var lastBackStackEntryId: String? = null,
        var lastDispatchedSeq: Long = 0L,
        var deferredEntryRef: WeakReference<LifecycleOwner>? = null,
        var deferredObserver: LifecycleEventObserver? = null,
    )

    @JvmStatic
    fun track(navController: NavController) {
        var addedTracked: TrackedController? = null
        try {
            val context = navController.context
            val activity = findActivity(context)
            AutoScreenTracker.registerNavigationCallbacks(
                resetCallback = Runnable { clearAll() },
                clearEntriesCallback = Runnable { clearLastBackStackEntries() },
                queryCallback = { candidate -> querySingleControllerState(candidate) },
            )

            var addedListener: NavController.OnDestinationChangedListener? = null
            lock.withLock {
                if (trackedControllers.containsKey(navController)) {
                    return
                }
                lateinit var tracked: TrackedController
                val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
                    dispatchDestination(controller, destination, tracked)
                }
                tracked = TrackedController(
                    listener = listener,
                    hostActivityRef = activity?.let { WeakReference(it) },
                )
                trackedControllers[navController] = tracked
                addedTracked = tracked
                addedListener = listener
            }
            addedListener?.let { navController.addOnDestinationChangedListener(it) }
        } catch (e: LinkageError) {
            addedTracked?.let { untrackIncompatibleController(navController, it) }
            logIncompatibleNavigationRuntime("track", e)
        } catch (e: RuntimeException) {
            addedTracked?.let { untrackIncompatibleController(navController, it) }
            logNavigationRuntimeError("track", e)
        }
    }

    private fun dispatchDestination(
        controller: NavController,
        destination: NavDestination,
        tracked: TrackedController,
        fromDeferredResume: Boolean = false,
        deferredPriorBridgeClaimId: String? = null,
    ) {
        try {
            dispatchDestinationInternal(
                controller,
                destination,
                tracked,
                fromDeferredResume,
                deferredPriorBridgeClaimId,
            )
        } catch (e: LinkageError) {
            untrackIncompatibleController(controller, tracked)
            logIncompatibleNavigationRuntime("dispatchDestination", e)
        } catch (e: RuntimeException) {
            logNavigationRuntimeError("dispatchDestination", e)
        }
    }

    private fun dispatchDestinationInternal(
        controller: NavController,
        destination: NavDestination,
        tracked: TrackedController,
        fromDeferredResume: Boolean = false,
        deferredPriorBridgeClaimId: String? = null,
    ) {
        if (isNavGraphContainer(destination)) {
            return
        }
        val liveDest = controller.currentDestination
        if (liveDest !== destination) {
            if (liveDest == null) {
                clearDeferredObserver(tracked)
                val hostActivity = findActivity(controller.context) ?: tracked.hostActivityRef?.get()
                MParticle.getInstance()
                    ?.Internal()
                    ?.autoScreenTracker
                    ?.onNavigationDestinationSuppressed(
                        hostActivity,
                        System.identityHashCode(controller),
                        clearOnlyOwnVisit = true,
                    )
            }
            return
        }
        val entry: NavBackStackEntry? = controller.currentBackStackEntry
        val entryState = readEntryLifecycleState(entry)
        if (entryState == Lifecycle.State.DESTROYED) {
            clearDeferredObserver(tracked)
            return
        }
        val entryId = entry?.id
        val currentTracker = MParticle.getInstance()?.Internal()?.autoScreenTracker
        val hostActivity = findActivity(controller.context) ?: tracked.hostActivityRef?.get()
        val controllerId = System.identityHashCode(controller)
        if (currentTracker == null || hostActivity == null) {
            return
        }
        val isActivityResumed = currentTracker.isActivityResumed(hostActivity)
        val hasOtherControllerOnActivity = lock.withLock {
            tracked.hostActivityRef = WeakReference(hostActivity)
            trackedControllers.entries.any { (otherController, otherTracked) ->
                if (otherTracked === tracked) {
                    false
                } else {
                    val otherHost = findActivity(otherController.context) ?: otherTracked.hostActivityRef?.get()
                    if (otherHost !== hostActivity) {
                        false
                    } else {
                        val otherDest = otherController.currentDestination
                        otherDest != null &&
                            !isNavGraphContainer(otherDest) &&
                            readEntryLifecycleState(otherController.currentBackStackEntry) == Lifecycle.State.RESUMED
                    }
                }
            }
        }
        if (isHiddenTabDispatch(entryState, isActivityResumed, hasOtherControllerOnActivity)) {
            currentTracker.clearPendingNavigation(hostActivity, controllerId)
            if (entry != null) {
                val priorBridgeClaimId = currentTracker.activeBridgeClaimId(hostActivity)
                deferUntilResumed(controller, destination, entry, tracked, priorBridgeClaimId)
            } else {
                clearDeferredObserver(tracked)
            }
            return
        }
        clearDeferredObserver(tracked)
        val alreadyLogged = lock.withLock {
            entryId != null && entryId == tracked.lastBackStackEntryId
        }
        if (alreadyLogged) {
            currentTracker.clearPendingNavigation(hostActivity, controllerId)
            return
        }
        val resolvedName = resolveDestinationName(controller.context, destination)
        if (resolvedName == null) {
            if (currentTracker.onNavigationDestinationSuppressed(hostActivity, controllerId)) {
                lock.withLock {
                    markControllerActiveLocked(hostActivity, tracked, entryId)
                }
            }
            return
        }
        val destinationIdentity = buildDestinationIdentity(entryId, destination, resolvedName)
        val advanceEntry: () -> Unit = {
            lock.withLock {
                markControllerActiveLocked(hostActivity, tracked, entryId)
            }
        }
        val advanced = currentTracker.onNavigationDestinationChanged(
            activity = hostActivity,
            screenName = resolvedName,
            destinationIdentity = destinationIdentity,
            controllerId = controllerId,
            deferredPriorBridgeClaimId = deferredPriorBridgeClaimId,
            isDeferredReplay = fromDeferredResume,
            destinationOwner = entry,
            requiresExactDestinationOwner = !isFragmentBackedDestination(destination),
            onLogged = advanceEntry,
        )
        if (advanced) {
            advanceEntry()
        }
    }

    private fun markControllerActiveLocked(hostActivity: Activity, activeTracked: TrackedController, entryId: String?) {
        activeTracked.lastBackStackEntryId = entryId
        activeTracked.lastDispatchedSeq = dispatchSequence.incrementAndGet()
        for ((otherController, otherTracked) in trackedControllers) {
            if (otherTracked === activeTracked) {
                continue
            }
            val otherHost = safeFindActivity(otherController, otherTracked)
            if (otherHost === hostActivity) {
                otherTracked.lastBackStackEntryId = null
            }
        }
    }

    internal fun isHiddenTabDispatch(entryState: Lifecycle.State?, isActivityResumed: Boolean, hasOtherControllerOnActivity: Boolean): Boolean {
        if (entryState == Lifecycle.State.DESTROYED) {
            return true
        }
        if (!isActivityResumed || entryState == null || entryState == Lifecycle.State.RESUMED) {
            return false
        }
        return hasOtherControllerOnActivity || entryState != Lifecycle.State.STARTED
    }

    private fun deferUntilResumed(
        controller: NavController,
        destination: NavDestination,
        entry: NavBackStackEntry,
        tracked: TrackedController,
        priorBridgeClaimId: String?,
    ) {
        val controllerRef = WeakReference(controller)
        val entryRef = WeakReference(entry)
        lateinit var observer: LifecycleEventObserver
        observer = LifecycleEventObserver { source, event ->
            if (event != Lifecycle.Event.ON_RESUME && event != Lifecycle.Event.ON_DESTROY) {
                return@LifecycleEventObserver
            }
            val stillTracked = lock.withLock {
                val wasCurrent = tracked.deferredObserver === observer
                if (wasCurrent) {
                    tracked.deferredObserver = null
                    tracked.deferredEntryRef = null
                }
                val liveController = controllerRef.get()
                wasCurrent && liveController != null && trackedControllers[liveController] === tracked
            }
            removeLifecycleObserverSafely(source, observer)
            if (event != Lifecycle.Event.ON_RESUME || !stillTracked) {
                return@LifecycleEventObserver
            }
            val liveController = controllerRef.get() ?: return@LifecycleEventObserver
            val liveEntry = entryRef.get() ?: return@LifecycleEventObserver
            val shouldDispatch = try {
                liveController.currentBackStackEntry === liveEntry &&
                    liveController.currentDestination === destination &&
                    source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            } catch (e: LinkageError) {
                untrackIncompatibleController(liveController, tracked)
                logIncompatibleNavigationRuntime("deferredDispatch", e)
                false
            } catch (e: RuntimeException) {
                logNavigationRuntimeError("deferredDispatch", e)
                false
            }
            if (shouldDispatch) {
                dispatchDestination(
                    liveController,
                    destination,
                    tracked,
                    fromDeferredResume = true,
                    deferredPriorBridgeClaimId = priorBridgeClaimId,
                )
            }
        }

        val entryOwner: LifecycleOwner = entry
        val previous: Pair<LifecycleOwner?, LifecycleEventObserver>? = lock.withLock {
            if (trackedControllers[controller] !== tracked) {
                return
            }
            if (tracked.deferredEntryRef?.get() === entryOwner && tracked.deferredObserver != null) {
                return
            }
            val prevObs = tracked.deferredObserver
            val prevOwner = tracked.deferredEntryRef?.get()
            tracked.deferredEntryRef = WeakReference(entryOwner)
            tracked.deferredObserver = observer
            if (prevObs != null) prevOwner to prevObs else null
        }
        if (previous != null) {
            removeLifecycleObserverSafely(previous.first, previous.second)
        }
        try {
            val entryLifecycle = entryOwner.lifecycle
            entryLifecycle.addObserver(observer)
            val shouldDetachNow = lock.withLock {
                val stillActive = trackedControllers[controller] === tracked && tracked.deferredObserver === observer
                if (!stillActive) {
                    true
                } else if (entryLifecycle.currentState == Lifecycle.State.DESTROYED) {
                    tracked.deferredObserver = null
                    tracked.deferredEntryRef = null
                    true
                } else {
                    false
                }
            }
            if (shouldDetachNow) {
                removeLifecycleObserverSafely(entryOwner, observer)
            }
        } catch (e: LinkageError) {
            lock.withLock {
                if (tracked.deferredObserver === observer) {
                    tracked.deferredObserver = null
                    tracked.deferredEntryRef = null
                }
            }
            untrackIncompatibleController(controller, tracked)
            logIncompatibleNavigationRuntime("deferUntilResumed", e)
        } catch (e: RuntimeException) {
            lock.withLock {
                if (tracked.deferredObserver === observer) {
                    tracked.deferredObserver = null
                    tracked.deferredEntryRef = null
                }
            }
            logNavigationRuntimeError("deferUntilResumed", e)
        }
    }

    private fun clearDeferredObserver(tracked: TrackedController) {
        val pair: Pair<LifecycleOwner?, LifecycleEventObserver>? = lock.withLock {
            val obs = tracked.deferredObserver
            val owner = tracked.deferredEntryRef?.get()
            tracked.deferredObserver = null
            tracked.deferredEntryRef = null
            if (obs != null) owner to obs else null
        }
        if (pair != null) {
            removeLifecycleObserverSafely(pair.first, pair.second)
        }
    }

    private fun removeLifecycleObserverSafely(owner: LifecycleOwner?, observer: LifecycleEventObserver) {
        if (owner == null) {
            return
        }
        try {
            owner.lifecycle.removeObserver(observer)
        } catch (e: LinkageError) {
            logIncompatibleNavigationRuntime("removeDeferredObserver", e)
        } catch (e: RuntimeException) {
            logNavigationRuntimeError("removeDeferredObserver", e)
        }
    }

    private fun readEntryLifecycleState(entry: LifecycleOwner?): Lifecycle.State? = entry?.lifecycle?.currentState

    internal fun querySingleControllerState(activity: Activity): AutoScreenTracker.SingleControllerState = try {
        querySingleControllerStateInternal(activity)
    } catch (e: LinkageError) {
        logIncompatibleNavigationRuntime("querySingleControllerState", e)
        AutoScreenTracker.SingleControllerState.None
    } catch (e: RuntimeException) {
        logNavigationRuntimeError("querySingleControllerState", e)
        AutoScreenTracker.SingleControllerState.None
    }

    private fun querySingleControllerStateInternal(activity: Activity): AutoScreenTracker.SingleControllerState {
        val matching: List<Pair<NavController, TrackedController>> = lock.withLock {
            trackedControllers.entries
                .filter { (controller, tracked) ->
                    val host = findActivity(controller.context) ?: tracked.hostActivityRef?.get()
                    host === activity
                }
                .map { it.key to it.value }
        }
        val withDest = matching.filter { (c, _) ->
            val d = c.currentDestination
            if (d == null || isNavGraphContainer(d)) {
                false
            } else {
                val state = readEntryLifecycleState(c.currentBackStackEntry)
                state != Lifecycle.State.DESTROYED &&
                    state != Lifecycle.State.CREATED &&
                    state != Lifecycle.State.INITIALIZED
            }
        }
        if (withDest.isEmpty()) {
            return AutoScreenTracker.SingleControllerState.None
        }
        val (controller, tracked) = if (withDest.size == 1) {
            withDest[0]
        } else {
            val resumed = withDest.filter { (c, _) ->
                readEntryLifecycleState(c.currentBackStackEntry) == Lifecycle.State.RESUMED
            }
            if (resumed.size == 1) {
                resumed[0]
            } else {
                val candidates = if (resumed.isNotEmpty()) resumed else withDest
                val latest = lock.withLock {
                    candidates.filter { it.second.lastDispatchedSeq > 0L }.maxByOrNull { it.second.lastDispatchedSeq }
                } ?: return AutoScreenTracker.SingleControllerState.Multiple
                latest
            }
        }
        val dest = controller.currentDestination ?: return AutoScreenTracker.SingleControllerState.None
        val controllerId = System.identityHashCode(controller)
        val resolvedName = resolveDestinationName(controller.context, dest)
            ?: return AutoScreenTracker.SingleControllerState.Suppressed(controllerId)
        if (resolvedName.length > Constants.LIMIT_ATTR_KEY || AutoScreenSkipList.isRouteExcluded(resolvedName)) {
            return AutoScreenTracker.SingleControllerState.Suppressed(controllerId)
        }
        val entryId = controller.currentBackStackEntry?.id
        val destinationIdentity = buildDestinationIdentity(entryId, dest, resolvedName)
        return AutoScreenTracker.SingleControllerState.Destination(
            controllerId = controllerId,
            screenName = resolvedName,
            destinationIdentity = destinationIdentity,
            onLogged = {
                lock.withLock {
                    markControllerActiveLocked(activity, tracked, entryId)
                }
            },
        )
    }

    private fun buildDestinationIdentity(entryId: String?, destination: NavDestination, resolvedName: String): String =
        entryId ?: "${destination.id}:${destination.route ?: resolvedName}"

    private fun clearLastBackStackEntries() {
        lock.withLock {
            for (tracked in trackedControllers.values) {
                tracked.lastBackStackEntryId = null
                tracked.lastDispatchedSeq = 0L
            }
        }
    }

    @JvmStatic
    fun untrack(navController: NavController) {
        var hostActivity: Activity? = null
        var deferredPair: Pair<LifecycleOwner?, LifecycleEventObserver>? = null
        val removed = lock.withLock {
            val r = trackedControllers.remove(navController)
            if (r != null) {
                hostActivity = safeFindActivity(navController, r)
                val obs = r.deferredObserver
                val owner = r.deferredEntryRef?.get()
                r.deferredObserver = null
                r.deferredEntryRef = null
                if (obs != null) {
                    deferredPair = owner to obs
                }
            }
            r
        }
        if (removed != null) {
            deferredPair?.let { removeLifecycleObserverSafely(it.first, it.second) }
            try {
                navController.removeOnDestinationChangedListener(removed.listener)
            } catch (e: LinkageError) {
                logIncompatibleNavigationRuntime("untrack", e)
            } catch (e: RuntimeException) {
                logNavigationRuntimeError("untrack", e)
            }
            MParticle.getInstance()
                ?.Internal()
                ?.autoScreenTracker
                ?.onNavigationControllerUntracked(hostActivity, System.identityHashCode(navController))
        }
    }

    @JvmStatic
    internal fun clearAll() {
        val snapshot: List<Pair<NavController, NavController.OnDestinationChangedListener>>
        val deferredSnapshot: List<Pair<LifecycleOwner?, LifecycleEventObserver>>
        lock.withLock {
            snapshot = trackedControllers.entries.map { it.key to it.value.listener }
            deferredSnapshot = trackedControllers.values.mapNotNull { tracked ->
                val obs = tracked.deferredObserver
                val owner = tracked.deferredEntryRef?.get()
                tracked.deferredObserver = null
                tracked.deferredEntryRef = null
                if (obs != null) owner to obs else null
            }
            trackedControllers.clear()
        }
        for ((owner, observer) in deferredSnapshot) {
            removeLifecycleObserverSafely(owner, observer)
        }
        for ((controller, listener) in snapshot) {
            try {
                controller.removeOnDestinationChangedListener(listener)
            } catch (e: LinkageError) {
                logIncompatibleNavigationRuntime("clearAll", e)
            } catch (e: RuntimeException) {
                logNavigationRuntimeError("clearAll", e)
            }
        }
    }

    internal fun resolveDestinationName(context: Context?, destination: NavDestination): String? = AutoScreenTracker.resolveDestinationName(
        route = destination.route,
        resId = destination.id,
        label = destination.label,
        resolveResourceEntryName = { id ->
            if (context == null) {
                null
            } else {
                try {
                    context.resources?.getResourceEntryName(id)
                } catch (_: Resources.NotFoundException) {
                    null
                }
            }
        },
    )

    private fun logIncompatibleNavigationRuntime(operation: String, error: LinkageError) {
        Logger.warning(
            error,
            "AndroidX Navigation integration ($operation) requires androidx.navigation:navigation-runtime 2.4.0 or later; " +
                "falling back to Activity-only automatic screen tracking.",
        )
    }

    private fun logNavigationRuntimeError(operation: String, error: RuntimeException) {
        Logger.warning(
            error,
            "AndroidX Navigation integration ($operation) failed unexpectedly.",
        )
    }

    private fun safeFindActivity(controller: NavController, tracked: TrackedController?): Activity? = try {
        findActivity(controller.context) ?: tracked?.hostActivityRef?.get()
    } catch (e: LinkageError) {
        logIncompatibleNavigationRuntime("context", e)
        tracked?.hostActivityRef?.get()
    } catch (e: RuntimeException) {
        logNavigationRuntimeError("context", e)
        tracked?.hostActivityRef?.get()
    }

    private fun untrackIncompatibleController(controller: NavController, tracked: TrackedController) {
        var deferredPair: Pair<LifecycleOwner?, LifecycleEventObserver>? = null
        val removed = lock.withLock {
            if (trackedControllers[controller] === tracked) {
                val obs = tracked.deferredObserver
                val owner = tracked.deferredEntryRef?.get()
                tracked.deferredObserver = null
                tracked.deferredEntryRef = null
                if (obs != null) {
                    deferredPair = owner to obs
                }
                trackedControllers.remove(controller)
            } else {
                null
            }
        }
        deferredPair?.let { removeLifecycleObserverSafely(it.first, it.second) }
        if (removed != null) {
            try {
                controller.removeOnDestinationChangedListener(removed.listener)
            } catch (_: LinkageError) {
                // Best-effort cleanup on an incompatible Navigation runtime.
            } catch (_: RuntimeException) {
                // Best-effort cleanup on an incompatible Navigation runtime.
            }
        }
    }

    internal fun isFragmentBackedDestination(destination: NavDestination): Boolean {
        var current: Class<*>? = destination.javaClass
        while (current != null && current != NavDestination::class.java && current != Any::class.java) {
            if (isFragmentDestinationClassName(current.name)) {
                return true
            }
            current = current.superclass
        }
        return false
    }

    internal fun isFragmentDestinationClassName(className: String?): Boolean =
        className == FRAGMENT_DESTINATION_CLASS || className == DIALOG_FRAGMENT_DESTINATION_CLASS

    private fun isNavGraphContainer(destination: NavDestination): Boolean = destination is NavGraph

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
}
