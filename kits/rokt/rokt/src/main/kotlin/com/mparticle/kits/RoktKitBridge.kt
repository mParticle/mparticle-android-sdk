package com.mparticle.kits

import android.graphics.Typeface
import com.mparticle.MParticle
import com.mparticle.rokt.RoktSession
import com.rokt.roktsdk.PlacementOptions
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.payment.PaymentExtension
import kotlinx.coroutines.flow.Flow
import java.lang.ref.WeakReference

internal data class ScreenViewIdSnapshot(
    val value: String?,
    val instance: MParticle?,
    val sessionUuid: String?,
    val roktSessionGeneration: Long,
    val coreSessionStartGeneration: Long = RoktKit.currentCoreSessionStartGeneration(),
    val coreSessionEndGeneration: Long = RoktKit.currentCoreSessionEndGeneration(),
    val routeKey: String? = null,
)

internal interface RoktKitBridge {
    fun selectPlacements(
        viewName: String,
        attributes: Map<String, String>,
        placeHolders: MutableMap<String, WeakReference<RoktEmbeddedView>>?,
        fontTypefaces: MutableMap<String, WeakReference<Typeface>>?,
        user: FilteredMParticleUser?,
        config: RoktConfig?,
        options: PlacementOptions?,
    )

    fun events(identifier: String): Flow<RoktEvent>

    fun enrichAttributes(attributes: MutableMap<String, String>, user: FilteredMParticleUser?)

    fun registerPaymentExtension(paymentExtension: PaymentExtension): Boolean

    fun selectShoppableAds(
        viewName: String,
        attributes: Map<String, String>,
        user: FilteredMParticleUser?,
        config: RoktConfig?,
    )

    fun purchaseFinalized(identifier: String, catalogItemId: String, success: Boolean)

    fun close()

    fun clearSession()

    fun setSession(session: RoktSession)

    fun getSession(): RoktSession?

    fun setSessionId(sessionId: String)

    fun getSessionId(): String?
}
