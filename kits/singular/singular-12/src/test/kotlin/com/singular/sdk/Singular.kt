package com.singular.sdk

import org.json.JSONObject

object Singular {
    var acceptEventJson = false
    var acceptEvent = false
    var limitDataSharingValue: Boolean? = null
    var customUserIdValue: String? = null
    var lastEventCustomUserId: String? = null
    var unsetCustomUserIdCalls = 0

    @JvmStatic
    fun limitDataSharing(shouldLimitDataSharing: Boolean) {
        limitDataSharingValue = shouldLimitDataSharing
    }

    @JvmStatic
    fun setCustomUserId(customUserId: String) {
        customUserIdValue = customUserId
    }

    @JvmStatic
    fun unsetCustomUserId() {
        customUserIdValue = null
        unsetCustomUserIdCalls += 1
    }

    @JvmStatic
    fun event(eventName: String): Boolean {
        lastEventCustomUserId = customUserIdValue
        return acceptEvent
    }

    @JvmStatic
    fun eventJSON(
        eventName: String,
        args: JSONObject,
    ): Boolean {
        lastEventCustomUserId = customUserIdValue
        return acceptEventJson
    }
}
