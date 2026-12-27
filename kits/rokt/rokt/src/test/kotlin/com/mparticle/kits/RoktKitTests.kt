package com.mparticle.kits

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build.VERSION
import android.os.Build.VERSION_CODES
import com.mparticle.AttributionError
import com.mparticle.AttributionResult
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticleOptions
import com.mparticle.MParticleOptions.DataplanOptions
import com.mparticle.TypedUserAttributeListener
import com.mparticle.UserAttributeListenerType
import com.mparticle.WrapperSdk
import com.mparticle.WrapperSdkVersion
import com.mparticle.identity.IdentityApi
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.CoreCallbacks
import com.mparticle.internal.CoreCallbacks.KitListener
import com.mparticle.internal.Logger
import com.mparticle.internal.MPUtility
import com.mparticle.kits.mocks.MockKitConfiguration
import com.rokt.roktsdk.FulfillmentAttributes
import com.rokt.roktsdk.Rokt
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.logging.RoktLogLevel
import com.rokt.roktsdk.payment.PaymentExtension
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import org.mockito.Mockito.mock
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class RoktKitTests {
    private val context = mockk<Context>(relaxed = true)
    private lateinit var roktKit: RoktKit
    private val settings = HashMap<String, String>()
    private lateinit var kitManager: TestKitManager
    private var coreCallbacksEnabled: Boolean = true

    @Before
    @Throws(Exception::class)
    fun setUp() {
        coreCallbacksEnabled = true
        settings["application_id"] = TEST_APPLICATION_ID
        every { context.applicationContext } returns context
        roktKit = RoktKit()
        kitManager = TestKitManager()
        MParticle.setInstance(mock(MParticle::class.java))
        Mockito.`when`(MParticle.getInstance()?.Identity()).thenReturn(
            mock(
                IdentityApi::class.java,
            ),
        )
        val kitManager = KitManagerImpl(
            mock(
                Context::class.java,
            ),
            null,
            emptyCoreCallbacks,
            mock(MParticleOptions::class.java),
        )
        roktKit.kitManager = kitManager
        // roktKit.configuration = KitConfiguration.createKitConfiguration(JSONObject().put("id", "-1"))
    }

    @Test
    fun onMParticleApiCall_forwards_the_code_to_Rokt_logMParticleApiCall() {
        mockkObject(Rokt)
        every { Rokt.logMParticleApiCall(any()) } just runs

        roktKit.onMParticleApiCall("LOG_EVENT")

        verify { Rokt.logMParticleApiCall("LOG_EVENT") }
        unmockkObject(Rokt)
    }

    @Test
    fun identity_callbacks_resync_NoTargeting_for_the_user_they_switched_to() {
        mockkObject(RoktKitRequestHelper)
        every { RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(any()) } just runs
        val newUser = mockk<MParticleUser>(relaxed = true)
        val request = mockk<FilteredIdentityApiRequest>(relaxed = true)

        roktKit.onIdentifyCompleted(newUser, request)
        roktKit.onLoginCompleted(newUser, request)
        roktKit.onLogoutCompleted(newUser, request)
        roktKit.onModifyCompleted(newUser, request)

        verify(exactly = 4) { RoktKitRequestHelper.syncNoTargetingAfterIdentityChange(newUser) }
        unmockkObject(RoktKitRequestHelper)
    }

    @Test
    fun onKitDestroy_closes_Rokt_and_unregisters_the_kit_even_if_close_fails() {
        mockkObject(Rokt)
        every { Rokt.close() } throws IllegalStateException("Rokt not initialized")
        RoktKit.register(roktKit)

        roktKit.onKitDestroy()

        verify { Rokt.close() }
        assertNull(RoktKit.instance)
        unmockkObject(Rokt)
    }

    @Test
    fun onKitDestroy_closes_Rokt_and_clears_its_session() {
        mockkObject(Rokt)
        every { Rokt.close() } just runs
        every { Rokt.clearSession() } just runs

        roktKit.onKitDestroy()

        verifyOrder {
            Rokt.close()
            Rokt.clearSession()
        }
        unmockkObject(Rokt)
    }

    @Test
    fun clearSession_forwards_to_Rokt_clearSession() {
        mockkObject(Rokt)
        every { Rokt.clearSession() } just runs

        roktKit.clearSession()

        verify { Rokt.clearSession() }
        unmockkObject(Rokt)
    }

    @Test
    fun onKitDestroy_keeps_a_newer_registered_kit() {
        mockkObject(Rokt)
        every { Rokt.close() } just runs
        every { Rokt.clearSession() } just runs
        val newerKit = RoktKit()
        RoktKit.register(newerKit)

        roktKit.onKitDestroy()

        assertTrue(RoktKit.instance === newerKit)
        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_filters_out_null_user_attributes() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())

        // Include a null value and a non-null non-string value to verify toString() behavior
        val userAttributes = HashMap<String, Any?>()
        userAttributes["attr_non_null_string"] = "value"
        userAttributes["attr_null"] = null
        userAttributes["attr_non_string"] = 123
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)
        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("ShouldFilter").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("ShouldFilter_key_2").toString()
            jsonObject.put(filteredKey, 0)
            jsonObject.put(filteredKey2, 1)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }
        val json = JSONObject()
        json.put("ua", jsonObject)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "prepareFinalAttributes",
            FilteredMParticleUser::class.java,
            Map::class.java,
        )
        method.isAccessible = true

        val inputAttributes: Map<String, String> = emptyMap()
        val result = method.invoke(roktKit, mockFilterUser, inputAttributes) as Map<*, *>

        // Should include only non-null user attributes, and convert non-string values via toString()
        assertTrue(result.containsKey("attr_non_null_string"))
        assertEquals("value", result["attr_non_null_string"])

        assertFalse(result.containsKey("attr_null"))

        assertTrue(result.containsKey("attr_non_string"))
        assertEquals("123", result["attr_non_string"])
    }

    private fun prepareFinalAttributesWithProfile(
        profile: Map<String, Any?>,
        callAttributes: Map<String, String>,
    ): Map<*, *> {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(HashMap(profile))
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "prepareFinalAttributes",
            FilteredMParticleUser::class.java,
            Map::class.java,
        )
        method.isAccessible = true
        return method.invoke(roktKit, mockFilterUser, callAttributes) as Map<*, *>
    }

    @Test
    fun test_prepareFinalAttributes_doesNotCarryStoredPaymentAndOrderKeysIntoALaterCall() {
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
        // What an earlier kit version, or the app itself, left on the profile after a payment-page call.
        val profile = mapOf<String, Any?>(
            "firstname" to "Jane",
            "email" to "jane@example.com",
            "cart_value" to "42.00",
            "paymenttype" to "card",
            "Payment_Type" to "card",
            "payment-type" to "card",
            "PaymentType" to "card",
            "confirmationref" to "ORDER-1",
            "amount" to 19.99,
            "paymentServiceProvider.name" to "psp",
        )

        val paymentPage = prepareFinalAttributesWithProfile(
            profile,
            mapOf("paymenttype" to "wallet", "confirmationref" to "ORDER-2"),
        )
        assertEquals("wallet", paymentPage["paymenttype"])
        assertEquals("ORDER-2", paymentPage["confirmationref"])
        assertFalse(paymentPage.containsKey("Payment_Type"))
        assertFalse(paymentPage.containsKey("amount"))

        val nextPage = prepareFinalAttributesWithProfile(profile, mapOf("country" to "US"))
        for (key in listOf(
            "paymenttype",
            "Payment_Type",
            "payment-type",
            "PaymentType",
            "confirmationref",
            "amount",
            "paymentServiceProvider.name",
        )) {
            assertFalse("$key should not be carried over", nextPage.containsKey(key))
        }
        assertEquals("Jane", nextPage["firstname"])
        assertEquals("jane@example.com", nextPage["email"])
        assertEquals("42.00", nextPage["cart_value"])
        assertEquals("US", nextPage["country"])
    }

    @Test
    fun test_prepareFinalAttributes_doesNotCarryStoredKeysMappedToOrFromAPaymentKey() {
        val mapping = JSONArray()
            .put(JSONObject().put("map", "pmt").put("value", "paymenttype"))
            .put(JSONObject().put("map", "orderid").put("value", "order_ref_out"))
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(
            JSONObject()
                .put("as", JSONObject().put("placementAttributesMapping", mapping.toString()))
                .put("hs", JSONObject()),
        )

        val result = prepareFinalAttributesWithProfile(
            mapOf("pmt" to "card", "order_ref_out" to "ORDER-1", "firstname" to "Jane"),
            emptyMap(),
        )

        assertFalse(result.containsKey("pmt"))
        assertFalse(result.containsKey("order_ref_out"))
        assertEquals("Jane", result["firstname"])
    }

    @Test
    fun test_prepareFinalAttributes_doesNotCarryStoredKeysAtTheEndOfAMappingChain() {
        val mapping = JSONArray()
            .put(JSONObject().put("map", "paymenttype").put("value", "pay_alias"))
            .put(JSONObject().put("map", "pay_alias").put("value", "pay_out"))
            .put(JSONObject().put("map", "confirmationref").put("value", "a"))
            .put(JSONObject().put("map", "a").put("value", "b"))
            .put(JSONObject().put("map", "b").put("value", "c"))
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(
            JSONObject()
                .put("as", JSONObject().put("placementAttributesMapping", mapping.toString()))
                .put("hs", JSONObject()),
        )

        val result = prepareFinalAttributesWithProfile(
            mapOf(
                "pay_out" to "card",
                "pay-out" to "card",
                "PayOut" to "card",
                "pay_alias" to "card",
                "c" to "ORDER-1",
                "b" to "ORDER-1",
                "firstname" to "Jane",
            ),
            emptyMap(),
        )

        for (key in listOf("pay_out", "pay-out", "PayOut", "pay_alias", "c", "b")) {
            assertFalse("$key should not be carried over", result.containsKey(key))
        }
        assertEquals("Jane", result["firstname"])
    }

    @Test
    fun test_transactionScopedMappedNames_followsChainsInBothDirectionsAndStopsOnCycles() {
        val names = transactionScopedMappedNames(
            listOf(
                "paymenttype" to "pay_alias",
                "pay_alias" to "pay_out",
                "pay_out" to "pay_alias",
                "x" to "y",
                "y" to "order_id",
                "email" to "email_out",
                "paymenttype" to "",
            ),
        )

        assertTrue(names.containsAll(listOf("paymenttype", "payalias", "payout", "x", "y", "orderid")))
        assertFalse(names.contains("email"))
        assertFalse(names.contains("emailout"))
        assertFalse(names.contains(""))
        assertTrue(isTransactionScopedAttribute("Pay-Out", names))
        assertFalse(isTransactionScopedAttribute("email_out", names))
    }

    @Test
    fun test_isTransactionScopedAttribute_matchesListedKeysInAnyCaseOrSeparator() {
        for (key in listOf(
            "paymenttype",
            "payment_type",
            "PaymentType",
            "payment-type",
            "Payment Type",
            "CC_BIN",
            "last_4",
            "Confirmation-Number",
            "ORDER_ID",
            "conversionType",
            "paymentServiceProvider",
            "payment_service_provider.name",
        )) {
            assertTrue(key, isTransactionScopedAttribute(key))
        }
        for (key in listOf("email", "firstname", "cart_value", "country", "billingzipcode", "shippingcountry")) {
            assertFalse(key, isTransactionScopedAttribute(key))
        }
    }

    @Test
    fun test_prepareFinalAttributes_converts_large_double_without_scientific_notation() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        // Large Double value that would produce scientific notation with toString()
        userAttributes["large_double"] = 50352212112.0
        userAttributes["large_double_negative"] = -50352212112.0
        userAttributes["double_with_decimal"] = 123.456789
        userAttributes["double_zero"] = 0.0
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        // Act
        val inputAttributes: Map<String, String> = mapOf("initial_attr" to "initial_value")
        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = inputAttributes,
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured
        assertEquals("50352212112", capturedAttributes["large_double"])

        assertEquals("-50352212112", capturedAttributes["large_double_negative"])

        assertTrue(capturedAttributes.containsKey("double_with_decimal"))
        assertEquals("123.456789", capturedAttributes["double_with_decimal"])

        assertEquals("0.0", capturedAttributes["double_zero"])

        // Verify initial attributes are preserved
        assertEquals("initial_value", capturedAttributes["initial_attr"])

        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_converts_long_values() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        userAttributes["long_value"] = Long.MAX_VALUE // 9223372036854775807L
        userAttributes["long_negative"] = Long.MIN_VALUE // -9223372036854775808L
        userAttributes["long_zero"] = 0L
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        // Act
        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = emptyMap(),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured
        assertEquals("9223372036854775807", capturedAttributes["long_value"])
        assertEquals("-9223372036854775808", capturedAttributes["long_negative"])
        assertEquals("0", capturedAttributes["long_zero"])

        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_converts_int_values() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        userAttributes["int_value"] = Int.MAX_VALUE // 2147483647
        userAttributes["int_negative"] = Int.MIN_VALUE // -2147483648
        userAttributes["int_zero"] = 0
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        // Act
        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = emptyMap(),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured
        assertEquals("2147483647", capturedAttributes["int_value"])
        assertEquals("-2147483648", capturedAttributes["int_negative"])
        assertEquals("0", capturedAttributes["int_zero"])

        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_preserves_string_values() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        userAttributes["string_value"] = "test_string"
        userAttributes["string_with_numbers"] = "123abc456"
        userAttributes["empty_string"] = ""
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        // Act
        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = emptyMap(),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured
        assertEquals("test_string", capturedAttributes["string_value"])
        assertEquals("123abc456", capturedAttributes["string_with_numbers"])
        assertEquals("", capturedAttributes["empty_string"])

        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_handlesSameKeysInAttributesAndUserAttributes() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        userAttributes["attr_non_null_string"] = "value"
        userAttributes["attr_null"] = null
        userAttributes["attr_non_string"] = 123
        userAttributes["user_key"] = "1231545"
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)
        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("ShouldFilter").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("ShouldFilter_key_2").toString()
            jsonObject.put(filteredKey, 0)
            jsonObject.put(filteredKey2, 0)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }
        val json = JSONObject()
        json.put("ua", jsonObject)
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))
        val inputAttributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
            "user_key" to "2223333",
            "ShouldFilter" to "testData",
        )
        // Act
        roktKit.selectPlacements(
            viewName = "test",
            attributes = inputAttributes,
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured

        assertEquals(7, capturedAttributes.size)
        assertEquals("value", capturedAttributes["attr_non_null_string"])
        assertEquals("123", capturedAttributes["attr_non_string"])
        assertEquals("2223333", capturedAttributes["user_key"])
        assertEquals("value1", capturedAttributes["key1"])
        assertEquals("value2", capturedAttributes["key2"])
        assertEquals("value3", capturedAttributes["key3"])
        assertEquals("12345", capturedAttributes["mpid"])

        assertFalse(capturedAttributes.containsKey("ShouldFilter"))
        assertFalse(capturedAttributes.containsKey("ShouldFilter_key_2"))
        unmockkObject(Rokt)
    }

    @Test
    fun test_prepareFinalAttributes_includesAttributeWhenFilterValueIsTrue() {
        // Arrange
        mockkObject(Rokt)
        val capturedAttributesSlot = slot<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributesSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)

        val userAttributes = HashMap<String, Any?>()
        userAttributes["attr_non_null_string"] = "value"
        userAttributes["attr_null"] = null
        userAttributes["attr_non_string"] = 123
        userAttributes["user_key"] = "1231545"
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)
        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("ShouldFilter").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("ShouldFilter_key_2").toString()
            jsonObject.put(filteredKey, 1)
            jsonObject.put(filteredKey2, 0)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }
        val json = JSONObject()
        json.put("ua", jsonObject)
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))
        val inputAttributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
            "user_key" to "2223333",
            "ShouldFilter" to "testData",
        )
        // Act
        roktKit.selectPlacements(
            viewName = "test",
            attributes = inputAttributes,
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        // Assert
        val capturedAttributes = capturedAttributesSlot.captured

        assertEquals(8, capturedAttributes.size)
        assertEquals("value", capturedAttributes["attr_non_null_string"])
        assertEquals("123", capturedAttributes["attr_non_string"])
        assertEquals("2223333", capturedAttributes["user_key"])
        assertEquals("value1", capturedAttributes["key1"])
        assertEquals("value2", capturedAttributes["key2"])
        assertEquals("value3", capturedAttributes["key3"])
        assertEquals("12345", capturedAttributes["mpid"])

        assertTrue(capturedAttributes.containsKey("ShouldFilter"))
        assertFalse(capturedAttributes.containsKey("ShouldFilter_key_2"))
        unmockkObject(Rokt)
    }

    private inner class TestKitManager :
        KitManagerImpl(context, null, TestCoreCallbacks(), mock(MParticleOptions::class.java)) {
        var attributes = HashMap<String, String>()
        var result: AttributionResult? = null
        private var error: AttributionError? = null
        override fun getIntegrationAttributes(kitIntegration: KitIntegration): Map<String, String> = attributes

        override fun setIntegrationAttributes(
            kitIntegration: KitIntegration,
            integrationAttributes: Map<String, String>,
        ) {
            attributes = integrationAttributes as HashMap<String, String>
        }

        override fun onResult(result: AttributionResult) {
            this.result = result
        }

        override fun onError(error: AttributionError) {
            this.error = error
        }
    }

    private inner class TestKitConfiguration : KitConfiguration() {
        override fun getKitId(): Int = TEST_KIT_ID
    }

    private inner class TestMParticle : MParticle() {
        override fun Identity(): IdentityApi = mock(IdentityApi::class.java)
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_IS_Null() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
        assertEquals(3, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_Contain_value() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "TestEmail@gamil.com")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
        assertEquals(4, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
        assertTrue(result.containsKey("email"))
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_And_attributes_contains_same_key() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "TestEmail@gamil.com")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
            "email" to "abc@gmail.com",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
        assertEquals(4, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
        assertTrue(result.containsKey("email"))
        assertEquals(
            mapOf(
                "key1" to "value1",
                "key2" to "value2",
                "key3" to "value3",
                "email" to "abc@gmail.com",
            ),
            result,
        )
    }

    @Test
    fun testAddIdentityAttributes_bothNull() {
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, null, null) as Map<String, String>
        assertTrue(result.isEmpty())
    }

    @Test
    fun testAddIdentityAttributes_nullAttributes_validUser() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "TestEmail@gamil.com")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, null, mockFilterUser) as Map<String, String>
        assertEquals(1, result.size)
        assertEquals(mapOf("email" to "TestEmail@gamil.com"), result)
    }

    @Test
    fun testAddIdentityAttributes_nullUser_returnsSameAttributes() {
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, null) as Map<String, String>
        assertEquals(3, result.size)
        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_Contain_other() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "TestEmail@gamil.com")
        userIdentities.put(IdentityType.Other, "hashedEmail@123.com")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
        assertEquals(5, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
        assertTrue(result.containsKey("email"))
        assertTrue(result.containsKey("other"))
    }

    @Test
    fun test_addIdentityAttributes_When_caller_passes_email_and_emailsha256_caller_values_win() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "stale@example.com")
        userIdentities.put(IdentityType.CustomerId, "customer-1")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes = mutableMapOf("Email" to "fresh@example.com", "emailsha256" to "freshhash")
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>

        assertEquals("fresh@example.com", result["Email"])
        assertFalse(result.containsKey("email"))
        assertEquals("freshhash", result["emailsha256"])
        assertEquals("customer-1", result["customerid"])
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_Contain_phone_numbers_use_snake_case_keys() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.MobileNumber, "+13125551515")
        userIdentities.put(IdentityType.PhoneNumber2, "+13125551516")
        userIdentities.put(IdentityType.PhoneNumber3, "+13125551517")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, mutableMapOf<String, String>(), mockFilterUser) as Map<String, String>

        assertEquals(
            mapOf(
                "mobile_number" to "+13125551515",
                "phone_number_2" to "+13125551516",
                "phone_number_3" to "+13125551517",
            ),
            result,
        )
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_Other_map_To_Identity() {
        val result = addIdentityAttributesWithHashedEmailSetting(
            "Other",
            mapOf(IdentityType.Email to "TestEmail@gamil.com", IdentityType.Other to "hashedEmail@123.com"),
        )
        assertEquals(5, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
        assertTrue(result.containsKey("email"))
        assertEquals("hashedEmail@123.com", result["emailsha256"])
        assertFalse(result.containsKey("other"))
    }

    @Test
    fun test_addIdentityAttributes_When_hashedEmailSetting_isLowercase_map_To_emailsha256() {
        val result = addIdentityAttributesWithHashedEmailSetting(
            "other",
            mapOf(IdentityType.Other to "hashedEmail@123.com"),
        )

        assertEquals("hashedEmail@123.com", result["emailsha256"])
        assertFalse(result.containsKey("other"))
    }

    @Test
    fun test_addIdentityAttributes_When_hashedEmailSetting_isOther2_map_only_Other2_To_emailsha256() {
        val result = addIdentityAttributesWithHashedEmailSetting(
            "Other2",
            mapOf(IdentityType.Other to "otherValue", IdentityType.Other2 to "hashedEmail@123.com"),
        )

        assertEquals("hashedEmail@123.com", result["emailsha256"])
        assertEquals("otherValue", result["other"])
        assertFalse(result.containsKey("other2"))
    }

    @Test
    fun test_parseIdentityType_isCaseInsensitive_and_rejectsUnknown() {
        assertEquals(IdentityType.Other, RoktKitRequestHelper.parseIdentityType("Other"))
        assertEquals(IdentityType.Other, RoktKitRequestHelper.parseIdentityType("other"))
        assertEquals(IdentityType.Other10, RoktKitRequestHelper.parseIdentityType("OTHER10"))
        assertNull(RoktKitRequestHelper.parseIdentityType("Unknown"))
        assertNull(RoktKitRequestHelper.parseIdentityType(null))
    }

    private fun addIdentityAttributesWithHashedEmailSetting(
        setting: String,
        identities: Map<IdentityType, String>,
    ): Map<String, String> {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap(identities))
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val hashedField = RoktKit::class.java.getDeclaredField("hashedEmailUserIdentityType")
        hashedField.isAccessible = true
        hashedField.set(roktKit, setting)
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
    }

    @Test
    fun test_addIdentityAttributes_When_userIdentities_Unknown_map_To_Identity() {
        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities.put(IdentityType.Email, "TestEmail@gamil.com")
        userIdentities.put(IdentityType.Other, "hashedEmail@123.com")
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        val attributes: Map<String, String> = mapOf(
            "key1" to "value1",
            "key2" to "value2",
            "key3" to "value3",
        )
        val hashedField = RoktKit::class.java.getDeclaredField("hashedEmailUserIdentityType")
        hashedField.isAccessible = true
        hashedField.set(roktKit, "Unknown")
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "addIdentityAttributes",
            Map::class.java,
            FilteredMParticleUser::class.java,
        )
        method.isAccessible = true
        val result = method.invoke(roktKit, attributes, mockFilterUser) as Map<String, String>
        assertEquals(5, result.size)

        assertTrue(result.containsKey("key1"))
        assertTrue(result.containsKey("key2"))
        assertTrue(result.containsKey("key3"))
        assertTrue(result.containsKey("email"))
        assertTrue(result.containsKey("other"))
    }

    @Test
    fun testSetSdkWrapper_correctlySetsRoktFramework() {
        mockkObject(Rokt)
        every { Rokt.setFrameworkType(any(), any()) } just runs

        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperFlutter, "1.0.0"))
        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperSdkReactNative, "1.0.0"))
        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperSdkCordova, "1.0.0"))
        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperNone, "1.0.0"))
        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperXamarin, "1.0.0"))
        roktKit.setWrapperSdkVersion(WrapperSdkVersion(WrapperSdk.WrapperMaui, "5.0.0"))

        verifyOrder {
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.Flutter, "1.0.0")
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.ReactNative, "1.0.0")
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.Cordova, "1.0.0")
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.Android, "")
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.Android, "")
            Rokt.setFrameworkType(Rokt.SdkFrameworkType.Maui, "5.0.0")
        }

        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_ShowLoadingIndicator() = runTest {
        mockkObject(Rokt)
        val roktEvent = RoktEvent.ShowLoadingIndicator
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.ShowLoadingIndicator)
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_HideLoadingIndicator() = runTest {
        mockkObject(Rokt)
        val roktEvent = RoktEvent.HideLoadingIndicator
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.HideLoadingIndicator)
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_FirstPositiveEngagement() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-123"
        val roktEvent = RoktEvent.FirstPositiveEngagement(
            placementId,
            object : FulfillmentAttributes {
                override fun sendAttributes(attributes: Map<String, String>) {
                }
            },
        )
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(placementId, (result as RoktEvent.FirstPositiveEngagement).identifier)
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PositiveEngagement() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-456"
        val roktEvent = RoktEvent.PositiveEngagement(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PositiveEngagement(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_OfferEngagement() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-789"
        val roktEvent = RoktEvent.OfferEngagement(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.OfferEngagement(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_OpenUrl() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-url"
        val url = "https://example.com"
        val roktEvent = RoktEvent.OpenUrl(placementId, url)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.OpenUrl(placementId, url))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementClosed() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-closed"
        val roktEvent = RoktEvent.PlacementClosed(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementClosed(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementCompleted() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-completed"
        val roktEvent = RoktEvent.PlacementCompleted(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementCompleted(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementFailure() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-failure"
        val roktEvent = RoktEvent.PlacementFailure(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementFailure(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementInteractive() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-interactive"
        val roktEvent = RoktEvent.PlacementInteractive(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementInteractive(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementReady() = runTest {
        mockkObject(Rokt)
        val placementId = "test-placement-ready"
        val roktEvent = RoktEvent.PlacementReady(placementId)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementReady(placementId))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_InitComplete() = runTest {
        mockkObject(Rokt)
        val success = true
        val roktEvent = RoktEvent.InitComplete(success)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.InitComplete(success))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_CartItemInstantPurchase() = runTest {
        mockkObject(Rokt)
        val roktEvent = RoktEvent.CartItemInstantPurchase(
            identifier = "test-placement-purchase",
            cartItemId = "cart-item-123",
            catalogItemId = "catalog-item-456",
            currency = "USD",
            description = "Test product description",
            linkedProductId = "linked-product-789",
            totalPrice = 99.99,
            quantity = 2,
            unitPrice = 49.99,
        )
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(
            result,
            RoktEvent.CartItemInstantPurchase(
                identifier = "test-placement-purchase",
                cartItemId = "cart-item-123",
                catalogItemId = "catalog-item-456",
                currency = "USD",
                description = "Test product description",
                linkedProductId = "linked-product-789",
                totalPrice = 99.99,
                quantity = 2,
                unitPrice = 49.99,
            ),
        )
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_PlacementFailureWithNullId() = runTest {
        mockkObject(Rokt)
        val roktEvent = RoktEvent.PlacementFailure(null)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.PlacementFailure(null))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_InitCompleteWithFailure() = runTest {
        mockkObject(Rokt)
        val success = false
        val roktEvent = RoktEvent.InitComplete(success)
        every { Rokt.events(any()) } returns flowOf(roktEvent)

        val result = roktKit.events("").first()

        assertEquals(result, RoktEvent.InitComplete(success))
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_MultipleEventsInFlow() = runTest {
        mockkObject(Rokt)
        val events = listOf(
            RoktEvent.ShowLoadingIndicator,
            RoktEvent.HideLoadingIndicator,
            RoktEvent.InitComplete(true),
        )
        every { Rokt.events(any()) } returns flowOf(*events.toTypedArray())

        val results = roktKit.events("").toList()

        assertEquals(3, results.size)
        assertEquals(RoktEvent.ShowLoadingIndicator, results[0])
        assertEquals(RoktEvent.HideLoadingIndicator, results[1])
        assertEquals(RoktEvent.InitComplete(true), results[2])

        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_EmptyFlow() = runTest {
        mockkObject(Rokt)
        every { Rokt.events(any()) } returns flowOf()

        val results = roktKit.events("").toList()

        assertTrue(results.isEmpty())
        unmockkObject(Rokt)
    }

    @Test
    fun testRoktEvents_WithDifferentIdentifiers() = runTest {
        mockkObject(Rokt)
        val identifier1 = "test-identifier-1"
        val identifier2 = "test-identifier-2"

        every { Rokt.events(identifier1) } returns flowOf(RoktEvent.ShowLoadingIndicator)
        every { Rokt.events(identifier2) } returns flowOf(RoktEvent.HideLoadingIndicator)

        val result1 = roktKit.events(identifier1).first()
        val result2 = roktKit.events(identifier2).first()

        assertEquals(RoktEvent.ShowLoadingIndicator, result1)
        assertEquals(RoktEvent.HideLoadingIndicator, result2)

        verify { Rokt.events(identifier1) }
        verify { Rokt.events(identifier2) }

        unmockkObject(Rokt)
    }

    @Test
    fun testVerifyHashedEmail_removes_when_emailsha256_is_present() {
        val attributes = mutableMapOf(
            "email" to "user@example.com",
            "emailsha256" to "hashed_email_value",
            "other" to "Test",
        )
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "verifyHashedEmail",
            MutableMap::class.java,
        )
        method.isAccessible = true
        method.invoke(roktKit, attributes)

        assertFalse(attributes.containsKey("email"))
        assertEquals("hashed_email_value", attributes["emailsha256"])
        assertEquals("Test", attributes["other"])
    }

    @Test
    fun testVerifyHashedEmail_removes_when_neither_emailsha256_nor_other_is_present() {
        val attributes = mutableMapOf(
            "email" to "user@example.com",
        )

        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "verifyHashedEmail",
            MutableMap::class.java,
        )
        method.isAccessible = true
        method.invoke(roktKit, attributes)

        assertEquals("user@example.com", attributes["email"])
        assertFalse(attributes.containsKey("emailsha256"))
    }

    @Test
    fun testFilterAttributes() {
        // Create test attributes
        val attributes: Map<String, String> = mapOf(
            "ShouldFilter" to "shoudl_filter_value",
            "ShouldFilter_key_2" to "ShouldFilter_value",
            "allowed_key" to "allowed_value",
        )

        // Get the private filterAttributes method using reflection
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "filterAttributes",
            Map::class.java,
            KitConfiguration::class.java,
        )
        method.isAccessible = true

        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("ShouldFilter").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("ShouldFilter_key_2").toString()
            jsonObject.put(filteredKey, 0)
            jsonObject.put(filteredKey2, 0)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }

        val json = JSONObject()
        json.put("ua", jsonObject)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))

        // Invoke the method and get the result
        val result = method.invoke(roktKit, attributes, roktKit.configuration) as Map<String, String>

        // Verify the results
        assertEquals(1, result.size)

        assertFalse(result.containsKey("ShouldFilter"))
        assertFalse(result.containsKey("ShouldFilter_key_2"))
        assertTrue(result.containsKey("allowed_key"))
        assertEquals("allowed_value", result["allowed_key"])
    }

    @Test
    fun testFilterAttributes_When_kitConfig_User_Attributes_Filtering_IS_NULL() {
        // Create test attributes
        val attributes: Map<String, String> = mapOf(
            "filtered_key" to "filtered_value",
            "allowed_key" to "allowed_value",
            "another_allowed_key" to "another_allowed_value",
        )

        // Get the private filterAttributes method using reflection
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "filterAttributes",
            Map::class.java,
            KitConfiguration::class.java,
        )
        method.isAccessible = true

        val json = JSONObject()

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))

        // Invoke the method and get the result
        val result = method.invoke(roktKit, attributes, roktKit.configuration) as Map<String, String>

        assertEquals(3, result.size)

        assertTrue(result.containsKey("allowed_key"))
        assertTrue(result.containsKey("filtered_key"))
        assertTrue(result.containsKey("another_allowed_key"))
        assertEquals("another_allowed_value", result["another_allowed_key"])
    }

    @Test
    fun testFilterAttributes_When_Attributes_IS_Empty() {
        // Create test attributes
        val emptyAttributes: Map<String, String> = emptyMap()

        // Get the private filterAttributes method using reflection
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "filterAttributes",
            Map::class.java,
            KitConfiguration::class.java,
        )
        method.isAccessible = true

        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("filtered_key").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("allowed_key").toString()
            jsonObject.put(filteredKey, 0)
            jsonObject.put(filteredKey2, 1)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }

        val json = JSONObject()
        json.put("aaa", jsonObject)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))

        // Invoke the method and get the result
        val result = method.invoke(roktKit, emptyAttributes, roktKit.configuration) as Map<String, String>

        assertEquals(0, result.size)
    }

    @Test
    fun testFilterAttributes_Allows_Attributes_To_Be_Set_When_When_Filtered_User_Attributes_Differ() {
        // Create test attributes
        val attributes: Map<String, String> = mapOf(
            "filtered_key" to "filtered_value",
            "allowed_key" to "allowed_value",
            "another_allowed_key" to "another_allowed_value",
        )

        // Get the private filterAttributes method using reflection
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "filterAttributes",
            Map::class.java,
            KitConfiguration::class.java,
        )
        method.isAccessible = true

        // Set up the configuration with our test filters
        val jsonObject = JSONObject()
        try {
            val filteredKey: String = KitUtils.hashForFiltering("Test1").toString()
            val filteredKey2: String = KitUtils.hashForFiltering("Test2").toString()
            jsonObject.put(filteredKey, 0)
            jsonObject.put(filteredKey2, 1)
        } catch (e: Exception) {
            println("Exception occurred: ${e.message}")
        }

        val json = JSONObject()
        json.put("us", jsonObject)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", json))

        // Invoke the method and get the result
        val result = method.invoke(roktKit, attributes, roktKit.configuration) as Map<String, String>

        // Verify the results
        assertEquals(3, result.size)

        assertTrue(result.containsKey("filtered_key"))
        assertTrue(result.containsKey("allowed_key"))
        assertTrue(result.containsKey("another_allowed_key"))
        assertEquals("another_allowed_value", result["another_allowed_key"])
        assertEquals("filtered_value", result["filtered_key"])
        assertEquals("allowed_value", result["allowed_key"])
    }

    internal inner class TestCoreCallbacks : CoreCallbacks {
        override fun isBackgrounded(): Boolean = false
        override fun getUserBucket(): Int = 0
        override fun isEnabled(): Boolean = false
        override fun setIntegrationAttributes(kitId: Int, integrationAttributes: Map<String, String>) {}
        override fun getIntegrationAttributes(kitId: Int): Map<String, String>? = null
        override fun getCurrentActivity(): WeakReference<Activity>? = null
        override fun getLatestKitConfiguration(): JSONArray? = null
        override fun getDataplanOptions(): DataplanOptions? = null
        override fun isPushEnabled(): Boolean = false
        override fun getPushSenderId(): String? = null
        override fun getPushInstanceId(): String? = null
        override fun getLaunchUri(): Uri? = null
        override fun getLaunchAction(): String? = null
        override fun getKitListener(): KitListener = object : KitListener {
            override fun kitFound(kitId: Int) {}
            override fun kitConfigReceived(kitId: Int, configuration: String?) {}
            override fun kitExcluded(kitId: Int, reason: String?) {}
            override fun kitStarted(kitId: Int) {}
            override fun onKitApiCalled(kitId: Int, used: Boolean?, vararg objects: Any?) {
            }

            override fun onKitApiCalled(methodName: String?, kitId: Int, used: Boolean?, vararg objects: Any?) {
            }
        }
    }

    companion object {
        private const val TEST_APPLICATION_ID = "app-abcdef1234567890"
        private const val TEST_ATTRIBUTION_TOKEN = "srctok-abcdef1234567890"
        private const val TEST_DEEP_LINK = "https://www.example.com/product/abc123"
        private const val TEST_KIT_ID = 0x01

        /*
         * Test Helpers
         */
        @Throws(Exception::class)
        private fun setTestSdkVersion(sdkVersion: Int) {
            setFinalStatic(VERSION::class.java.getField("SDK_INT"), sdkVersion)
        }

        @Throws(Exception::class)
        private fun setFinalStatic(field: Field, newValue: Int) {
            field.isAccessible = true
            val getDeclaredFields0 = Class::class.java.getDeclaredMethod(
                "getDeclaredFields0",
                Boolean::class.javaPrimitiveType,
            )
            getDeclaredFields0.isAccessible = true
            val fields = getDeclaredFields0.invoke(Field::class.java, false) as Array<Field>
            var modifiersField: Field? = null
            for (each in fields) {
                if ("modifiers" == each.name) {
                    modifiersField = each
                    break
                }
            }
            modifiersField!!.isAccessible = true
            modifiersField.setInt(field, field.modifiers and Modifier.FINAL.inv())
            field[null] = newValue
        }
    }

    @Test
    fun test_prepareFinalAttributes_logs_event_without_custom_attributes() {
        val mParticleMock = MParticle.getInstance()!!
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "prepareFinalAttributes",
            FilteredMParticleUser::class.java,
            Map::class.java,
        )
        method.isAccessible = true

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(9876L)
        val userAttributes = hashMapOf<String, Any?>("user_key" to "user_val")
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
        val attributes: Map<String, String> = mapOf("attr1" to "val1")

        method.invoke(roktKit, mockFilterUser, attributes)

        val eventCaptor = ArgumentCaptor.forClass(MPEvent::class.java)
        Mockito.verify(mParticleMock).logEvent(eventCaptor.capture())

        val loggedEvent = eventCaptor.value
        assertEquals("selectPlacements", loggedEvent.eventName)
        assertEquals(MParticle.EventType.Other, loggedEvent.eventType)
        assertNull(loggedEvent.customAttributes)
    }

    @Test
    fun test_prepareFinalAttributes_sends_identities_to_rokt_and_leaves_them_out_of_the_logged_event() {
        val mParticleMock = MParticle.getInstance()!!
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "prepareFinalAttributes",
            FilteredMParticleUser::class.java,
            Map::class.java,
        )
        method.isAccessible = true

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        val userIdentities = HashMap<IdentityType, String>()
        userIdentities[IdentityType.Email] = "test@example.com"
        userIdentities[IdentityType.CustomerId] = "customer-123"
        userIdentities[IdentityType.MobileNumber] = "555-0100"
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
        Mockito.`when`(mockFilterUser.id).thenReturn(9876L)
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(hashMapOf<String, Any?>("user_key" to "user_val"))

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        @Suppress("UNCHECKED_CAST")
        val finalAttributes = method.invoke(roktKit, mockFilterUser, mapOf("attr1" to "val1")) as Map<String, String>

        // Rokt still receives the identities it is permitted to see.
        assertEquals("test@example.com", finalAttributes["email"])
        assertEquals("customer-123", finalAttributes["customerid"])
        assertEquals("555-0100", finalAttributes["mobile_number"])

        // The event core forwards to every other kit carries none of them.
        val eventCaptor = ArgumentCaptor.forClass(MPEvent::class.java)
        Mockito.verify(mParticleMock).logEvent(eventCaptor.capture())
        assertEquals("selectPlacements", eventCaptor.value.eventName)
        assertNull(eventCaptor.value.customAttributes)
    }

    @Test
    fun test_prepareFinalAttributes_sends_paypalpayerid_and_leaves_it_out_of_the_logged_event() {
        val mParticleMock = MParticle.getInstance()!!
        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "prepareFinalAttributes",
            FilteredMParticleUser::class.java,
            Map::class.java,
        )
        method.isAccessible = true

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(9876L)
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(HashMap<String, Any?>())

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
        val attributes: Map<String, String> = mapOf(
            "attr1" to "val1",
            "paypalpayerid" to "PAYERID123",
            "PayPalPayerID" to "PAYERID456",
        )

        @Suppress("UNCHECKED_CAST")
        val finalAttributes = method.invoke(roktKit, mockFilterUser, attributes) as Map<String, String>

        assertEquals("PAYERID123", finalAttributes["paypalpayerid"])
        assertEquals("PAYERID456", finalAttributes["PayPalPayerID"])

        val eventCaptor = ArgumentCaptor.forClass(MPEvent::class.java)
        Mockito.verify(mParticleMock).logEvent(eventCaptor.capture())
        assertNull(eventCaptor.value.customAttributes)
    }

    @Test
    fun testRegisterPaymentExtensionPassesStripeKeyFromKitConfiguration() {
        val paymentExtension = mock(PaymentExtension::class.java)
        var registrationConfig: Map<*, *>? = null
        Mockito.`when`(paymentExtension.id).thenReturn("capturing-payment-extension")
        Mockito.doAnswer {
            registrationConfig = it.arguments[0] as Map<*, *>
            true
        }.`when`(paymentExtension).onRegister(Mockito.anyMap())
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(
            JSONObject()
                .put("as", JSONObject().put("stripePublishableKey", "pk_test_123"))
                .put("hs", JSONObject()),
        )

        val result = roktKit.registerPaymentExtension(paymentExtension)

        assertTrue(result)
        assertEquals(mapOf("stripeKey" to "pk_test_123"), registrationConfig)
    }

    @Test
    fun testRegisterPaymentExtensionPassesEmptyConfigWhenStripeKeyAbsent() {
        val paymentExtension = mock(PaymentExtension::class.java)
        var registrationConfig: Map<*, *>? = null
        Mockito.`when`(paymentExtension.id).thenReturn("capturing-payment-extension")
        Mockito.doAnswer {
            registrationConfig = it.arguments[0] as Map<*, *>
            false
        }.`when`(paymentExtension).onRegister(Mockito.anyMap())
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        val result = roktKit.registerPaymentExtension(paymentExtension)

        assertFalse(result)
        assertTrue(registrationConfig?.isEmpty() == true)
    }

    @Test
    fun testSelectShoppableAdsInvokesRoktAndLogsEvent() {
        mockkObject(Rokt)
        try {
            val capturedAttributesSlot = slot<Map<String, String>>()
            every {
                Rokt.selectPlacements(
                    any<String>(),
                    capture(capturedAttributesSlot),
                    isNull(),
                    isNull(),
                    isNull(),
                    any(),
                    isNull(),
                )
            } just runs

            val mockFilterUser = mock(FilteredMParticleUser::class.java)
            val userIdentities = HashMap<IdentityType, String>()
            userIdentities[IdentityType.Email] = "test@example.com"
            Mockito.`when`(mockFilterUser.userIdentities).thenReturn(userIdentities)
            Mockito.`when`(mockFilterUser.id).thenReturn(9876L)
            val userAttributes = HashMap<String, Any>()
            userAttributes["user_key"] = "user_val"
            Mockito.`when`(mockFilterUser.userAttributes).thenReturn(userAttributes)
            roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
            val config = RoktConfig.Builder().colorMode(RoktConfig.ColorMode.DARK).build()

            roktKit.selectShoppableAds(
                viewName = "ShopView",
                attributes = mapOf("attr1" to "val1"),
                filterUser = mockFilterUser,
                roktConfig = config,
            )

            assertEquals(
                mapOf(
                    "user_key" to "user_val",
                    "attr1" to "val1",
                    "mpid" to "9876",
                    "email" to "test@example.com",
                    "adsExperience" to "shoppable",
                ),
                capturedAttributesSlot.captured,
            )

            val eventCaptor = ArgumentCaptor.forClass(MPEvent::class.java)
            Mockito.verify(MParticle.getInstance()!!).logEvent(eventCaptor.capture())
            val loggedEvent = eventCaptor.value
            assertEquals("selectShoppableAds", loggedEvent.eventName)
            assertEquals(MParticle.EventType.Other, loggedEvent.eventType)
            assertNull(loggedEvent.customAttributes)
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun test_execute_logsMPEventWhenMParticleInstanceIsNull() {
        // Arrange
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                any<Map<String, String>>(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockFilterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(mockFilterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(mockFilterUser.id).thenReturn(12345L)
        Mockito.`when`(mockFilterUser.userAttributes).thenReturn(HashMap<String, Any?>())

        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

        val testAttributes = mapOf("key1" to "value1")

        // Set MParticle instance to null
        MParticle.setInstance(null)

        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = testAttributes,
            placeHolders = null,
            fontTypefaces = null,
            filterUser = mockFilterUser,
            roktConfig = null,
            placementOptions = null,
        )

        verify(exactly = 1) {
            Rokt.selectPlacements(
                any<String>(),
                any<Map<String, String>>(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        }

        unmockkObject(Rokt)
    }

    @Test
    fun testSetSession_delegatesToRoktSdk() {
        mockkObject(Rokt)
        every { Rokt.setSession(any()) } just runs

        roktKit.setSession(com.mparticle.rokt.RoktSession("sid", "jwt", 123L))

        verify {
            Rokt.setSession(
                match {
                    it.sessionId == "sid" && it.sessionToken == "jwt" && it.expiresAt == 123L
                },
            )
        }
        verify(exactly = 0) { Rokt.setSessionId(any()) }
        unmockkObject(Rokt)
    }

    @Test
    fun testSetSession_blankTokenIsIgnored() {
        mockkObject(Rokt)

        roktKit.setSession(com.mparticle.rokt.RoktSession("sid", "  "))

        verify(exactly = 0) { Rokt.setSession(any()) }
        verify(exactly = 0) { Rokt.setSessionId(any()) }
        unmockkObject(Rokt)
    }

    @Test
    fun testSetSession_blankIdIsIgnored() {
        mockkObject(Rokt)

        roktKit.setSession(com.mparticle.rokt.RoktSession("  ", "jwt"))

        verify(exactly = 0) { Rokt.setSession(any()) }
        verify(exactly = 0) { Rokt.setSessionId(any()) }
        unmockkObject(Rokt)
    }

    @Test
    fun testGetSession_mapsValueFromRoktSdk() {
        mockkObject(Rokt)
        every { Rokt.getSession() } returns com.rokt.roktsdk.RoktSession("sid", "jwt", 456L)

        val result = roktKit.getSession()

        assertEquals("sid", result?.sessionId)
        assertEquals("jwt", result?.sessionToken)
        assertEquals(456L, result?.expiresAt)
        verify { Rokt.getSession() }
        unmockkObject(Rokt)
    }

    @Test
    fun testGetSession_whenNativeSessionIsAbsent_returnsNull() {
        mockkObject(Rokt)
        every { Rokt.getSession() } returns null

        val result = roktKit.getSession()

        assertNull(result)
        verify { Rokt.getSession() }
        unmockkObject(Rokt)
    }

    @Test
    fun testSetSessionId_delegatesToRoktSdk() {
        mockkObject(Rokt)
        every { Rokt.setSessionId(any()) } just runs

        roktKit.setSessionId("test-session-id")

        verify { Rokt.setSessionId("test-session-id") }
        unmockkObject(Rokt)
    }

    @Test
    fun testGetSessionId_returnsValueFromRoktSdk() {
        mockkObject(Rokt)
        every { Rokt.getSessionId() } returns "expected-session-id"

        val result = roktKit.getSessionId()

        assertEquals("expected-session-id", result)
        verify { Rokt.getSessionId() }
        unmockkObject(Rokt)
    }

    private var emptyCoreCallbacks: CoreCallbacks = object : CoreCallbacks {
        var activity = Activity()
        override fun isBackgrounded(): Boolean = false

        override fun getUserBucket(): Int = 0

        override fun isEnabled(): Boolean = coreCallbacksEnabled

        override fun setIntegrationAttributes(kitId: Int, integrationAttributes: Map<String, String>) {}

        override fun getIntegrationAttributes(i: Int): Map<String, String>? = null

        override fun getCurrentActivity(): WeakReference<Activity> = WeakReference(activity)

        override fun getLatestKitConfiguration(): JSONArray? = null

        override fun getDataplanOptions(): DataplanOptions? = null

        override fun isPushEnabled(): Boolean = false

        override fun getPushSenderId(): String? = null

        override fun getPushInstanceId(): String? = null

        override fun getLaunchUri(): Uri? = null

        override fun getLaunchAction(): String? = null

        override fun getKitListener(): KitListener = object : KitListener {
            override fun kitFound(kitId: Int) {}
            override fun kitConfigReceived(kitId: Int, configuration: String?) {}
            override fun kitExcluded(kitId: Int, reason: String?) {}
            override fun kitStarted(kitId: Int) {}
            override fun onKitApiCalled(kitId: Int, used: Boolean?, vararg objects: Any?) {}
            override fun onKitApiCalled(methodName: String?, kitId: Int, used: Boolean?, vararg objects: Any?) {}
        }
    }

    @Test
    fun testLogLevelMapping_VERBOSE() {
        // Arrange
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true

        // Act & Assert
        assertEquals(RoktLogLevel.VERBOSE, method.invoke(roktKit, MParticle.LogLevel.VERBOSE))
    }

    @Test
    fun testLogLevelMapping_DEBUG() {
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true
        assertEquals(RoktLogLevel.DEBUG, method.invoke(roktKit, MParticle.LogLevel.DEBUG))
    }

    @Test
    fun testLogLevelMapping_INFO() {
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true
        assertEquals(RoktLogLevel.INFO, method.invoke(roktKit, MParticle.LogLevel.INFO))
    }

    @Test
    fun testLogLevelMapping_WARNING() {
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true
        assertEquals(RoktLogLevel.WARNING, method.invoke(roktKit, MParticle.LogLevel.WARNING))
    }

    @Test
    fun testLogLevelMapping_ERROR() {
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true
        assertEquals(RoktLogLevel.ERROR, method.invoke(roktKit, MParticle.LogLevel.ERROR))
    }

    @Test
    fun testLogLevelMapping_NONE() {
        val method = RoktKit::class.java.getDeclaredMethod(
            "toRoktLogLevel",
            MParticle.LogLevel::class.java,
        )
        method.isAccessible = true
        assertEquals(RoktLogLevel.NONE, method.invoke(roktKit, MParticle.LogLevel.NONE))
    }

    @Test
    fun resolveRoktLogLevel_clampsVerboseAndDebugToNoneInProductionAndAllowsInDevelopment() {
        val mp = MParticle.getInstance()!!
        try {
            Mockito.`when`(mp.environment).thenReturn(MParticle.Environment.Production)

            Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, true)
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.VERBOSE, true)
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.INFO, true)
            assertEquals(RoktLogLevel.INFO, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.WARNING, true)
            assertEquals(RoktLogLevel.WARNING, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.ERROR, true)
            assertEquals(RoktLogLevel.ERROR, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.NONE, true)
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())

            Mockito.`when`(mp.environment).thenReturn(MParticle.Environment.Development)

            Logger.setMinLogLevel(MParticle.LogLevel.VERBOSE, true)
            assertEquals(RoktLogLevel.VERBOSE, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
            assertEquals(RoktLogLevel.DEBUG, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.INFO, true)
            assertEquals(RoktLogLevel.INFO, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.WARNING, true)
            assertEquals(RoktLogLevel.WARNING, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.ERROR, true)
            assertEquals(RoktLogLevel.ERROR, roktKit.resolveRoktLogLevel())

            Logger.setMinLogLevel(MParticle.LogLevel.NONE, true)
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())
        } finally {
            Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        }
    }

    @Test
    fun resolveRoktLogLevel_fallsBackToMPUtilityWhenMParticleEnvironmentIsNull() {
        val previousInstance = MParticle.getInstance()
        try {
            mockkStatic(MPUtility::class)
            MParticle.setInstance(null)
            Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)

            every { MPUtility.isDevEnv() } returns false
            assertEquals(RoktLogLevel.NONE, roktKit.resolveRoktLogLevel())

            every { MPUtility.isDevEnv() } returns true
            assertEquals(RoktLogLevel.DEBUG, roktKit.resolveRoktLogLevel())
        } finally {
            MParticle.setInstance(previousInstance)
            unmockkStatic(MPUtility::class)
            Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        }
    }

    private fun verifyOnKitCreateSetsLogLevelBeforeInit(
        environment: MParticle.Environment,
        minLogLevel: MParticle.LogLevel,
        expectedRoktLogLevel: RoktLogLevel,
        wrapperSetBeforeStart: WrapperSdkVersion? = null,
        expectedFrameworkType: Rokt.SdkFrameworkType? = null,
        expectedFrameworkVersion: String = "",
    ) {
        val mp = MParticle.getInstance()!!
        val mockApp = mockk<Application>(relaxed = true)
        val mockPm = mockk<PackageManager>(relaxed = true)
        val pkgInfo = PackageInfo().apply { versionName = "1.0.0" }
        every { mockApp.applicationContext } returns mockApp
        every { mockApp.packageName } returns "com.example.test"
        every { mockApp.packageManager } returns mockPm
        if (VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
            every {
                mockPm.getPackageInfo("com.example.test", any<PackageManager.PackageInfoFlags>())
            } returns pkgInfo
        } else {
            @Suppress("DEPRECATION")
            every { mockPm.getPackageInfo("com.example.test", 0) } returns pkgInfo
        }
        roktKit.kitManager = KitManagerImpl(
            mockApp,
            null,
            emptyCoreCallbacks,
            mock(MParticleOptions::class.java),
        )
        try {
            mockkObject(Rokt)
            mockkStatic(Rokt::class)
            every { Rokt.setLogLevel(any()) } just runs
            every { Rokt.setFrameworkType(any(), any()) } just runs
            Mockito.`when`(mp.wrapperSdkVersion).thenReturn(wrapperSetBeforeStart)
            every {
                Rokt.init(
                    roktTagId = any(),
                    appVersion = any(),
                    application = any<Application>(),
                    fontPostScriptNames = any(),
                    fontFilePathMap = any(),
                    mParticleSdkVersion = any(),
                    mParticleKitVersion = any(),
                )
            } just runs

            Mockito.`when`(mp.environment).thenReturn(environment)
            Logger.setMinLogLevel(minLogLevel, true)
            roktKit.onKitCreate(mapOf(RoktKit.ROKT_ACCOUNT_ID to "test-account"), mockApp)

            verify(exactly = 1) { Rokt.setLogLevel(any()) }
            if (expectedFrameworkType == null) {
                verify(exactly = 0) { Rokt.setFrameworkType(any(), any()) }
            }
            verifyOrder {
                Rokt.setLogLevel(expectedRoktLogLevel)
                expectedFrameworkType?.let { Rokt.setFrameworkType(it, expectedFrameworkVersion) }
                Rokt.init(
                    roktTagId = "test-account",
                    appVersion = "1.0.0",
                    application = mockApp,
                    fontPostScriptNames = any(),
                    fontFilePathMap = any(),
                    mParticleSdkVersion = any(),
                    mParticleKitVersion = any(),
                )
            }
        } finally {
            unmockkStatic(Rokt::class)
            unmockkObject(Rokt)
            RoktKit.unregister(roktKit)
            Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        }
    }

    @Test
    fun onKitCreate_setsNoneLogLevelBeforeRoktInitInProduction() {
        verifyOnKitCreateSetsLogLevelBeforeInit(
            environment = MParticle.Environment.Production,
            minLogLevel = Logger.DEFAULT_MIN_LOG_LEVEL,
            expectedRoktLogLevel = RoktLogLevel.NONE,
        )
    }

    @Test
    fun onKitCreate_setsDebugLogLevelBeforeRoktInitInDevelopment() {
        verifyOnKitCreateSetsLogLevelBeforeInit(
            environment = MParticle.Environment.Development,
            minLogLevel = MParticle.LogLevel.DEBUG,
            expectedRoktLogLevel = RoktLogLevel.DEBUG,
        )
    }

    @Test
    fun onKitCreate_appliesAWrapperSetBeforeTheKitStarted() {
        verifyOnKitCreateSetsLogLevelBeforeInit(
            environment = MParticle.Environment.Production,
            minLogLevel = Logger.DEFAULT_MIN_LOG_LEVEL,
            expectedRoktLogLevel = RoktLogLevel.NONE,
            wrapperSetBeforeStart = WrapperSdkVersion(WrapperSdk.WrapperFlutter, "2.3.1"),
            expectedFrameworkType = Rokt.SdkFrameworkType.Flutter,
            expectedFrameworkVersion = "2.3.1",
        )
    }

    // MARK: - applyCustomBaseURLIfSet

    private fun invokeApplyCustomBaseURLIfSet() {
        val method = RoktKit::class.java.getDeclaredMethod("applyCustomBaseURLIfSet")
        method.isAccessible = true
        method.invoke(roktKit)
    }

    private fun stubNetworkOptionsCustomBaseURL(customBaseURL: String?): com.mparticle.networking.NetworkOptions {
        val mockInternal = mock(MParticle.Internal::class.java)
        val mockConfigManager = mock(com.mparticle.internal.ConfigManager::class.java)
        val mockNetworkOptions = mock(com.mparticle.networking.NetworkOptions::class.java)
        Mockito.`when`(MParticle.getInstance()?.Internal()).thenReturn(mockInternal)
        Mockito.`when`(mockInternal.configManager).thenReturn(mockConfigManager)
        Mockito.`when`(mockConfigManager.networkOptions).thenReturn(mockNetworkOptions)
        Mockito.`when`(mockNetworkOptions.customBaseURL).thenReturn(customBaseURL)
        return mockNetworkOptions
    }

    @Test
    fun applyCustomBaseURLIfSet_whenHostIsSet_forwardsHttpsURLToRokt() {
        stubNetworkOptionsCustomBaseURL("rkt.example.com")
        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 1) {
            Rokt.setCustomBaseURL(java.net.URL("https://rkt.example.com"))
        }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun applyCustomBaseURLIfSet_whenHostHasPort_preservesPortInURL() {
        stubNetworkOptionsCustomBaseURL("rkt.example.com:8443")
        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 1) {
            Rokt.setCustomBaseURL(java.net.URL("https://rkt.example.com:8443"))
        }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun applyCustomBaseURLIfSet_whenHostIsNull_doesNotCallRokt() {
        stubNetworkOptionsCustomBaseURL(null)
        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 0) { Rokt.setCustomBaseURL(any()) }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun applyCustomBaseURLIfSet_whenHostIsEmpty_doesNotCallRokt() {
        stubNetworkOptionsCustomBaseURL("")
        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 0) { Rokt.setCustomBaseURL(any()) }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun applyCustomBaseURLIfSet_whenNetworkOptionsIsNull_doesNotCallRokt() {
        val mockInternal = mock(MParticle.Internal::class.java)
        val mockConfigManager = mock(com.mparticle.internal.ConfigManager::class.java)
        Mockito.`when`(MParticle.getInstance()?.Internal()).thenReturn(mockInternal)
        Mockito.`when`(mockInternal.configManager).thenReturn(mockConfigManager)
        Mockito.`when`(mockConfigManager.networkOptions).thenReturn(null)

        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 0) { Rokt.setCustomBaseURL(any()) }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun applyCustomBaseURLIfSet_whenMParticleInstanceIsNull_doesNotCallRokt() {
        MParticle.setInstance(null)
        mockkStatic(Rokt::class)
        every { Rokt.setCustomBaseURL(any()) } just runs

        invokeApplyCustomBaseURLIfSet()

        verify(exactly = 0) { Rokt.setCustomBaseURL(any()) }
        unmockkStatic(Rokt::class)
    }

    @Test
    fun selectPlacements_whenEveryPlaceholderWasReleased_doesNotThrowAndSkipsTheCall() {
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        } just runs

        // A reference whose view is already gone, as when the host screen is destroyed
        // while the identity call made by RoktKitRequestHelper is still in flight.
        val releasedPlaceholder: WeakReference<RoktEmbeddedView> = WeakReference(null)

        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = mapOf("initial_attr" to "initial_value"),
            placeHolders = mutableMapOf("placeholder" to releasedPlaceholder),
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        // An embedded placement with no surviving view must not degrade into an overlay one.
        verify(exactly = 0) {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        }

        // The attempt still reaches mParticle, as it does on iOS, so abandoned calls stay
        // countable rather than showing up only in a device log.
        val loggedEvent = ArgumentCaptor.forClass(MPEvent::class.java)
        Mockito.verify(MParticle.getInstance())?.logEvent(loggedEvent.capture())
        assertEquals("selectPlacements", loggedEvent.value.eventName)

        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_whenNoPlaceholdersWereSupplied_stillCallsRokt() {
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        } just runs

        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = mapOf("initial_attr" to "initial_value"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        roktKit.selectPlacements(
            viewName = "test_view",
            attributes = mapOf("initial_attr" to "initial_value"),
            placeHolders = mutableMapOf(),
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        verify(exactly = 2) {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        }
        unmockkObject(Rokt)
    }

    private fun selectPlacementsTestUser(): FilteredMParticleUser {
        val filterUser = mock(FilteredMParticleUser::class.java)
        Mockito.`when`(filterUser.userIdentities).thenReturn(HashMap())
        Mockito.`when`(filterUser.userAttributes).thenReturn(HashMap<String, Any?>())
        Mockito.`when`(filterUser.id).thenReturn(12345L)
        roktKit.configuration =
            MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
        return filterUser
    }

    @Test
    fun testFilterAttributes_exemptsReservedPrivacyAttributesAndNormalizesKeys() {
        val uaFilters = JSONObject()
        for (key in listOf(
            "noFunctional",
            "noTargeting",
            "doNotShareOrSell",
            "gpcEnabled",
            "NoTargeting",
            "GPCENABLED",
            "sandbox",
            "ShouldFilter",
        )) {
            uaFilters.put(KitUtils.hashForFiltering(key).toString(), 0)
        }
        val hsJson = JSONObject().put("ua", uaFilters)
        roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", hsJson))

        val method: Method = RoktKit::class.java.getDeclaredMethod(
            "filterAttributes",
            Map::class.java,
            KitConfiguration::class.java,
        )
        method.isAccessible = true

        val attributes = mapOf(
            "noFunctional" to "true",
            "NoTargeting" to "TRUE",
            "doNotShareOrSell" to "FALSE",
            "GPCENABLED" to "true",
            "Sandbox" to "true",
            "ShouldFilter" to "blocked_value",
            "allowed_key" to "allowed_value",
        )

        @Suppress("UNCHECKED_CAST")
        val result = method.invoke(roktKit, attributes, roktKit.configuration) as Map<String, String>

        assertFalse(result.containsKey("ShouldFilter"))
        assertFalse(result.containsKey("NoTargeting"))
        assertFalse(result.containsKey("GPCENABLED"))
        assertFalse(result.containsKey("Sandbox"))
        assertEquals("true", result["noFunctional"])
        assertEquals("true", result["noTargeting"])
        assertEquals("false", result["doNotShareOrSell"])
        assertEquals("true", result["gpcEnabled"])
        assertEquals("true", result["sandbox"])
        assertEquals("allowed_value", result["allowed_key"])
    }

    @Test
    fun testSelectPlacements_exemptsProfilePrivacyAttributesFromFilters_andPerCallOverridesProfile() {
        mockkObject(Rokt)
        try {
            val capturedAttributesList = mutableListOf<Map<String, String>>()
            every {
                Rokt.selectPlacements(
                    any<String>(),
                    capture(capturedAttributesList),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } just runs

            val uaFilters = JSONObject()
            for (key in listOf("noTargeting", "noFunctional", "notargeting", "ShouldFilter")) {
                uaFilters.put(KitUtils.hashForFiltering(key).toString(), 0)
            }
            val hsJson = JSONObject().put("ua", uaFilters)
            roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", hsJson))

            val mockMpUser = mock(MParticleUser::class.java)
            Mockito.`when`(mockMpUser.id).thenReturn(12345L)
            Mockito.`when`(mockMpUser.userIdentities).thenReturn(HashMap())
            val profileAttributes = hashMapOf<String, Any?>(
                "noTargeting" to "true",
                "noFunctional" to "false",
                "ShouldFilter" to "blocked_profile_value",
                "allowedProfileAttr" to "allowed_profile_value",
            )
            Mockito.`when`(mockMpUser.userAttributes).thenReturn(profileAttributes)

            val filterUser = FilteredMParticleUser.getInstance(mockMpUser, roktKit)

            roktKit.selectPlacements(
                viewName = "test_view",
                attributes = emptyMap(),
                placeHolders = null,
                fontTypefaces = null,
                filterUser = filterUser,
                roktConfig = null,
                placementOptions = null,
            )

            val firstCaptured = capturedAttributesList[0]
            assertEquals("true", firstCaptured["noTargeting"])
            assertEquals("false", firstCaptured["noFunctional"])
            assertEquals("allowed_profile_value", firstCaptured["allowedProfileAttr"])
            assertFalse(firstCaptured.containsKey("ShouldFilter"))

            roktKit.selectPlacements(
                viewName = "test_view",
                attributes = mapOf(
                    "notargeting" to "false",
                    "nofunctional" to "true",
                ),
                placeHolders = null,
                fontTypefaces = null,
                filterUser = filterUser,
                roktConfig = null,
                placementOptions = null,
            )

            val secondCaptured = capturedAttributesList[1]
            assertEquals("true", secondCaptured["noTargeting"])
            assertEquals("true", secondCaptured["noFunctional"])
            assertFalse(secondCaptured.containsKey("notargeting"))
            assertFalse(secondCaptured.containsKey("nofunctional"))
            assertFalse(secondCaptured.containsKey("ShouldFilter"))
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun testSelectPlacements_forwardsNoTargetingUserAttributeFromEffectiveNoTargeting() {
        mockkObject(Rokt)
        try {
            val capturedAttributesList = mutableListOf<Map<String, String>>()
            every {
                Rokt.selectPlacements(
                    any<String>(),
                    capture(capturedAttributesList),
                    any(),
                    any(),
                    any(),
                    any(),
                    any(),
                )
            } just runs
            roktKit.configuration = MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))

            val mockMpUser = mock(MParticleUser::class.java)
            Mockito.`when`(mockMpUser.id).thenReturn(12345L)
            Mockito.`when`(mockMpUser.userIdentities).thenReturn(HashMap())
            val profileAttributes = hashMapOf<String, Any?>()
            Mockito.`when`(mockMpUser.userAttributes).thenReturn(profileAttributes)
            val filterUser = FilteredMParticleUser.getInstance(mockMpUser, roktKit)

            roktKit.selectPlacements(
                viewName = "test_view",
                attributes = mapOf("noTargeting" to "true"),
                placeHolders = null,
                fontTypefaces = null,
                filterUser = filterUser,
                roktConfig = null,
                placementOptions = null,
            )
            assertEquals("true", capturedAttributesList[0]["\$NoTargeting"])

            profileAttributes["\$NoTargeting"] = true
            roktKit.selectPlacements(
                viewName = "test_view",
                attributes = mapOf("noTargeting" to "false"),
                placeHolders = null,
                fontTypefaces = null,
                filterUser = filterUser,
                roktConfig = null,
                placementOptions = null,
            )
            assertEquals("false", capturedAttributesList[1]["noTargeting"])
            assertFalse(capturedAttributesList[1].containsKey("\$NoTargeting"))
        } finally {
            unmockkObject(Rokt)
        }
    }

    private fun stubAppStateManagerScreenViewId(screenViewId: String?): com.mparticle.internal.AppStateManager {
        val mockInternal = mock(MParticle.Internal::class.java)
        val mockAppStateManager = mock(com.mparticle.internal.AppStateManager::class.java)
        Mockito.`when`(MParticle.getInstance()?.Internal()).thenReturn(mockInternal)
        Mockito.`when`(mockInternal.appStateManager).thenReturn(mockAppStateManager)
        Mockito.`when`(mockAppStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn(screenViewId)
        return mockAppStateManager
    }

    @Test
    fun selectPlacements_attachesScreenViewIdFromAppStateManager() {
        val capturedAttributes = slot<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        stubAppStateManagerScreenViewId("sv-core-uuid-123")

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("cart_value" to "42.00"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        assertEquals("sv-core-uuid-123", capturedAttributes.captured["screen_view_id"])
        assertEquals("42.00", capturedAttributes.captured["cart_value"])
        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_preservesCallerProvidedScreenViewId() {
        val capturedAttributes = slot<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        stubAppStateManagerScreenViewId("sv-core-uuid-123")

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("screen_view_id" to "caller-sv-999"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        assertEquals("caller-sv-999", capturedAttributes.captured["screen_view_id"])
        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_whenScreenViewIdIsFilteredOut_suppressesBothCallerAndCoreScreenViewId() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        stubAppStateManagerScreenViewId("sv-core-uuid-123")

        val filterUser = selectPlacementsTestUser()
        Mockito.`when`(filterUser.userAttributes).thenReturn(hashMapOf<String, Any?>("screen_view_id" to "user-sv-1"))
        val uaFilters = JSONObject().put(KitUtils.hashForFiltering(RoktKit.SCREEN_VIEW_ID).toString(), 0)
        roktKit.configuration =
            MockKitConfiguration.createKitConfiguration(
                JSONObject().put("hs", JSONObject().put("ua", uaFilters)),
            )

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("screen_view_id" to "caller-sv-999", "cart_value" to "42.00"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = filterUser,
            roktConfig = null,
            placementOptions = null,
        )

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("cart_value" to "42.00"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = filterUser,
            roktConfig = null,
            placementOptions = null,
        )

        assertEquals(2, capturedAttributes.size)
        assertFalse(capturedAttributes[0].containsKey("screen_view_id"))
        assertEquals("42.00", capturedAttributes[0]["cart_value"])
        assertFalse(capturedAttributes[1].containsKey("screen_view_id"))
        assertEquals("42.00", capturedAttributes[1]["cart_value"])
        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_whenCallerOmitsScreenViewId_ignoresUserAttributeAndResolvesCoreId() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockAppStateManager = stubAppStateManagerScreenViewId("sv-core-screen-1")
        val filterUser = selectPlacementsTestUser()
        Mockito
            .`when`(filterUser.userAttributes)
            .thenReturn(hashMapOf<String, Any?>("screen_view_id" to "caller-sv-first-screen"))

        roktKit.selectPlacements(
            viewName = "screen_one",
            attributes = mapOf("screen_view_id" to "caller-sv-first-screen"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = filterUser,
            roktConfig = null,
            placementOptions = null,
        )

        Mockito.`when`(mockAppStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-core-screen-2")

        roktKit.selectPlacements(
            viewName = "screen_two",
            attributes = mapOf("cart_value" to "19.99"),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = filterUser,
            roktConfig = null,
            placementOptions = null,
        )

        assertEquals(2, capturedAttributes.size)
        assertEquals("caller-sv-first-screen", capturedAttributes[0]["screen_view_id"])
        assertEquals("sv-core-screen-2", capturedAttributes[1]["screen_view_id"])
        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_whenCallerSuppliesBlankScreenViewId_fallsBackToCoreScreenViewId() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        val mockAppStateManager = stubAppStateManagerScreenViewId("sv-core-uuid-123")

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("screen_view_id" to ""),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("screen_view_id" to "   "),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        Mockito.`when`(mockAppStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn(null)

        roktKit.selectPlacements(
            viewName = "checkout_view",
            attributes = mapOf("screen_view_id" to "   "),
            placeHolders = null,
            fontTypefaces = null,
            filterUser = selectPlacementsTestUser(),
            roktConfig = null,
            placementOptions = null,
        )

        assertEquals(3, capturedAttributes.size)
        assertEquals("sv-core-uuid-123", capturedAttributes[0]["screen_view_id"])
        assertEquals("sv-core-uuid-123", capturedAttributes[1]["screen_view_id"])
        assertFalse(capturedAttributes[2].containsKey("screen_view_id"))
        unmockkObject(Rokt)
    }

    @Test
    fun selectPlacements_usesCapturedScreenViewIdInsteadOfLaterScreenId() {
        val capturedAttributes = slot<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            stubAppStateManagerScreenViewId("sv-next-screen-999")
            val snapshot = ScreenViewIdSnapshot(
                value = "sv-origin-screen-111",
                instance = MParticle.getInstance(),
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )

            RoktKit.withCapturedScreenViewId(snapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            assertEquals("sv-origin-screen-111", capturedAttributes.captured["screen_view_id"])
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun selectPlacements_whenCapturedScreenViewIdIsNull_doesNotFallbackToLaterScreenId() {
        val capturedAttributes = slot<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            stubAppStateManagerScreenViewId("sv-next-screen-999")
            val snapshot = ScreenViewIdSnapshot(
                value = null,
                instance = MParticle.getInstance(),
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )

            RoktKit.withCapturedScreenViewId(snapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            assertFalse(capturedAttributes.captured.containsKey("screen_view_id"))
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun selectPlacements_whenOptedOutOrClearSessionOrSessionChanges_omitsCapturedScreenViewId() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            val instance = MParticle.getInstance()!!

            // 1. Opt-out after capture drops captured core ID.
            val optOutSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-1",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            Mockito.`when`(instance.optOut).thenReturn(true)
            RoktKit.withCapturedScreenViewId(optOutSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 2. Opt-out read throwing fails closed.
            Mockito.doThrow(RuntimeException("boom")).`when`(instance).optOut
            RoktKit.withCapturedScreenViewId(optOutSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 2b. SDK disabled after capture drops captured core ID.
            Mockito.doReturn(false).`when`(instance).optOut
            coreCallbacksEnabled = false
            RoktKit.withCapturedScreenViewId(optOutSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }
            coreCallbacksEnabled = true

            // 3. clearSession between customers drops captured core ID.
            every { Rokt.clearSession() } just runs
            val preClearSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-2",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            roktKit.clearSession()
            RoktKit.withCapturedScreenViewId(preClearSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 4. Ended core session (onSessionEnd) drops captured core ID;
            // new core session (null -> SESSION-2 via onSessionStart, and SESSION-1 -> SESSION-2)
            // drops captured core ID while keeping explicit caller ID.
            stubAppStateManagerScreenViewId("sv-later-screen")
            val endedSessionSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-ended",
                instance = instance,
                sessionUuid = "SESSION-1",
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            roktKit.onSessionEnd()
            Mockito.`when`(instance.currentSession).thenReturn(null)
            RoktKit.withCapturedScreenViewId(endedSessionSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            val preSessionSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-3",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            val activeToActiveSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-4",
                instance = instance,
                sessionUuid = "SESSION-1",
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            val newSession = mock(com.mparticle.Session::class.java)
            Mockito.`when`(newSession.sessionUUID).thenReturn("SESSION-2")
            Mockito.`when`(instance.currentSession).thenReturn(newSession)
            roktKit.onSessionStart()
            RoktKit.withCapturedScreenViewId(preSessionSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("screen_view_id" to "caller-sv-999", "cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }
            RoktKit.withCapturedScreenViewId(activeToActiveSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            assertEquals(8, capturedAttributes.size)
            assertFalse(capturedAttributes[0].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[1].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[2].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[3].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[4].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[5].containsKey("screen_view_id"))
            assertEquals("caller-sv-999", capturedAttributes[6]["screen_view_id"])
            assertFalse(capturedAttributes[7].containsKey("screen_view_id"))
        } finally {
            coreCallbacksEnabled = true
            unmockkObject(Rokt)
        }
    }

    @Test
    fun selectPlacements_whenOnSessionStartReplaysSameSessionUuid_preservesCapturedScreenViewId() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            val instance = MParticle.getInstance()!!
            stubAppStateManagerScreenViewId("sv-later-screen")
            val activeSession = mock(com.mparticle.Session::class.java)
            Mockito.`when`(activeSession.sessionUUID).thenReturn("SESSION-1")
            Mockito.`when`(instance.currentSession).thenReturn(activeSession)

            // 1. Replayed onSessionStart for the same sessionUUID keeps the captured screen_view_id.
            val replayedSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-replayed",
                instance = instance,
                sessionUuid = "SESSION-1",
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            roktKit.onSessionStart()
            RoktKit.withCapturedScreenViewId(replayedSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 2. onSessionStart when live sessionUUID is null still drops the captured screen_view_id.
            val nullLiveSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-null-live",
                instance = instance,
                sessionUuid = "SESSION-1",
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            Mockito.`when`(instance.currentSession).thenReturn(null)
            roktKit.onSessionStart()
            RoktKit.withCapturedScreenViewId(nullLiveSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 3. onSessionEnd followed by onSessionStart with the same sessionUUID still drops the captured ID.
            Mockito.`when`(instance.currentSession).thenReturn(activeSession)
            val endedSameUuidSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-ended-same-uuid",
                instance = instance,
                sessionUuid = "SESSION-1",
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            roktKit.onSessionEnd()
            roktKit.onSessionStart()
            RoktKit.withCapturedScreenViewId(endedSameUuidSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            assertEquals(3, capturedAttributes.size)
            assertEquals("sv-origin-replayed", capturedAttributes[0]["screen_view_id"])
            assertFalse(capturedAttributes[1].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[2].containsKey("screen_view_id"))
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun selectPlacementsAndShoppableAds_duringIdleForegroundSession_preservesOverlayAndNavigatedScreenViewId() {
        val capturedViewNames = mutableListOf<String>()
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                capture(capturedViewNames),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            val instance = MParticle.getInstance()!!
            val mockAppStateManager = stubAppStateManagerScreenViewId("sv-later-screen")
            // Public currentSession is null during foreground inactivity, then revived on attribute write
            // without ending or starting a new core session (no onSessionEnd / onSessionStart).
            Mockito.`when`(instance.currentSession).thenReturn(null)
            val overlaySnapshot = ScreenViewIdSnapshot(
                value = "sv-overlay-visit-1",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )
            val navigatedSnapshot = ScreenViewIdSnapshot(
                value = "sv-origin-screen-1",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
            )

            val revivedPublicSession = mock(com.mparticle.Session::class.java)
            Mockito.`when`(revivedPublicSession.sessionUUID).thenReturn("SESSION-IDLE-1")
            Mockito.`when`(instance.currentSession).thenReturn(revivedPublicSession)

            // 1. Overlay Activity: getCurrentScreenViewId() returns null because overlays are not in boundScreenViewIds.
            Mockito.`when`(mockAppStateManager.getCurrentScreenViewId()).thenReturn(null)
            RoktKit.withCapturedScreenViewId(overlaySnapshot) {
                roktKit.selectPlacements(
                    viewName = "overlay_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
                roktKit.selectShoppableAds(
                    viewName = "overlay_shoppable",
                    attributes = mapOf("cart_value" to "42.00"),
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                )
            }

            // 2. Navigation before async callback completion: getCurrentScreenViewId() returns the next screen's ID.
            Mockito.`when`(mockAppStateManager.getCurrentScreenViewId()).thenReturn("sv-next-screen-2")
            RoktKit.withCapturedScreenViewId(navigatedSnapshot) {
                roktKit.selectPlacements(
                    viewName = "origin_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
                roktKit.selectShoppableAds(
                    viewName = "origin_shoppable",
                    attributes = mapOf("cart_value" to "42.00"),
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                )
            }

            assertEquals(
                listOf("overlay_view", "overlay_shoppable", "origin_view", "origin_shoppable"),
                capturedViewNames,
            )
            assertEquals(4, capturedAttributes.size)
            assertEquals("sv-overlay-visit-1", capturedAttributes[0]["screen_view_id"])
            assertEquals("sv-overlay-visit-1", capturedAttributes[1]["screen_view_id"])
            assertEquals("shoppable", capturedAttributes[1]["adsExperience"])
            assertEquals("sv-origin-screen-1", capturedAttributes[2]["screen_view_id"])
            assertEquals("sv-origin-screen-1", capturedAttributes[3]["screen_view_id"])
            assertEquals("shoppable", capturedAttributes[3]["adsExperience"])
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun testSelectPlacements_emptyCallerAttributeOverridesCaseMismatchedStoredProfileKey() {
        mockkObject(Rokt)
        val capturedAttributes = mutableListOf<Map<String, String>>()
        every {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        } answers {
            capturedAttributes.add(secondArg())
        }
        try {
            val filterUser = selectPlacementsTestUser()
            val storedAttrs = hashMapOf<String, Any?>(
                "FirstName" to "Ada",
                "KAYIT" to "stored-unicode",
                "Email" to "old@example.com",
                "custom_attr" to "stored",
                "noFunctional" to "true",
                "noTargeting" to "true",
                "doNotShareOrSell" to "true",
                "gpcEnabled" to "true",
                "sandbox" to "true",
            )
            Mockito.`when`(filterUser.userAttributes).thenReturn(storedAttrs)

            roktKit.selectPlacements(
                viewName = "checkout",
                attributes = mapOf(
                    "firstname" to "",
                    "kay\u0131t" to "",
                    "email" to "new@example.com",
                    "custom_attr" to "",
                    "noFunctional" to "",
                    "NOTARGETING" to "",
                    "doNotShareOrSell" to "",
                    "gpcEnabled" to "",
                    "SANDBOX" to "",
                ),
                placeHolders = null,
                fontTypefaces = null,
                filterUser = filterUser,
                roktConfig = null,
                placementOptions = null,
            )

            assertEquals(1, capturedAttributes.size)
            val sent = capturedAttributes[0]
            assertEquals("", sent["firstname"])
            assertFalse(sent.containsKey("FirstName"))
            assertEquals("", sent["kay\u0131t"])
            assertFalse(sent.containsKey("KAYIT"))
            assertEquals("new@example.com", sent["email"])
            assertFalse(sent.containsKey("Email"))
            assertEquals("", sent["custom_attr"])
            assertEquals("true", sent["noFunctional"])
            assertEquals("true", sent["noTargeting"])
            assertEquals("true", sent["doNotShareOrSell"])
            assertEquals("true", sent["gpcEnabled"])
            assertEquals("true", sent["sandbox"])
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun testSelectPlacements_publicPathPreservesStoredSandboxOnOmittedAndEmptySandbox() {
        mockkObject(Rokt)
        mockkStatic(MPUtility::class)
        val capturedAttributes = mutableListOf<Map<String, String>>()
        every { MPUtility.isDevEnv() } returns false
        every {
            Rokt.selectPlacements(any<String>(), any(), any(), any(), any(), any(), any())
        } answers {
            capturedAttributes.add(secondArg())
        }
        try {
            roktKit.configuration =
                MockKitConfiguration.createKitConfiguration(JSONObject().put("hs", JSONObject()))
            val storedAttrs = hashMapOf<String, Any?>(
                "Sandbox" to "true",
                "KAYIT" to "stored-unicode",
            )
            val user = mockk<MParticleUser>(relaxed = true)
            every { user.id } returns 12345L
            every { user.userIdentities } returns HashMap()
            every { user.userAttributes } answers { HashMap(storedAttrs) }
            every { user.getUserAttributes(any<UserAttributeListenerType>()) } answers {
                (firstArg<UserAttributeListenerType>() as TypedUserAttributeListener).onUserAttributesReceived(
                    HashMap(storedAttrs),
                    emptyMap(),
                    12345L,
                )
                null
            }
            val identityApi = MParticle.getInstance()!!.Identity()
            Mockito.`when`(identityApi.currentUser).thenReturn(user)
            Mockito.`when`(identityApi.getUser(12345L)).thenReturn(user)

            RoktKitRequestHelper.selectPlacements(
                kitIntegration = roktKit,
                roktListener = roktKit,
                viewName = "checkout",
                attributes = mapOf("kay\u0131t" to ""),
                placeHolders = null,
                fontTypefaces = null,
                config = null,
                options = null,
            )

            RoktKitRequestHelper.selectPlacements(
                kitIntegration = roktKit,
                roktListener = roktKit,
                viewName = "checkout",
                attributes = mapOf("SANDBOX" to "", "kay\u0131t" to ""),
                placeHolders = null,
                fontTypefaces = null,
                config = null,
                options = null,
            )

            assertEquals(2, capturedAttributes.size)
            for (sent in capturedAttributes) {
                assertEquals("true", sent["Sandbox"])
                assertEquals("false", sent["sandbox"])
                assertEquals("", sent["kay\u0131t"])
                assertFalse(sent.containsKey("KAYIT"))
            }
        } finally {
            unmockkStatic(MPUtility::class)
            unmockkObject(Rokt)
        }
    }

    @Test
    fun testSelectShoppableAdsAndEnrichAttributes_keepExistingProfileMergeBehavior() {
        mockkObject(Rokt)
        val capturedShoppable = mutableListOf<Map<String, String>>()
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedShoppable),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs
        try {
            val filterUser = selectPlacementsTestUser()
            val storedAttrs = hashMapOf<String, Any?>("Tier" to "gold")
            Mockito.`when`(filterUser.userAttributes).thenReturn(storedAttrs)

            roktKit.selectShoppableAds(
                viewName = "shop",
                attributes = mapOf("tier" to ""),
                filterUser = filterUser,
                roktConfig = null,
            )

            assertEquals(1, capturedShoppable.size)
            assertEquals("gold", capturedShoppable[0]["Tier"])
            assertEquals("", capturedShoppable[0]["tier"])

            val enriched = prepareFinalAttributesWithProfile(
                profile = mapOf("Tier" to "gold"),
                callAttributes = mapOf("tier" to ""),
            )
            assertEquals("gold", enriched["Tier"])
            assertEquals("", enriched["tier"])
        } finally {
            unmockkObject(Rokt)
        }
    }

    @Test
    fun selectPlacements_resolvesWrapperRouteKeyAtDispatchWithFallbackAndOptOutGuard() {
        val capturedAttributes = mutableListOf<Map<String, String>>()
        mockkObject(Rokt)
        every {
            Rokt.selectPlacements(
                any<String>(),
                capture(capturedAttributes),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } just runs

        try {
            val instance = MParticle.getInstance()!!
            val mockInternal = Mockito.mock(MParticle.Internal::class.java)
            Mockito.`when`(instance.Internal()).thenReturn(mockInternal)
            Mockito.`when`(instance.optOut).thenReturn(false)
            Mockito.`when`(mockInternal.resolveWrapperRouteScreenViewIdResult("route-b")).thenReturn(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                    com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.RESOLVED,
                    "sv-route-b",
                ),
            )
            Mockito.`when`(mockInternal.resolveWrapperRouteScreenViewIdResult("route-unknown-auto-on")).thenReturn(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                    com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
                ),
            )
            Mockito.`when`(mockInternal.resolveWrapperRouteScreenViewIdResult("route-fallback-allowed")).thenReturn(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                    com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
                ),
            )
            Mockito.`when`(mockInternal.resolveWrapperRouteScreenViewIdResult("route-opt-out")).thenReturn(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                    com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.OPTED_OUT,
                ),
            )

            // 1. Route reported by dispatch time wins over request-time snapshot value.
            val routeSnapshot = ScreenViewIdSnapshot(
                value = "sv-screen-a",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
                routeKey = "route-b",
            )
            RoktKit.withCapturedScreenViewId(routeSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 2. Unknown routeKey with AutoLogPageView on (no manual log, not opted out) omits screen_view_id.
            val unknownAutoOnSnapshot = ScreenViewIdSnapshot(
                value = "sv-previous-page",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
                routeKey = "route-unknown-auto-on",
            )
            RoktKit.withCapturedScreenViewId(unknownAutoOnSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 3. Unknown routeKey with AutoLogPageView off or manual log latched preserves existing/manual ID.
            val fallbackSnapshot = ScreenViewIdSnapshot(
                value = "sv-manual-fallback",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
                routeKey = "route-fallback-allowed",
            )
            RoktKit.withCapturedScreenViewId(fallbackSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 4. Blank / absent routeKey preserves existing snapshot value.
            val blankRouteSnapshot = ScreenViewIdSnapshot(
                value = "sv-blank-route-fallback",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
                routeKey = "   ",
            )
            RoktKit.withCapturedScreenViewId(blankRouteSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 5. Explicit caller-supplied screen_view_id wins even when routeKey is unknown.
            RoktKit.withCapturedScreenViewId(unknownAutoOnSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00", "screen_view_id" to "sv-caller-explicit"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 6. OPTED_OUT lookup status omits screen_view_id even before instance.optOut check trips.
            val optedOutLookupSnapshot = ScreenViewIdSnapshot(
                value = "sv-should-not-send",
                instance = instance,
                sessionUuid = null,
                roktSessionGeneration = RoktKit.currentRoktSessionGeneration(),
                routeKey = "route-opt-out",
            )
            RoktKit.withCapturedScreenViewId(optedOutLookupSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            // 7. Opt-out at dispatch suppresses screen_view_id even when routeKey is set.
            Mockito.`when`(instance.optOut).thenReturn(true)
            RoktKit.withCapturedScreenViewId(routeSnapshot) {
                roktKit.selectPlacements(
                    viewName = "checkout_view",
                    attributes = mapOf("cart_value" to "42.00"),
                    placeHolders = null,
                    fontTypefaces = null,
                    filterUser = selectPlacementsTestUser(),
                    roktConfig = null,
                    placementOptions = null,
                )
            }

            assertEquals(7, capturedAttributes.size)
            assertEquals("sv-route-b", capturedAttributes[0]["screen_view_id"])
            assertFalse(capturedAttributes[1].containsKey("screen_view_id"))
            assertEquals("sv-manual-fallback", capturedAttributes[2]["screen_view_id"])
            assertEquals("sv-blank-route-fallback", capturedAttributes[3]["screen_view_id"])
            assertEquals("sv-caller-explicit", capturedAttributes[4]["screen_view_id"])
            assertFalse(capturedAttributes[5].containsKey("screen_view_id"))
            assertFalse(capturedAttributes[6].containsKey("screen_view_id"))
        } finally {
            Mockito.`when`(MParticle.getInstance()!!.optOut).thenReturn(false)
            unmockkObject(Rokt)
        }
    }
}
