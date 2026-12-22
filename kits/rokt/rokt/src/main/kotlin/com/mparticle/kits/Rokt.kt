package com.mparticle.kits

import android.graphics.Typeface
import androidx.annotation.RestrictTo
import com.mparticle.MParticle
import com.mparticle.internal.KitManager
import com.mparticle.internal.Logger
import com.mparticle.rokt.RoktSession
import com.rokt.roktsdk.PlacementOptions
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.payment.PaymentExtension
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.lang.ref.WeakReference

/**
 * Public facade for interacting with the Rokt Kit through mParticle.
 */
class Rokt internal constructor(private val mKitManager: KitManager) {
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
            if (resolved != null) {
                val (kitIntegration, roktListener) = resolved
                val attributesCopy = HashMap(attributes)
                val capturedScreenViewId = captureScreenViewId(attributesCopy, kitIntegration.configuration, routeKey)
                RoktKitRequestHelper.selectPlacements(
                    kitIntegration = kitIntegration,
                    roktListener = roktListener,
                    viewName = identifier,
                    attributes = attributesCopy,
                    placeHolders = embeddedViews,
                    fontTypefaces = fontTypefaces,
                    config = config,
                    options = buildPlacementOptions(),
                    capturedScreenViewId = capturedScreenViewId,
                )
            } else {
                Logger.warning("Rokt Kit is not available. Make sure the Rokt Kit is included in your app.")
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
        return if (isEnabled()) {
            resolveRoktKit()?.second?.events(identifier) ?: flowOf()
        } else {
            flowOf()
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
            if (resolved != null) {
                val (kitIntegration, roktListener) = resolved
                val attributesCopy = HashMap(attributes)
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
                Logger.warning("Rokt Kit is not available. Make sure the Rokt Kit is included in your app.")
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
            resolveRoktKit()?.second?.clearSession()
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
            instance
                ?.Internal()
                ?.appStateManager
                ?.getOrCreateScreenViewIdForPlacement()
                ?.takeIf { it.isNotBlank() }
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
