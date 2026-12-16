package com.mparticle.kits

import android.app.Application
import android.app.Application.ActivityLifecycleCallbacks
import android.content.Context
import android.content.Intent
import android.os.Handler
import com.braze.Braze
import com.braze.BrazeActivityLifecycleCallbackListener
import com.braze.BrazeUser
import com.braze.configuration.BrazeConfig
import com.braze.enums.BrazeSdkMetadata
import com.braze.enums.Gender
import com.braze.enums.Month
import com.braze.enums.NotificationSubscriptionType
import com.braze.enums.SdkFlavor
import com.braze.events.IValueCallback
import com.braze.models.outgoing.BrazeProperties
import com.braze.models.recommended.ecommerce.CartUpdatedAction
import com.braze.models.recommended.ecommerce.CartUpdatedEvent
import com.braze.models.recommended.ecommerce.CheckoutStartedEvent
import com.braze.models.recommended.ecommerce.EcommerceProduct
import com.braze.models.recommended.ecommerce.OrderPlacedEvent
import com.braze.models.recommended.ecommerce.ProductViewedEvent
import com.braze.push.BrazeFirebaseMessagingService
import com.braze.push.BrazeNotificationUtils.isBrazePushMessage
import com.google.firebase.messaging.RemoteMessage
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticle.UserAttributes
import com.mparticle.commerce.CommerceEvent
import com.mparticle.commerce.Impression
import com.mparticle.commerce.Product
import com.mparticle.commerce.Promotion
import com.mparticle.consent.ConsentState
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.Logger
import com.mparticle.kits.CommerceEventUtils.OnAttributeExtracted
import com.mparticle.kits.KitIntegration.ModifyIdentityListener
import com.mparticle.kits.KitIntegration.CommerceListener
import com.mparticle.kits.KitIntegration.EventListener
import com.mparticle.kits.KitIntegration.IdentityListener
import com.mparticle.kits.KitIntegration.LogoutListener
import com.mparticle.kits.KitIntegration.PushListener
import com.mparticle.kits.KitIntegration.UserAttributeListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.util.Calendar
import java.util.EnumSet
import java.util.LinkedList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.HashMap

/**
 * mParticle client-side Braze integration
 */
open class BrazeKit :
    KitIntegration(),
    ModifyIdentityListener,
    LogoutListener,
    CommerceListener,
    KitIntegration.EventListener,
    PushListener,
    IdentityListener,
    KitIntegration.UserAttributeListener {
    var enableTypeDetection = false
    var bundleCommerceEvents = false
    var useEcommerceRecommendedEvents = false
    var isMpidIdentityType = false
    var identityType: IdentityType? = null
    var subscriptionGroupIds: MutableMap<String, String>? = mutableMapOf()
    private val dataFlushHandler = Handler()
    private var dataFlushRunnable: Runnable? = null
    private var forwardScreenViews = false
    private lateinit var updatedInstanceId: String
    private val pendingUpdatesLock = Any()
    private val pendingConsentByUser: ConcurrentHashMap<String, ConcurrentHashMap<String, PendingConsentUpdate>> =
        ConcurrentHashMap()
    private val pendingUserAttributesByUser: ConcurrentHashMap<String, PendingUserAttributes> = ConcurrentHashMap()

    private data class PendingConsentUpdate(
        val value: Boolean,
        val deviceScoped: Boolean,
        val clearedRemovedPurposes: Set<String> = emptySet(),
    )

    private data class PendingUserAttributes(
        val scalarAttributes: Map<String, String>,
        val listAttributes: Map<String, List<String>>,
    )

    override fun getName() = NAME

    public override fun onKitCreate(
        settings: Map<String, String?>,
        context: Context,
    ): List<ReportingMessage>? {
        val key = settings[APPBOY_KEY]
        require(!KitUtils.isEmpty(key)) { "Braze key is empty." }

        // try to get endpoint from the host setting
        val authority = settings[HOST]
        if (!KitUtils.isEmpty(authority)) {
            setAuthority(authority)
        }
        val enableDetectionType = settings[ENABLE_TYPE_DETECTION]
        if (!KitUtils.isEmpty(enableDetectionType)) {
            try {
                enableTypeDetection = enableDetectionType.toBoolean()
            } catch (e: Exception) {
                Logger.warning("Braze, unable to parse \"enableDetectionType\"")
            }
        }
        val bundleCommerce = settings[BUNDLE_COMMERCE_EVENTS]
        if (!KitUtils.isEmpty(bundleCommerce)) {
            try {
                bundleCommerceEvents = bundleCommerce.toBoolean()
            } catch (e: Exception) {
                bundleCommerceEvents = false
            }
        }
        val useEcommerceRecommended = settings[USE_ECOMMERCE_RECOMMENDED_EVENTS]
        if (!KitUtils.isEmpty(useEcommerceRecommended)) {
            try {
                useEcommerceRecommendedEvents = useEcommerceRecommended.toBoolean()
            } catch (e: Exception) {
                useEcommerceRecommendedEvents = false
            }
        }
        forwardScreenViews = settings[FORWARD_SCREEN_VIEWS].toBoolean()
        subscriptionGroupIds =
            settings[SUBSCRIPTION_GROUP_MAPPING]
                ?.let {
                    getSubscriptionGroupIds(it)
                }
        if (key != null) {
            val config =
                BrazeConfig
                    .Builder()
                    .setApiKey(key)
                    .setSdkFlavor(SdkFlavor.MPARTICLE)
                    .setSdkMetadata(EnumSet.of(BrazeSdkMetadata.MPARTICLE))
                    .build()
            Braze.configure(context, config)
        }
        dataFlushRunnable =
            Runnable {
                if (kitManager.isBackgrounded) {
                    Braze.getInstance(getContext()).requestImmediateDataFlush()
                }
            }
        queueDataFlush()
        if (setDefaultBrazeLifecycleCallbackListener) {
            (context.applicationContext as Application).registerActivityLifecycleCallbacks(
                BrazeActivityLifecycleCallbackListener() as ActivityLifecycleCallbacks,
            )
        }
        setIdentityType(settings)

        val user = currentUser
        if (user != null) {
            updateUser(user)
        }
        return null
    }

    fun setIdentityType(settings: Map<String, String?>) {
        val userIdentificationType = settings[USER_IDENTIFICATION_TYPE]
        if (!KitUtils.isEmpty(userIdentificationType)) {
            if (userIdentificationType == "MPID") {
                isMpidIdentityType = true
            } else {
                identityType = userIdentificationType?.let { IdentityType.valueOf(it) }
            }
        }
    }

    override fun setOptOut(optedOut: Boolean): List<ReportingMessage> = emptyList()

    override fun leaveBreadcrumb(breadcrumb: String): List<ReportingMessage> = emptyList()

    override fun logError(
        message: String,
        errorAttributes: Map<String, String>,
    ): List<ReportingMessage> = emptyList()

    override fun logException(
        exception: Exception,
        exceptionAttributes: Map<String, String>,
        message: String,
    ): List<ReportingMessage> = emptyList()

    override fun logEvent(event: MPEvent): List<ReportingMessage> {
        val newAttributes: MutableMap<String, Any?> = HashMap()
        if (event.customAttributes == null) {
            Braze.getInstance(context).logCustomEvent(event.eventName)
        } else {
            val properties = BrazeProperties()
            val brazePropertiesSetter = BrazePropertiesSetter(properties, enableTypeDetection)
            event.customAttributeStrings?.let { it ->
                for ((key, value) in it) {
                    newAttributes[key] = brazePropertiesSetter.parseValue(key, value)
                }
            }
            Braze.getInstance(context).logCustomEvent(event.eventName, properties)
            Braze
                .getInstance(context)
                .getCurrentUser(
                    object : IValueCallback<BrazeUser> {
                        override fun onSuccess(value: BrazeUser) {
                            val userAttributeSetter = UserAttributeSetter(value, enableTypeDetection)
                            event.customAttributeStrings?.let { it ->
                                for ((key, attributeValue) in it) {
                                    val hashedKey =
                                        KitUtils.hashForFiltering(event.eventType.value.toString() + event.eventName + key)

                                    configuration.eventAttributesAddToUser?.get(hashedKey)?.let {
                                        value.addToCustomAttributeArray(it, attributeValue)
                                    }
                                    configuration.eventAttributesRemoveFromUser?.get(hashedKey)?.let {
                                        value.removeFromCustomAttributeArray(it, attributeValue)
                                    }
                                    configuration.eventAttributesSingleItemUser?.get(hashedKey)?.let {
                                        userAttributeSetter.parseValue(it, attributeValue)
                                    }
                                }
                            }
                        }

                        override fun onError() {
                            Logger.warning("unable to acquire user to add or remove custom user attributes from events")
                        }
                    },
                )
        }
        queueDataFlush()
        return listOf(ReportingMessage.fromEvent(this, event).setAttributes(newAttributes))
    }

    override fun logScreen(
        screenName: String,
        screenAttributes: Map<String, String>?,
    ): List<ReportingMessage> =
        if (forwardScreenViews) {
            if (screenAttributes == null) {
                Braze.getInstance(context).logCustomEvent(screenName)
            } else {
                val properties = BrazeProperties()
                val propertyParser = BrazePropertiesSetter(properties, enableTypeDetection)
                for ((key, value) in screenAttributes) {
                    propertyParser.parseValue(key, value)
                }
                Braze.getInstance(context).logCustomEvent(screenName, properties)
            }
            queueDataFlush()
            val messages: MutableList<ReportingMessage> = LinkedList()
            messages.add(
                ReportingMessage(
                    this,
                    ReportingMessage.MessageType.SCREEN_VIEW,
                    System.currentTimeMillis(),
                    screenAttributes,
                ),
            )
            messages
        } else {
            emptyList()
        }

    override fun logLtvIncrease(
        valueIncreased: BigDecimal,
        valueTotal: BigDecimal,
        eventName: String,
        contextInfo: Map<String, String>,
    ): List<ReportingMessage> = emptyList()

    override fun logEvent(event: CommerceEvent): List<ReportingMessage> {
        if (useEcommerceRecommendedEvents) {
            val recommendedMessages = routeRecommendedCommerceEvent(event)
            if (recommendedMessages != null) {
                queueDataFlush()
                return recommendedMessages
            }
        }
        val messages: MutableList<ReportingMessage> = LinkedList()
        if (!KitUtils.isEmpty(event.productAction) &&
            event.productAction.equals(
                Product.PURCHASE,
                true,
            ) &&
            !event.products.isNullOrEmpty()
        ) {
            if (bundleCommerceEvents) {
                logOrderLevelTransaction(event)
            } else {
                val productList = event.products.orEmpty().filter { purchaseIdentifier(it) != null }
                if (productList.isEmpty()) {
                    return messages
                }
                for (product in productList) {
                    logTransaction(event, product)
                }
            }
            messages.add(ReportingMessage.fromEvent(this, event))
        } else {
            if (bundleCommerceEvents) {
                logOrderLevelTransaction(event)
                messages.add(ReportingMessage.fromEvent(this, event))
            } else {
                val eventList = CommerceEventUtils.expand(event)
                if (eventList != null) {
                    for (i in eventList.indices) {
                        try {
                            val e = eventList[i]
                            removeFilteredProductFields(e)
                            val map = mutableMapOf<String, String>()
                            event.customAttributeStrings?.let { map.putAll(it) }
                            for (pair in map) {
                                e.customAttributes?.put(pair.key, pair.value)
                            }
                            logEvent(e)
                            messages.add(ReportingMessage.fromEvent(this, event))
                        } catch (e: Exception) {
                            Logger.warning("Failed to call logCustomEvent to Braze kit: $e")
                        }
                    }
                }
            }
        }
        queueDataFlush()
        return messages
    }

    private fun applyScalarUserAttribute(
        keyIn: String,
        attributeValue: String,
    ) {
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(value: BrazeUser) {
                        val userAttributeSetter = UserAttributeSetter(value, enableTypeDetection)
                        applyScalarUserAttributeOnUser(value, keyIn, attributeValue, userAttributeSetter)
                        queueDataFlush()
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to set a user attribute (no current user)")
                    }
                },
            )
    }

    private fun applyScalarUserAttributeOnUser(
        user: BrazeUser,
        key: String,
        attributeValue: String,
        userAttributeSetter: UserAttributeSetter,
    ) {
        when (key) {
            UserAttributes.CITY -> user.setHomeCity(attributeValue)
            UserAttributes.COUNTRY -> user.setCountry(attributeValue)
            UserAttributes.FIRSTNAME -> user.setFirstName(attributeValue)
            UserAttributes.LASTNAME -> user.setLastName(attributeValue)
            UserAttributes.MOBILE_NUMBER -> user.setPhoneNumber(attributeValue)
            UserAttributes.ZIPCODE -> user.setCustomUserAttribute("Zip", attributeValue)
            UserAttributes.AGE -> setAgeAsDateOfBirthFromUserAttribute(user, attributeValue)
            EMAIL_SUBSCRIBE -> setEmailSubscriptionFromUserAttribute(user, attributeValue)
            PUSH_SUBSCRIBE -> setPushSubscriptionFromUserAttribute(user, attributeValue)
            DOB -> useDobString(attributeValue, user)
            UserAttributes.GENDER -> setGenderFromUserAttribute(user, attributeValue)
            else -> applyUnmappedScalarUserAttribute(user, key, attributeValue, userAttributeSetter)
        }
    }

    private fun setAgeAsDateOfBirthFromUserAttribute(
        user: BrazeUser,
        attributeValue: String,
    ) {
        val calendar = getCalendarMinusYears(attributeValue)
        if (calendar != null) {
            user.setDateOfBirth(calendar[Calendar.YEAR], Month.JANUARY, 1)
        } else {
            Logger.warning("Braze: unable to set date of birth from age (invalid value)")
        }
    }

    private fun setEmailSubscriptionFromUserAttribute(
        user: BrazeUser,
        attributeValue: String,
    ) {
        when (attributeValue) {
            OPTED_IN -> user.setEmailNotificationSubscriptionType(NotificationSubscriptionType.OPTED_IN)
            UNSUBSCRIBED -> user.setEmailNotificationSubscriptionType(NotificationSubscriptionType.UNSUBSCRIBED)
            SUBSCRIBED -> user.setEmailNotificationSubscriptionType(NotificationSubscriptionType.SUBSCRIBED)
            else -> Logger.warning("Braze: unable to set email_subscribe (invalid value)")
        }
    }

    private fun setPushSubscriptionFromUserAttribute(
        user: BrazeUser,
        attributeValue: String,
    ) {
        when (attributeValue) {
            OPTED_IN -> user.setPushNotificationSubscriptionType(NotificationSubscriptionType.OPTED_IN)
            UNSUBSCRIBED -> user.setPushNotificationSubscriptionType(NotificationSubscriptionType.UNSUBSCRIBED)
            SUBSCRIBED -> user.setPushNotificationSubscriptionType(NotificationSubscriptionType.SUBSCRIBED)
            else -> Logger.warning("Braze: unable to set push_subscribe (invalid value)")
        }
    }

    private fun setGenderFromUserAttribute(
        user: BrazeUser,
        attributeValue: String,
    ) {
        if (attributeValue.contains("fe")) {
            user.setGender(Gender.FEMALE)
        } else {
            user.setGender(Gender.MALE)
        }
    }

    private fun applySubscriptionGroupAttribute(
        user: BrazeUser,
        key: String,
        attributeValue: String,
    ) {
        val groupId = subscriptionGroupIds?.get(key)
        when (attributeValue.lowercase()) {
            "true" -> groupId?.let { user.addToSubscriptionGroup(it) }
            "false" -> groupId?.let { user.removeFromSubscriptionGroup(it) }
            else ->
                Logger.warning("Braze: unable to set subscription group (expected a boolean)")
        }
    }

    private fun applyUnmappedScalarUserAttribute(
        user: BrazeUser,
        key: String,
        attributeValue: String,
        userAttributeSetter: UserAttributeSetter,
    ) {
        if (subscriptionGroupIds?.containsKey(key) == true) {
            applySubscriptionGroupAttribute(user, key, attributeValue)
        } else {
            val customKey = if (key.startsWith("$")) key.substring(1) else key
            userAttributeSetter.parseValue(customKey, attributeValue)
        }
    }

    // Expected Date Format @"yyyy'-'MM'-'dd"
    private fun useDobString(
        value: String,
        user: BrazeUser,
    ) {
        val match = ISO_LOCAL_DATE_REGEX.matchEntire(value)
        if (match == null) {
            Logger.warning("Braze: unable to set date of birth from dob")
            return
        }
        val year = match.groupValues[1].toIntOrNull()
        val monthNumber = match.groupValues[2].toIntOrNull()
        val day = match.groupValues[3].toIntOrNull()
        if (year == null || monthNumber == null || day == null || monthNumber !in 1..12) {
            Logger.warning("Braze: unable to set date of birth from dob")
            return
        }
        val calendar =
            Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(year, monthNumber - 1, day)
            }
        try {
            calendar.timeInMillis
        } catch (_: IllegalArgumentException) {
            Logger.warning("Braze: unable to set date of birth from dob")
            return
        }

        user.setDateOfBirth(
            year,
            Month.values()[monthNumber - 1],
            day,
        )
    }

    override fun onIncrementUserAttribute(
        key: String?,
        incrementedBy: Number?,
        value: String?,
    ) {
    }

    override fun onRemoveUserAttribute(
        key: String?,
    ) {
        if (key == null) {
            return
        }
        var keyMut = key
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(value: BrazeUser) {
                        when (keyMut) {
                            UserAttributes.CITY -> value.setHomeCity(null)
                            UserAttributes.COUNTRY -> value.setCountry(null)
                            UserAttributes.FIRSTNAME -> value.setFirstName(null)
                            UserAttributes.LASTNAME -> value.setLastName(null)
                            UserAttributes.MOBILE_NUMBER -> value.setPhoneNumber(null)
                            else -> {
                                var customKey = keyMut
                                if (customKey.startsWith("$")) {
                                    customKey = customKey.substring(1)
                                }
                                value.unsetCustomUserAttribute(customKey)
                            }
                        }
                        queueDataFlush()
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to remove a user attribute (no current user)")
                    }
                },
            )
    }

    override fun onSetUserAttribute(
        key: String?,
        value: Any?,
    ) {
        if (key == null || value == null || value !is String) {
            return
        }
        applyScalarUserAttribute(key, value)
    }

    override fun onSetUserTag(
        key: String?,
    ) {
        // No-op: this kit does not implement this feature.
    }

    override fun onSetUserAttributeList(
        attributeKey: String?,
        attributeValueList: List<String>?,
    ) {
        if (attributeKey == null || attributeValueList == null) {
            return
        }
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(value: BrazeUser) {
                        val array = attributeValueList.toTypedArray<String?>()
                        value.setCustomAttributeArray(attributeKey, array)
                        queueDataFlush()
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to set a user attribute list (no current user)")
                    }
                },
            )
    }

    private fun userKey(mParticleUser: MParticleUser? = currentUser): String =
        mParticleUser?.id?.toString() ?: DEFAULT_USER_KEY

    private fun syncedUserScope(
        userKey: String,
        targetUser: MParticleUser? = null,
    ): String {
        val configuredIdentity =
            if (isMpidIdentityType || identityType != null) {
                getIdentity(isMpidIdentityType, identityType, targetUser)
            } else {
                null
            }
        return if (configuredIdentity != null && configuredIdentity != userKey) {
            "$userKey::$configuredIdentity"
        } else {
            userKey
        }
    }

    private fun syncedAttributesPrefKey(
        userKey: String,
        targetUser: MParticleUser? = null,
    ): String = "$PREF_KEY_HAS_SYNCED_ATTRIBUTES::${syncedUserScope(userKey, targetUser)}"

    private fun syncedConsentPrefKey(
        userKey: String,
        targetUser: MParticleUser?,
        consentKey: String,
    ): String = "$PREF_KEY_HAS_SYNCED_CONSENT::${syncedUserScope(userKey, targetUser)}::$consentKey"

    private fun recordSyncedConsentState(
        userKey: String,
        targetUser: MParticleUser?,
        consentKey: String,
        value: Boolean,
    ) {
        val prefs = kitPreferences ?: return
        val editor = prefs.edit() ?: return
        val prefKey = syncedConsentPrefKey(userKey, targetUser, consentKey)
        if (value) {
            editor.putBoolean(prefKey, true)
        } else {
            editor.remove(prefKey)
        }
        editor.apply()
    }

    private fun resolveTargetUser(
        sourceMpid: Long?,
        activeUser: MParticleUser?,
    ): MParticleUser? {
        if (sourceMpid == null) {
            return activeUser
        }
        if (activeUser != null && activeUser.id == sourceMpid) {
            return activeUser
        }
        return MParticle.getInstance()?.Identity()?.getUser(sourceMpid)
    }

    private enum class BrazeUserMatch {
        MATCH,
        PENDING_IDENTITY_CHANGE,
        NO_EXPECTED_IDENTITY,
    }

    private fun brazeUserMatchState(
        brazeUser: BrazeUser,
        targetUser: MParticleUser?,
    ): BrazeUserMatch {
        if (!isMpidIdentityType && identityType == null) {
            return BrazeUserMatch.MATCH
        }
        val expectedIdentity = getIdentity(isMpidIdentityType, identityType, targetUser)
        val currentBrazeUserId = brazeUser.userId
        return when {
            expectedIdentity != null ->
                if (currentBrazeUserId == expectedIdentity) {
                    BrazeUserMatch.MATCH
                } else {
                    BrazeUserMatch.PENDING_IDENTITY_CHANGE
                }
            currentBrazeUserId.isNullOrEmpty() -> BrazeUserMatch.MATCH
            else -> BrazeUserMatch.NO_EXPECTED_IDENTITY
        }
    }

    private fun retainPendingConsent(
        userKey: String,
        key: String,
        value: Boolean,
        deviceScoped: Boolean = false,
        clearedRemovedPurposes: Set<String> = emptySet(),
    ) {
        synchronized(pendingUpdatesLock) {
            var map = pendingConsentByUser[userKey]
            if (map == null) {
                val created = ConcurrentHashMap<String, PendingConsentUpdate>()
                map = pendingConsentByUser.putIfAbsent(userKey, created) ?: created
            }
            val existing = map[key]
            val mergedPurposes =
                if (existing == null || existing.clearedRemovedPurposes.isEmpty()) {
                    clearedRemovedPurposes
                } else if (clearedRemovedPurposes.isEmpty()) {
                    existing.clearedRemovedPurposes
                } else {
                    existing.clearedRemovedPurposes + clearedRemovedPurposes
                }
            map[key] = PendingConsentUpdate(value, deviceScoped, mergedPurposes)
        }
    }

    private fun removePendingConsentKey(
        userKey: String,
        key: String,
    ) {
        synchronized(pendingUpdatesLock) {
            val map = pendingConsentByUser[userKey] ?: return
            map.remove(key)
            if (map.isEmpty()) {
                pendingConsentByUser.remove(userKey)
            }
        }
    }

    private fun shouldSkipLegacyUpgradeSubscriptionAttribute(
        key: String,
        value: String,
    ): Boolean =
        (key == EMAIL_SUBSCRIBE || key == PUSH_SUBSCRIBE) &&
            (value == OPTED_IN || value == SUBSCRIBED)

    private fun retainPendingUserAttributes(
        userKey: String,
        attributes: Map<String, String>,
        attributeLists: Map<String, List<String>>,
    ) {
        synchronized(pendingUpdatesLock) {
            pendingUserAttributesByUser[userKey] =
                PendingUserAttributes(
                    scalarAttributes = LinkedHashMap(attributes),
                    listAttributes = attributeLists.mapValues { it.value.toList() },
                )
        }
    }

    private fun syncAllUserAttributesForUser(
        targetUser: MParticleUser?,
        userKey: String,
        attributes: Map<String, String>,
        attributeLists: Map<String, List<String>>,
    ) {
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(brazeUser: BrazeUser) {
                        val latestUser = currentUser
                        if (targetUser != null && latestUser != null && latestUser.id != targetUser.id) {
                            Logger.warning(
                                "Braze: active mParticle user changed before attribute sync completed; skipping stale snapshot",
                            )
                            return
                        }
                        when (brazeUserMatchState(brazeUser, targetUser)) {
                            BrazeUserMatch.PENDING_IDENTITY_CHANGE -> {
                                Logger.warning(
                                    "Braze: current Braze user does not match mParticle user; retaining attributes",
                                )
                                retainPendingUserAttributes(userKey, attributes, attributeLists)
                                return
                            }
                            BrazeUserMatch.NO_EXPECTED_IDENTITY -> {
                                Logger.warning(
                                    "Braze: skipping bulk attribute sync without configured identity on identified profile",
                                )
                                synchronized(pendingUpdatesLock) {
                                    pendingUserAttributesByUser.remove(userKey)
                                }
                                return
                            }
                            BrazeUserMatch.MATCH -> Unit
                        }
                        val isLegacyUpgrade =
                            kitPreferences.getBoolean(PREF_KEY_HAS_SYNCED_ATTRIBUTES, false)
                        val userAttributeSetter = UserAttributeSetter(brazeUser, enableTypeDetection)
                        for ((key, value) in attributes) {
                            if (isLegacyUpgrade && shouldSkipLegacyUpgradeSubscriptionAttribute(key, value)) {
                                continue
                            }
                            applyScalarUserAttributeOnUser(brazeUser, key, value, userAttributeSetter)
                        }
                        for ((key, value) in attributeLists) {
                            val array = value.toTypedArray<String?>()
                            brazeUser.setCustomAttributeArray(key, array)
                        }
                        synchronized(pendingUpdatesLock) {
                            pendingUserAttributesByUser.remove(userKey)
                        }
                        kitPreferences
                            .edit()
                            .putBoolean(syncedAttributesPrefKey(userKey, targetUser), true)
                            .apply()
                        queueDataFlush()
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to sync user attributes (no current user); retaining for retry")
                        retainPendingUserAttributes(userKey, attributes, attributeLists)
                    }
                },
            )
    }

    override fun onSetAllUserAttributes(
        userAttributes: MutableMap<String, String>?,
        userAttributeLists: MutableMap<String, MutableList<String>>?,
    ) {
        val sourceMpid = KitManagerImpl.getDispatchingMpid()
        val activeUser = currentUser
        if (sourceMpid != null && activeUser != null && activeUser.id != sourceMpid) {
            Logger.warning("Braze: ignoring user attribute snapshot for non-current user")
            return
        }
        val targetUser = resolveTargetUser(sourceMpid, activeUser)
        val userKey = sourceMpid?.toString() ?: userKey(targetUser)
        val pending = synchronized(pendingUpdatesLock) { pendingUserAttributesByUser[userKey] }
        if (kitPreferences.getBoolean(syncedAttributesPrefKey(userKey, targetUser), false) && pending == null) {
            return
        }
        val attributes = LinkedHashMap<String, String>()
        if (userAttributes != null) {
            for ((key, value) in userAttributes) {
                if (value != null) {
                    attributes[key] = value
                }
            }
        } else {
            pending?.scalarAttributes?.let { attributes.putAll(it) }
        }

        val attributeLists = LinkedHashMap<String, List<String>>()
        if (userAttributeLists != null) {
            for ((key, value) in userAttributeLists) {
                if (value != null) {
                    attributeLists[key] = value.toList()
                }
            }
        } else {
            pending?.listAttributes?.let { attributeLists.putAll(it) }
        }

        syncAllUserAttributesForUser(targetUser, userKey, attributes, attributeLists)
    }

    override fun supportsAttributeLists(): Boolean = true

    override fun onConsentStateUpdated(
        oldState: ConsentState,
        newState: ConsentState,
    ) {
        setConsent(newState, oldState)
    }

    private fun isDeviceWideConsent(): Boolean {
        if (KitManagerImpl.isDispatchingDeviceConsent()) {
            return true
        }
        val instance = MParticle.getInstance() ?: return false
        if (instance.isDeviceBasedConsentEnabled()) {
            return true
        }
        return instance.Internal()?.configManager?.hasDeviceConsentOverride() == true
    }

    private fun brazeConsentKeyFor(mappedValue: String?): String? =
        when (mappedValue) {
            "google_ad_user_data" -> KEY_GOOGLE_AD_USER_DATA
            "google_ad_personalization" -> KEY_GOOGLE_AD_PERSONALIZATION
            else -> null
        }

    private fun setConsent(
        consentState: ConsentState,
        oldState: ConsentState? = null,
        explicitTargetUser: MParticleUser? = null,
    ) {
        val mappings = parseConsentMapping(configuration?.settings?.get(CONSENT_MAPPING_SDK))
        if (mappings.isEmpty()) {
            return
        }
        val clientConsentSettings = parseToNestedMap(consentState.toString())
        val previousConsentSettings = oldState?.let { parseToNestedMap(it.toString()) }
        val targetUser = explicitTargetUser ?: currentUser
        val targetUserKey = userKey(targetUser)
        val pendingRemovedPurposes =
            targetUser?.id?.let { KitManagerImpl.getPendingRemovedConsentPurposes(context, it) } ?: emptySet()
        val pendingDeviceRemovedPurposes = KitManagerImpl.getPendingRemovedDeviceConsentPurposes(context)

        val presentBrazeKeys = HashSet<String>()
        val brazeKeyToRemovedPurposes = HashMap<String, MutableSet<String>>()
        val brazeKeyToDeviceRemovedPurposes = HashMap<String, MutableSet<String>>()
        for (mapping in mappings) {
            val brazeKey = brazeConsentKeyFor(mapping.value) ?: continue
            if (searchKeyInNestedMap(clientConsentSettings, key = mapping.key) != null) {
                presentBrazeKeys.add(brazeKey)
            }
            val normalizedPurpose = mapping.key.lowercase(Locale.US)
            if (normalizedPurpose in pendingRemovedPurposes) {
                brazeKeyToRemovedPurposes.getOrPut(brazeKey) { HashSet() }.add(normalizedPurpose)
            }
            if (normalizedPurpose in pendingDeviceRemovedPurposes) {
                brazeKeyToDeviceRemovedPurposes.getOrPut(brazeKey) { HashSet() }.add(normalizedPurpose)
            }
        }
        val reconciledRemovedBrazeKeys = HashSet<String>()

        mappings.iterator().forEach { currentConsent ->
            val brazeKey = brazeConsentKeyFor(currentConsent.value) ?: return@forEach
            val isConsentAvailable =
                searchKeyInNestedMap(clientConsentSettings, key = currentConsent.key)
            val normalizedPurpose = currentConsent.key.lowercase(Locale.US)
            val hadSyncedGrant =
                kitPreferences?.getBoolean(
                    syncedConsentPrefKey(targetUserKey, targetUser, brazeKey),
                    false,
                ) == true
            val wasRemovedWhileInactive = normalizedPurpose in pendingRemovedPurposes
            val wasRemovedDeviceWide = normalizedPurpose in pendingDeviceRemovedPurposes

            val isSynthesizedRemoval =
                isConsentAvailable == null &&
                    previousConsentSettings == null &&
                    oldState == null &&
                    brazeKey !in presentBrazeKeys &&
                    brazeKey !in reconciledRemovedBrazeKeys &&
                    (hadSyncedGrant || wasRemovedWhileInactive || wasRemovedDeviceWide)

            val isConsentGranted: Boolean? =
                when {
                    isConsentAvailable != null ->
                        JSONObject(isConsentAvailable.toString()).optBoolean("consented", false)
                    previousConsentSettings != null &&
                        searchKeyInNestedMap(previousConsentSettings, key = currentConsent.key) != null ->
                        false
                    isSynthesizedRemoval -> {
                        reconciledRemovedBrazeKeys.add(brazeKey)
                        false
                    }
                    else -> null
                }

            if (isConsentGranted != null) {
                val clearedPurposes =
                    when {
                        isConsentAvailable != null && normalizedPurpose in pendingRemovedPurposes ->
                            setOf(normalizedPurpose)
                        isSynthesizedRemoval ->
                            brazeKeyToRemovedPurposes[brazeKey]?.toSet() ?: emptySet()
                        previousConsentSettings != null && normalizedPurpose in pendingRemovedPurposes ->
                            setOf(normalizedPurpose)
                        else -> emptySet()
                    }
                val clearedDevicePurposes =
                    when {
                        isConsentAvailable != null && normalizedPurpose in pendingDeviceRemovedPurposes ->
                            setOf(normalizedPurpose)
                        isSynthesizedRemoval ->
                            brazeKeyToDeviceRemovedPurposes[brazeKey]?.toSet() ?: emptySet()
                        previousConsentSettings != null && normalizedPurpose in pendingDeviceRemovedPurposes ->
                            setOf(normalizedPurpose)
                        else -> emptySet()
                    }
                val isDeviceScopedSynthesizedRemoval = isSynthesizedRemoval && clearedDevicePurposes.isNotEmpty()
                setConsentValueToBraze(
                    brazeKey,
                    isConsentGranted,
                    explicitTargetUser,
                    clearedPurposes,
                    forceProfileScope = isSynthesizedRemoval && !isDeviceScopedSynthesizedRemoval,
                    forceDeviceScope = isDeviceScopedSynthesizedRemoval,
                    clearedDeviceRemovedPurposes = clearedDevicePurposes,
                )
            }
        }
    }

    private fun setConsentValueToBraze(
        key: String,
        value: Boolean,
        explicitTargetUser: MParticleUser? = null,
        clearedRemovedPurposes: Set<String> = emptySet(),
        forceProfileScope: Boolean = false,
        forceDeviceScope: Boolean = false,
        clearedDeviceRemovedPurposes: Set<String> = emptySet(),
    ) {
        val sourceMpid = if (explicitTargetUser != null) null else KitManagerImpl.getDispatchingMpid()
        val isDeviceConsent = forceDeviceScope || (!forceProfileScope && isDeviceWideConsent())
        val activeUser = currentUser
        if (sourceMpid != null && activeUser != null && activeUser.id != sourceMpid) {
            Logger.warning("Braze: ignoring consent update for non-current user")
            return
        }
        val targetUser = explicitTargetUser ?: resolveTargetUser(sourceMpid, activeUser)
        val userKey = sourceMpid?.toString() ?: userKey(targetUser)
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(brazeUser: BrazeUser) {
                        val matchState = brazeUserMatchState(brazeUser, targetUser)
                        if (isDeviceConsent) {
                            removePendingConsentKey(userKey, key)
                            brazeUser.setCustomUserAttribute(key, value)
                            if (matchState == BrazeUserMatch.MATCH) {
                                val pending =
                                    synchronized(pendingUpdatesLock) {
                                        pendingConsentByUser.remove(userKey)
                                    }
                                pending?.forEach { (pendingKey, pendingUpdate) ->
                                    if (pendingKey != key) {
                                        brazeUser.setCustomUserAttribute(pendingKey, pendingUpdate.value)
                                        recordSyncedConsentState(userKey, targetUser, pendingKey, pendingUpdate.value)
                                        if (pendingUpdate.clearedRemovedPurposes.isNotEmpty() && targetUser != null) {
                                            KitManagerImpl.clearPendingRemovedConsentPurposes(
                                                context,
                                                targetUser.id,
                                                pendingUpdate.clearedRemovedPurposes,
                                            )
                                        }
                                    }
                                }
                                recordSyncedConsentState(userKey, targetUser, key, value)
                                if (clearedRemovedPurposes.isNotEmpty() && targetUser != null) {
                                    KitManagerImpl.clearPendingRemovedConsentPurposes(
                                        context,
                                        targetUser.id,
                                        clearedRemovedPurposes,
                                    )
                                }
                                if (clearedDeviceRemovedPurposes.isNotEmpty()) {
                                    KitManagerImpl.clearPendingRemovedDeviceConsentPurposes(
                                        context,
                                        clearedDeviceRemovedPurposes,
                                    )
                                }
                            } else if (matchState == BrazeUserMatch.PENDING_IDENTITY_CHANGE) {
                                retainPendingConsent(
                                    userKey,
                                    key,
                                    value,
                                    deviceScoped = true,
                                    clearedRemovedPurposes = clearedRemovedPurposes,
                                )
                            } else if (clearedDeviceRemovedPurposes.isNotEmpty()) {
                                KitManagerImpl.clearPendingRemovedDeviceConsentPurposes(
                                    context,
                                    clearedDeviceRemovedPurposes,
                                )
                            }
                            queueDataFlush()
                            return
                        }
                        val latestUser = currentUser
                        if (targetUser != null && latestUser != null && latestUser.id != targetUser.id) {
                            if (matchState == BrazeUserMatch.MATCH && (isMpidIdentityType || identityType != null)) {
                                removePendingConsentKey(userKey, key)
                                brazeUser.setCustomUserAttribute(key, value)
                                recordSyncedConsentState(userKey, targetUser, key, value)
                                if (clearedRemovedPurposes.isNotEmpty()) {
                                    KitManagerImpl.clearPendingRemovedConsentPurposes(
                                        context,
                                        targetUser.id,
                                        clearedRemovedPurposes,
                                    )
                                }
                                if (clearedDeviceRemovedPurposes.isNotEmpty()) {
                                    KitManagerImpl.clearPendingRemovedDeviceConsentPurposes(
                                        context,
                                        clearedDeviceRemovedPurposes,
                                    )
                                }
                                queueDataFlush()
                            } else {
                                Logger.warning(
                                    "Braze: active mParticle user changed before consent update completed; retaining for source user",
                                )
                                retainPendingConsent(
                                    userKey,
                                    key,
                                    value,
                                    deviceScoped = false,
                                    clearedRemovedPurposes = clearedRemovedPurposes,
                                )
                            }
                            return
                        }
                        if (matchState == BrazeUserMatch.PENDING_IDENTITY_CHANGE) {
                            Logger.warning("Braze: current Braze user does not match mParticle user; retaining consent for retry")
                            retainPendingConsent(
                                userKey,
                                key,
                                value,
                                deviceScoped = false,
                                clearedRemovedPurposes = clearedRemovedPurposes,
                            )
                            return
                        }
                        if (matchState == BrazeUserMatch.NO_EXPECTED_IDENTITY) {
                            Logger.warning(
                                "Braze: skipping per-user consent update without configured identity on identified profile",
                            )
                            retainPendingConsent(
                                userKey,
                                key,
                                value,
                                deviceScoped = false,
                                clearedRemovedPurposes = clearedRemovedPurposes,
                            )
                            return
                        }
                        val pending =
                            synchronized(pendingUpdatesLock) {
                                pendingConsentByUser.remove(userKey)
                            }
                        pending?.forEach { (pendingKey, pendingUpdate) ->
                            if (pendingKey != key) {
                                brazeUser.setCustomUserAttribute(pendingKey, pendingUpdate.value)
                                recordSyncedConsentState(userKey, targetUser, pendingKey, pendingUpdate.value)
                                if (pendingUpdate.clearedRemovedPurposes.isNotEmpty() && targetUser != null) {
                                    KitManagerImpl.clearPendingRemovedConsentPurposes(
                                        context,
                                        targetUser.id,
                                        pendingUpdate.clearedRemovedPurposes,
                                    )
                                }
                            }
                        }
                        brazeUser.setCustomUserAttribute(key, value)
                        recordSyncedConsentState(userKey, targetUser, key, value)
                        if (clearedRemovedPurposes.isNotEmpty() && targetUser != null) {
                            KitManagerImpl.clearPendingRemovedConsentPurposes(
                                context,
                                targetUser.id,
                                clearedRemovedPurposes,
                            )
                        }
                        if (clearedDeviceRemovedPurposes.isNotEmpty()) {
                            KitManagerImpl.clearPendingRemovedDeviceConsentPurposes(
                                context,
                                clearedDeviceRemovedPurposes,
                            )
                        }
                        queueDataFlush()
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to set consent attribute (no current user); retaining for retry")
                        retainPendingConsent(
                            userKey,
                            key,
                            value,
                            deviceScoped = isDeviceConsent,
                            clearedRemovedPurposes = clearedRemovedPurposes,
                        )
                    }
                },
            )
    }

    private fun flushPendingUserUpdates(mParticleUser: MParticleUser) {
        val userKey = userKey(mParticleUser)
        val hasPending =
            synchronized(pendingUpdatesLock) {
                pendingConsentByUser.containsKey(userKey) || pendingUserAttributesByUser.containsKey(userKey)
            }
        if (!hasPending) {
            return
        }
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(brazeUser: BrazeUser) {
                        val latestUser = currentUser
                        if (latestUser != null && latestUser.id != mParticleUser.id) {
                            return
                        }
                        val matchState = brazeUserMatchState(brazeUser, mParticleUser)
                        if (matchState == BrazeUserMatch.PENDING_IDENTITY_CHANGE) {
                            return
                        }
                        var pendingConsent: Map<String, PendingConsentUpdate>? = null
                        var retainedAttrs: PendingUserAttributes? = null
                        synchronized(pendingUpdatesLock) {
                            if (matchState == BrazeUserMatch.MATCH) {
                                pendingConsent = pendingConsentByUser.remove(userKey)
                            } else {
                                val map = pendingConsentByUser[userKey]
                                if (map != null) {
                                    val deviceOnly = HashMap<String, PendingConsentUpdate>()
                                    val iterator = map.entries.iterator()
                                    while (iterator.hasNext()) {
                                        val entry = iterator.next()
                                        if (entry.value.deviceScoped) {
                                            deviceOnly[entry.key] = entry.value
                                            iterator.remove()
                                        }
                                    }
                                    if (map.isEmpty()) {
                                        pendingConsentByUser.remove(userKey)
                                    }
                                    if (deviceOnly.isNotEmpty()) {
                                        pendingConsent = deviceOnly
                                    }
                                }
                            }
                            retainedAttrs = pendingUserAttributesByUser.remove(userKey)
                        }
                        var wrote = false
                        pendingConsent?.forEach { (consentKey, pendingUpdate) ->
                            brazeUser.setCustomUserAttribute(consentKey, pendingUpdate.value)
                            if (matchState == BrazeUserMatch.MATCH) {
                                recordSyncedConsentState(userKey, mParticleUser, consentKey, pendingUpdate.value)
                                if (pendingUpdate.clearedRemovedPurposes.isNotEmpty()) {
                                    KitManagerImpl.clearPendingRemovedConsentPurposes(
                                        context,
                                        mParticleUser.id,
                                        pendingUpdate.clearedRemovedPurposes,
                                    )
                                }
                            }
                            wrote = true
                        }
                        val attrsToApply = retainedAttrs
                        if (attrsToApply != null) {
                            if (matchState == BrazeUserMatch.NO_EXPECTED_IDENTITY) {
                                Logger.warning(
                                    "Braze: dropping retained attributes without configured identity on identified profile",
                                )
                            } else {
                                val isLegacyUpgrade =
                                    kitPreferences.getBoolean(PREF_KEY_HAS_SYNCED_ATTRIBUTES, false)
                                val userAttributeSetter = UserAttributeSetter(brazeUser, enableTypeDetection)
                                for ((key, value) in attrsToApply.scalarAttributes) {
                                    if (isLegacyUpgrade && shouldSkipLegacyUpgradeSubscriptionAttribute(key, value)) {
                                        continue
                                    }
                                    applyScalarUserAttributeOnUser(brazeUser, key, value, userAttributeSetter)
                                }
                                for ((key, value) in attrsToApply.listAttributes) {
                                    brazeUser.setCustomAttributeArray(key, value.toTypedArray<String?>())
                                }
                                kitPreferences
                                    .edit()
                                    .putBoolean(syncedAttributesPrefKey(userKey, mParticleUser), true)
                                    .apply()
                                wrote = true
                            }
                        }
                        if (wrote) {
                            queueDataFlush()
                        }
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to flush pending user updates (no current user)")
                    }
                },
            )
    }

    private fun parseConsentMapping(json: String?): Map<String, String> {
        if (json.isNullOrEmpty()) {
            return emptyMap()
        }
        val jsonWithFormat = json.replace("\\", "")

        return try {
            JSONArray(jsonWithFormat)
                .let { jsonArray ->
                    (0 until jsonArray.length())
                        .associate {
                            val jsonObject = jsonArray.getJSONObject(it)
                            val map = jsonObject.getString("map")
                            val value = jsonObject.getString("value")
                            map to value
                        }
                }
        } catch (jse: JSONException) {
            Logger.warning(
                jse,
                "The Braze kit threw an exception while searching for the configured consent purpose mapping in the current user's consent status.",
            )
            emptyMap()
        }
    }

    private fun parseToNestedMap(jsonString: String): Map<String, Any> {
        val topLevelMap = mutableMapOf<String, Any>()
        try {
            val jsonObject = JSONObject(jsonString)

            for (key in jsonObject.keys()) {
                val value = jsonObject.get(key)
                if (value is JSONObject) {
                    topLevelMap[key] = parseToNestedMap(value.toString())
                } else {
                    topLevelMap[key] = value
                }
            }
        } catch (e: Exception) {
            Logger.error(e, "The Braze kit was unable to parse the user's ConsentState, consent may not be set correctly on the Braze SDK")
        }
        return topLevelMap
    }

    private fun searchKeyInNestedMap(
        map: Map<*, *>,
        key: Any,
    ): Any? {
        if (map.isNullOrEmpty()) {
            return null
        }
        try {
            for ((mapKey, mapValue) in map) {
                if (mapKey.toString().equals(key.toString(), ignoreCase = true)) {
                    return mapValue
                }
                if (mapValue is Map<*, *>) {
                    val foundValue = searchKeyInNestedMap(mapValue, key)
                    if (foundValue != null) {
                        return foundValue
                    }
                }
            }
        } catch (e: Exception) {
            Logger.error(
                e,
                "The Braze kit threw an exception while searching for the configured consent purpose mapping in the current user's consent status.",
            )
        }
        return null
    }

    protected open fun queueDataFlush() {
        dataFlushRunnable?.let { dataFlushHandler.removeCallbacks(it) }
        dataFlushRunnable?.let { dataFlushHandler.postDelayed(it, FLUSH_DELAY.toLong()) }
    }

    override fun setUserIdentity(
        identityType: IdentityType,
        identity: String,
    ) {}

    override fun removeUserIdentity(identityType: IdentityType) {
        // No-op: this kit does not implement this feature.
    }

    override fun logout(): List<ReportingMessage> = emptyList()

    // The core SDK removes a filtered coupon code, brand, category, variant or position from a
    // product but leaves its identifier, name, price and quantity in place, so every read of those
    // four goes through these accessors, which report a field filtered for this kit as null.
    private val Product.forwardedSku: String?
        get() = sku.takeIf { isProductFieldForwarded(CommerceEventUtils.Constants.ATT_PRODUCT_ID) }

    private val Product.forwardedName: String?
        get() = name.takeIf { isProductFieldForwarded(CommerceEventUtils.Constants.ATT_PRODUCT_NAME) }

    private val Product.forwardedUnitPrice: Double?
        get() = unitPrice.takeIf { isProductFieldForwarded(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE) }

    private val Product.forwardedQuantity: Double?
        get() = quantity.takeIf { isProductFieldForwarded(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY) }

    private fun isProductFieldForwarded(key: String): Boolean =
        configuration
            ?.commerceEntityAttributeFilters
            ?.get(PRODUCT_ENTITY)
            ?.get(KitUtils.hashForFiltering(key), true)
            ?: true

    // Braze identifies a purchase by this value, so a product whose identifier was filtered
    // cannot be forwarded at all.
    private fun purchaseIdentifier(product: Product): String? {
        try {
            if (settings[REPLACE_SKU_AS_PRODUCT_NAME] == "True") {
                return product.forwardedName
            }
        } catch (e: Exception) {
            Logger.error(e, "The Braze kit threw an exception while searching for forward sku as product name flag.")
        }
        return product.forwardedSku
    }

    // Matches by key, so a product custom attribute sharing a built-in field's name is removed too.
    private fun removeFilteredProductFields(event: MPEvent) {
        val attributes = event.customAttributes ?: return
        val filteredKeys = PRODUCT_FILTERABLE_FIELDS.filterNot { isProductFieldForwarded(it) }
        if (filteredKeys.isEmpty()) {
            return
        }
        attributes.keys.removeAll(filteredKeys.toSet())
        if (CommerceEventUtils.Constants.ATT_PRODUCT_PRICE in filteredKeys ||
            CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY in filteredKeys
        ) {
            attributes.remove(CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT)
        }
    }

    fun logTransaction(
        event: CommerceEvent?,
        product: Product,
    ) {
        val sanitizedProductName = purchaseIdentifier(product) ?: return
        val purchaseProperties = BrazeProperties()
        val currency = arrayOfNulls<String>(1)
        val commerceTypeParser: StringTypeParser =
            BrazePropertiesSetter(
                purchaseProperties,
                enableTypeDetection,
            )
        val onAttributeExtracted: OnAttributeExtracted =
            object : OnAttributeExtracted {
                override fun onAttributeExtracted(
                    key: String,
                    value: String,
                ) {
                    if (!checkCurrency(key, value)) {
                        commerceTypeParser.parseValue(key, value)
                    }
                }

                override fun onAttributeExtracted(
                    key: String,
                    value: Double,
                ) {
                    if (!checkCurrency(key, value)) {
                        purchaseProperties.addProperty(key, value)
                    }
                }

                override fun onAttributeExtracted(
                    key: String,
                    value: Int,
                ) {
                    purchaseProperties.addProperty(key, value)
                }

                override fun onAttributeExtracted(attributes: Map<String, String>) {
                    for ((key, value) in attributes) {
                        if (!checkCurrency(key, value)) {
                            commerceTypeParser.parseValue(key, value)
                        }
                    }
                }

                private fun checkCurrency(
                    key: String,
                    value: Any?,
                ): Boolean =
                    if (CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE ==
                        key
                    ) {
                        currency[0] = value?.toString()
                        true
                    } else {
                        false
                    }
            }
        CommerceEventUtils.extractActionAttributes(event, onAttributeExtracted)
        var currencyValue = currency[0]
        if (KitUtils.isEmpty(currencyValue)) {
            currencyValue = CommerceEventUtils.Constants.DEFAULT_CURRENCY_CODE
        }

        event?.customAttributes?.let {
            for ((key, value) in it) {
                purchaseProperties.addProperty(key, value)
            }
        }

        product.couponCode?.let {
            purchaseProperties.addProperty(
                CommerceEventUtils.Constants.ATT_PRODUCT_COUPON_CODE,
                it,
            )
        }
        product.brand?.let {
            purchaseProperties.addProperty(CommerceEventUtils.Constants.ATT_PRODUCT_BRAND, it)
        }
        product.category?.let {
            purchaseProperties.addProperty(CommerceEventUtils.Constants.ATT_PRODUCT_CATEGORY, it)
        }
        product.forwardedName?.let {
            purchaseProperties.addProperty(CommerceEventUtils.Constants.ATT_PRODUCT_NAME, it)
        }
        product.variant?.let {
            purchaseProperties.addProperty(CommerceEventUtils.Constants.ATT_PRODUCT_VARIANT, it)
        }
        product.position?.let {
            purchaseProperties.addProperty(CommerceEventUtils.Constants.ATT_PRODUCT_POSITION, it)
        }
        product.customAttributes?.let {
            for ((key, value) in it) {
                purchaseProperties.addProperty(key, value)
            }
        }

        // Braze rejects a purchase with a quantity below one, so a filtered quantity is sent as one.
        Braze.Companion.getInstance(context).logPurchase(
            sanitizedProductName,
            currencyValue,
            BigDecimal(product.forwardedUnitPrice ?: 0.0),
            product.forwardedQuantity?.toInt() ?: 1,
            purchaseProperties,
        )
    }

    fun logOrderLevelTransaction(event: CommerceEvent?) {
        val properties = BrazeProperties()
        val currency = arrayOfNulls<String>(1)
        val commerceTypeParser: StringTypeParser =
            BrazePropertiesSetter(
                properties,
                enableTypeDetection,
            )
        val onAttributeExtracted: OnAttributeExtracted =
            object : OnAttributeExtracted {
                override fun onAttributeExtracted(
                    key: String,
                    value: String,
                ) {
                    if (!checkCurrency(key, value)) {
                        commerceTypeParser.parseValue(key, value)
                    }
                }

                override fun onAttributeExtracted(
                    key: String,
                    value: Double,
                ) {
                    if (!checkCurrency(key, value)) {
                        properties.addProperty(key, value)
                    }
                }

                override fun onAttributeExtracted(
                    key: String,
                    value: Int,
                ) {
                    properties.addProperty(key, value)
                }

                override fun onAttributeExtracted(attributes: Map<String, String>) {
                    for ((key, value) in attributes) {
                        if (!checkCurrency(key, value)) {
                            commerceTypeParser.parseValue(key, value)
                        }
                    }
                }

                private fun checkCurrency(
                    key: String,
                    value: Any?,
                ): Boolean =
                    if (CommerceEventUtils.Constants.ATT_ACTION_CURRENCY_CODE ==
                        key
                    ) {
                        currency[0] = value?.toString()
                        true
                    } else {
                        false
                    }
            }
        CommerceEventUtils.extractActionAttributes(event, onAttributeExtracted)
        var currencyValue = currency[0]
        if (KitUtils.isEmpty(currencyValue)) {
            currencyValue = CommerceEventUtils.Constants.DEFAULT_CURRENCY_CODE
        }

        event?.customAttributes?.let {
            properties.addProperty(CUSTOM_ATTRIBUTES_KEY, it)
        }

        val productList = event?.products
        productList?.let {
            val productArray = getProductListParameters(it)
            properties.addProperty(PRODUCT_KEY, productArray)
        }

        val promotionList = event?.promotions
        promotionList?.let {
            val promotionArray = getPromotionListParameters(it)
            properties.addProperty(PROMOTION_KEY, promotionArray)
        }

        val impressionList = event?.impressions
        impressionList?.let {
            val impressionArray = getImpressionListParameters(it)
            properties.addProperty(IMPRESSION_KEY, impressionArray)
        }

        val eventName = "eCommerce - %s"
        if (!KitUtils.isEmpty(event?.productAction) &&
            event?.productAction.equals(Product.PURCHASE, true)
        ) {
            Braze.Companion.getInstance(context).logPurchase(
                String.format(eventName, event?.productAction),
                currencyValue,
                event?.transactionAttributes?.revenue?.let { BigDecimal(it) } ?: BigDecimal(0),
                1,
                properties,
            )
        } else {
            if (!KitUtils.isEmpty(event?.productAction)) {
                Braze
                    .getInstance(context)
                    .logCustomEvent(
                        String.format(eventName, event?.productAction),
                        properties,
                    )
            } else if (!KitUtils.isEmpty(event?.promotionAction)) {
                Braze
                    .getInstance(context)
                    .logCustomEvent(
                        String.format(eventName, event?.promotionAction),
                        properties,
                    )
            } else {
                Braze
                    .getInstance(context)
                    .logCustomEvent(
                        String.format(eventName, "Impression"),
                        properties,
                    )
            }
        }
    }

    /**
     * Attempts to forward the commerce event using Braze's recommended eCommerce event schema.
     *
     * Returns the resulting reporting messages when the event was handled, or `null` when it should
     * fall back to the legacy forwarding path (no products, or an unsupported product action).
     */
    private fun routeRecommendedCommerceEvent(event: CommerceEvent): List<ReportingMessage>? {
        val products = event.products
        if (products.isNullOrEmpty()) {
            return null
        }
        val action = event.productAction?.takeIf { !KitUtils.isEmpty(it) } ?: return null
        // Braze requires a product identifier, so a product whose identifier was filtered is not
        // forwarded. An event left with none is handled with nothing forwarded: returning null
        // would send it down the legacy path instead.
        val forwardableProducts = products.filter { it.forwardedSku != null }
        if (forwardableProducts.isEmpty()) {
            return if (RECOMMENDED_PRODUCT_ACTIONS.any { it.equals(action, true) }) emptyList() else null
        }
        val lineItems = recommendedLineItems(forwardableProducts)
        val currency =
            event.currency?.takeIf { it.isNotEmpty() }
                ?: CommerceEventUtils.Constants.DEFAULT_CURRENCY_CODE
        val eventMetadataMap = buildEventMetadataMap(event, action)
        val eventMetadata = mapToBrazeProperties(eventMetadataMap)
        val source = recommendedEcommerceSource()
        val braze = Braze.getInstance(context)
        when {
            action.equals(Product.ADD_TO_CART, true) || action.equals(Product.REMOVE_FROM_CART, true) -> {
                val cartAction =
                    if (action.equals(Product.ADD_TO_CART, true)) {
                        CartUpdatedAction.ADD
                    } else {
                        CartUpdatedAction.REMOVE
                    }
                braze.logEcommerceEvent(
                    CartUpdatedEvent(
                        cartId = recommendedCartId(event),
                        currency = currency,
                        source = source,
                        totalValue = recommendedTotalValue(event, lineItems),
                        subtotalValue = recommendedSubtotalValue(event),
                        tax = recommendedTax(event),
                        shipping = recommendedShipping(event),
                        products = lineItems,
                        metadata = eventMetadata,
                        action = cartAction,
                    ),
                )
            }
            action.equals(Product.CHECKOUT, true) -> {
                braze.logEcommerceEvent(
                    CheckoutStartedEvent(
                        checkoutId = recommendedCheckoutId(event),
                        currency = currency,
                        source = source,
                        totalValue = recommendedTotalValue(event, lineItems),
                        products = lineItems,
                        cartId = recommendedCartId(event),
                        subtotalValue = recommendedSubtotalValue(event),
                        tax = recommendedTax(event),
                        shipping = recommendedShipping(event),
                        metadata = eventMetadata,
                    ),
                )
            }
            action.equals(Product.DETAIL, true) -> {
                for (product in forwardableProducts) {
                    braze.logEcommerceEvent(
                        ProductViewedEvent(
                            productId = product.sku,
                            productName = product.forwardedName.orEmpty(),
                            variantId = recommendedVariantId(product),
                            price = product.forwardedUnitPrice ?: 0.0,
                            currency = currency,
                            source = source,
                            imageUrl = recommendedImageUrl(product),
                            productUrl = recommendedProductUrl(product),
                            metadata = combinedProductMetadata(product, eventMetadataMap),
                        ),
                    )
                }
            }
            action.equals(Product.PURCHASE, true) -> {
                braze.logEcommerceEvent(
                    OrderPlacedEvent(
                        orderId = recommendedOrderId(event),
                        currency = currency,
                        source = source,
                        totalValue = recommendedTotalValue(event, lineItems),
                        products = lineItems,
                        cartId = recommendedCartId(event),
                        totalDiscounts = recommendedTotalDiscounts(event),
                        subtotalValue = recommendedSubtotalValue(event),
                        tax = recommendedTax(event),
                        shipping = recommendedShipping(event),
                        metadata = eventMetadata,
                    ),
                )
            }
            action.equals(Product.REFUND, true) -> {
                // Braze has no typed order_refunded event; forward it as a custom event that
                // mirrors the recommended ecommerce.order_refunded schema.
                val properties = BrazeProperties()
                properties.addProperty(RECOMMENDED_ORDER_ID_KEY, recommendedOrderId(event))
                properties.addProperty(RECOMMENDED_TOTAL_VALUE_KEY, recommendedTotalValue(event, lineItems))
                properties.addProperty(RECOMMENDED_CURRENCY_KEY, currency)
                properties.addProperty(RECOMMENDED_SOURCE_KEY, source)
                properties.addProperty(PRODUCT_KEY, recommendedProductsJson(forwardableProducts))
                recommendedTotalDiscounts(event)?.let {
                    properties.addProperty(RECOMMENDED_TOTAL_DISCOUNTS_KEY, it)
                }
                recommendedSubtotalValue(event)?.let {
                    properties.addProperty(RECOMMENDED_SUBTOTAL_VALUE_KEY, it)
                }
                recommendedTax(event)?.let {
                    properties.addProperty(RECOMMENDED_TAX_KEY, it)
                }
                recommendedShipping(event)?.let {
                    properties.addProperty(RECOMMENDED_SHIPPING_KEY, it)
                }
                if (eventMetadataMap.isNotEmpty()) {
                    properties.addProperty(METADATA_KEY, JSONObject(eventMetadataMap as Map<*, *>))
                }
                braze.logCustomEvent(ORDER_REFUNDED_EVENT_NAME, properties)
            }
            else -> return null
        }
        return listOf(ReportingMessage.fromEvent(this, event))
    }

    private fun recommendedSessionId(): String? = MParticle.getInstance()?.currentSession?.sessionUUID

    /**
     * Resolves the mParticle attribute name configured for a kit mapping setting.
     *
     * The UI stores mappings as a JSON array of objects with a `value` field naming the attribute.
     * A plain attribute-name string is also accepted for simpler local/test configs.
     */
    private fun mappedAttributeName(mappingConfigKey: String): String? {
        val configString = settings?.get(mappingConfigKey)
        if (configString.isNullOrEmpty()) {
            return null
        }
        val trimmed = configString.trim()
        if (trimmed.startsWith("[")) {
            return try {
                val array = JSONArray(trimmed)
                if (array.length() == 0) {
                    return null
                }
                val first = array.optJSONObject(0) ?: return null
                first.optString(MAPPING_VALUE_KEY, "").takeIf { it.isNotEmpty() }
            } catch (_: JSONException) {
                null
            }
        }
        return configString
    }

    private fun mappedCustomAttributeValue(
        event: CommerceEvent,
        mappingConfigKey: String,
    ): String? {
        val attributeKey = mappedAttributeName(mappingConfigKey) ?: return null
        return recommendedCustomAttribute(event, attributeKey)
    }

    private fun recommendedCustomAttribute(
        event: CommerceEvent,
        key: String,
    ): String? {
        val value = event.customAttributeStrings?.get(key)
        return if (value.isNullOrEmpty()) null else value
    }

    private fun recommendedEcommerceSource(): String {
        val configured = settings?.get(ECOMMERCE_SOURCE_SETTING)
        return if (!configured.isNullOrEmpty()) configured else ECOMMERCE_SOURCE_DEFAULT
    }

    private fun recommendedCartId(event: CommerceEvent): String =
        mappedCustomAttributeValue(event, CART_ID_ATTRIBUTE_MAPPING)
            ?: recommendedSessionId()
            ?: java.util.UUID.randomUUID().toString()

    private fun recommendedCheckoutId(event: CommerceEvent): String =
        mappedCustomAttributeValue(event, CHECKOUT_ID_ATTRIBUTE_MAPPING)
            ?: recommendedSessionId()
            ?: java.util.UUID.randomUUID().toString()

    private fun recommendedOrderId(event: CommerceEvent): String {
        val transactionId = event.transactionAttributes?.id
        if (!transactionId.isNullOrEmpty()) {
            return transactionId
        }
        return recommendedSessionId() ?: java.util.UUID.randomUUID().toString()
    }

    private fun recommendedVariantId(product: Product): String {
        val variant = product.variant
        return if (variant.isNullOrEmpty()) product.sku else variant
    }

    private fun recommendedImageUrl(product: Product): String? {
        val attributeKey = mappedAttributeName(IMAGE_URL_ATTRIBUTE_MAPPING) ?: return null
        val value = product.customAttributes?.get(attributeKey)
        return value?.takeIf { it.isNotEmpty() }
    }

    private fun recommendedProductUrl(product: Product): String? {
        val attributeKey = mappedAttributeName(PRODUCT_URL_ATTRIBUTE_MAPPING) ?: return null
        val value = product.customAttributes?.get(attributeKey)
        return value?.takeIf { it.isNotEmpty() }
    }

    // Summed over the line items rather than the event's products, so a product dropped for a
    // filtered identifier does not count towards the total.
    private fun recommendedTotalValue(
        event: CommerceEvent,
        lineItems: List<EcommerceProduct>,
    ): Double = event.transactionAttributes?.revenue ?: lineItems.sumOf { it.price * it.quantity }

    private fun recommendedTotalDiscounts(event: CommerceEvent): Double? {
        val value = recommendedCustomAttribute(event, TOTAL_DISCOUNTS_ATTRIBUTE) ?: return null
        return value.toDoubleOrNull()
    }

    private fun recommendedSubtotalValue(event: CommerceEvent): Double? {
        val value = mappedCustomAttributeValue(event, SUBTOTAL_VALUE_ATTRIBUTE_MAPPING) ?: return null
        return value.toDoubleOrNull()
    }

    private fun recommendedTax(event: CommerceEvent): Double? = event.transactionAttributes?.tax

    private fun recommendedShipping(event: CommerceEvent): Double? = event.transactionAttributes?.shipping

    private fun recommendedLineItems(products: List<Product>): List<EcommerceProduct> =
        products.map { product ->
            EcommerceProduct(
                productId = product.sku,
                productName = product.forwardedName.orEmpty(),
                variantId = recommendedVariantId(product),
                price = product.forwardedUnitPrice ?: 0.0,
                quantity = recommendedQuantity(product),
                imageUrl = recommendedImageUrl(product),
                productUrl = recommendedProductUrl(product),
                metadata = mapToBrazeProperties(buildProductMetadataMap(product)),
            )
        }

    private fun recommendedQuantity(product: Product): Long = (product.forwardedQuantity ?: 1.0).toLong().coerceAtLeast(1L)

    private fun recommendedProductsJson(products: List<Product>): JSONArray {
        val array = JSONArray()
        for (product in products) {
            val obj = JSONObject()
            obj.put(RECOMMENDED_PRODUCT_ID_KEY, product.sku)
            obj.put(RECOMMENDED_PRODUCT_NAME_KEY, product.forwardedName.orEmpty())
            obj.put(RECOMMENDED_VARIANT_ID_KEY, recommendedVariantId(product))
            obj.put(RECOMMENDED_QUANTITY_KEY, recommendedQuantity(product))
            obj.put(RECOMMENDED_PRICE_KEY, product.forwardedUnitPrice ?: 0.0)
            recommendedImageUrl(product)?.let { obj.put(RECOMMENDED_IMAGE_URL_KEY, it) }
            recommendedProductUrl(product)?.let { obj.put(RECOMMENDED_PRODUCT_URL_KEY, it) }
            val productMetadata = buildProductMetadataMap(product)
            if (productMetadata.isNotEmpty()) {
                obj.put(METADATA_KEY, JSONObject(productMetadata as Map<*, *>))
            }
            array.put(obj)
        }
        return array
    }

    private fun promotedEventMetadataAttributeNames(action: String): Set<String> {
        val promoted = mutableSetOf<String>()
        when {
            action.equals(Product.ADD_TO_CART, true) || action.equals(Product.REMOVE_FROM_CART, true) -> {
                mappedAttributeName(CART_ID_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
                mappedAttributeName(SUBTOTAL_VALUE_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
            }
            action.equals(Product.CHECKOUT, true) -> {
                mappedAttributeName(CART_ID_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
                mappedAttributeName(CHECKOUT_ID_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
                mappedAttributeName(SUBTOTAL_VALUE_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
            }
            action.equals(Product.PURCHASE, true) -> {
                promoted.add(TOTAL_DISCOUNTS_ATTRIBUTE)
                mappedAttributeName(CART_ID_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
                mappedAttributeName(SUBTOTAL_VALUE_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
            }
            action.equals(Product.REFUND, true) -> {
                promoted.add(TOTAL_DISCOUNTS_ATTRIBUTE)
                mappedAttributeName(SUBTOTAL_VALUE_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
            }
        }
        return promoted
    }

    private fun promotedProductMetadataAttributeNames(): Set<String> {
        val promoted = mutableSetOf<String>()
        mappedAttributeName(IMAGE_URL_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
        mappedAttributeName(PRODUCT_URL_ATTRIBUTE_MAPPING)?.let { promoted.add(it) }
        return promoted
    }

    private fun buildProductMetadataMap(product: Product): Map<String, Any> {
        val metadata = linkedMapOf<String, Any>()
        val promotedProductAttributes = promotedProductMetadataAttributeNames()
        product.brand?.let { if (it.isNotEmpty()) metadata[METADATA_BRAND_KEY] = it }
        product.category?.let { if (it.isNotEmpty()) metadata[METADATA_CATEGORY_KEY] = it }
        product.couponCode?.let { if (it.isNotEmpty()) metadata[METADATA_COUPON_CODE_KEY] = it }
        product.position?.let { metadata[METADATA_POSITION_KEY] = it }
        metadata[METADATA_SKU_KEY] = product.sku
        product.customAttributes?.forEach { (key, value) ->
            if (key !in promotedProductAttributes && !value.isNullOrEmpty()) {
                metadata[key] = value
            }
        }
        return metadata
    }

    private fun buildEventMetadataMap(
        event: CommerceEvent,
        action: String,
    ): Map<String, Any> {
        val metadata = linkedMapOf<String, Any>()
        val promotedAttributes = promotedEventMetadataAttributeNames(action)
        event.customAttributeStrings?.forEach { (key, value) ->
            // Skip attributes already promoted to typed recommended-event fields to avoid
            // emitting them both at the top level and inside metadata.
            if (key !in promotedAttributes && !value.isNullOrEmpty()) {
                metadata[key] = value
            }
        }
        event.transactionAttributes?.affiliation?.let { if (it.isNotEmpty()) metadata[METADATA_AFFILIATION_KEY] = it }
        event.transactionAttributes?.couponCode?.let { if (it.isNotEmpty()) metadata[METADATA_COUPON_CODE_KEY] = it }
        // tax/shipping are promoted to typed recommended-event fields (Braze 43+).
        return metadata
    }

    private fun combinedProductMetadata(
        product: Product,
        eventMetadataMap: Map<String, Any>,
    ): BrazeProperties? {
        val combined = linkedMapOf<String, Any>()
        combined.putAll(buildProductMetadataMap(product))
        combined.putAll(eventMetadataMap)
        return mapToBrazeProperties(combined)
    }

    private fun mapToBrazeProperties(map: Map<String, Any>): BrazeProperties? {
        if (map.isEmpty()) {
            return null
        }
        val properties = BrazeProperties()
        for ((key, value) in map) {
            when (value) {
                is Int -> properties.addProperty(key, value)
                is Long -> properties.addProperty(key, value)
                is Double -> properties.addProperty(key, value)
                is Boolean -> properties.addProperty(key, value)
                else -> properties.addProperty(key, value.toString())
            }
        }
        return properties
    }

    override fun willHandlePushMessage(intent: Intent): Boolean =
        if (!(settings[PUSH_ENABLED].toBoolean())) {
            false
        } else {
            intent.isBrazePushMessage()
        }

    override fun onPushMessageReceived(
        context: Context,
        pushIntent: Intent,
    ) {
        if (settings[PUSH_ENABLED].toBoolean()) {
            BrazeFirebaseMessagingService.handleBrazeRemoteMessage(
                context,
                RemoteMessage(pushIntent.extras),
            )
        }
    }

    override fun onPushRegistration(
        instanceId: String,
        senderId: String,
    ): Boolean =
        if (settings[PUSH_ENABLED].toBoolean()) {
            updatedInstanceId = instanceId
            Braze.getInstance(context).registeredPushToken = instanceId
            queueDataFlush()
            true
        } else {
            false
        }

    protected open fun setAuthority(authority: String?) {
        Braze.setEndpointProvider { appboyEndpoint ->
            appboyEndpoint
                .buildUpon()
                .authority(authority)
                .build()
        }
    }

    override fun onIdentifyCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest?,
    ) {
        updateUser(mParticleUser)
    }

    override fun onLoginCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest?,
    ) {
        updateUser(mParticleUser)
    }

    override fun onLogoutCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest?,
    ) {
        updateUser(mParticleUser)
    }

    override fun onModifyCompleted(
        mParticleUser: MParticleUser,
        filteredIdentityApiRequest: FilteredIdentityApiRequest?,
    ) {
        updateUser(mParticleUser)
    }

    private fun updateUser(mParticleUser: MParticleUser) {
        val identity = getIdentity(isMpidIdentityType, identityType, mParticleUser)
        val email = mParticleUser.userIdentities[IdentityType.Email]
        identity?.let { setId(it) }
        email?.let { setEmail(it) }
        flushPendingUserUpdates(mParticleUser)
        mParticleUser.consentState?.let {
            setConsent(it, oldState = null, explicitTargetUser = mParticleUser)
        }
    }

    fun getIdentity(
        isMpidIdentityType: Boolean,
        identityType: IdentityType?,
        mParticleUser: MParticleUser?,
    ): String? {
        var identity: String? = null
        if (isMpidIdentityType && mParticleUser != null) {
            identity = mParticleUser.id.toString()
        } else if (identityType != null && mParticleUser != null) {
            identity = mParticleUser.userIdentities[identityType]
        }
        return identity
    }

    protected open fun setId(customerId: String) {
        Braze
            .getInstance(context)
            .getCurrentUser(
                object : IValueCallback<BrazeUser> {
                    override fun onSuccess(value: BrazeUser) {
                        if (value.userId != customerId) {
                            Braze.getInstance(context).changeUser(customerId)
                            queueDataFlush()
                        }
                        currentUser?.let { flushPendingUserUpdates(it) }
                    }

                    override fun onError() {
                        Logger.warning("Braze: unable to change user (no current user)")
                    }
                },
            )
    }

    protected open fun setEmail(email: String) {
        if (email != kitPreferences.getString(PREF_KEY_CURRENT_EMAIL, null)) {
            Braze
                .getInstance(context)
                .getCurrentUser(
                    object : IValueCallback<BrazeUser> {
                        override fun onSuccess(value: BrazeUser) {
                            value.setEmail(email)
                            queueDataFlush()
                            kitPreferences
                                .edit()
                                .putString(PREF_KEY_CURRENT_EMAIL, email)
                                .apply()
                        }

                        override fun onError() {
                            Logger.warning("Braze: unable to set email (no current user)")
                        }
                    },
                )
        }
    }

    override fun onUserIdentified(mParticleUser: MParticleUser) {
        if (::updatedInstanceId.isInitialized && updatedInstanceId.isNotEmpty()) {
            Braze.getInstance(context).registeredPushToken = updatedInstanceId
        }
        flushPendingUserUpdates(mParticleUser)
    }

    fun addToProperties(
        properties: BrazeProperties,
        key: String,
        value: String,
    ) {
        try {
            if ("true".equals(value, true) ||
                "false".equals(
                    value,
                    true,
                )
            ) {
                properties.addProperty(key, (value).toBoolean())
            } else {
                val doubleValue = value.toDouble()
                if (doubleValue % 1 == 0.0) {
                    properties.addProperty(key, value.toInt())
                } else {
                    properties.addProperty(key, doubleValue)
                }
            }
        } catch (e: Exception) {
            properties.addProperty(key, value)
        }
    }

    fun getCalendarMinusYears(yearsString: String): Calendar? {
        try {
            val years = yearsString.toInt()
            return getCalendarMinusYears(years)
        } catch (ignored: NumberFormatException) {
            try {
                val years = yearsString.toDouble()
                return getCalendarMinusYears(years.toInt())
            } catch (ignoredToo: NumberFormatException) {
            }
        }
        return null
    }

    fun getCalendarMinusYears(years: Int): Calendar? =
        if (years >= 0) {
            val calendar = Calendar.getInstance()
            calendar[Calendar.YEAR] = calendar[Calendar.YEAR] - years
            calendar
        } else {
            null
        }

    fun getProductListParameters(productList: List<Product>): JSONArray {
        val productArray = JSONArray()
        for ((i, product) in productList.withIndex()) {
            val productProperties = JSONObject()

            product.customAttributes?.let {
                productProperties.put(CUSTOM_ATTRIBUTES_KEY, it)
            }
            product.couponCode?.let {
                productProperties.put(
                    CommerceEventUtils.Constants.ATT_PRODUCT_COUPON_CODE,
                    it,
                )
            }
            product.brand?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_BRAND, it)
            }
            product.category?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_CATEGORY, it)
            }
            product.forwardedName?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_NAME, it)
            }
            product.forwardedSku?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_ID, it)
            }
            product.variant?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_VARIANT, it)
            }
            product.position?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_POSITION, it)
            }
            val unitPrice = product.forwardedUnitPrice
            val quantity = product.forwardedQuantity
            unitPrice?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_PRICE, it)
            }
            quantity?.let {
                productProperties.put(CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY, it)
            }
            if (unitPrice != null && quantity != null) {
                productProperties.put(
                    CommerceEventUtils.Constants.ATT_PRODUCT_TOTAL_AMOUNT,
                    product.totalAmount,
                )
            }

            productArray.put(productProperties)
        }
        return productArray
    }

    fun getPromotionListParameters(promotionList: List<Promotion>): JSONArray {
        val promotionArray = JSONArray()
        for ((i, promotion) in promotionList.withIndex()) {
            val promotionProperties = JSONObject()
            promotion.creative?.let {
                promotionProperties.put(
                    CommerceEventUtils.Constants.ATT_PROMOTION_CREATIVE,
                    it,
                )
            }
            promotion.id?.let {
                promotionProperties.put(CommerceEventUtils.Constants.ATT_PROMOTION_ID, it)
            }
            promotion.name?.let {
                promotionProperties.put(CommerceEventUtils.Constants.ATT_PROMOTION_NAME, it)
            }
            promotion.position?.let {
                promotionProperties.put(
                    CommerceEventUtils.Constants.ATT_PROMOTION_POSITION,
                    it,
                )
            }
            promotionArray.put(promotionProperties)
        }
        return promotionArray
    }

    private fun getSubscriptionGroupIds(subscriptionGroupMap: String): MutableMap<String, String> {
        val subscriptionGroupIds = mutableMapOf<String, String>()

        if (subscriptionGroupMap.isEmpty()) {
            return subscriptionGroupIds
        }

        return try {
            val subscriptionGroupsArray = JSONArray(subscriptionGroupMap)
            for (i in 0 until subscriptionGroupsArray.length()) {
                val subscriptionGroup = subscriptionGroupsArray.getJSONObject(i)
                val key = subscriptionGroup.getString("map")
                val value = subscriptionGroup.getString("value")
                subscriptionGroupIds[key] = value
            }
            subscriptionGroupIds
        } catch (e: JSONException) {
            Logger.warning("Braze, unable to parse \"subscriptionGroup\"")
            mutableMapOf()
        }
    }

    fun getImpressionListParameters(impressionList: List<Impression>): JSONArray {
        val impressionArray = JSONArray()
        for ((i, impression) in impressionList.withIndex()) {
            val impressionProperties = JSONObject()
            impression.listName?.let {
                impressionProperties.put("Product Impression List", it)
            }
            impression.products?.let {
                val productArray = getProductListParameters(it)
                impressionProperties.put(PRODUCT_KEY, productArray)
            }
            impressionArray.put(impressionProperties)
        }
        return impressionArray
    }

    internal abstract class StringTypeParser(
        var enableTypeDetection: Boolean,
    ) {
        fun parseValue(
            key: String,
            value: String,
        ): Any {
            if (!enableTypeDetection) {
                toString(key, value)
                return value
            }
            return if (
                true.toString().equals(value, true) ||
                false.toString().equals(
                    value,
                    true,
                )
            ) {
                val newBool = (value).toBoolean()
                toBoolean(key, newBool)
                newBool
            } else {
                try {
                    if (value.contains(".")) {
                        val doubleValue = value.toDouble()
                        toDouble(key, doubleValue)
                        doubleValue
                    } else {
                        val newLong = value.toLong()
                        if (newLong <= Int.MAX_VALUE && newLong >= Int.MIN_VALUE) {
                            val newInt = newLong.toInt()
                            toInt(key, newInt)
                            newInt
                        } else {
                            toLong(key, newLong)
                            newLong
                        }
                    }
                } catch (nfe: NumberFormatException) {
                    toString(key, value)
                    value
                }
            }
        }

        abstract fun toInt(
            key: String,
            value: Int,
        )

        abstract fun toLong(
            key: String,
            value: Long,
        )

        abstract fun toDouble(
            key: String,
            value: Double,
        )

        abstract fun toBoolean(
            key: String,
            value: Boolean,
        )

        abstract fun toString(
            key: String,
            value: String,
        )
    }

    internal inner class BrazePropertiesSetter(
        private var properties: BrazeProperties,
        enableTypeDetection: Boolean,
    ) : StringTypeParser(enableTypeDetection) {
        override fun toInt(
            key: String,
            value: Int,
        ) {
            properties.addProperty(key, value)
        }

        override fun toLong(
            key: String,
            value: Long,
        ) {
            properties.addProperty(key, value)
        }

        override fun toDouble(
            key: String,
            value: Double,
        ) {
            properties.addProperty(key, value)
        }

        override fun toBoolean(
            key: String,
            value: Boolean,
        ) {
            properties.addProperty(key, value)
        }

        override fun toString(
            key: String,
            value: String,
        ) {
            properties.addProperty(key, value)
        }
    }

    internal inner class UserAttributeSetter(
        private var brazeUser: BrazeUser,
        enableTypeDetection: Boolean,
    ) : StringTypeParser(enableTypeDetection) {
        override fun toInt(
            key: String,
            value: Int,
        ) {
            brazeUser.setCustomUserAttribute(key, value)
        }

        override fun toLong(
            key: String,
            value: Long,
        ) {
            brazeUser.setCustomUserAttribute(key, value)
        }

        override fun toDouble(
            key: String,
            value: Double,
        ) {
            brazeUser.setCustomUserAttribute(key, value)
        }

        override fun toBoolean(
            key: String,
            value: Boolean,
        ) {
            brazeUser.setCustomUserAttribute(key, value)
        }

        override fun toString(
            key: String,
            value: String,
        ) {
            brazeUser.setCustomUserAttribute(key, value)
        }
    }

    companion object {
        const val APPBOY_KEY = "apiKey"
        const val FORWARD_SCREEN_VIEWS = "forwardScreenViews"
        const val USER_IDENTIFICATION_TYPE = "userIdentificationType"
        const val ENABLE_TYPE_DETECTION = "enableTypeDetection"
        const val BUNDLE_COMMERCE_EVENTS = "bundleCommerceEventData"
        const val USE_ECOMMERCE_RECOMMENDED_EVENTS = "useEcommerceRecommendedEvents"
        const val SUBSCRIPTION_GROUP_MAPPING = "subscriptionGroupMapping"
        const val HOST = "host"
        const val PUSH_ENABLED = "push_enabled"
        const val NAME = "Braze"

        // if this flag is true, kit will send Product name as sku
        const val REPLACE_SKU_AS_PRODUCT_NAME = "replaceSkuWithProductName"
        private const val PRODUCT_ENTITY = 1
        private val RECOMMENDED_PRODUCT_ACTIONS =
            setOf(
                Product.ADD_TO_CART,
                Product.REMOVE_FROM_CART,
                Product.CHECKOUT,
                Product.DETAIL,
                Product.PURCHASE,
                Product.REFUND,
            )
        private val PRODUCT_FILTERABLE_FIELDS =
            listOf(
                CommerceEventUtils.Constants.ATT_PRODUCT_ID,
                CommerceEventUtils.Constants.ATT_PRODUCT_NAME,
                CommerceEventUtils.Constants.ATT_PRODUCT_PRICE,
                CommerceEventUtils.Constants.ATT_PRODUCT_QUANTITY,
            )
        private const val PREF_KEY_HAS_SYNCED_ATTRIBUTES = "appboy::has_synced_attributes"
        private const val PREF_KEY_HAS_SYNCED_CONSENT = "appboy::has_synced_consent"
        private const val PREF_KEY_CURRENT_EMAIL = "appboy::current_email"
        private const val DEFAULT_USER_KEY = "default"
        private val ISO_LOCAL_DATE_REGEX = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
        private const val FLUSH_DELAY = 5000
        var setDefaultBrazeLifecycleCallbackListener = true

        private const val EMAIL_SUBSCRIBE = "email_subscribe"
        private const val PUSH_SUBSCRIBE = "push_subscribe"
        private const val DOB = "dob"

        private const val OPTED_IN = "opted_in"
        private const val UNSUBSCRIBED = "unsubscribed"
        private const val SUBSCRIBED = "subscribed"

        // Constants for Read Consent
        private const val CONSENT_MAPPING_SDK = "consentMappingSDK"
        private const val KEY_GOOGLE_AD_USER_DATA = "\$google_ad_user_data"
        private const val KEY_GOOGLE_AD_PERSONALIZATION = "\$google_ad_personalization"

        const val CUSTOM_ATTRIBUTES_KEY = "Attributes"
        const val PRODUCT_KEY = "products"
        const val PROMOTION_KEY = "promotions"
        const val IMPRESSION_KEY = "impressions"

        // Braze recommended eCommerce events — kit attribute-mapping settings (mParticle UI keys)
        const val CART_ID_ATTRIBUTE_MAPPING = "cartIdAttribute"
        const val CHECKOUT_ID_ATTRIBUTE_MAPPING = "checkoutIdAttribute"
        const val SUBTOTAL_VALUE_ATTRIBUTE_MAPPING = "subtotalValueAttribute"
        const val IMAGE_URL_ATTRIBUTE_MAPPING = "imageUrlAttribute"
        const val PRODUCT_URL_ATTRIBUTE_MAPPING = "productUrlAttribute"
        const val ECOMMERCE_SOURCE_SETTING = "source"

        private const val ECOMMERCE_SOURCE_DEFAULT = "android"
        private const val ORDER_REFUNDED_EVENT_NAME = "ecommerce.order_refunded"
        private const val TOTAL_DISCOUNTS_ATTRIBUTE = "total_discounts"
        private const val MAPPING_VALUE_KEY = "value"
        private const val METADATA_KEY = "metadata"
        private const val METADATA_BRAND_KEY = "brand"
        private const val METADATA_CATEGORY_KEY = "category"
        private const val METADATA_COUPON_CODE_KEY = "coupon_code"
        private const val METADATA_POSITION_KEY = "position"
        private const val METADATA_SKU_KEY = "sku"
        private const val METADATA_AFFILIATION_KEY = "affiliation"
        private const val RECOMMENDED_ORDER_ID_KEY = "order_id"
        private const val RECOMMENDED_TOTAL_VALUE_KEY = "total_value"
        private const val RECOMMENDED_CURRENCY_KEY = "currency"
        private const val RECOMMENDED_SOURCE_KEY = "source"
        private const val RECOMMENDED_TOTAL_DISCOUNTS_KEY = "total_discounts"
        private const val RECOMMENDED_SUBTOTAL_VALUE_KEY = "subtotal_value"
        private const val RECOMMENDED_TAX_KEY = "tax"
        private const val RECOMMENDED_SHIPPING_KEY = "shipping"
        private const val RECOMMENDED_PRODUCT_ID_KEY = "product_id"
        private const val RECOMMENDED_PRODUCT_NAME_KEY = "product_name"
        private const val RECOMMENDED_VARIANT_ID_KEY = "variant_id"
        private const val RECOMMENDED_QUANTITY_KEY = "quantity"
        private const val RECOMMENDED_PRICE_KEY = "price"
        private const val RECOMMENDED_IMAGE_URL_KEY = "image_url"
        private const val RECOMMENDED_PRODUCT_URL_KEY = "product_url"
    }
}

/**
 * Legacy class name retained so [com.mparticle.kits.KitIntegrationFactory] can still load
 * `com.mparticle.kits.AppboyKit` for the Braze module id. Prefer [BrazeKit].
 */
@Deprecated("Renamed to BrazeKit", ReplaceWith("BrazeKit"))
open class AppboyKit : BrazeKit()
