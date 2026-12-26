package com.mparticle.internal

import android.app.Activity
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal object FragmentScreenBridge {
    private const val MIN_FULL_SCREEN_WIDTH_RATIO: Float = 0.75f
    private const val MIN_FULL_SCREEN_HEIGHT_RATIO: Float = 0.65f

    // Not synchronized: coverage tools can turn monitors in our minified bytecode into ART VerifyErrors.
    private val lock = ReentrantLock()
    private val registeredCallbacks: WeakHashMap<Activity, RegisteredCallback> = WeakHashMap()

    private class RegisteredCallback(val trackerRef: WeakReference<AutoScreenTracker>, val callback: FragmentManager.FragmentLifecycleCallbacks)

    internal fun register(activity: Activity, tracker: AutoScreenTracker): Boolean {
        val fragmentActivity = activity as? FragmentActivity ?: return false
        val fragmentManager = try {
            fragmentActivity.supportFragmentManager
        } catch (_: RuntimeException) {
            return false
        }
        if (fragmentManager.isDestroyed) {
            return false
        }
        val activityRef = WeakReference(fragmentActivity)
        val trackerRef = WeakReference(tracker)
        val callback = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                trackerRef.get()?.onFragmentResumed(activityRef.get(), f)
            }

            override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
                trackerRef.get()?.onFragmentViewDestroyed(activityRef.get(), f)
            }
        }
        val existing: RegisteredCallback? = lock.withLock {
            val current = registeredCallbacks[fragmentActivity]
            if (current != null && current.trackerRef.get() === tracker) {
                return true
            }
            registeredCallbacks[fragmentActivity] = RegisteredCallback(trackerRef, callback)
            current
        }
        if (existing != null) {
            unregisterSafely(fragmentManager, existing.callback)
        }
        return try {
            fragmentManager.registerFragmentLifecycleCallbacks(callback, true)
            true
        } catch (_: RuntimeException) {
            lock.withLock {
                if (registeredCallbacks[fragmentActivity]?.callback === callback) {
                    registeredCallbacks.remove(fragmentActivity)
                }
            }
            false
        }
    }

    internal fun unregister(activity: Activity, tracker: AutoScreenTracker): Int {
        val fragmentActivity = activity as? FragmentActivity
        var removed: RegisteredCallback? = null
        val remaining = lock.withLock {
            if (fragmentActivity != null) {
                val current = registeredCallbacks[fragmentActivity]
                if (current != null && (current.trackerRef.get() === tracker || current.trackerRef.get() == null)) {
                    removed = registeredCallbacks.remove(fragmentActivity)
                }
            }
            countForTrackerLocked(tracker)
        }
        val removedCallback = removed
        if (fragmentActivity != null && removedCallback != null) {
            val fragmentManager = try {
                fragmentActivity.supportFragmentManager
            } catch (_: RuntimeException) {
                null
            }
            if (fragmentManager != null) {
                unregisterSafely(fragmentManager, removedCallback.callback)
            }
        }
        return remaining
    }

    internal fun unregisterAll(tracker: AutoScreenTracker) {
        val toRemove = ArrayList<Pair<FragmentActivity, FragmentManager.FragmentLifecycleCallbacks>>()
        lock.withLock {
            val iterator = registeredCallbacks.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val owner = entry.value.trackerRef.get()
                if (owner === tracker || owner == null) {
                    val fragmentActivity = entry.key as? FragmentActivity
                    if (fragmentActivity != null) {
                        toRemove.add(fragmentActivity to entry.value.callback)
                    }
                    iterator.remove()
                }
            }
        }
        for ((fragmentActivity, callback) in toRemove) {
            val fragmentManager = try {
                fragmentActivity.supportFragmentManager
            } catch (_: RuntimeException) {
                null
            }
            if (fragmentManager != null) {
                unregisterSafely(fragmentManager, callback)
            }
        }
    }

    internal fun shouldHandleFragmentResume(fragment: Any): Boolean {
        val f = fragment as? Fragment ?: return false
        return f !is DialogFragment && !f.isHidden && f.isAdded && !f.isRemoving && !f.isDetached
    }

    internal fun shouldHandleFragmentViewDestroyed(fragment: Any): Boolean {
        val f = fragment as? Fragment ?: return false
        return f !is DialogFragment
    }

    internal fun fragmentSlot(fragment: Any): String? {
        val f = fragment as? Fragment ?: return null
        return "${f.id}:${f.tag ?: ""}"
    }

    internal fun isFragmentPendingFullScreen(activity: Activity, fragment: Any): Boolean {
        val f = fragment as? Fragment ?: return false
        val fragmentActivity = activity as? FragmentActivity ?: return false
        if (!shouldHandleFragmentResume(f) || !f.isResumed || isLibraryFragment(f)) {
            return false
        }
        if (isInsideTrackedNavHost(f)) {
            return false
        }
        val contentView = resolveContentView(fragmentActivity) ?: return false
        val contentWidth = contentView.width
        val contentHeight = contentView.height
        if (contentWidth <= 0 || contentHeight <= 0) {
            return true
        }
        val view = f.view ?: return false
        if (view.visibility != View.VISIBLE) {
            return false
        }
        val viewWidth = view.width
        val viewHeight = view.height
        if (viewWidth <= 0 || viewHeight <= 0) {
            return true
        }
        return viewWidth >= contentWidth * MIN_FULL_SCREEN_WIDTH_RATIO &&
            viewHeight >= contentHeight * MIN_FULL_SCREEN_HEIGHT_RATIO
    }

    internal fun isAncestorIdentityOf(ancestorIdentity: String, fragment: Any): Boolean {
        var current: Fragment? = try {
            (fragment as? Fragment)?.parentFragment
        } catch (_: RuntimeException) {
            null
        }
        while (current != null) {
            if (AutoScreenTracker.buildFragmentIdentity(current) == ancestorIdentity) {
                return true
            }
            current = try {
                current.parentFragment
            } catch (_: RuntimeException) {
                null
            }
        }
        return false
    }

    internal fun isContentLayoutReady(activity: Activity): Boolean {
        val fragmentActivity = activity as? FragmentActivity ?: return false
        val contentView = resolveContentView(fragmentActivity) ?: return false
        return contentView.width > 0 && contentView.height > 0
    }

    private enum class MountedFragmentState {
        ABSENT,
        MATCH,
        COVERED,
        OPAQUE_LIBRARY,
    }

    internal fun isFragmentOnTop(activity: Activity, fragmentIdentity: String): Boolean {
        val fragmentActivity = activity as? FragmentActivity ?: return false
        val fragmentManager = try {
            fragmentActivity.supportFragmentManager
        } catch (_: RuntimeException) {
            return false
        }
        if (fragmentManager.isDestroyed) {
            return false
        }
        val contentView = resolveContentView(fragmentActivity)
        val contentWidth = contentView?.width ?: 0
        val contentHeight = contentView?.height ?: 0
        val contentLoc = if (contentView != null && contentWidth > 0 && contentHeight > 0) {
            IntArray(2).also { contentView.getLocationOnScreen(it) }
        } else {
            null
        }
        return findMountedFragmentState(
            fragmentManager = fragmentManager,
            fragmentIdentity = fragmentIdentity,
            contentWidth = contentWidth,
            contentHeight = contentHeight,
            contentLoc = contentLoc,
            requireOnTop = true,
        ) == MountedFragmentState.MATCH
    }

    internal fun hasMountedFragmentIdentity(activity: Activity, fragmentIdentity: String): Boolean {
        val fragmentActivity = activity as? FragmentActivity ?: return false
        val fragmentManager = try {
            fragmentActivity.supportFragmentManager
        } catch (_: RuntimeException) {
            return false
        }
        if (fragmentManager.isDestroyed) {
            return false
        }
        return findMountedFragmentState(
            fragmentManager = fragmentManager,
            fragmentIdentity = fragmentIdentity,
            contentWidth = 0,
            contentHeight = 0,
            contentLoc = null,
            requireOnTop = false,
        ) == MountedFragmentState.MATCH
    }

    private fun findMountedFragmentState(
        fragmentManager: FragmentManager,
        fragmentIdentity: String,
        contentWidth: Int,
        contentHeight: Int,
        contentLoc: IntArray?,
        requireOnTop: Boolean,
    ): MountedFragmentState {
        val fragments: List<Fragment?> = fragmentManager.fragments
        for (index in fragments.indices.reversed()) {
            val fragment = fragments[index] ?: continue
            if (fragment is DialogFragment) {
                continue
            }
            if (fragment.isHidden || !fragment.isAdded || fragment.isRemoving || fragment.isDetached) {
                continue
            }
            val view = fragment.view ?: continue
            if (view.visibility != View.VISIBLE) {
                continue
            }
            val childManager = safeChildFragmentManager(fragment)
            if (childManager != null) {
                val childState = findMountedFragmentState(
                    fragmentManager = childManager,
                    fragmentIdentity = fragmentIdentity,
                    contentWidth = contentWidth,
                    contentHeight = contentHeight,
                    contentLoc = contentLoc,
                    requireOnTop = requireOnTop,
                )
                if (childState == MountedFragmentState.MATCH || childState == MountedFragmentState.COVERED) {
                    return childState
                }
            }
            val isMatch = AutoScreenTracker.buildFragmentIdentity(fragment) == fragmentIdentity
            if (
                requireOnTop &&
                contentLoc != null &&
                fillsScreen(view, contentWidth, contentHeight, contentLoc)
            ) {
                if (isMatch) {
                    return MountedFragmentState.MATCH
                }
                return if (isLibraryFragment(fragment)) {
                    MountedFragmentState.OPAQUE_LIBRARY
                } else {
                    MountedFragmentState.COVERED
                }
            }
            if (isMatch && (!requireOnTop || contentLoc == null)) {
                return MountedFragmentState.MATCH
            }
        }
        return MountedFragmentState.ABSENT
    }

    internal fun findTopFullScreenResumedFragment(activity: Activity): AutoScreenTracker.FragmentScreenState {
        val fragmentActivity = activity as? FragmentActivity ?: return AutoScreenTracker.FragmentScreenState.None
        val fragmentManager = try {
            fragmentActivity.supportFragmentManager
        } catch (_: RuntimeException) {
            return AutoScreenTracker.FragmentScreenState.None
        }
        if (fragmentManager.isDestroyed) {
            return AutoScreenTracker.FragmentScreenState.None
        }
        val contentView = resolveContentView(fragmentActivity) ?: return AutoScreenTracker.FragmentScreenState.None
        val contentWidth = contentView.width
        val contentHeight = contentView.height
        if (contentWidth <= 0 || contentHeight <= 0) {
            return AutoScreenTracker.FragmentScreenState.None
        }
        val contentLoc = IntArray(2)
        contentView.getLocationOnScreen(contentLoc)
        return findInnermostFragment(
            fragmentManager = fragmentManager,
            contentWidth = contentWidth,
            contentHeight = contentHeight,
            contentLoc = contentLoc,
            isInsideTrackedNavHost = false,
        )
    }

    private fun findInnermostFragment(
        fragmentManager: FragmentManager,
        contentWidth: Int,
        contentHeight: Int,
        contentLoc: IntArray,
        isInsideTrackedNavHost: Boolean,
    ): AutoScreenTracker.FragmentScreenState {
        val fragments: List<Fragment?> = fragmentManager.fragments
        for (index in fragments.indices.reversed()) {
            val fragment = fragments[index] ?: continue
            if (fragment is DialogFragment) {
                continue
            }
            if (
                fragment.isHidden ||
                !fragment.isAdded ||
                !fragment.isResumed ||
                fragment.isRemoving ||
                fragment.isDetached
            ) {
                continue
            }
            val view = fragment.view ?: continue
            if (view.visibility != View.VISIBLE) {
                continue
            }
            val trackedByNav = isInsideTrackedNavHost || isTrackedNavHost(fragment)
            val childManager = safeChildFragmentManager(fragment)
            if (childManager != null) {
                val childResult = findInnermostFragment(
                    fragmentManager = childManager,
                    contentWidth = contentWidth,
                    contentHeight = contentHeight,
                    contentLoc = contentLoc,
                    isInsideTrackedNavHost = trackedByNav,
                )
                if (childResult !is AutoScreenTracker.FragmentScreenState.None) {
                    return childResult
                }
            }
            if (fillsScreen(view, contentWidth, contentHeight, contentLoc)) {
                if (trackedByNav) {
                    return AutoScreenTracker.FragmentScreenState.TrackedByNavigation
                }
                if (isLibraryFragment(fragment)) {
                    return AutoScreenTracker.FragmentScreenState.None
                }
                val screenName = fragment.javaClass.simpleName
                if (screenName.isBlank() || screenName.length > Constants.LIMIT_ATTR_KEY) {
                    return AutoScreenTracker.FragmentScreenState.None
                }
                return AutoScreenTracker.FragmentScreenState.Found(
                    screenName = screenName,
                    identity = AutoScreenTracker.buildFragmentIdentity(fragment),
                    slot = fragmentSlot(fragment),
                )
            }
        }
        return AutoScreenTracker.FragmentScreenState.None
    }

    private fun fillsScreen(view: View, contentWidth: Int, contentHeight: Int, contentLoc: IntArray): Boolean {
        val viewWidth = view.width
        val viewHeight = view.height
        if (viewWidth <= 0 || viewHeight <= 0) {
            return false
        }
        val viewLoc = IntArray(2)
        view.getLocationOnScreen(viewLoc)
        val visibleLeft = maxOf(viewLoc[0], contentLoc[0])
        val visibleTop = maxOf(viewLoc[1], contentLoc[1])
        val visibleRight = minOf(viewLoc[0] + viewWidth, contentLoc[0] + contentWidth)
        val visibleBottom = minOf(viewLoc[1] + viewHeight, contentLoc[1] + contentHeight)
        val visibleWidth = (visibleRight - visibleLeft).coerceAtLeast(0)
        val visibleHeight = (visibleBottom - visibleTop).coerceAtLeast(0)
        return visibleWidth >= contentWidth * MIN_FULL_SCREEN_WIDTH_RATIO &&
            visibleHeight >= contentHeight * MIN_FULL_SCREEN_HEIGHT_RATIO
    }

    internal fun isLibraryFragmentClassName(name: String): Boolean = name.startsWith("android.") ||
        name.startsWith("androidx.") ||
        name.startsWith("com.android.") ||
        name.startsWith("com.google.android.") ||
        AutoScreenSkipList.isWrapperClassName(name) ||
        AutoScreenSkipList.isSkippedByClassName(name)

    private fun isLibraryFragment(fragment: Fragment): Boolean = isLibraryFragmentClassName(fragment.javaClass.name)

    private fun isInsideTrackedNavHost(fragment: Fragment): Boolean {
        var current: Fragment? = fragment
        while (current != null) {
            if (isTrackedNavHost(current)) {
                return true
            }
            current = try {
                current.parentFragment
            } catch (_: RuntimeException) {
                null
            }
        }
        return false
    }

    private fun isTrackedNavHost(fragment: Fragment): Boolean {
        val controller = try {
            fragment.javaClass.getMethod("getNavController").invoke(fragment)
        } catch (_: Throwable) {
            null
        } ?: return false
        return AutoScreenTracker.isNavigationControllerTracked(controller)
    }

    private fun safeChildFragmentManager(fragment: Fragment): FragmentManager? = try {
        fragment.childFragmentManager
    } catch (_: IllegalStateException) {
        null
    }

    private fun resolveContentView(activity: Activity): View? {
        val content = try {
            activity.findViewById<View>(android.R.id.content)
        } catch (_: RuntimeException) {
            null
        }
        if (content != null) {
            return content
        }
        return try {
            activity.window?.decorView
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun countForTrackerLocked(tracker: AutoScreenTracker): Int {
        var count = 0
        val iterator = registeredCallbacks.values.iterator()
        while (iterator.hasNext()) {
            val owner = iterator.next().trackerRef.get()
            if (owner == null) {
                iterator.remove()
            } else if (owner === tracker) {
                count++
            }
        }
        return count
    }

    private fun unregisterSafely(fragmentManager: FragmentManager, callback: FragmentManager.FragmentLifecycleCallbacks) {
        try {
            fragmentManager.unregisterFragmentLifecycleCallbacks(callback)
        } catch (_: RuntimeException) {
            // FragmentManager teardown races should not break Activity lifecycle tracking.
        }
    }
}
