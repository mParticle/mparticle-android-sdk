package com.mparticle.kits

import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import com.mparticle.BuildConfig
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.WrapperSdk
import com.mparticle.WrapperSdkVersion
import com.mparticle.commerce.CommerceEvent
import com.mparticle.consent.ConsentState
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.Logger
import com.mparticle.internal.MPUtility
import com.mparticle.kits.KitIntegration.CommerceListener
import com.mparticle.kits.KitIntegration.IdentityListener
import com.mparticle.kits.KitIntegration.RoktListener
import com.mparticle.kits.KitIntegration.SessionListener
import com.mparticle.kits.KitIntegration.UserAttributeListener
import com.mparticle.rokt.RoktApiDiagnosticsForwarder
import com.mparticle.rokt.RoktSession
import com.rokt.roktsdk.PlacementOptions
import com.rokt.roktsdk.Rokt
import com.rokt.roktsdk.Rokt.SdkFrameworkType.Android
import com.rokt.roktsdk.Rokt.SdkFrameworkType.Cordova
import com.rokt.roktsdk.Rokt.SdkFrameworkType.Flutter
import com.rokt.roktsdk.Rokt.SdkFrameworkType.Maui
import com.rokt.roktsdk.Rokt.SdkFrameworkType.ReactNative
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.RoktWidgetDimensionCallBack
import com.rokt.roktsdk.Widget
import com.rokt.roktsdk.logging.RoktLogLevel
import com.rokt.roktsdk.payment.PaymentExtension
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.math.BigDecimal
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import com.rokt.roktsdk.RoktSession as NativeRoktSession

const val ROKT_ATTRIBUTE_SANDBOX_MODE: String = "sandbox"
internal const val ROKT_ATTRIBUTE_NO_FUNCTIONAL: String = "noFunctional"
internal const val ROKT_ATTRIBUTE_NO_TARGETING: String = "noTargeting"
internal const val ROKT_ATTRIBUTE_DO_NOT_SHARE_OR_SELL: String = "doNotShareOrSell"
internal const val ROKT_ATTRIBUTE_GPC_ENABLED: String = "gpcEnabled"
internal const val NO_TARGETING_USER_ATTRIBUTE: String = "\$NoTargeting"

internal fun canonicalPrivacyKey(key: String): String? = when (key.lowercase()) {
    "nofunctional" -> ROKT_ATTRIBUTE_NO_FUNCTIONAL
    "notargeting" -> ROKT_ATTRIBUTE_NO_TARGETING
    "donotshareorsell" -> ROKT_ATTRIBUTE_DO_NOT_SHARE_OR_SELL
    "gpcenabled" -> ROKT_ATTRIBUTE_GPC_ENABLED
    else -> null
}

internal fun isReservedAttributeKey(key: String): Boolean =
    key.equals(ROKT_ATTRIBUTE_SANDBOX_MODE, ignoreCase = true) || canonicalPrivacyKey(key) != null

// Payment and order details describe one checkout, so they belong to the call that passes them.
// They are sent to Rokt on that call but never saved to the user profile or read back from it,
// or a later call that omits them would carry an earlier order's values. The iOS and web kits
// are being moved to this same list and matching; change all three together.
private val TRANSACTION_SCOPED_ATTRIBUTE_KEYS: Set<String> = setOf(
    "paymenttype",
    "rawpaymenttype",
    "paymentmethod",
    "ccbin",
    "rawccbin",
    "paymentbinfirst6",
    "cardtype",
    "last4",
    "paypalpayerid",
    "confirmationref",
    "confirmationnum",
    "confirmationnumber",
    "orderid",
    "ordernumber",
    "transactionid",
    "amount",
    "totalprice",
    "subtotal",
    "tax",
    "shipping",
    "discount",
    "currency",
    "cartitems",
    "quantity",
    "conversiontype",
)
private const val TRANSACTION_SCOPED_ATTRIBUTE_PREFIX: String = "paymentserviceprovider"

// Lowercase, then drop everything but a-z, 0-9 and '.', so "Payment_Type" and "payment-type" match "paymenttype".
internal fun normalizeAttributeKey(key: String): String =
    key.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '.' }

private fun isNormalizedKeyTransactionScoped(normalized: String): Boolean =
    normalized in TRANSACTION_SCOPED_ATTRIBUTE_KEYS || normalized.startsWith(TRANSACTION_SCOPED_ATTRIBUTE_PREFIX)

internal fun isTransactionScopedAttribute(key: String): Boolean =
    isNormalizedKeyTransactionScoped(normalizeAttributeKey(key))

// Normalized names that placement attribute mappings link to a listed key through any number of hops, in either
// direction. Mappings apply in order, so "paymenttype" -> "a" then "a" -> "b" leaves the payment type under "b".
internal fun transactionScopedMappedNames(mappings: List<Pair<String, String>>): Set<String> {
    val linked = HashMap<String, MutableSet<String>>()
    for ((from, to) in mappings) {
        val normalizedFrom = normalizeAttributeKey(from)
        val normalizedTo = normalizeAttributeKey(to)
        if (normalizedFrom.isEmpty() || normalizedTo.isEmpty()) continue
        linked.getOrPut(normalizedFrom) { HashSet() } += normalizedTo
        linked.getOrPut(normalizedTo) { HashSet() } += normalizedFrom
    }
    val scoped = linked.keys.filterTo(HashSet(), ::isNormalizedKeyTransactionScoped)
    val pending = ArrayDeque(scoped)
    while (pending.isNotEmpty()) {
        for (next in linked[pending.removeFirst()].orEmpty()) {
            if (scoped.add(next)) pending.addLast(next)
        }
    }
    return scoped
}

// Also true for a key in `scopedMappedNames`, compared after the same normalization.
internal fun isTransactionScopedAttribute(key: String, scopedMappedNames: Set<String>): Boolean {
    val normalized = normalizeAttributeKey(key)
    return isNormalizedKeyTransactionScoped(normalized) || normalized in scopedMappedNames
}

// The kit's placement attribute mapping as (map, value) pairs. Empty when unset or not valid JSON.
internal fun placementAttributeMappings(
    kitConfig: KitConfiguration?,
    warnIfInvalid: Boolean = true,
): List<Pair<String, String>> {
    val jsonArray = try {
        kitConfig?.placementAttributesMapping ?: return emptyList()
    } catch (e: org.json.JSONException) {
        if (warnIfInvalid) Logger.warning("Invalid placementAttributes for Rokt Kit JSON: ${e.message}")
        return emptyList()
    }
    val mappings = mutableListOf<Pair<String, String>>()
    for (i in 0 until jsonArray.length()) {
        val obj = jsonArray.optJSONObject(i) ?: continue
        mappings += obj.optString("map") to obj.optString("value")
    }
    return mappings
}

internal fun normalizePrivacyValue(rawValue: String): String = when {
    rawValue.equals("true", ignoreCase = true) -> "true"
    rawValue.equals("false", ignoreCase = true) -> "false"
    else -> rawValue
}

internal fun extractPrivacyAttributesFromStrings(attributes: Map<String, String>): Map<String, String> {
    val result = mutableMapOf<String, String>()
    for (key in attributes.keys.sorted()) {
        val canonicalKey = canonicalPrivacyKey(key) ?: continue
        val rawValue = attributes[key] ?: continue
        if (rawValue.isEmpty()) continue
        val normalized = normalizePrivacyValue(rawValue)
        val existing = result[canonicalKey]
        if (existing == "true") continue
        if (normalized == "true" || existing == null || key == canonicalKey) {
            result[canonicalKey] = normalized
        }
    }
    return result
}

internal fun extractPrivacyAttributesFromObjects(attributes: Map<String, Any?>?): Map<String, String> {
    if (attributes == null) return emptyMap()
    val stringMap = mutableMapOf<String, String>()
    for ((key, value) in attributes) {
        if (value != null && canonicalPrivacyKey(key) != null) {
            val str = value.toString()
            if (str.isNotEmpty()) {
                stringMap[key] = str
            }
        }
    }
    return extractPrivacyAttributesFromStrings(stringMap)
}

/**
 * Merges two privacy attribute maps with opt-out precedence: `"true"` in [base] is never
 * overwritten by a non-`"true"` value in [override]. This ensures a profile-level opt-out
 * (such as a stored `noTargeting="true"`) cannot be weakened by a per-call `"false"` default.
 * Apps upgrading from older SDK versions that want to opt a user back in must remove the stored
 * `noTargeting` profile attribute via `user.removeUserAttribute("noTargeting")`.
 */
internal fun mergePrivacyMapsWithOptOutPrecedence(
    base: Map<String, String>,
    override: Map<String, String>,
): Map<String, String> {
    val merged = base.toMutableMap()
    for ((key, value) in override) {
        if (merged[key] != "true") {
            merged[key] = normalizePrivacyValue(value)
        }
    }
    return merged
}

internal fun extractSandboxValue(attributes: Map<String, String>): String? {
    val exact = attributes[ROKT_ATTRIBUTE_SANDBOX_MODE]
    if (!exact.isNullOrEmpty()) return exact
    for (key in attributes.keys.sorted()) {
        if (key.equals(ROKT_ATTRIBUTE_SANDBOX_MODE, ignoreCase = true)) {
            val value = attributes[key]
            if (!value.isNullOrEmpty()) return value
        }
    }
    return null
}

/**
 * MParticle embedded implementation of the Rokt Library.
 *
 * Learn more at our [Developer Docs](https://docs.rokt.com/developers/integration-guides/android)
 */

@Suppress("unused")
class RoktKit :
    KitIntegration(),
    CommerceListener,
    IdentityListener,
    SessionListener,
    UserAttributeListener,
    RoktListener,
    RoktKitBridge,
    RoktApiDiagnosticsForwarder {
    private var applicationContext: Context? = null
    private var hashedEmailUserIdentityType: String? = null
    override fun getName(): String = NAME

    override fun getInstance(): RoktKit = this

    /** Forwards a bounded public-API-usage diagnostic code from mParticle core into the Rokt SDK. */
    override fun onMParticleApiCall(code: String) {
        Rokt.logMParticleApiCall(code)
    }

    private var deferredAttributes: CompletableDeferred<Map<String, String>>? = null

    public override fun onKitCreate(settings: Map<String, String>, ctx: Context): List<ReportingMessage> {
        register(this)
        applicationContext = ctx.applicationContext
        val roktTagId = settings[ROKT_ACCOUNT_ID]
        if (KitUtils.isEmpty(roktTagId)) {
            throwOnKitCreateError(NO_ROKT_ACCOUNT_ID)
        }
        hashedEmailUserIdentityType = settings[HASHED_EMAIL_USER_IDENTITY_TYPE]
        RoktKitRequestHelper.updateConsentMappings(settings[CONSENT_MAPPING_SDK])
        applicationContext?.let {
            val manager = context.packageManager
            if (roktTagId != null) {
                try {
                    val info = manager.getPackageInfoForApp(context.packageName, 0)
                    val application = context.applicationContext as Application
                    val mparticleVersion = BuildConfig.VERSION_NAME

                    // Get RoktOptions from the kit manager
                    val roktOptions = kitManager?.roktOptions
                    val fontFilePathMap = roktOptions?.fontFilePathMap ?: emptyMap()
                    val fontPostScriptNames = roktOptions?.fontPostScriptNames ?: emptySet()

                    val mappedLogLevel = resolveRoktLogLevel()
                    Rokt.setLogLevel(mappedLogLevel)

                    applyCustomBaseURLIfSet()
                    applyWrapperSetBeforeKitStarted()

                    Rokt.init(
                        roktTagId = roktTagId,
                        appVersion = info.versionName,
                        application = application,
                        fontPostScriptNames = fontPostScriptNames,
                        fontFilePathMap = fontFilePathMap,
                        mParticleSdkVersion = mparticleVersion,
                        mParticleKitVersion = mparticleVersion,
                    )
                } catch (e: PackageManager.NameNotFoundException) {
                    throwOnKitCreateError(NO_APP_VERSION_FOUND)
                } catch (e: Exception) {
                    logError("Error initializing Rokt", e)
                }
            }
        }
        return emptyList()
    }

    override fun onSettingsUpdated(settings: Map<String, String>) {
        // A changed mapping applies now, so clearing it also lifts a $NoTargeting that consent set.
        if (RoktKitRequestHelper.updateConsentMappings(settings[CONSENT_MAPPING_SDK])) {
            RoktKitRequestHelper.syncNoTargetingForCurrentUser()
        }
    }

    override fun setOptOut(optedOut: Boolean): List<ReportingMessage> = emptyList()

    public override fun reset() {
        bumpRoktSessionGeneration()
        super.reset()
    }

    public override fun onKitDestroy() {
        bumpRoktSessionGeneration()
        kitManager?.runOnMainThread {
            try {
                Rokt.close()
                Rokt.clearSession()
            } catch (e: Exception) {
                logError("Error closing Rokt", e)
            }
        }
        unregister(this)
    }

    /*
     * Overrides for CommerceListener
     */
    override fun logLtvIncrease(
        bigDecimal: BigDecimal,
        bigDecimal1: BigDecimal,
        s: String,
        map: Map<String, String>,
    ): List<ReportingMessage> = emptyList()

    override fun logEvent(commerceEvent: CommerceEvent): List<ReportingMessage> = emptyList()

    /*
     * Overrides for IdentityListener. $NoTargeting belongs to an MPID, so every identity change re-syncs it for the
     * user it switched to.
     */
    override fun onIdentifyCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest,
    ) {
        RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(mParticleUser)
    }

    override fun onLoginCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest,
    ) {
        RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(mParticleUser)
    }

    override fun onLogoutCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest,
    ) {
        RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(mParticleUser)
    }

    override fun onModifyCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest,
    ) {
        RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(mParticleUser)
    }

    override fun onUserIdentified(mParticleUser: MParticleUser) {}

    /*
     * Overrides for UserAttributeListener. Only consent changes matter: a mapped GDPR decline is a $NoTargeting source.
     */
    override fun supportsAttributeLists(): Boolean = true

    override fun onRemoveUserAttribute(key: String?) {}

    override fun onSetUserAttribute(key: String?, value: Any?) {}

    override fun onSetUserAttributeList(attributeKey: String?, attributeValueList: List<String>?) {}

    override fun onSetAllUserAttributes(
        userAttributes: Map<String, String>?,
        userAttributeLists: Map<String, List<String>>?,
    ) {}

    override fun onIncrementUserAttribute(key: String?, incrementedBy: Number?, value: String?) {}

    override fun onSetUserTag(key: String?) {}

    override fun onConsentStateUpdated(oldState: ConsentState?, newState: ConsentState?) {
        if (RoktKitRequestHelper.consentMappings.isNotEmpty()) RoktKitRequestHelper.syncNoTargetingForCurrentUser()
    }

    private fun logError(message: String, t: Throwable) {
        Logger.error(t, "RoktKit: $message")
    }

    internal fun resolveRoktLogLevel(): RoktLogLevel {
        val isDevelopment = when (val environment = MParticle.getInstance()?.environment) {
            null -> MPUtility.isDevEnv()
            else -> environment == MParticle.Environment.Development
        }
        val minLogLevel = Logger.getMinLogLevel() ?: return RoktLogLevel.NONE
        return when (minLogLevel) {
            MParticle.LogLevel.VERBOSE -> if (isDevelopment) RoktLogLevel.VERBOSE else RoktLogLevel.NONE
            MParticle.LogLevel.DEBUG -> if (isDevelopment) RoktLogLevel.DEBUG else RoktLogLevel.NONE
            else -> minLogLevel.toRoktLogLevel()
        }
    }

    private fun MParticle.LogLevel.toRoktLogLevel(): RoktLogLevel = when (this) {
        MParticle.LogLevel.VERBOSE -> RoktLogLevel.VERBOSE
        MParticle.LogLevel.DEBUG -> RoktLogLevel.DEBUG
        MParticle.LogLevel.INFO -> RoktLogLevel.INFO
        MParticle.LogLevel.WARNING -> RoktLogLevel.WARNING
        MParticle.LogLevel.ERROR -> RoktLogLevel.ERROR
        MParticle.LogLevel.NONE -> RoktLogLevel.NONE
    }

    private fun throwOnKitCreateError(message: String): Unit = throw IllegalArgumentException(message)

    /**
     * Reads `customBaseURL` from the mParticle network options and forwards it to the
     * Rokt SDK as a CNAME override. No-op if MParticle is uninitialized, the host is
     * absent, or it's an empty string.
     */
    private fun applyCustomBaseURLIfSet() {
        val customBaseURL = MParticle.getInstance()
            ?.Internal()
            ?.configManager
            ?.networkOptions
            ?.customBaseURL
        if (!customBaseURL.isNullOrEmpty()) {
            Rokt.setCustomBaseURL(URL("https://$customBaseURL"))
        }
    }

    /*
      For more details, visit the official documentation:
     https://docs.rokt.com/developers/integration-guides/android/how-to/adding-a-placement/
     */
    override fun selectPlacements(
        viewName: String,
        attributes: Map<String, String>,
        placeHolders: MutableMap<String, WeakReference<RoktEmbeddedView>>?,
        fontTypefaces: MutableMap<String, WeakReference<Typeface>>?,
        filterUser: FilteredMParticleUser?,
        roktConfig: RoktConfig?,
        placementOptions: PlacementOptions?,
    ) {
        val placeholders: Map<String, WeakReference<Widget>>? = placeHolders?.mapNotNull { entry ->
            val embeddedView = entry.value.get()
            if (embeddedView == null) {
                Logger.warning("RoktKit: placeholder \"${entry.key}\" was released before placements were selected")
                return@mapNotNull null
            }
            val widget = Widget(embeddedView.context)
            embeddedView.removeAllViews()
            embeddedView.addView(widget)
            embeddedView.dimensionCallBack?.let {
                widget.registerDimensionListener(
                    object : RoktWidgetDimensionCallBack {
                        override fun onHeightChanged(height: Int) {
                            it.onHeightChanged(height)
                        }
                    },
                )
            }
            entry.key to WeakReference(widget)
        }?.toMap()

        // Attributes are prepared before the guard below because doing so logs the
        // selectPlacements event. The iOS kit logs unconditionally too, so an abandoned call
        // stays countable on both platforms.
        val finalAttributes = prepareFinalAttributesForEvent(
            filterUser,
            attributes,
            EVENT_NAME_SELECT_PLACEMENTS,
            stripCaseCollidingProfileKeys = true,
        )

        if (!placeHolders.isNullOrEmpty() && placeholders.isNullOrEmpty()) {
            Logger.warning(
                "RoktKit: every placeholder was released before placements were selected; " +
                    "skipping selectPlacements for \"$viewName\"",
            )
            return
        }

        Rokt.selectPlacements(
            identifier = viewName,
            attributes = finalAttributes,
            eventCollector = null,
            // Pass placeholders and fontTypefaces only if they are not empty or null
            placeholders = placeholders.takeIf { it?.isNotEmpty() == true },
            fontTypefaces = fontTypefaces.takeIf { it?.isNotEmpty() == true },
            config = roktConfig,
            placementOptions = placementOptions,
        )
    }

    private fun prepareFinalAttributes(
        filterUser: FilteredMParticleUser?,
        attributes: Map<String, String>,
    ): Map<String, String> = prepareFinalAttributesForEvent(filterUser, attributes, EVENT_NAME_SELECT_PLACEMENTS)

    private fun prepareFinalAttributesForEvent(
        filterUser: FilteredMParticleUser?,
        attributes: Map<String, String>,
        eventName: String,
        stripCaseCollidingProfileKeys: Boolean = false,
    ): Map<String, String> {
        val finalAttributes = mutableMapOf<String, String>()
        // The request helper already warned about a malformed mapping on this call.
        val scopedMappedNames =
            transactionScopedMappedNames(placementAttributeMappings(configuration, warnIfInvalid = false))

        filterUser?.userAttributes?.let { userAttrs ->
            for ((key, value) in userAttrs) {
                if (value != null &&
                    key != SCREEN_VIEW_ID &&
                    canonicalPrivacyKey(key) == null &&
                    !isTransactionScopedAttribute(key, scopedMappedNames)
                ) {
                    finalAttributes[key] = convertValueToString(value)
                }
            }
        }

        val profilePrivacy = mergePrivacyMapsWithOptOutPrecedence(
            extractPrivacyAttributesFromObjects(filterUser?.userAttributes),
            extractPrivacyAttributesFromObjects(filterUser?.mpUser?.userAttributes),
        )
        val filteredCaller = filterAttributes(attributes, configuration)
        val callerPrivacy = extractPrivacyAttributesFromStrings(filteredCaller)

        if (stripCaseCollidingProfileKeys) {
            val callerKeysToStrip = filteredCaller.entries
                .filter { (key, value) ->
                    if (isReservedAttributeKey(key)) return@filter false
                    val isIdentityEmailKey =
                        key.equals("email", ignoreCase = true) || key.equals("emailsha256", ignoreCase = true)
                    !isIdentityEmailKey || value.isNotEmpty()
                }
                .map { it.key }
            if (callerKeysToStrip.isNotEmpty()) {
                finalAttributes.keys.removeAll { storedKey ->
                    callerKeysToStrip.any { callerKey -> storedKey.equals(callerKey, ignoreCase = true) }
                }
            }
        }
        for ((key, value) in filteredCaller) {
            if (canonicalPrivacyKey(key) == null) {
                finalAttributes[key] = value
            }
        }
        val effectivePrivacy = mergePrivacyMapsWithOptOutPrecedence(profilePrivacy, callerPrivacy)
        finalAttributes.putAll(effectivePrivacy)
        // The profile write of $NoTargeting is asynchronous and may be filtered, so set it here too.
        if (effectivePrivacy[ROKT_ATTRIBUTE_NO_TARGETING].equals("true", ignoreCase = true)) {
            finalAttributes[NO_TARGETING_USER_ATTRIBUTE] = "true"
        } else {
            finalAttributes.keys.removeAll { it.equals(NO_TARGETING_USER_ATTRIBUTE, ignoreCase = true) }
        }

        filterUser?.id?.toString()?.let { mpid ->
            finalAttributes[MPID] = mpid
        } ?: Logger.warning("RoktKit: No user ID available for placement")

        if (isAttributeAllowed(SCREEN_VIEW_ID, configuration)) {
            val callerScreenViewId = filteredCaller[SCREEN_VIEW_ID]?.takeIf { it.isNotBlank() }
            if (callerScreenViewId != null) {
                finalAttributes[SCREEN_VIEW_ID] = callerScreenViewId
            } else {
                finalAttributes.remove(SCREEN_VIEW_ID)
                val capturedScreenViewId = currentCapturedScreenViewId()
                val resolvedScreenViewId = if (capturedScreenViewId != null) {
                    if (isScreenViewIdSnapshotValid(capturedScreenViewId)) {
                        resolveWrapperRouteScreenViewId(
                            capturedScreenViewId.routeKey,
                            capturedScreenViewId.value,
                        )
                    } else {
                        null
                    }
                } else {
                    resolveScreenViewId()
                }
                resolvedScreenViewId?.takeIf { it.isNotBlank() }?.let { screenViewId ->
                    finalAttributes[SCREEN_VIEW_ID] = screenViewId
                }
            }
        } else {
            finalAttributes.remove(SCREEN_VIEW_ID)
        }

        addIdentityAttributes(finalAttributes, filterUser)

        verifyHashedEmail(finalAttributes)

        logRoktEvent(eventName)
        return finalAttributes
    }

    private fun convertValueToString(value: Any?): String = when (value) {
        is Double -> BigDecimal.valueOf(value).toPlainString()
        is Long -> BigDecimal.valueOf(value).toPlainString()
        is Int -> BigDecimal.valueOf(value.toLong()).toPlainString()
        is Number -> BigDecimal(value.toString()).toPlainString()
        else -> value.toString()
    }

    private fun isScreenViewIdSnapshotValid(snapshot: ScreenViewIdSnapshot): Boolean {
        if (roktSessionGeneration.get() != snapshot.roktSessionGeneration) {
            return false
        }
        if (coreSessionEndGeneration.get() != snapshot.coreSessionEndGeneration) {
            return false
        }
        val liveInstance = MParticle.getInstance()
        if (snapshot.instance != null && liveInstance !== snapshot.instance) {
            return false
        }
        val optedOut = try {
            liveInstance?.optOut == true
        } catch (_: Throwable) {
            return false
        }
        if (optedOut) {
            return false
        }
        val isDisabled = try {
            kitManager?.isEnabled == false
        } catch (_: Throwable) {
            return false
        }
        if (isDisabled) {
            return false
        }
        val liveSessionUuid = try {
            liveInstance?.currentSession?.sessionUUID
        } catch (_: Throwable) {
            return false
        }
        val sessionStarted = coreSessionStartGeneration.get() != snapshot.coreSessionStartGeneration
        if (sessionStarted && (snapshot.sessionUuid == null || snapshot.sessionUuid != liveSessionUuid)) {
            if (snapshot.sessionUuid != null) {
                return false
            }
            val preservedScreenViewId = try {
                liveInstance?.Internal()?.appStateManager?.getCurrentScreenViewId()
            } catch (_: Throwable) {
                return false
            }
            if (snapshot.value == null || preservedScreenViewId != snapshot.value) {
                return false
            }
        } else if (liveSessionUuid != null && snapshot.sessionUuid != null && liveSessionUuid != snapshot.sessionUuid) {
            return false
        }
        return true
    }

    private fun filterAttributes(
        attributes: Map<String, String>,
        kitConfiguration: KitConfiguration?,
    ): MutableMap<String, String> {
        val userAttributes = mutableMapOf<String, String>()
        val extractedPrivacy = extractPrivacyAttributesFromStrings(attributes)
        val explicitSandbox = extractSandboxValue(attributes)
        for ((key, value) in attributes) {
            if (isReservedAttributeKey(key)) {
                continue
            }
            val hashKey = KitUtils.hashForFiltering(key)
            if (kitConfiguration?.mUserAttributeFilters?.get(hashKey, true) != false) {
                userAttributes[key] = value
            }
        }
        if (explicitSandbox != null) {
            userAttributes[ROKT_ATTRIBUTE_SANDBOX_MODE] = explicitSandbox
        }
        userAttributes.putAll(extractedPrivacy)
        return userAttributes
    }

    override fun onSessionStart(): List<ReportingMessage> {
        coreSessionStartGeneration.incrementAndGet()
        return emptyList()
    }

    override fun onSessionEnd(): List<ReportingMessage> {
        coreSessionEndGeneration.incrementAndGet()
        return emptyList()
    }

    override fun events(identifier: String): Flow<RoktEvent> = Rokt.events(identifier)

    override fun registerPaymentExtension(paymentExtension: PaymentExtension): Boolean {
        val stripeKey = configuration?.settings?.get(STRIPE_PUBLISHABLE_KEY)
        val paymentConfig = if (stripeKey.isNullOrEmpty()) {
            emptyMap()
        } else {
            mapOf(STRIPE_KEY_ALIAS to stripeKey)
        }
        return Rokt.registerPaymentExtension(paymentExtension, paymentConfig)
    }

    override fun selectShoppableAds(
        viewName: String,
        attributes: Map<String, String>,
        filterUser: FilteredMParticleUser?,
        roktConfig: RoktConfig?,
    ) {
        val finalAttributes = prepareFinalAttributesForEvent(filterUser, attributes, EVENT_NAME_SELECT_SHOPPABLE_ADS)

        Rokt.selectShoppableAds(
            identifier = viewName,
            attributes = finalAttributes,
            config = roktConfig,
            eventCollector = null,
        )
    }

    // mParticle passes a wrapper only to kits already running, so a wrapper set before this kit
    // started is read from the mParticle instance here.
    private fun applyWrapperSetBeforeKitStarted() {
        MParticle.getInstance()?.wrapperSdkVersion
            ?.takeIf { it.sdk != WrapperSdk.WrapperNone }
            ?.let { setWrapperSdkVersion(it) }
    }

    override fun setWrapperSdkVersion(wrapperSdkVersion: WrapperSdkVersion) {
        val sdkFrameworkType = when (wrapperSdkVersion.sdk) {
            WrapperSdk.WrapperFlutter -> Flutter
            WrapperSdk.WrapperSdkReactNative -> ReactNative
            WrapperSdk.WrapperSdkCordova -> Cordova
            WrapperSdk.WrapperMaui -> Maui
            else -> Android
        }
        val wrapperVersion = if (sdkFrameworkType == Android) "" else wrapperSdkVersion.version.orEmpty()
        Rokt.setFrameworkType(sdkFrameworkType, wrapperVersion)
    }

    override fun purchaseFinalized(identifier: String, catalogItemId: String, success: Boolean) {
        Rokt.purchaseFinalized(identifier, catalogItemId, success)
    }

    override fun close() {
        Rokt.close()
    }

    override fun clearSession() {
        bumpRoktSessionGeneration()
        Rokt.clearSession()
    }

    /**
     * Set the session to use for the next execute call.
     *
     * Non-empty [RoktSession.sessionId] and [RoktSession.sessionToken] values seed session
     * continuity through [Rokt.setSession]. Blank values are ignored.
     */
    override fun setSession(session: RoktSession) {
        val sessionId = session.sessionId.trim()
        val sessionToken = session.sessionToken.trim()
        if (sessionId.isEmpty() || sessionToken.isEmpty()) {
            return
        }
        bumpRoktSessionGeneration()
        Rokt.setSession(
            NativeRoktSession(
                sessionId = sessionId,
                sessionToken = sessionToken,
                expiresAt = session.expiresAt,
            ),
        )
    }

    /**
     * Get the current session (id + token) for WebView / non-native handoff.
     */
    override fun getSession(): RoktSession? {
        val session = Rokt.getSession() ?: return null
        return RoktSession(
            sessionId = session.sessionId,
            sessionToken = session.sessionToken,
            expiresAt = session.expiresAt,
        )
    }

    /**
     * Set the session id to use for the next execute call.
     * This is useful for cases where you have a session id from a non-native integration,
     * e.g. WebView, and you want the session to be consistent across integrations.
     *
     * Prefer [setSession] so the session token is also applied for offers and events.
     *
     * @param sessionId The session id to be set. Must be a non-empty string.
     */
    @Deprecated("Use setSession to set session id and session token.")
    override fun setSessionId(sessionId: String) {
        if (sessionId.isNotEmpty()) {
            bumpRoktSessionGeneration()
        }
        Rokt.setSessionId(sessionId)
    }

    /**
     * Get the session id to use within a non-native integration e.g. WebView.
     *
     * Prefer [getSession] to also read the session token.
     *
     * @return The session id or null if no session is present.
     */
    @Deprecated("Use getSession to read session id and session token.")
    override fun getSessionId(): String? = Rokt.getSessionId()

    override fun enrichAttributes(attributes: MutableMap<String, String>, user: FilteredMParticleUser?) {
        val finalAttributes = prepareFinalAttributes(user, attributes)
        deferredAttributes?.complete(finalAttributes)
    }

    suspend fun prepareComposableAttributes(attributes: Map<String, String>, onResult: (Map<String, String>) -> Unit) {
        val requestDeferred = CompletableDeferred<Map<String, String>>()
        RoktKitRequestHelper.prepareAttributesAsync(
            kitIntegration = this,
            roktListener = this,
            attributes = attributes,
            onEnriched = { enrichedAttributes, filterUser ->
                val finalAttributes = prepareFinalAttributes(filterUser, enrichedAttributes)
                requestDeferred.complete(finalAttributes)
            },
        )
        CoroutineScope(Dispatchers.Default).launch {
            val resultAttributes = requestDeferred.await()
            onResult(resultAttributes)
        }
    }

    private fun addIdentityAttributes(
        attributes: MutableMap<String, String>?,
        filterUser: FilteredMParticleUser?,
    ): MutableMap<String, String> {
        val identityAttributes = mutableMapOf<String, String>()
        if (filterUser != null) {
            val hashedEmailIdentity = RoktKitRequestHelper.parseIdentityType(hashedEmailUserIdentityType)
            for ((identityNumberKey, identityValue) in filterUser.userIdentities) {
                if (identityNumberKey == hashedEmailIdentity) {
                    identityAttributes["emailsha256"] = identityValue
                } else {
                    getStringForIdentity(identityNumberKey)?.let { identityAttributes[it] = identityValue }
                }
            }
        }
        if (attributes != null) {
            // Caller values are fresher than the user's identities while a background identify is in flight.
            for (key in listOf(MParticle.IdentityType.Email.name.lowercase(), "emailsha256")) {
                if (attributes.any { it.key.equals(key, ignoreCase = true) && it.value.isNotEmpty() }) {
                    identityAttributes.remove(key)
                }
            }
            attributes.putAll(identityAttributes)
            return attributes
        } else {
            return identityAttributes
        }
    }

    private fun verifyHashedEmail(attributes: MutableMap<String, String>?) {
        if (attributes == null) return

        val emailKey = MParticle.IdentityType.Email.name.lowercase()
        val emailShaKey = "emailsha256"

        val emailShaValue = attributes.entries.find { it.key.equals(emailShaKey, ignoreCase = true) }?.value

        when {
            !emailShaValue.isNullOrEmpty() -> {
                // If emailsha256 is already present, remove entries with email
                val iterator = attributes.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.key.equals(emailKey, ignoreCase = true)) {
                        iterator.remove()
                    }
                }
            }
        }
    }

    /**
     * Logs the placement event with no custom attributes. Core forwards this event to every
     * other kit and uploads it, while the prepared attributes hold the user's identities,
     * the Rokt-filtered profile and the caller's placement attributes, which only Rokt may
     * receive. Copying them onto the event would skip each receiving kit's identity and
     * user-attribute filters. This matches the iOS kit.
     */
    private fun logRoktEvent(eventName: String) {
        val event = MPEvent.Builder(eventName, MParticle.EventType.Other)
            .build()
        // Kit-internal telemetry (forwarding a Rokt engagement as an mParticle event) — not a
        // partner LOG_EVENT call, so suppress the usage diagnostic.
        MParticle.withoutRoktApiUsage {
            MParticle.getInstance()?.logEvent(event)
        }
    }

    internal fun resolveScreenViewId(): String? = try {
        MParticle.getInstance()
            ?.Internal()
            ?.appStateManager
            ?.getOrCreateScreenViewIdForPlacement()
    } catch (_: Throwable) {
        null
    }

    internal fun resolveWrapperRouteScreenViewId(routeKey: String?, fallbackScreenViewId: String? = null): String? {
        if (routeKey.isNullOrBlank()) {
            return fallbackScreenViewId
        }
        val internal = try {
            MParticle.getInstance()?.Internal()
        } catch (_: Throwable) {
            return fallbackScreenViewId
        } ?: return fallbackScreenViewId
        val resolution = try {
            internal.resolveWrapperRouteScreenViewIdResult(routeKey)
        } catch (_: Throwable) {
            return fallbackScreenViewId
        } ?: return fallbackScreenViewId
        return when (resolution.status) {
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.RESOLVED ->
                resolution.screenViewId?.takeIf { it.isNotBlank() }
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.OPTED_OUT,
            -> null
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED ->
                fallbackScreenViewId
            else -> fallbackScreenViewId
        }
    }

    private fun getStringForIdentity(identityType: IdentityType): String? = when (identityType) {
        IdentityType.Other -> "other"
        IdentityType.CustomerId -> "customerid"
        IdentityType.Facebook -> "facebook"
        IdentityType.Twitter -> "twitter"
        IdentityType.Google -> "google"
        IdentityType.Microsoft -> "microsoft"
        IdentityType.Yahoo -> "yahoo"
        IdentityType.Email -> "email"
        IdentityType.Alias -> "alias"
        IdentityType.FacebookCustomAudienceId -> "facebookcustomaudienceid"
        IdentityType.Other2 -> "other2"
        IdentityType.Other3 -> "other3"
        IdentityType.Other4 -> "other4"
        IdentityType.Other5 -> "other5"
        IdentityType.Other6 -> "other6"
        IdentityType.Other7 -> "other7"
        IdentityType.Other8 -> "other8"
        IdentityType.Other9 -> "other9"
        IdentityType.Other10 -> "other10"
        IdentityType.MobileNumber -> "mobile_number"
        IdentityType.PhoneNumber2 -> "phone_number_2"
        IdentityType.PhoneNumber3 -> "phone_number_3"
        else -> null
    }

    companion object {
        @Volatile
        var instance: RoktKit? = null
            private set

        fun register(kit: RoktKit) {
            instance = kit
        }

        internal fun unregister(kit: RoktKit) {
            if (instance === kit) {
                instance = null
            }
        }

        private val roktSessionGeneration = AtomicLong(0L)
        private val coreSessionStartGeneration = AtomicLong(0L)
        private val coreSessionEndGeneration = AtomicLong(0L)
        private val capturedScreenViewIdStack = ThreadLocal<ArrayDeque<ScreenViewIdSnapshot>>()

        internal fun currentRoktSessionGeneration(): Long = roktSessionGeneration.get()

        internal fun bumpRoktSessionGeneration(): Long = roktSessionGeneration.incrementAndGet()

        internal fun currentCoreSessionStartGeneration(): Long = coreSessionStartGeneration.get()

        internal fun currentCoreSessionEndGeneration(): Long = coreSessionEndGeneration.get()

        internal fun <T> withCapturedScreenViewId(snapshot: ScreenViewIdSnapshot?, block: () -> T): T {
            if (snapshot == null) {
                return block()
            }
            val stack = capturedScreenViewIdStack.get() ?: ArrayDeque<ScreenViewIdSnapshot>().also {
                capturedScreenViewIdStack.set(it)
            }
            stack.addLast(snapshot)
            return try {
                block()
            } finally {
                stack.removeLastOrNull()
                if (stack.isEmpty()) {
                    capturedScreenViewIdStack.remove()
                }
            }
        }

        internal fun currentCapturedScreenViewId(): ScreenViewIdSnapshot? =
            capturedScreenViewIdStack.get()?.lastOrNull()

        internal fun isAttributeAllowed(key: String, kitConfiguration: KitConfiguration?): Boolean {
            val filters = kitConfiguration?.mUserAttributeFilters ?: return true
            return filters.get(KitUtils.hashForFiltering(key), true)
        }

        const val NAME = "Rokt"
        const val ROKT_ACCOUNT_ID = "accountId"
        const val HASHED_EMAIL_USER_IDENTITY_TYPE = "hashedEmailUserIdentityType"
        private const val CONSENT_MAPPING_SDK = "consentMappingSDK"
        const val STRIPE_PUBLISHABLE_KEY = "stripePublishableKey"
        const val STRIPE_KEY_ALIAS = "stripeKey"
        const val MPID = "mpid"
        const val SCREEN_VIEW_ID = "screen_view_id"
        const val EVENT_NAME_SELECT_PLACEMENTS = "selectPlacements"
        const val EVENT_NAME_SELECT_SHOPPABLE_ADS = "selectShoppableAds"
        const val NO_ROKT_ACCOUNT_ID = "No Rokt account ID provided, can't initialize kit."
        const val NO_APP_VERSION_FOUND = "No App version found, can't initialize kit."
    }
}

fun PackageManager.getPackageInfoForApp(packageName: String, flags: Int = 0): PackageInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageInfo(packageName, flags)
    }
