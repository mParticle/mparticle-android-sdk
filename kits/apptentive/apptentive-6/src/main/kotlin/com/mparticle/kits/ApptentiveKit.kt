package com.mparticle.kits

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import apptentive.com.android.feedback.Apptentive
import apptentive.com.android.feedback.ApptentiveConfiguration
import apptentive.com.android.feedback.RegisterResult
import apptentive.com.android.util.InternalUseOnly
import apptentive.com.android.util.LogLevel
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.consent.ConsentState
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.Logger
import com.mparticle.internal.MPUtility
import com.mparticle.kits.KitIntegration.IdentityListener
import com.mparticle.kits.KitIntegration.UserAttributeListener
import java.util.LinkedList
import java.util.concurrent.TimeUnit
import kotlin.collections.HashMap

@OptIn(InternalUseOnly::class)
class ApptentiveKit :
    KitIntegration(),
    KitIntegration.EventListener,
    IdentityListener,
    UserAttributeListener {
    private var enableTypeDetection = true
    private var encryptStorage = false
    private var lastKnownFirstName: String? = null
    private var lastKnownLastName: String? = null
    private var boundMpid: Long? = null
    private val addedPersonDataKeys = mutableSetOf<String>()
    private var personStateLoaded = false
    private var personNameNeedsRefresh = false

    //region KitIntegration
    override fun getName(): String = NAME

    override fun onKitCreate(
        settings: Map<String, String>,
        context: Context,
    ): List<ReportingMessage> {
        val apptentiveAppKey = settings[APPTENTIVE_APP_KEY]
        val apptentiveAppSignature = settings[APPTENTIVE_APP_SIGNATURE]
        require(!KitUtils.isEmpty(apptentiveAppKey)) { KEY_REQUIRED }
        require(!KitUtils.isEmpty(apptentiveAppSignature)) { SIGNATURE_REQUIRED }
        enableTypeDetection = StringUtils.tryParseSettingFlag(settings, ENABLE_TYPE_DETECTION, true)

        if (apptentiveAppKey != null && apptentiveAppSignature != null) {
            val configuration = ApptentiveConfiguration(apptentiveAppKey, apptentiveAppSignature)
            configuration.logLevel = getApptentiveLogLevel()
            configuration.distributionVersion = com.mparticle.BuildConfig.VERSION_NAME
            configuration.distributionName = "mParticle"
            configuration.shouldSanitizeLogMessages =
                StringUtils.tryParseSettingFlag(settings, SHOULD_SANITIZE_LOG_MESSAGES, true)
            encryptStorage = StringUtils.tryParseSettingFlag(settings, SHOULD_ENCRYPT_STORAGE, false)
            configuration.shouldEncryptStorage = encryptStorage
            if (encryptStorage) {
                personPreferences()?.edit()?.clear()?.apply()
            }
            configuration.shouldInheritAppTheme =
                StringUtils.tryParseSettingFlag(settings, SHOULD_INHERIT_APP_THEME, true)
            configuration.customAppStoreURL = settings[CUSTOM_APP_STORE_URL]
            configuration.ratingInteractionThrottleLength =
                StringUtils.tryParseLongSettingFlag(
                    settings,
                    RATING_INTERACTION_THROTTLE_LENGTH,
                    TimeUnit.DAYS.toMillis(7),
                )
            Apptentive.register(
                context.applicationContext as Application,
                configuration,
            ) { registerResult ->
                if (registerResult is RegisterResult.Success) {
                    currentUser?.id?.let { bindUser(it, forceSetMParticleId = true) }
                }
            }
        }
        return emptyList()
    }

    override fun setOptOut(optedOut: Boolean): List<ReportingMessage> = emptyList()

    override fun supportsAttributeLists(): Boolean = false

    override fun onConsentStateUpdated(
        oldState: ConsentState?,
        newState: ConsentState?,
    ) {
        // Ignored
    }

    //endregion

    //region UserAttributeListener
    override fun onIncrementUserAttribute(
        key: String?,
        incrementedBy: Number?,
        value: String?,
    ) {
        // Ignored
    }

    override fun onRemoveUserAttribute(
        key: String?,
    ) {
        bindUser(currentUser?.id)
        key?.let {
            Apptentive.removeCustomPersonData(it)
            untrackPersonDataKey(it)
        }
    }

    override fun onSetUserAttribute(
        key: String?,
        value: Any?,
    ) {
        bindUser(currentUser?.id)
        if (key != null && value != null) {
            when (key.lowercase()) {
                MParticle.UserAttributes.FIRSTNAME.lowercase() -> {
                    lastKnownFirstName = value.toString()
                }
                MParticle.UserAttributes.LASTNAME.lowercase() -> {
                    lastKnownLastName = value.toString()
                }
                else -> {
                    addCustomPersonData(key, value.toString())
                    return
                }
            }
            val fullName =
                listOfNotNull(lastKnownFirstName, lastKnownLastName)
                    .joinToString(separator = " ")
                    .trim()
            if (fullName.isNotBlank()) {
                Logger.debug("Setting user name $fullName")
                Apptentive.setPersonName(fullName)
                personNameNeedsRefresh = false
            }
        }
    }

    override fun onSetUserTag(
        key: String?,
    ) {
        // Ignored
    }

    override fun onSetUserAttributeList(
        attributeKey: String?,
        attributeValueList: List<String>?,
    ) {
        // Ignored
    }

    override fun onSetAllUserAttributes(
        userAttributes: MutableMap<String, String>?,
        userAttributeLists: MutableMap<String, MutableList<String>>?,
    ) {
        bindUser(currentUser?.id)
        userAttributes?.let { userAttribute ->
            val firstName = userAttribute[MParticle.UserAttributes.FIRSTNAME] ?: ""
            val lastName = userAttribute[MParticle.UserAttributes.LASTNAME] ?: ""
            val fullName =
                listOfNotNull(firstName, lastName)
                    .joinToString(separator = " ")
                    .trim()
            if (fullName.isNotBlank()) {
                Logger.debug("Setting user name $fullName")
                Apptentive.setPersonName(fullName)
                personNameNeedsRefresh = false
            }
            userAttribute
                .filterKeys { key ->
                    key != MParticle.UserAttributes.FIRSTNAME && key != MParticle.UserAttributes.LASTNAME
                }.forEach {
                    addCustomPersonData(it.key, it.value, persist = false)
                }
            persistPersonStateSnapshot()
        }
    }

    //endregion

    //region EventListener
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
        engage(event.eventName, event.customAttributeStrings)
        val messageList = LinkedList<ReportingMessage>()
        messageList.add(ReportingMessage.fromEvent(this, event))
        return messageList
    }

    override fun logScreen(
        screenName: String,
        eventAttributes: Map<String, String>,
    ): List<ReportingMessage> {
        engage(screenName, eventAttributes)
        val messages = LinkedList<ReportingMessage>()
        messages.add(
            ReportingMessage(
                this,
                ReportingMessage.MessageType.SCREEN_VIEW,
                System.currentTimeMillis(),
                eventAttributes,
            ),
        )
        return messages
    } //endregion

    //region IdentityListener
    override fun onIdentifyCompleted(
        mParticleUser: MParticleUser?,
        identityApiRequest: FilteredIdentityApiRequest?,
    ) {
        setUserIdentity(mParticleUser)
    }

    override fun onLoginCompleted(
        mParticleUser: MParticleUser?,
        identityApiRequest: FilteredIdentityApiRequest?,
    ) {
        setUserIdentity(mParticleUser)
    }

    override fun onLogoutCompleted(
        mParticleUser: MParticleUser?,
        identityApiRequest: FilteredIdentityApiRequest?,
    ) {
        setUserIdentity(mParticleUser)
    }

    override fun onModifyCompleted(
        mParticleUser: MParticleUser?,
        identityApiRequest: FilteredIdentityApiRequest?,
    ) {
        setUserIdentity(mParticleUser)
    }

    override fun onUserIdentified(mParticleUser: MParticleUser?) {
        if (!isCurrentUser(mParticleUser)) {
            return
        }
        bindUser(mParticleUser?.id)
    }

    //endregion

    //region Helpers
    internal fun getApptentiveLogLevel(): LogLevel =
        when (Logger.getMinLogLevel()) {
            MParticle.LogLevel.VERBOSE -> if (MPUtility.isDevEnv()) LogLevel.Verbose else LogLevel.Info
            MParticle.LogLevel.DEBUG -> if (MPUtility.isDevEnv()) LogLevel.Debug else LogLevel.Info
            MParticle.LogLevel.INFO -> LogLevel.Info
            MParticle.LogLevel.WARNING -> LogLevel.Warning
            MParticle.LogLevel.ERROR -> LogLevel.Error
            MParticle.LogLevel.NONE -> LogLevel.Info
            null -> LogLevel.Info
        }

    /**
     * True when [user] is the current mParticle user. An identity callback can arrive late, for
     * example a modify that completes after a logout, and name a user who is no longer current.
     * Such a callback is ignored, so it cannot rebind the Apptentive person to the previous user
     * or remove the current user's custom person data.
     */
    private fun isCurrentUser(user: MParticleUser?): Boolean {
        val mpid = user?.id ?: return false
        val currentMpid = currentUser?.id
        if (mpid != currentMpid) {
            Logger.debug("Ignoring an identity callback for an mParticle user who is not the current user")
            return false
        }
        return true
    }

    private fun setUserIdentity(user: MParticleUser?) {
        if (!isCurrentUser(user)) {
            return
        }
        val userChanged = bindUser(user?.id)
        user?.userIdentities?.entries?.let {
            for (i in it.indices) {
                val entry = it.elementAt(i)
                when (entry.key) {
                    IdentityType.CustomerId -> {
                        if (!KitUtils.isEmpty(entry.value) &&
                            (userChanged || personNameNeedsRefresh || KitUtils.isEmpty(Apptentive.getPersonName()))
                        ) {
                            // Use id as customer name when switching users or if no full name is set yet.
                            Logger.debug("Setting customer id as user name")
                            Apptentive.setPersonName(entry.value)
                            personNameNeedsRefresh = false
                        }
                    }
                    IdentityType.Email -> {
                        Logger.debug("Setting customer email ${entry.value}")
                        Apptentive.setPersonEmail(entry.value)
                    }
                    else -> Logger.debug("Other identity type")
                }
            }
        }
    }

    /**
     * Ties the Apptentive person to the current mParticle user. When the user changes, for
     * example on logout (including after an app restart), the custom person data this kit added
     * for the previous user is removed and the remembered name parts are reset, so they do not
     * carry over to the next user. Apptentive keeps the person's name and email until new values
     * are set, because its API cannot clear them.
     *
     * @return true when this call switched from a previously bound user to a different user.
     */
    @Synchronized
    private fun bindUser(
        mpid: Long?,
        forceSetMParticleId: Boolean = false,
    ): Boolean {
        if (mpid == null || mpid == 0L) {
            return false
        }
        loadPersonStateIfNeeded()
        if (mpid == boundMpid) {
            if (forceSetMParticleId) {
                Apptentive.setMParticleId(mpid.toString())
            }
            return false
        }
        val previousMpid = boundMpid
        boundMpid = mpid
        val userChanged = previousMpid != null
        if (userChanged) {
            addedPersonDataKeys.forEach { Apptentive.removeCustomPersonData(it) }
            addedPersonDataKeys.clear()
            lastKnownFirstName = null
            lastKnownLastName = null
            personNameNeedsRefresh = true
        }
        persistPersonState()
        Apptentive.setMParticleId(mpid.toString())
        return userChanged
    }

    @Synchronized
    private fun trackPersonDataKey(
        key: String,
        persist: Boolean = true,
    ) {
        loadPersonStateIfNeeded()
        if (addedPersonDataKeys.add(key) && persist) {
            persistPersonState()
        }
    }

    @Synchronized
    private fun persistPersonStateSnapshot() {
        loadPersonStateIfNeeded()
        persistPersonState()
    }

    @Synchronized
    private fun untrackPersonDataKey(key: String) {
        loadPersonStateIfNeeded()
        if (addedPersonDataKeys.remove(key)) {
            persistPersonState()
        }
    }

    private fun personPreferences(): SharedPreferences? =
        kitManager?.context?.getSharedPreferences(PERSON_STATE_PREFERENCES, Context.MODE_PRIVATE)

    private fun loadPersonStateIfNeeded() {
        if (personStateLoaded || encryptStorage) {
            return
        }
        val prefs = personPreferences() ?: return
        personStateLoaded = true
        if (boundMpid == null && prefs.contains(KEY_BOUND_MPID)) {
            val storedMpid = prefs.getLong(KEY_BOUND_MPID, 0L)
            if (storedMpid != 0L) {
                boundMpid = storedMpid
            }
        }
        prefs.getStringSet(KEY_ADDED_PERSON_DATA_KEYS, null)?.let {
            addedPersonDataKeys.addAll(it)
        }
    }

    private fun persistPersonState() {
        if (encryptStorage) {
            return
        }
        val prefs = personPreferences() ?: return
        val editor = prefs.edit()
        val currentBound = boundMpid
        if (currentBound != null && currentBound != 0L) {
            editor.putLong(KEY_BOUND_MPID, currentBound)
        } else {
            editor.remove(KEY_BOUND_MPID)
        }
        if (addedPersonDataKeys.isEmpty()) {
            editor.remove(KEY_ADDED_PERSON_DATA_KEYS)
        } else {
            editor.putStringSet(KEY_ADDED_PERSON_DATA_KEYS, HashSet(addedPersonDataKeys))
        }
        editor.apply()
    }

    private fun engage(
        event: String,
        customData: Map<String, String>?,
    ) {
        Apptentive.engage(event, parseCustomData(customData))
    }

    // Apptentive SDK does not provide a function which accepts Object as custom data so we need to cast
    private fun addCustomPersonData(
        key: String,
        value: String,
        persist: Boolean = true,
    ) {
        // original key
        Logger.debug("Adding custom person data $key to $value")
        Apptentive.addCustomPersonData(key, value)
        trackPersonDataKey(key, persist = persist)

        // typed key
        if (enableTypeDetection) {
            when (val typedValue = CustomDataParser.parseValue(value)) {
                is String -> {
                    // the value is already set
                }
                is Boolean -> {
                    Apptentive.addCustomPersonData(key + SUFFIX_KEY_FLAG, typedValue)
                    trackPersonDataKey(key + SUFFIX_KEY_FLAG, persist = persist)
                }
                is Number -> {
                    Apptentive.addCustomPersonData(key + SUFFIX_KEY_NUMBER, typedValue)
                    trackPersonDataKey(key + SUFFIX_KEY_NUMBER, persist = persist)
                }
                else -> {
                    Logger.error(
                        "Unexpected custom person data type:${typedValue?.javaClass}",
                    )
                }
            }
        }
    }

    private fun parseCustomData(map: Map<String, String>?): Map<String, Any>? {
        if (map != null) {
            val res: MutableMap<String, Any> = HashMap()
            for ((key, value) in map) {
                // original key
                res[key] = value

                // typed key
                if (enableTypeDetection) {
                    when (val typedValue = CustomDataParser.parseValue(value)) {
                        is String -> {
                            // the value is already set
                        }
                        is Boolean -> {
                            res[key + SUFFIX_KEY_FLAG] = typedValue
                        }
                        is Number -> {
                            res[key + SUFFIX_KEY_NUMBER] = typedValue
                        }
                        else -> {
                            Logger.error(
                                "Unexpected custom data type:${typedValue?.javaClass}",
                            )
                        }
                    }
                }
            }
            return res
        }
        return null
    }
    //endregion

    companion object {
        private const val APPTENTIVE_APP_KEY = "apptentiveAppKey"
        private const val APPTENTIVE_APP_SIGNATURE = "apptentiveAppSignature"
        private const val ENABLE_TYPE_DETECTION = "enableTypeDetection"
        private const val SHOULD_INHERIT_APP_THEME = "shouldInheritAppTheme"
        private const val SHOULD_SANITIZE_LOG_MESSAGES = "shouldSanitizeLogMessages"
        private const val SHOULD_ENCRYPT_STORAGE = "shouldEncryptStorage"
        private const val RATING_INTERACTION_THROTTLE_LENGTH = "ratingInteractionThrottleLength"
        private const val CUSTOM_APP_STORE_URL = "customAppStoreURL"
        private const val SUFFIX_KEY_FLAG = "_flag"
        private const val SUFFIX_KEY_NUMBER = "_number"
        internal const val PERSON_STATE_PREFERENCES = "mp::kit::apptentive::person"
        internal const val KEY_BOUND_MPID = "boundMpid"
        internal const val KEY_ADDED_PERSON_DATA_KEYS = "addedPersonDataKeys"
        private const val KEY_REQUIRED =
            "Apptentive App Key is required. If you are migrating from a previous version, you may need to enter the new Apptentive App Key and Signature on the mParticle website."
        private const val SIGNATURE_REQUIRED =
            "Apptentive App Signature is required. If you are migrating from a previous version, you may need to enter the new Apptentive App Key and Signature on the mParticle website."
        const val NAME = "Apptentive"
    }
}
