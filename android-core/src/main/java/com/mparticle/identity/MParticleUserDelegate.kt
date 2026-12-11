package com.mparticle.identity

import android.content.Context
import android.os.Build
import com.mparticle.MParticle
import com.mparticle.UserAttributeListenerType
import com.mparticle.audience.AudienceResponse
import com.mparticle.audience.AudienceTask
import com.mparticle.audience.BaseAudienceTask
import com.mparticle.consent.ConsentState
import com.mparticle.internal.AppStateManager
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.Constants
import com.mparticle.internal.Constants.MessageKey
import com.mparticle.internal.KitKatHelper
import com.mparticle.internal.KitManager
import com.mparticle.internal.Logger
import com.mparticle.internal.MPUtility
import com.mparticle.internal.MessageManager
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.ArrayList

/**
 * package-private
 */
internal open class MParticleUserDelegate internal constructor(
    private val mAppStateManager: AppStateManager?,
    private val mConfigManager: ConfigManager?,
    private val mMessageManager: MessageManager?,
    private val mKitManager: KitManager?,
) {
    open fun getUserAttributes(mpId: Long): Map<String, Any?>? = mMessageManager!!.getUserAttributes(null, mpId)

    open fun getUserAttributes(listener: UserAttributeListenerType?, mpId: Long): Map<String, Any?>? =
        mMessageManager!!.getUserAttributes(UserAttributeListenerWrapper(listener!!), mpId)

    open fun getUserIdentities(mpId: Long): Map<MParticle.IdentityType, String>? = mMessageManager!!.getUserIdentities(mpId)

    open fun setUserIdentity(id: String?, identityType: MParticle.IdentityType?, mpId: Long): Boolean = setUserIdentity(id, identityType, mpId, true)

    private fun setUserIdentity(id: String?, identityType: MParticle.IdentityType?, mpId: Long, notifyKitManager: Boolean): Boolean {
        if (identityType != null) {
            if (id == null) {
                Logger.debug("Removing User Identity type: ${identityType.name}")
            } else {
                Logger.debug("Setting User Identity type: ${identityType.name}")
            }

            if (!MPUtility.isEmpty(id) && id!!.length > Constants.LIMIT_ATTR_VALUE) {
                Logger.warning("User Identity value length exceeds limit. Will not set identity for type: ${identityType.name}")
                return false
            }

            var userIdentities = mMessageManager!!.getUserIdentityJson(mpId)
            var oldIdentity: JSONObject? = null
            try {
                var index = -1
                for (i in 0 until userIdentities!!.length()) {
                    if (identityType.value == userIdentities.getJSONObject(i).optInt(MessageKey.IDENTITY_NAME)) {
                        oldIdentity = userIdentities.getJSONObject(i)
                        index = i
                        break
                    }
                }

                var idChanged = true

                var newObject: JSONObject? = null
                if (id != null) {
                    newObject = JSONObject()
                    newObject.put(MessageKey.IDENTITY_NAME, identityType.value)
                    newObject.put(MessageKey.IDENTITY_VALUE, id)
                    if (oldIdentity != null) {
                        idChanged = id != oldIdentity.optString(MessageKey.IDENTITY_VALUE)
                        newObject.put(
                            MessageKey.IDENTITY_DATE_FIRST_SEEN,
                            oldIdentity.optLong(MessageKey.IDENTITY_DATE_FIRST_SEEN, System.currentTimeMillis()),
                        )
                        newObject.put(MessageKey.IDENTITY_FIRST_SEEN, false)
                        userIdentities.put(index, newObject)
                    } else {
                        newObject.put(MessageKey.IDENTITY_DATE_FIRST_SEEN, System.currentTimeMillis())
                        newObject.put(MessageKey.IDENTITY_FIRST_SEEN, true)
                        userIdentities.put(newObject)
                    }
                } else {
                    if (oldIdentity == null || index < 0) {
                        Logger.debug("Attempted to remove ID type that didn't exist: ${identityType.name}")
                        return false
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                        KitKatHelper.remove(userIdentities, index)
                    } else {
                        val newIdentities = JSONArray()
                        for (i in 0 until userIdentities.length()) {
                            if (i != index) {
                                newIdentities.put(userIdentities.get(i))
                            }
                        }
                        userIdentities = newIdentities
                    }
                }
                if (idChanged) {
                    mMessageManager.logUserIdentityChangeMessage(newObject, oldIdentity, userIdentities, mpId)
                }

                if (notifyKitManager) {
                    notifyKitUserIdentity(id, identityType)
                }
                return true
            } catch (e: JSONException) {
                Logger.error("Error setting identity for type: ${identityType.name}")
            }
        }
        return false
    }

    private fun notifyKitUserIdentity(id: String?, identityType: MParticle.IdentityType) {
        if (id == null) {
            mKitManager?.removeUserIdentity(identityType)
        } else {
            mKitManager?.setUserIdentity(id, identityType)
        }
    }

    private fun persistUserIdentities(identities: Map<MParticle.IdentityType, String?>?, mpid: Long): List<Pair<MParticle.IdentityType, String?>> {
        if (identities == null) {
            return emptyList()
        }
        val persisted = ArrayList<Pair<MParticle.IdentityType, String?>>(identities.size)
        if (identities.containsKey(MParticle.IdentityType.CustomerId)) {
            val value = identities[MParticle.IdentityType.CustomerId]
            if (setUserIdentity(value, MParticle.IdentityType.CustomerId, mpid, false)) {
                persisted.add(MParticle.IdentityType.CustomerId to value)
            }
        }
        if (identities.containsKey(MParticle.IdentityType.Email)) {
            val value = identities[MParticle.IdentityType.Email]
            if (setUserIdentity(value, MParticle.IdentityType.Email, mpid, false)) {
                persisted.add(MParticle.IdentityType.Email to value)
            }
        }
        for ((identityType, value) in identities) {
            if (identityType != MParticle.IdentityType.CustomerId && identityType != MParticle.IdentityType.Email) {
                if (setUserIdentity(value, identityType, mpid, false)) {
                    persisted.add(identityType to value)
                }
            }
        }
        return persisted
    }

    open fun setUserAttribute(key: String?, value: Any?, userMpId: Long): Boolean = setUserAttribute(key, value, userMpId, false)

    /**
     * setUserAttributes is an asynchronous method, and should normally be run as such. In certain
     * cases, like when an IdentityApiRequest has copyUserAttributes set to true, we need to set the
     * user attributes on the new user synchronously, and only then should we use this flag
     */
    open fun setUserAttribute(key: String?, value: Any?, userMpId: Long, synchronously: Boolean): Boolean {
        if (mConfigManager!!.isEnabled) {
            mAppStateManager!!.ensureActiveSession()
            if (MPUtility.isEmpty(key)) {
                Logger.warning("Error while setting user attribute - called with null key. This is a no-op.")
                return false
            }
            if (key!!.length > Constants.LIMIT_ATTR_KEY) {
                Logger.warning(
                    "Error while setting user attribute - attribute keys cannot be longer than " +
                        "${Constants.LIMIT_ATTR_KEY} characters. Attribute not set: $key",
                )
                return false
            }

            if (value is List<*>) {
                val values = value
                val clonedList: MutableList<String> = ArrayList()
                try {
                    var totalLength = 0
                    for (i in values.indices) {
                        totalLength += values[i]!!.toString().length
                        if (totalLength > Constants.LIMIT_ATTR_VALUE) {
                            Logger.warning(
                                "Error while setting user attribute - attribute lists cannot contain values of " +
                                    "combined length greater than ${Constants.LIMIT_ATTR_VALUE} characters. Attribute not set.",
                            )
                            return false
                        } else {
                            clonedList.add(values[i]!!.toString())
                        }
                    }
                    Logger.debug("Setting user attribute list: $key with values: $values")
                    mMessageManager!!.setUserAttribute(key, clonedList, userMpId, synchronously)
                    mKitManager!!.setUserAttributeList(key, clonedList, userMpId)
                } catch (e: Exception) {
                    Logger.warning("Error while setting user attribute - $e")
                    return false
                }
            } else {
                var stringValue: String? = null
                if (value != null) {
                    stringValue = value.toString()
                    if (stringValue.length > Constants.LIMIT_ATTR_VALUE) {
                        Logger.warning(
                            "Error while setting user attribute - attribute values cannot be longer than " +
                                "${Constants.LIMIT_ATTR_VALUE} characters. Attribute not set.",
                        )
                        return false
                    }
                    Logger.debug("Setting user attribute: $key with value: $stringValue")
                    mMessageManager!!.setUserAttribute(key, stringValue, userMpId, synchronously)
                    mKitManager!!.setUserAttribute(key, stringValue, userMpId)
                } else {
                    Logger.debug("Setting user tag: $key")
                    mMessageManager!!.setUserAttribute(key, stringValue, userMpId, synchronously)
                    mKitManager!!.setUserTag(key, userMpId)
                }
            }
            return true
        }
        return false
    }

    open fun setUserAttributeList(key: String?, value: Any?, userMpId: Long): Boolean {
        if (value == null) {
            Logger.warning("setUserAttributeList called with a null list, this is a no-op.")
            return false
        }
        return setUserAttribute(key, value, userMpId)
    }

    open fun incrementUserAttribute(key: String?, value: Number?, userMpId: Long): Boolean {
        if (key == null) {
            Logger.warning("incrementUserAttribute called with a null key. Ignoring...")
            return false
        }
        Logger.debug("Incrementing user attribute: $key with value $value")
        mMessageManager!!.incrementUserAttribute(key, value, userMpId)
        return true
    }

    open fun removeUserAttribute(key: String?, userMpId: Long): Boolean {
        if (MPUtility.isEmpty(key)) {
            Logger.debug("removeUserAttribute called with an empty key.")
            return false
        }
        Logger.debug("Removing user attribute: \"$key\" for mpId: $userMpId")
        mMessageManager!!.removeUserAttribute(key, userMpId)
        mKitManager!!.removeUserAttribute(key, userMpId)
        return true
    }

    open fun setUser(
        context: Context?,
        previousMpid: Long,
        newMpid: Long,
        identities: Map<MParticle.IdentityType, String?>?,
        isLoggedIn: Boolean,
    ): Boolean = setUser(context, previousMpid, newMpid, identities, isLoggedIn, null)

    open fun setUser(
        context: Context?,
        previousMpid: Long,
        newMpid: Long,
        identities: Map<MParticle.IdentityType, String?>?,
        isLoggedIn: Boolean,
        beforeUserIdentities: Runnable?,
    ): Boolean {
        // if the mpid remains equal to the temporary_mpid, as the case could be when a network request fails
        // or on startup, then there is no reason to do anything
        if (newMpid == Constants.TEMPORARY_MPID) {
            setUserIdentities(this, identities, newMpid)
            return false
        }
        if (beforeUserIdentities != null) {
            val persistedIdentities = persistUserIdentities(identities, newMpid)
            mConfigManager!!.mergeUserConfigs(Constants.TEMPORARY_MPID, newMpid)
            mMessageManager!!.mParticleDBManager!!.updateMpId(Constants.TEMPORARY_MPID, newMpid)
            mConfigManager.deleteUserStorage(Constants.TEMPORARY_MPID)
            mConfigManager.setMpid(newMpid, isLoggedIn)
            beforeUserIdentities.run()
            for ((identityType, value) in persistedIdentities) {
                notifyKitUserIdentity(value, identityType)
            }
            return true
        }
        setUserIdentities(this, identities, newMpid)
        mConfigManager!!.mergeUserConfigs(Constants.TEMPORARY_MPID, newMpid)
        mMessageManager!!.mParticleDBManager!!.updateMpId(Constants.TEMPORARY_MPID, newMpid)
        mConfigManager.deleteUserStorage(Constants.TEMPORARY_MPID)
        mConfigManager.setMpid(newMpid, isLoggedIn)
        return true
    }

    open fun getConsentState(mpid: Long): ConsentState = mConfigManager!!.getEffectiveConsentState(mpid)

    open fun setConsentState(state: ConsentState?, mpid: Long) {
        val oldState = getConsentState(mpid)
        mConfigManager!!.setConsentState(state, mpid)
        if (mConfigManager.isDeviceBasedConsentEnabled) {
            mConfigManager.setDeviceConsentState(state)
        }
        val newState = getConsentState(mpid)
        mKitManager!!.onConsentStateUpdated(oldState, newState, mpid)
    }

    open fun isLoggedIn(mpid: Long): Boolean = mConfigManager!!.getUserStorage(mpid).isLoggedIn

    open fun getFirstSeenTime(mpid: Long): Long = mConfigManager!!.getUserStorage(mpid).firstSeenTime!!

    open fun getLastSeenTime(mpid: Long): Long = if (mpid == mConfigManager!!.mpid) {
        System.currentTimeMillis()
    } else {
        mConfigManager.getUserStorage(mpid).lastSeenTime!!
    }

    open fun getUserAudiences(mpId: Long): AudienceTask<AudienceResponse> {
        val uploadHandler = mMessageManager?.mUploadHandler
        return if (uploadHandler != null) {
            uploadHandler.fetchUserAudiences(mpId)
        } else {
            val task = BaseAudienceTask()
            task.setFailed(
                AudienceResponse(
                    IdentityApi.UNKNOWN_ERROR,
                    "Error while fetching user audiences",
                ),
            )
            task
        }
    }

    companion object {
        @JvmStatic
        fun setUserIdentities(userDelegate: MParticleUserDelegate, identities: Map<MParticle.IdentityType, String?>?, mpid: Long) {
            if (identities != null) {
                // some legacy consumers of Identity (kits) require customer ID first
                // this is a mitigation for those that have not adopted the new Identity API interfaces.
                if (identities.containsKey(MParticle.IdentityType.CustomerId)) {
                    userDelegate.setUserIdentity(
                        identities[MParticle.IdentityType.CustomerId],
                        MParticle.IdentityType.CustomerId,
                        mpid,
                    )
                }
                if (identities.containsKey(MParticle.IdentityType.Email)) {
                    userDelegate.setUserIdentity(
                        identities[MParticle.IdentityType.Email],
                        MParticle.IdentityType.Email,
                        mpid,
                    )
                }

                for ((identityType, value) in identities) {
                    if (identityType != MParticle.IdentityType.CustomerId && identityType != MParticle.IdentityType.Email) {
                        userDelegate.setUserIdentity(value, identityType, mpid)
                    }
                }
            }
        }
    }
}
