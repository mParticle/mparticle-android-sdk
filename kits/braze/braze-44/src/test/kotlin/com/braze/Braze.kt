package com.braze

import android.content.Context
import com.braze.configuration.BrazeConfig
import com.braze.events.IValueCallback
import com.braze.models.outgoing.BrazeProperties
import com.braze.models.recommended.ecommerce.EcommerceEvent
import com.mparticle.kits.BrazePurchase
import java.math.BigDecimal

class Braze {
    var registeredPushToken: String? = null

    fun changeUser(userId: String) {
        currentUser.userId = userId
    }

    fun getCurrentUser(): BrazeUser = Companion.currentUser

    fun getCustomAttributeArray(): java.util.HashMap<String, MutableList<String>> = Companion.currentUser.getCustomAttribute()

    fun getCurrentUser(callback: IValueCallback<BrazeUser>) {
        if (failCurrentUserLookup) {
            callback.onError()
        } else {
            callback.onSuccess(currentUser)
        }
    }

    fun logCustomEvent(
        key: String,
        brazeProperties: BrazeProperties,
    ) {
        events[key] = brazeProperties
    }

    fun logCustomEvent(key: String) {
        events[key] = BrazeProperties()
    }

    fun logPurchase(
        sku: String,
        currency: String,
        unitPrice: BigDecimal,
        quantity: Int,
        purchaseProperties: BrazeProperties,
    ) {
        purchases.add(BrazePurchase(sku, currency, unitPrice, quantity, purchaseProperties))
    }

    fun logEcommerceEvent(event: EcommerceEvent) {
        ecommerceEvents.add(event)
    }

    companion object {
        val purchases: MutableList<BrazePurchase> = ArrayList()
        val events: MutableMap<String, BrazeProperties> = HashMap()
        val ecommerceEvents: MutableList<EcommerceEvent> = ArrayList()

        fun clearPurchases() {
            purchases.clear()
        }

        fun clearEvents() {
            events.clear()
        }

        fun clearEcommerceEvents() {
            ecommerceEvents.clear()
        }

        val currentUser = BrazeUser()
        var failCurrentUserLookup = false

        @JvmStatic
        fun configure(
            context: Context?,
            config: BrazeConfig?,
        ) = true

        @JvmStatic
        fun getInstance(context: Context?): Braze = Braze()
    }
}
