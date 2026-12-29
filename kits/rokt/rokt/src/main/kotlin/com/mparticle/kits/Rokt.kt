package com.mparticle.kits

import android.app.Activity
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.annotation.RestrictTo
import com.mparticle.MParticle
import com.mparticle.internal.AutoScreenTracker
import com.mparticle.internal.KitFrameworkWrapper
import com.mparticle.internal.KitManager
import com.mparticle.internal.Logger
import com.mparticle.rokt.RoktSession
import com.rokt.roktsdk.PlacementOptions
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.payment.PaymentExtension
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

internal const val COLD_START_TIMEOUT_MS = 3_000L
private const val MAX_BUFFERED_PLACEMENT_FAILURES = 16
private const val KIT_NOT_AVAILABLE_WARNING =
    "Rokt Kit is not available. Make sure the Rokt Kit is included in your app."

private fun defaultScheduleTimeout(timeoutMs: Long, runnable: Runnable): () -> Unit {
    val looper = Looper.getMainLooper() ?: return {}
    val handler = Handler(looper)
    handler.postDelayed(runnable, timeoutMs)
    return { handler.removeCallbacks(runnable) }
}

/**
 * Public facade for interacting with the Rokt Kit through mParticle.
 */
class Rokt internal constructor(private val mKitManager: KitManager) {
    private val kitFrameworkWrapper: KitFrameworkWrapper? = mKitManager as? KitFrameworkWrapper
    private val pendingLock = Any()
    private var pendingPlacementCall: PendingPlacementCall? = null
    private var pendingClearSession = false
    private val pendingEventWaiters = mutableListOf<EventWaiter>()
    private val undeliveredFailures = LinkedHashMap<String, ArrayDeque<Long>>()
    private var kitsLoadedListenerRegistered = false

    internal var coldStartTimeoutMs: Long = COLD_START_TIMEOUT_MS
    internal var scheduleTimeout: (Long, Runnable) -> (() -> Unit) = ::defaultScheduleTimeout
    internal var elapsedTimeMs: () -> Long = { System.nanoTime() / 1_000_000L }

    private class EventWaiter(val identifier: String, val deadlineMs: Long) {
        var pendingFailures = 0
        var onKitsLoaded: (() -> Unit)? = null
    }

    private sealed class PendingPlacementCall(
        val identifier: String,
        val attributes: Map<String, String>,
        val config: RoktConfig?,
        val capturedScreenViewId: ScreenViewIdSnapshot,
        val capturedUserId: Long?,
        val callStartMs: Long,
        val hadCapturedActivity: Boolean,
        val capturedActivity: WeakReference<Activity>?,
    ) {
        var finished = false
        var failureAlreadyEmitted = false
        var cancelTimeout: (() -> Unit)? = null

        class SelectPlacements(
            identifier: String,
            attributes: Map<String, String>,
            val embeddedViews: Map<String, WeakReference<RoktEmbeddedView>>?,
            val fontTypefaces: Map<String, WeakReference<Typeface>>?,
            config: RoktConfig?,
            val options: PlacementOptions,
            capturedScreenViewId: ScreenViewIdSnapshot,
            val routeKey: String?,
            capturedUserId: Long?,
            callStartMs: Long,
            hadCapturedActivity: Boolean,
            capturedActivity: WeakReference<Activity>?,
        ) : PendingPlacementCall(
            identifier,
            attributes,
            config,
            capturedScreenViewId,
            capturedUserId,
            callStartMs,
            hadCapturedActivity,
            capturedActivity,
        )

        class SelectShoppableAds(
            identifier: String,
            attributes: Map<String, String>,
            config: RoktConfig?,
            capturedScreenViewId: ScreenViewIdSnapshot,
            capturedUserId: Long?,
            callStartMs: Long,
            hadCapturedActivity: Boolean,
            capturedActivity: WeakReference<Activity>?,
        ) : PendingPlacementCall(
            identifier,
            attributes,
            config,
            capturedScreenViewId,
            capturedUserId,
            callStartMs,
            hadCapturedActivity,
            capturedActivity,
        )
    }

    /**
     * Display a Rokt placement with the specified parameters.
     *
     * @param identifier The placement identifier
     * @param attributes User attributes to pass to Rokt
     * @param embeddedViews Optional map of embedded view placeholders
     * @param fontTypefaces Optional map of font typefaces
     * @param config Optional Rokt configuration
     */
    @JvmOverloads
    fun selectPlacements(
        identifier: String,
        attributes: Map<String, String>,
        embeddedViews: Map<String, WeakReference<RoktEmbeddedView>>? = null,
        fontTypefaces: Map<String, WeakReference<Typeface>>? = null,
        config: RoktConfig? = null,
    ) {
        selectPlacementsInternal(
            identifier = identifier,
            attributes = attributes,
            embeddedViews = embeddedViews,
            fontTypefaces = fontTypefaces,
            config = config,
            routeKey = null,
        )
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun selectPlacementsForWrapperRoute(
        identifier: String,
        attributes: Map<String, String>,
        embeddedViews: Map<String, WeakReference<RoktEmbeddedView>>? = null,
        fontTypefaces: Map<String, WeakReference<Typeface>>? = null,
        config: RoktConfig? = null,
        routeKey: String? = null,
    ) {
        selectPlacementsInternal(
            identifier = identifier,
            attributes = attributes,
            embeddedViews = embeddedViews,
            fontTypefaces = fontTypefaces,
            config = config,
            routeKey = routeKey,
        )
    }

    private fun selectPlacementsInternal(
        identifier: String,
        attributes: Map<String, String>,
        embeddedViews: Map<String, WeakReference<RoktEmbeddedView>>?,
        fontTypefaces: Map<String, WeakReference<Typeface>>?,
        config: RoktConfig?,
        routeKey: String?,
    ) {
        MParticle.logRoktApiUsage("SELECT_PLACEMENTS")
        if (isEnabled()) {
            val resolved = resolveRoktKit()
            val attributesCopy = HashMap(attributes)
            val options = buildPlacementOptions()
            if (resolved != null) {
                val (kitIntegration, roktListener) = resolved
                val capturedScreenViewId = captureScreenViewId(attributesCopy, kitIntegration.configuration, routeKey)
                RoktKitRequestHelper.selectPlacements(
                    kitIntegration = kitIntegration,
                    roktListener = roktListener,
                    viewName = identifier,
                    attributes = attributesCopy,
                    placeHolders = embeddedViews,
                    fontTypefaces = fontTypefaces,
                    config = config,
                    options = options,
                    capturedScreenViewId = capturedScreenViewId,
                )
            } else {
                val wrapper = kitFrameworkWrapper
                if (wrapper != null && !wrapper.kitsLoaded) {
                    val callStartMs = elapsedTimeMs()
                    val capturedScreenViewId = captureScreenViewId(attributesCopy, null, routeKey)
                    val capturedUserId = currentUserIdOrNull()
                    val capturedActivity = captureCurrentActivity()
                    enqueuePlacementCall(
                        wrapper = wrapper,
                        pending = PendingPlacementCall.SelectPlacements(
                            identifier = identifier,
                            attributes = attributesCopy,
                            embeddedViews = embeddedViews?.let { HashMap(it) },
                            fontTypefaces = fontTypefaces?.let { HashMap(it) },
                            config = config,
                            options = options,
                            capturedScreenViewId = capturedScreenViewId,
                            routeKey = routeKey,
                            capturedUserId = capturedUserId,
                            callStartMs = callStartMs,
                            hadCapturedActivity = capturedActivity != null,
                            capturedActivity = capturedActivity,
                        ),
                    )
                } else {
                    Logger.warning(KIT_NOT_AVAILABLE_WARNING)
                }
            }
        }
    }

    /**
     * Get a Flow of Rokt events for the specified identifier.
     *
     * @param identifier The placement identifier to listen for events
     * @return A Flow emitting RoktEvent objects
     */
    fun events(identifier: String): Flow<RoktEvent> {
        MParticle.logRoktApiUsage("ROKT_EVENTS")
        if (!isEnabled()) {
            return flowOf()
        }
        val callStartMs = elapsedTimeMs()
        resolveRoktKit()?.let { resolved ->
            if (!hasUndeliveredFailures(identifier)) {
                return resolved.second.events(identifier)
            }
            return flow {
                repeat(drainUndeliveredFailures(identifier)) {
                    emit(RoktEvent.PlacementFailure(identifier))
                }
                emitAll(resolved.second.events(identifier))
            }
        }
        val wrapper = kitFrameworkWrapper ?: return flow {
            repeat(drainUndeliveredFailures(identifier)) {
                emit(RoktEvent.PlacementFailure(identifier))
            }
        }
        if (wrapper.kitsLoaded) {
            return flow {
                repeat(drainUndeliveredFailures(identifier)) {
                    emit(RoktEvent.PlacementFailure(identifier))
                }
            }
        }
        return flow {
            val waiter = EventWaiter(identifier, callStartMs + coldStartTimeoutMs)
            val initialBuffered = drainUndeliveredFailures(identifier)
            repeat(initialBuffered) {
                emit(RoktEvent.PlacementFailure(identifier))
            }
            val postEmitBuffered = synchronized(pendingLock) {
                val count = drainUndeliveredFailuresLocked(identifier)
                pendingEventWaiters.add(waiter)
                count
            }
            try {
                repeat(postEmitBuffered) {
                    emit(RoktEvent.PlacementFailure(identifier))
                }
                val remainingMs = (coldStartTimeoutMs - (elapsedTimeMs() - callStartMs)).coerceAtLeast(0L)
                val resolved = awaitRoktKitLoaded(wrapper, waiter, remainingMs)
                val failureCount = synchronized(pendingLock) {
                    val count = waiter.pendingFailures
                    waiter.pendingFailures = 0
                    count
                }
                repeat(failureCount) {
                    emit(RoktEvent.PlacementFailure(identifier))
                }
                if (resolved != null) {
                    emitAll(resolved.second.events(identifier))
                }
            } finally {
                synchronized(pendingLock) {
                    pendingEventWaiters.remove(waiter)
                }
            }
        }
    }

    /**
     * Register a payment extension for Shoppable Ads.
     *
     * The Rokt Kit adds mParticle dashboard configuration before forwarding to the Rokt SDK.
     *
     * @param paymentExtension The payment extension implementation to register
     * @return true if the Rokt SDK accepts the payment extension configuration
     */
    fun registerPaymentExtension(paymentExtension: PaymentExtension): Boolean {
        MParticle.logRoktApiUsage("REGISTER_PAYMENT_EXTENSION")
        return if (isEnabled()) {
            val resolved = resolveRoktKit()
            if (resolved != null) {
                resolved.second.registerPaymentExtension(paymentExtension)
            } else {
                Logger.warning("Rokt Kit is not available. Make sure the Rokt Kit is included in your app.")
                false
            }
        } else {
            false
        }
    }

    /**
     * Display a Rokt Shoppable Ads placement with the specified parameters.
     *
     * @param identifier The placement identifier
     * @param attributes User attributes to pass to Rokt
     * @param config Optional Rokt configuration
     */
    @JvmOverloads
    fun selectShoppableAds(
        identifier: String,
        attributes: Map<String, String> = emptyMap(),
        config: RoktConfig? = null,
    ) {
        MParticle.logRoktApiUsage("SELECT_SHOPPABLE_ADS")
        if (isEnabled()) {
            val resolved = resolveRoktKit()
            val attributesCopy = HashMap(attributes)
            if (resolved != null) {
                val (kitIntegration, roktListener) = resolved
                val capturedScreenViewId = captureScreenViewId(attributesCopy, kitIntegration.configuration)
                RoktKitRequestHelper.selectShoppableAds(
                    kitIntegration = kitIntegration,
                    roktListener = roktListener,
                    viewName = identifier,
                    attributes = attributesCopy,
                    config = config,
                    capturedScreenViewId = capturedScreenViewId,
                )
            } else {
                val wrapper = kitFrameworkWrapper
                if (wrapper != null && !wrapper.kitsLoaded) {
                    val callStartMs = elapsedTimeMs()
                    val capturedScreenViewId = captureScreenViewId(attributesCopy, null)
                    val capturedUserId = currentUserIdOrNull()
                    val capturedActivity = captureCurrentActivity()
                    enqueuePlacementCall(
                        wrapper = wrapper,
                        pending = PendingPlacementCall.SelectShoppableAds(
                            identifier = identifier,
                            attributes = attributesCopy,
                            config = config,
                            capturedScreenViewId = capturedScreenViewId,
                            capturedUserId = capturedUserId,
                            callStartMs = callStartMs,
                            hadCapturedActivity = capturedActivity != null,
                            capturedActivity = capturedActivity,
                        ),
                    )
                } else {
                    Logger.warning(KIT_NOT_AVAILABLE_WARNING)
                }
            }
        }
    }

    /**
     * Notify Rokt that a purchase has been finalized.
     *
     * @param identifier The placement identifier
     * @param catalogItemId The catalog item identifier
     * @param success Whether the purchase was successful
     */
    fun purchaseFinalized(identifier: String, catalogItemId: String, success: Boolean) {
        MParticle.logRoktApiUsage("PURCHASE_FINALIZED")
        if (isEnabled()) {
            resolveRoktKit()?.second?.purchaseFinalized(identifier, catalogItemId, success)
        }
    }

    /**
     * Close any active Rokt placements.
     */
    fun close() {
        MParticle.logRoktApiUsage("ROKT_CLOSE")
        if (isEnabled()) {
            resolveRoktKit()?.second?.close()
        }
    }

    /**
     * End the current Rokt session so the next selectPlacements call starts a new one.
     *
     * Intended for self-service terminals, such as kiosks, counter tablets and shared point-of-sale
     * hardware, where a queue of unrelated customers uses a single device. Without this the Rokt SDK
     * reuses its stored session, so successive customers are recorded as one person.
     *
     * Call this at a transaction boundary, not between screens within one customer's journey: two
     * placements shown to the same customer are meant to share a session.
     *
     * Events already buffered are still sent in the background under the ended session. Calling this
     * with no active session is a no-op. This also clears the session returned by [getSession], so a
     * WebView session hand-off must be re-established afterwards.
     */
    fun clearSession() {
        MParticle.logRoktApiUsage("ROKT_CLEAR_SESSION")
        if (isEnabled()) {
            RoktKit.bumpRoktSessionGeneration()
            val resolved = resolveRoktKit()
            val deferReset = resolved == null
            cancelPendingPlacementCalls(deferNativeReset = deferReset)
            if (deferReset) {
                kitFrameworkWrapper?.takeIf { !it.kitsLoaded }?.let { wrapper ->
                    ensureKitsLoadedListenerRegistered(wrapper)
                }
            } else {
                resolved?.second?.clearSession()
            }
        }
    }

    /**
     * Set the session to use for the next execute call.
     *
     * Use this when you have a session from a non-native integration (e.g. WebView)
     * and want the session to stay consistent across integrations. Call before the next
     * selectPlacements.
     *
     * Both [RoktSession.sessionId] and [RoktSession.sessionToken] must be non-empty. The optional
     * [RoktSession.expiresAt] value is passed to the Rokt SDK, which applies its default expiry when
     * the value is omitted or already in the past.
     *
     * @param session The session id, session token, and optional expiry.
     */
    fun setSession(session: RoktSession) {
        MParticle.logRoktApiUsage("ROKT_SET_SESSION")
        if (isEnabled()) {
            if (session.sessionId.trim().isNotEmpty() && session.sessionToken.trim().isNotEmpty()) {
                RoktKit.bumpRoktSessionGeneration()
            }
            resolveRoktKit()?.second?.setSession(session)
        }
    }

    /**
     * Get the current session (id + token) for use within a non-native integration e.g. WebView.
     *
     * @return The session, or null if disabled, no session is present, or the token has expired.
     */
    fun getSession(): RoktSession? {
        MParticle.logRoktApiUsage("ROKT_GET_SESSION")
        return if (isEnabled()) {
            resolveRoktKit()?.second?.getSession()
        } else {
            null
        }
    }

    /**
     * Set the session id to use for the next execute call.
     *
     * This is useful for cases where you have a session id from a non-native integration,
     * e.g. WebView, and you want the session to be consistent across integrations.
     *
     * **Note:** Empty strings are ignored and will not update the session.
     * Prefer [setSession] so the session token is also applied for offers and events.
     *
     * @param sessionId The session id to be set. Must be a non-empty string.
     */
    @Deprecated("Use setSession to set session id and session token.")
    fun setSessionId(sessionId: String) {
        MParticle.logRoktApiUsage("ROKT_SET_SESSION_ID")
        if (isEnabled()) {
            if (sessionId.isNotEmpty()) {
                RoktKit.bumpRoktSessionGeneration()
            }
            resolveRoktKit()?.second?.setSessionId(sessionId)
        }
    }

    /**
     * Get the session id to use within a non-native integration e.g. WebView.
     *
     * Prefer [getSession] to also read the session token.
     *
     * @return The session id or null if no session is present or SDK is not initialized.
     */
    @Deprecated("Use getSession to read session id and session token.")
    fun getSessionId(): String? {
        MParticle.logRoktApiUsage("ROKT_GET_SESSION_ID")
        return if (isEnabled()) {
            resolveRoktKit()?.second?.getSessionId()
        } else {
            null
        }
    }

    /**
     * Prepare attributes asynchronously before executing a placement.
     *
     * @param attributes The attributes to prepare
     */
    internal fun prepareAttributesAsync(attributes: Map<String, String>) {
        if (isEnabled()) {
            val resolved = resolveRoktKit()
            if (resolved != null) {
                val (kitIntegration, roktListener) = resolved
                RoktKitRequestHelper.prepareAttributesAsync(
                    kitIntegration = kitIntegration,
                    roktListener = roktListener,
                    attributes = attributes,
                )
            }
        }
    }

    private fun currentUserIdOrNull(): Long? = try {
        MParticle.getInstance()?.Identity()?.currentUser?.id
    } catch (_: Throwable) {
        null
    }

    private fun captureCurrentActivity(): WeakReference<Activity>? {
        val active = mKitManager.getCurrentActivity()?.get() ?: return null
        return WeakReference(active)
    }

    private fun isCapturedActivityActive(pending: PendingPlacementCall, allowPaused: Boolean): Boolean {
        if (!pending.hadCapturedActivity) {
            return true
        }
        val captured = pending.capturedActivity?.get() ?: return false
        if (captured.isFinishing || captured.isDestroyed) {
            return false
        }
        val current = mKitManager.getCurrentActivity()?.get() ?: return allowPaused
        return current === captured
    }

    private fun pruneExpiredFailuresLocked(nowMs: Long) {
        val maxAgeMs = coldStartTimeoutMs
        val iterator = undeliveredFailures.entries.iterator()
        while (iterator.hasNext()) {
            val timestamps = iterator.next().value
            while (timestamps.isNotEmpty() && nowMs - timestamps.first() >= maxAgeMs) {
                timestamps.removeFirst()
            }
            if (timestamps.isEmpty()) {
                iterator.remove()
            }
        }
    }

    private fun recordPlacementFailure(identifier: String) {
        synchronized(pendingLock) {
            val waiter = pendingEventWaiters.firstOrNull { it.identifier == identifier }
            if (waiter != null) {
                waiter.pendingFailures += 1
                return
            }
            val nowMs = elapsedTimeMs()
            pruneExpiredFailuresLocked(nowMs)
            val existing = undeliveredFailures[identifier]
            if (existing != null) {
                existing.addLast(nowMs)
                return
            }
            if (undeliveredFailures.size >= MAX_BUFFERED_PLACEMENT_FAILURES) {
                val oldestKey = undeliveredFailures.entries.iterator().next().key
                undeliveredFailures.remove(oldestKey)
            }
            undeliveredFailures[identifier] = ArrayDeque<Long>().apply { addLast(nowMs) }
        }
    }

    private fun hasUndeliveredFailures(identifier: String): Boolean = synchronized(pendingLock) {
        pruneExpiredFailuresLocked(elapsedTimeMs())
        (undeliveredFailures[identifier]?.size ?: 0) > 0
    }

    private fun drainUndeliveredFailuresLocked(identifier: String): Int {
        pruneExpiredFailuresLocked(elapsedTimeMs())
        return undeliveredFailures.remove(identifier)?.size ?: 0
    }

    private fun drainUndeliveredFailures(identifier: String): Int = synchronized(pendingLock) {
        drainUndeliveredFailuresLocked(identifier)
    }

    private fun enqueuePlacementCall(wrapper: KitFrameworkWrapper, pending: PendingPlacementCall) {
        val timeoutMs = coldStartTimeoutMs
        val remainingMs = (timeoutMs - (elapsedTimeMs() - pending.callStartMs)).coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            Logger.warning("Cold-start wait budget already expired before queueing placement '${pending.identifier}'.")
            recordPlacementFailure(pending.identifier)
            return
        }
        var staleDropped: PendingPlacementCall? = null
        var staleCancel: (() -> Unit)? = null
        var duplicateDropped = false
        var duplicateSameIdentifier = false
        synchronized(pendingLock) {
            val existing = pendingPlacementCall
            if (existing != null && !existing.finished) {
                if (existing.hadCapturedActivity && !isCapturedActivityActive(existing, allowPaused = false)) {
                    existing.finished = true
                    existing.failureAlreadyEmitted = true
                    staleCancel = existing.cancelTimeout
                    existing.cancelTimeout = null
                    staleDropped = existing
                    pendingPlacementCall = pending
                } else {
                    duplicateDropped = true
                    duplicateSameIdentifier = existing.identifier == pending.identifier
                }
            } else {
                pendingPlacementCall = pending
            }
        }
        staleCancel?.invoke()
        staleDropped?.let { stale ->
            Logger.warning("Activity changed while waiting for Rokt Kit; dropping placement '${stale.identifier}'.")
            recordPlacementFailure(stale.identifier)
        }
        if (duplicateDropped) {
            Logger.warning(
                "Another cold-start placement call is already held; dropping duplicate '${pending.identifier}'.",
            )
            if (!duplicateSameIdentifier) {
                recordPlacementFailure(pending.identifier)
            }
            return
        }
        val timeoutRunnable = Runnable {
            val dropped = synchronized(pendingLock) {
                if (pending.finished) {
                    false
                } else {
                    pending.finished = true
                    if (pendingPlacementCall === pending) {
                        pendingPlacementCall = null
                    }
                    pending.cancelTimeout = null
                    val emit = !pending.failureAlreadyEmitted
                    pending.failureAlreadyEmitted = true
                    emit
                }
            }
            if (dropped) {
                Logger.warning(
                    "Rokt Kit did not load within $timeoutMs ms; dropping placement '${pending.identifier}'.",
                )
                recordPlacementFailure(pending.identifier)
            }
        }
        val cancelTimeout = scheduleTimeout(remainingMs, timeoutRunnable)
        val shouldCancelImmediately = synchronized(pendingLock) {
            if (pending.finished) {
                true
            } else {
                pending.cancelTimeout = cancelTimeout
                false
            }
        }
        if (shouldCancelImmediately) {
            cancelTimeout()
        }
        ensureKitsLoadedListenerRegistered(wrapper)
    }

    private suspend fun awaitRoktKitLoaded(
        wrapper: KitFrameworkWrapper,
        waiter: EventWaiter,
        timeoutMs: Long,
    ): Pair<KitIntegration, RoktKitBridge>? {
        if (!isEnabled()) {
            return null
        }
        var waitMs = timeoutMs
        var extendedFor: PendingPlacementCall? = null
        while (true) {
            if (waitMs <= 0L) {
                val extension = takeHeldPlacementExtension(waiter, extendedFor)
                if (extension != null) {
                    extendedFor = extension.first
                    waitMs = extension.second
                    continue
                }
                Logger.warning("Rokt Kit cold-start wait budget expired before event stream wait.")
                dropHeldPlacementForTimedOutWaiter(waiter)
                return null
            }
            resolveRoktKit()?.let { return it }
            if (wrapper.kitsLoaded) {
                Logger.warning(KIT_NOT_AVAILABLE_WARNING)
                return null
            }
            val loaded = withTimeoutOrNull(waitMs) {
                suspendCancellableCoroutine { continuation ->
                    var alreadyLoaded = false
                    synchronized(pendingLock) {
                        if (wrapper.kitsLoaded) {
                            alreadyLoaded = true
                        } else {
                            waiter.onKitsLoaded = {
                                if (continuation.isActive) {
                                    continuation.resume(Unit)
                                }
                            }
                        }
                    }
                    if (alreadyLoaded) {
                        if (continuation.isActive) {
                            continuation.resume(Unit)
                        }
                        return@suspendCancellableCoroutine
                    }
                    continuation.invokeOnCancellation {
                        synchronized(pendingLock) {
                            waiter.onKitsLoaded = null
                        }
                    }
                    ensureKitsLoadedListenerRegistered(wrapper)
                }
            }
            if (loaded == null) {
                val extension = takeHeldPlacementExtension(waiter, extendedFor)
                if (extension != null) {
                    extendedFor = extension.first
                    waitMs = extension.second
                    continue
                }
                Logger.warning("Rokt Kit did not load within $waitMs ms; stopping event stream wait.")
                dropHeldPlacementForTimedOutWaiter(waiter)
                return null
            }
            if (!isEnabled()) {
                return null
            }
            return resolveRoktKit().also {
                if (it == null) {
                    Logger.warning(KIT_NOT_AVAILABLE_WARNING)
                }
            }
        }
    }

    private fun takeHeldPlacementExtension(
        waiter: EventWaiter,
        alreadyExtendedFor: PendingPlacementCall?,
    ): Pair<PendingPlacementCall, Long>? {
        val nowMs = elapsedTimeMs()
        return synchronized(pendingLock) {
            val held = pendingPlacementCall
            if (held != null &&
                held !== alreadyExtendedFor &&
                !held.finished &&
                held.identifier == waiter.identifier &&
                held.callStartMs < waiter.deadlineMs
            ) {
                val remainingMs = (held.callStartMs + coldStartTimeoutMs - nowMs).coerceAtLeast(0L)
                if (remainingMs > 0L) held to remainingMs else null
            } else {
                null
            }
        }
    }

    private fun dropHeldPlacementForTimedOutWaiter(waiter: EventWaiter) {
        var droppedHeldCancel: (() -> Unit)? = null
        synchronized(pendingLock) {
            val held = pendingPlacementCall
            if (held != null &&
                !held.finished &&
                held.identifier == waiter.identifier &&
                held.callStartMs < waiter.deadlineMs
            ) {
                held.finished = true
                pendingPlacementCall = null
                droppedHeldCancel = held.cancelTimeout
                held.cancelTimeout = null
                if (!held.failureAlreadyEmitted) {
                    held.failureAlreadyEmitted = true
                    waiter.pendingFailures += 1
                }
            }
        }
        droppedHeldCancel?.invoke()
    }

    private fun ensureKitsLoadedListenerRegistered(wrapper: KitFrameworkWrapper) {
        val shouldRegister = synchronized(pendingLock) {
            if (kitsLoadedListenerRegistered) {
                false
            } else {
                kitsLoadedListenerRegistered = true
                true
            }
        }
        if (!shouldRegister) {
            return
        }
        wrapper.addKitsLoadedListener {
            onKitsLoaded()
        }
    }

    private fun onKitsLoaded() {
        val pending: PendingPlacementCall?
        val cancel: (() -> Unit)?
        val waiterCallbacks: List<() -> Unit>
        val shouldApplyClearSession: Boolean
        synchronized(pendingLock) {
            kitsLoadedListenerRegistered = false
            shouldApplyClearSession = pendingClearSession
            pending = pendingPlacementCall
            pendingPlacementCall = null
            if (pending != null) {
                pending.finished = true
                cancel = pending.cancelTimeout
                pending.cancelTimeout = null
            } else {
                cancel = null
            }
            waiterCallbacks = pendingEventWaiters.mapNotNull { it.onKitsLoaded }
            for (waiter in pendingEventWaiters) {
                waiter.onKitsLoaded = null
            }
        }
        cancel?.invoke()
        try {
            val resolved = if (shouldApplyClearSession || pending != null) {
                resolveRoktKit()
            } else {
                null
            }
            var deferredResetDelta = 0L
            if (shouldApplyClearSession && resolved != null) {
                val preClearGen = RoktKit.currentRoktSessionGeneration()
                resolved.second.clearSession()
                deferredResetDelta = RoktKit.currentRoktSessionGeneration() - preClearGen
                synchronized(pendingLock) {
                    pendingClearSession = false
                }
            }
            if (pending != null && isEnabled()) {
                val expired = (elapsedTimeMs() - pending.callStartMs) >= coldStartTimeoutMs
                val expectedGen = pending.capturedScreenViewId.roktSessionGeneration + deferredResetDelta
                val sessionChanged = RoktKit.currentRoktSessionGeneration() != expectedGen
                val capturedUserId = pending.capturedUserId
                val currentUserId = currentUserIdOrNull()
                val userChanged =
                    capturedUserId != null && currentUserId != null && currentUserId != capturedUserId
                if (resolved == null) {
                    Logger.warning(KIT_NOT_AVAILABLE_WARNING)
                    emitPendingFailureOnce(pending)
                } else if (sessionChanged) {
                    Logger.warning(
                        "Session changed while waiting for Rokt Kit; dropping placement '${pending.identifier}'.",
                    )
                    emitPendingFailureOnce(pending)
                } else if (expired) {
                    Logger.warning(
                        "Cold-start wait budget expired before replay; dropping placement '${pending.identifier}'.",
                    )
                    emitPendingFailureOnce(pending)
                } else if (userChanged) {
                    Logger.warning(
                        "User changed while waiting for Rokt Kit; dropping placement '${pending.identifier}'.",
                    )
                    emitPendingFailureOnce(pending)
                } else if (!isCapturedActivityActive(pending, allowPaused = true)) {
                    Logger.warning(
                        "Activity changed while waiting for Rokt Kit; dropping placement '${pending.identifier}'.",
                    )
                    emitPendingFailureOnce(pending)
                } else {
                    try {
                        val (kitIntegration, roktListener) = resolved
                        val routeKey = (pending as? PendingPlacementCall.SelectPlacements)?.routeKey
                        val capturedScreenViewId = resolveReplayedScreenViewId(
                            attributes = pending.attributes,
                            captured = pending.capturedScreenViewId,
                            kitConfiguration = kitIntegration.configuration,
                            routeKey = routeKey,
                        )
                        when (pending) {
                            is PendingPlacementCall.SelectPlacements -> {
                                RoktKitRequestHelper.selectPlacements(
                                    kitIntegration = kitIntegration,
                                    roktListener = roktListener,
                                    viewName = pending.identifier,
                                    attributes = pending.attributes,
                                    placeHolders = pending.embeddedViews,
                                    fontTypefaces = pending.fontTypefaces,
                                    config = pending.config,
                                    options = pending.options,
                                    capturedScreenViewId = capturedScreenViewId,
                                )
                            }

                            is PendingPlacementCall.SelectShoppableAds -> {
                                RoktKitRequestHelper.selectShoppableAds(
                                    kitIntegration = kitIntegration,
                                    roktListener = roktListener,
                                    viewName = pending.identifier,
                                    attributes = pending.attributes,
                                    config = pending.config,
                                    capturedScreenViewId = capturedScreenViewId,
                                )
                            }
                        }
                    } catch (e: RuntimeException) {
                        Logger.warning(
                            "Failed to replay cold-start placement '${pending.identifier}': ${e.message}",
                        )
                        emitPendingFailureOnce(pending)
                    }
                }
            }
        } finally {
            for (callback in waiterCallbacks) {
                callback()
            }
        }
    }

    private fun emitPendingFailureOnce(pending: PendingPlacementCall) {
        val shouldEmit = synchronized(pendingLock) {
            val emit = !pending.failureAlreadyEmitted
            pending.failureAlreadyEmitted = true
            emit
        }
        if (shouldEmit) {
            recordPlacementFailure(pending.identifier)
        }
    }

    private fun cancelPendingPlacementCalls(deferNativeReset: Boolean) {
        val cancel = synchronized(pendingLock) {
            if (deferNativeReset) {
                pendingClearSession = true
            }
            undeliveredFailures.clear()
            for (waiter in pendingEventWaiters) {
                waiter.pendingFailures = 0
            }
            val existing = pendingPlacementCall ?: return@synchronized null
            pendingPlacementCall = null
            existing.finished = true
            existing.failureAlreadyEmitted = true
            val c = existing.cancelTimeout
            existing.cancelTimeout = null
            c
        }
        cancel?.invoke()
    }

    private fun resolveReplayedScreenViewId(
        attributes: Map<String, String>,
        captured: ScreenViewIdSnapshot,
        kitConfiguration: KitConfiguration?,
        routeKey: String?,
    ): ScreenViewIdSnapshot {
        if (!RoktKit.isAttributeAllowed(RoktKit.SCREEN_VIEW_ID, kitConfiguration)) {
            return captured.copy(value = null)
        }
        if (hasEffectiveCallerScreenViewId(attributes, kitConfiguration)) {
            return captured.copy(value = null)
        }
        if (captured.value == null && hasEffectiveCallerScreenViewId(attributes, null)) {
            return captureScreenViewId(attributes, kitConfiguration, routeKey)
        }
        return captured
    }

    private fun resolveRoktKit(): Pair<KitIntegration, RoktKitBridge>? {
        if (!mKitManager.isKitActive(MParticle.ServiceProviders.ROKT)) {
            return null
        }
        val kitInstance = mKitManager.getKitInstance(MParticle.ServiceProviders.ROKT) as? KitIntegration ?: return null
        val roktBridge = kitInstance as? RoktKitBridge ?: return null
        return kitInstance to roktBridge
    }

    private fun isEnabled(): Boolean = mKitManager.isEnabled

    private fun buildPlacementOptions(): PlacementOptions = PlacementOptions(
        jointSdkSelectPlacements = System.currentTimeMillis(),
        dynamicPerformanceMarkers = mapOf(),
    )

    private fun captureScreenViewId(
        attributes: Map<String, String>,
        kitConfiguration: KitConfiguration?,
        routeKey: String? = null,
    ): ScreenViewIdSnapshot {
        val normalizedRouteKey = routeKey?.takeIf { it.isNotBlank() }
        val instance = MParticle.getInstance()
        val roktSessionGeneration = RoktKit.currentRoktSessionGeneration()
        val coreSessionStartGeneration = RoktKit.currentCoreSessionStartGeneration()
        val coreSessionEndGeneration = RoktKit.currentCoreSessionEndGeneration()
        val sessionUuid = try {
            instance?.currentSession?.sessionUUID
        } catch (_: Throwable) {
            return ScreenViewIdSnapshot(
                value = null,
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = roktSessionGeneration,
                coreSessionStartGeneration = coreSessionStartGeneration,
                coreSessionEndGeneration = coreSessionEndGeneration,
                routeKey = normalizedRouteKey,
            )
        }
        if (!RoktKit.isAttributeAllowed(RoktKit.SCREEN_VIEW_ID, kitConfiguration)) {
            return ScreenViewIdSnapshot(
                value = null,
                instance = instance,
                sessionUuid = sessionUuid,
                roktSessionGeneration = roktSessionGeneration,
                coreSessionStartGeneration = coreSessionStartGeneration,
                coreSessionEndGeneration = coreSessionEndGeneration,
                routeKey = normalizedRouteKey,
            )
        }
        if (hasEffectiveCallerScreenViewId(attributes, kitConfiguration)) {
            return ScreenViewIdSnapshot(
                value = null,
                instance = instance,
                sessionUuid = sessionUuid,
                roktSessionGeneration = roktSessionGeneration,
                coreSessionStartGeneration = coreSessionStartGeneration,
                coreSessionEndGeneration = coreSessionEndGeneration,
                routeKey = normalizedRouteKey,
            )
        }
        val value = try {
            val internal = instance?.Internal()
            if (internal == null) {
                null
            } else if (normalizedRouteKey != null) {
                val hasLookupMethod = try {
                    internal.javaClass.getMethod("resolveWrapperRouteScreenViewIdResult", String::class.java)
                    true
                } catch (_: NoSuchMethodException) {
                    false
                }
                val wrapperStatus = if (hasLookupMethod) {
                    try {
                        internal.resolveWrapperRouteScreenViewIdResult(normalizedRouteKey)?.status
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
                if (
                    !hasLookupMethod ||
                    wrapperStatus == AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED
                ) {
                    internal
                        .appStateManager
                        ?.getOrCreateScreenViewIdForPlacement()
                        ?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            } else {
                internal
                    .appStateManager
                    ?.getOrCreateScreenViewIdForPlacement()
                    ?.takeIf { it.isNotBlank() }
            }
        } catch (_: Throwable) {
            null
        }
        return ScreenViewIdSnapshot(
            value = value,
            instance = instance,
            sessionUuid = sessionUuid,
            roktSessionGeneration = roktSessionGeneration,
            coreSessionStartGeneration = coreSessionStartGeneration,
            coreSessionEndGeneration = coreSessionEndGeneration,
            routeKey = normalizedRouteKey,
        )
    }

    private fun hasEffectiveCallerScreenViewId(
        attributes: Map<String, String>,
        kitConfiguration: KitConfiguration?,
    ): Boolean {
        val mappings = placementAttributeMappings(kitConfiguration, warnIfInvalid = false)
        if (mappings.isEmpty()) {
            return !attributes[RoktKit.SCREEN_VIEW_ID].isNullOrBlank()
        }
        val mapped = attributes.toMutableMap()
        for ((mapFrom, mapTo) in mappings) {
            if (mapped.containsKey(mapFrom)) {
                val value = mapped.remove(mapFrom)
                if (value != null) {
                    mapped[mapTo] = value
                }
            }
        }
        return !mapped[RoktKit.SCREEN_VIEW_ID].isNullOrBlank()
    }
}
