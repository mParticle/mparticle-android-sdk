package com.mparticle.kits

import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.commerce.CommerceEvent
import com.mparticle.commerce.Product
import com.mparticle.consent.CCPAConsent
import com.mparticle.consent.ConsentState
import com.mparticle.identity.IdentityApi
import com.mparticle.identity.IdentityApiRequest
import com.mparticle.identity.MParticleUser
import com.singular.sdk.Singular
import com.singular.sdk.SingularConfig
import org.json.JSONObject
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExpectedException
import org.mockito.Mock
import org.mockito.Mockito
import org.powermock.core.classloader.annotations.PowerMockIgnore
import org.powermock.modules.junit4.rule.PowerMockRule

@PowerMockIgnore("org.mockito.*", "org.robolectric.*", "android.*")
class KitTests {
    //region Tests Setup
    private var kit: MockSingularKit? = null
    private lateinit var settings: HashMap<String, String>
    private val config: SingularConfig? = null

    @get:Rule
    var rule = PowerMockRule()

    @get:Rule
    var exception: ExpectedException = ExpectedException.none()

    @Mock
    private val reportingMessage: ReportingMessage? = null

    @Before
    fun setUp() {
        // MockitoAnnotations.initMocks(this);
        kit = MockSingularKit()
        settings = HashMap()
        settings[API_KEY] = "Test"
        settings[API_SECRET] = "Test"
    }

    //endregion
    //region Config Tests
    @Test
    fun buildConfigWithoutSettings() {
        val testConfig = kit?.buildSingularConfig(null)
        Assert.assertNull(testConfig)
    }

    @Test
    fun buildConfigWithEmptySettings() {
        val testConfig = kit?.buildSingularConfig(HashMap())
        Assert.assertNull(testConfig)
    }

    //endregion
    //region Log MPEvent Tests
    @Test
    fun logEventWithInfo() {
        var result: List<ReportingMessage?>? = null
        try {
            // Creating the event
            val eventJson = JSONObject()
            eventJson.put("eventName", "Testing")
            eventJson.put("eventType", "Unknown")
            val event = MPEvent.Builder.parseString(eventJson.toString())?.build()

            // Mocking the Kit Methods
            Singular.acceptEvent = true
            result = event?.let { kit?.logEvent(it) }
        } catch (e: Exception) {
            e.printStackTrace()
            Assert.fail(
                String.format(
                    "logEventWithInfo failed with exception message:%s",
                    e.message,
                ),
            )
        } finally {
            Assert.assertTrue(!result.isNullOrEmpty())
        }
    }

    @Test
    fun logEventWithoutInfo() {
        var result: List<ReportingMessage?>? = null
        try {
            // Creating the event
            val eventJson = JSONObject()
            eventJson.put("eventName", "Testing")
            eventJson.put("eventType", "Unknown")
            val event = MPEvent.Builder.parseString(eventJson.toString())?.build()
            if (event != null) {
                event.customAttributes?.clear()

                // Mocking the kit Methods
                Singular.acceptEvent = true
                result = kit?.logEvent(event)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Assert.fail(
                String.format(
                    "logEventWithInfo failed with exception message:%s",
                    e.message,
                ),
            )
        } finally {
            Assert.assertTrue(!result.isNullOrEmpty())
        }
    }

    @Test
    fun logEventWithInvalidData() {
        val event: MPEvent? = null
        val result = event?.let { kit?.logEvent(it) }
        if (result != null) {
            Assert.assertTrue(result.isEmpty())
        }
    }

    //endregion
    //region Log CommerceEvent Tests
    @Test
    fun logCommercePurchaseEvents() {
        var result: List<ReportingMessage?>? = null
        try {
            val commerceEvent =
                CommerceEvent
                    .Builder(
                        Product.PURCHASE,
                        Product
                            .Builder("Testing", "Unknown", 2.0)
                            .quantity(1.0)
                            .category("Category")
                            .build(),
                    ).addProduct(Product.Builder("Unknown", "b", 1.0).build())
                    .build()
            result = kit?.logEvent(commerceEvent)
        } catch (e: Exception) {
            e.printStackTrace()
            Assert.fail(
                String.format(
                    "logCommercePurchaseEvents failed with exception message:%s",
                    e.message,
                ),
            )
        } finally {
            Assert.assertTrue(!result.isNullOrEmpty())
        }
    }

    @Test
    fun logCommerceNonPurchaseEvents() {
        var result: List<ReportingMessage?>? = null
        try {
            val commerceEvent =
                CommerceEvent
                    .Builder(
                        Product.DETAIL,
                        Product
                            .Builder("Testing", "Unknown", 2.0)
                            .quantity(1.0)
                            .category("Category")
                            .build(),
                    ).addProduct(Product.Builder("Unknown", "b", 1.0).build())
                    .build()
            result = kit?.logEvent(commerceEvent)
        } catch (e: Exception) {
            e.printStackTrace()
            Assert.fail(
                String.format(
                    "logCommerceNonPurchaseEvents failed with exception message:%s",
                    e.message,
                ),
            )
        } finally {
            Assert.assertTrue(!result.isNullOrEmpty())
        }
    }

    //endregion
    //region Consent Tests
    @Test
    fun onConsentStateUpdatedForwardsNewCcpaState() {
        val oldState =
            ConsentState
                .builder()
                .setCCPAConsentState(CCPAConsent.builder(true).build())
                .build()
        val newState =
            ConsentState
                .builder()
                .setCCPAConsentState(CCPAConsent.builder(false).build())
                .build()
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(kit, true)
        Singular.limitDataSharingValue = null

        kit?.onConsentStateUpdated(oldState, newState)

        Assert.assertEquals(false, Singular.limitDataSharingValue)
    }

    @Test
    fun logoutClearsCustomUserIdAndPreservesSubsequentCustomerIdUpdate() {
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(kit, true)
        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        val messages = kit?.logout()

        Assert.assertEquals(1, messages?.size)
        Assert.assertEquals(1, Singular.unsetCustomUserIdCalls)
        Assert.assertNull(Singular.customUserIdValue)

        kit?.setUserIdentity(MParticle.IdentityType.CustomerId, "user-2")

        val replacementUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(replacementUser.id).thenReturn(200L)
        val filteredRequest =
            FilteredIdentityApiRequest(
                IdentityApiRequest.withEmptyUser().customerId("user-2").build(),
                kit!!,
            )
        kit?.onLogoutCompleted(replacementUser, filteredRequest)

        Assert.assertEquals("user-2", Singular.customUserIdValue)
    }

    @Test
    fun logoutToAnonymousUserRebindsToCommittedMpidWithoutReusingStaleCustomerId() {
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(kit, true)
        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        kit?.logout()

        val sameMpidUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(sameMpidUser.id).thenReturn(100L)
        Mockito.`when`(sameMpidUser.userIdentities).thenReturn(
            mapOf(MParticle.IdentityType.CustomerId to "user-1"),
        )
        val emptyRequest =
            FilteredIdentityApiRequest(
                IdentityApiRequest.withEmptyUser().build(),
                kit!!,
            )
        kit?.onLogoutCompleted(sameMpidUser, emptyRequest)

        Assert.assertEquals(1, Singular.unsetCustomUserIdCalls)
        Assert.assertEquals("100", Singular.customUserIdValue)
    }

    @Test
    fun staleLogoutCallbackDoesNotOverwriteNewerCustomerId() {
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(kit, true)
        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        kit?.logout()
        kit?.setUserIdentity(MParticle.IdentityType.CustomerId, "user-3")

        val anonymousUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(anonymousUser.id).thenReturn(200L)
        val emptyRequest =
            FilteredIdentityApiRequest(
                IdentityApiRequest.withEmptyUser().build(),
                kit!!,
            )
        kit?.onLogoutCompleted(anonymousUser, emptyRequest)

        Assert.assertEquals("user-3", Singular.customUserIdValue)
    }

    @Test
    fun backToBackLogoutsDoNotRestoreEarlierReplacementCustomerId() {
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(kit, true)
        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        // First logout replaces customer ID; second logout switches to anonymous user before callbacks drain.
        kit?.logout()
        kit?.setUserIdentity(MParticle.IdentityType.CustomerId, "user-2")
        kit?.logout()

        val anonymousUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(anonymousUser.id).thenReturn(300L)
        val firstLogoutRequest =
            FilteredIdentityApiRequest(
                IdentityApiRequest.withEmptyUser().customerId("user-2").build(),
                kit!!,
            )
        kit?.onLogoutCompleted(anonymousUser, firstLogoutRequest)

        Assert.assertEquals("300", Singular.customUserIdValue)
    }

    @Test
    fun postLogoutEventBindsCommittedGuestMpidAndIgnoresStaleLogoutCallback() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val staleUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(staleUser.id).thenReturn(200L)
        val guestUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(guestUser.id).thenReturn(300L)

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(guestUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.lastEventCustomUserId = null
        Singular.unsetCustomUserIdCalls = 0
        Singular.acceptEvent = true

        MParticle.setInstance(mockMParticle)
        try {
            // IdentityApi commits guest MPID 300 before invoking kit logout().
            realKit.logout()
            Assert.assertEquals(1, Singular.unsetCustomUserIdCalls)
            Assert.assertNull(Singular.customUserIdValue)

            // A stale onLogoutCompleted callback for an earlier MPID must not bind 200 or clear pending state.
            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(staleUser, emptyRequest)
            Assert.assertNull(Singular.customUserIdValue)

            // The first post-logout event binds the committed guest MPID 300 before sending the event.
            realKit.logEvent(MPEvent.Builder("post-logout", MParticle.EventType.Other).build())
            Assert.assertEquals("300", Singular.lastEventCustomUserId)
            Assert.assertEquals("300", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun sameMpidGuestLogoutEventBindsCommittedMpidBeforeOnLogoutCompleted() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val sameMpidUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(sameMpidUser.id).thenReturn(100L)

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(sameMpidUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.lastEventCustomUserId = null
        Singular.unsetCustomUserIdCalls = 0
        Singular.acceptEvent = true
        Singular.acceptEventJson = true

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            Assert.assertNull(Singular.customUserIdValue)

            // Because IdentityApi commits the replacement user before logout(), an immediate attribute update binds 100.
            realKit.onSetUserAttribute(MParticle.UserAttributes.AGE, "30")
            Assert.assertEquals("100", Singular.lastEventCustomUserId)
            Assert.assertEquals("100", Singular.customUserIdValue)

            // A subsequent same-MPID logout followed by an immediate event also binds 100 before sending.
            Singular.lastEventCustomUserId = null
            realKit.logout()
            realKit.logEvent(MPEvent.Builder("same-mpid-event", MParticle.EventType.Other).build())
            Assert.assertEquals("100", Singular.lastEventCustomUserId)
            Assert.assertEquals("100", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun postLogoutEmailOnlyLoginAndIdentifyRebindFromGuestMpid() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val guestUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(guestUser.id).thenReturn(200L)
        val emailUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(emailUser.id).thenReturn(300L)
        Mockito.`when`(emailUser.userIdentities).thenReturn(
            mapOf(MParticle.IdentityType.Email to "user@example.com"),
        )
        val identifiedUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(identifiedUser.id).thenReturn(400L)
        Mockito.`when`(identifiedUser.userIdentities).thenReturn(
            mapOf(
                MParticle.IdentityType.Email to "known@example.com",
                MParticle.IdentityType.CustomerId to "cust-400",
            ),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(guestUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(guestUser, emptyRequest)
            Assert.assertEquals("200", Singular.customUserIdValue)

            Mockito.`when`(mockIdentity.currentUser).thenReturn(emailUser)
            val emailLoginRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("user@example.com").build(),
                    realKit,
                )
            realKit.onLoginCompleted(emailUser, emailLoginRequest)
            Assert.assertEquals("300", Singular.customUserIdValue)

            Mockito.`when`(mockIdentity.currentUser).thenReturn(identifiedUser)
            val emailIdentifyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("known@example.com").build(),
                    realKit,
                )
            realKit.onIdentifyCompleted(identifiedUser, emailIdentifyRequest)
            Assert.assertEquals("cust-400", Singular.customUserIdValue)

            // A subsequent email-only identify to a different MPID still rebinds after CustomerId was bound.
            val nextEmailUser = Mockito.mock(MParticleUser::class.java)
            Mockito.`when`(nextEmailUser.id).thenReturn(500L)
            Mockito.`when`(nextEmailUser.userIdentities).thenReturn(
                mapOf(MParticle.IdentityType.Email to "next@example.com"),
            )
            Mockito.`when`(mockIdentity.currentUser).thenReturn(nextEmailUser)
            val nextIdentifyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("next@example.com").build(),
                    realKit,
                )
            realKit.onIdentifyCompleted(nextEmailUser, nextIdentifyRequest)
            Assert.assertEquals("500", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun logoutWithExplicitCustomerIdRemovalKeepsInitializedAndBindsReplacementMpid() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val guestUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(guestUser.id).thenReturn(250L)

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(guestUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            // Even if an attribute update binds the fallback MPID before deferred removal runs, stay initialized.
            Singular.acceptEventJson = true
            realKit.onSetUserAttribute(MParticle.UserAttributes.AGE, "30")
            Assert.assertEquals("250", Singular.customUserIdValue)
            realKit.removeUserIdentity(MParticle.IdentityType.CustomerId)
            Assert.assertTrue(initialized.getBoolean(realKit))

            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(guestUser, emptyRequest)
            Assert.assertEquals("250", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun sameMpidEmailOnlyLoginAfterGuestLogoutRestoresCustomerIdWhileEmptyIdentifyDoesNot() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val sameMpidUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(sameMpidUser.id).thenReturn(100L)
        Mockito.`when`(sameMpidUser.userIdentities).thenReturn(
            mapOf(
                MParticle.IdentityType.Email to "user@example.com",
                MParticle.IdentityType.CustomerId to "cust-100",
            ),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(sameMpidUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "cust-100"
        Singular.unsetCustomUserIdCalls = 0

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(sameMpidUser, emptyRequest)
            Assert.assertEquals("100", Singular.customUserIdValue)

            // Empty identify on the same guest MPID (isLoggedIn = false) must not restore the stale CustomerId.
            Mockito.`when`(sameMpidUser.isLoggedIn).thenReturn(false)
            realKit.onIdentifyCompleted(sameMpidUser, emptyRequest)
            Assert.assertEquals("100", Singular.customUserIdValue)

            // Email-only login back into the same MPID (isLoggedIn = true) restores its stored CustomerId.
            Mockito.`when`(sameMpidUser.isLoggedIn).thenReturn(true)
            val emailLoginRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("user@example.com").build(),
                    realKit,
                )
            realKit.onLoginCompleted(sameMpidUser, emailLoginRequest)
            Assert.assertEquals("cust-100", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun postLogoutEmailOnlyLoginBeforeOnLogoutCompletedRebindsAndIgnoresStaleCallbacks() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val guestUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(guestUser.id).thenReturn(200L)
        val emailUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(emailUser.id).thenReturn(300L)
        Mockito.`when`(emailUser.userIdentities).thenReturn(
            mapOf(MParticle.IdentityType.Email to "user@example.com"),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(guestUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            Assert.assertNull(Singular.customUserIdValue)

            // Email-only login commits MPID 300 before onLogoutCompleted(200) runs.
            Mockito.`when`(mockIdentity.currentUser).thenReturn(emailUser)
            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(guestUser, emptyRequest)
            Assert.assertNull(Singular.customUserIdValue)

            val emailLoginRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("user@example.com").build(),
                    realKit,
                )
            realKit.onLoginCompleted(emailUser, emailLoginRequest)
            Assert.assertEquals("300", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun stalePreLogoutLoginCallbackForSameMpidDoesNotRestoreOldCustomerId() {
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration =
                    KitConfiguration.createKitConfiguration(
                        JSONObject().put("id", MParticle.ServiceProviders.SINGULAR),
                    )
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val sameMpidUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(sameMpidUser.id).thenReturn(100L)
        Mockito.`when`(sameMpidUser.userIdentities).thenReturn(
            mapOf(MParticle.IdentityType.CustomerId to "user-1"),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(sameMpidUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.unsetCustomUserIdCalls = 0

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            Assert.assertNull(Singular.customUserIdValue)

            val staleLoginRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().email("user@example.com").build(),
                    realKit,
                )
            realKit.onLoginCompleted(sameMpidUser, staleLoginRequest)
            Assert.assertNull(Singular.customUserIdValue)

            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(sameMpidUser, emptyRequest)
            Assert.assertEquals("100", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun postLogoutEventAfterEmailOnlyLoginBeforeCallbackBindsNewUserMpid() {
        val mockConfig = Mockito.mock(KitConfiguration::class.java)
        Mockito.`when`(mockConfig.kitId).thenReturn(MParticle.ServiceProviders.SINGULAR)
        Mockito.`when`(mockConfig.shouldSetIdentity(Mockito.any())).thenReturn(true)
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration = mockConfig
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val guestUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(guestUser.id).thenReturn(200L)
        val emailUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(emailUser.id).thenReturn(300L)
        Mockito.`when`(emailUser.userIdentities).thenReturn(
            mapOf(MParticle.IdentityType.Email to "user@example.com"),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(guestUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.lastEventCustomUserId = null
        Singular.unsetCustomUserIdCalls = 0
        Singular.acceptEvent = true

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            val emptyRequest =
                FilteredIdentityApiRequest(
                    IdentityApiRequest.withEmptyUser().build(),
                    realKit,
                )
            realKit.onLogoutCompleted(guestUser, emptyRequest)
            Assert.assertEquals("200", Singular.customUserIdValue)

            // Email-only login commits MPID 300; an immediate event before onLoginCompleted must bind 300.
            Mockito.`when`(mockIdentity.currentUser).thenReturn(emailUser)
            realKit.logEvent(MPEvent.Builder("post-login-event", MParticle.EventType.Other).build())
            Assert.assertEquals("300", Singular.lastEventCustomUserId)
            Assert.assertEquals("300", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun postLogoutEventAfterSameMpidEmailOnlyLoginBeforeLogoutCallbackBindsCustomerId() {
        val mockConfig = Mockito.mock(KitConfiguration::class.java)
        Mockito.`when`(mockConfig.kitId).thenReturn(MParticle.ServiceProviders.SINGULAR)
        Mockito.`when`(mockConfig.shouldSetIdentity(Mockito.any())).thenReturn(true)
        val realKit =
            object : SingularKit() {
                override fun getConfiguration(): KitConfiguration = mockConfig
            }
        val initialized = SingularKit::class.java.getDeclaredField("isInitialized")
        initialized.isAccessible = true
        initialized.set(realKit, true)

        val loggedOutUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(loggedOutUser.id).thenReturn(200L)
        Mockito.`when`(loggedOutUser.isLoggedIn).thenReturn(false)

        val reloggedInUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(reloggedInUser.id).thenReturn(200L)
        Mockito.`when`(reloggedInUser.isLoggedIn).thenReturn(true)
        Mockito.`when`(reloggedInUser.userIdentities).thenReturn(
            mapOf(
                MParticle.IdentityType.Email to "user@example.com",
                MParticle.IdentityType.CustomerId to "cust-200",
            ),
        )

        val mockIdentity = Mockito.mock(IdentityApi::class.java)
        Mockito.`when`(mockIdentity.currentUser).thenReturn(loggedOutUser)
        val mockMParticle = Mockito.mock(MParticle::class.java)
        Mockito.`when`(mockMParticle.Identity()).thenReturn(mockIdentity)

        Singular.customUserIdValue = "user-1"
        Singular.lastEventCustomUserId = null
        Singular.unsetCustomUserIdCalls = 0
        Singular.acceptEvent = true

        MParticle.setInstance(mockMParticle)
        try {
            realKit.logout()
            // Before onLogoutCompleted drains, an email-only login restores MPID 200 as logged in.
            Mockito.`when`(mockIdentity.currentUser).thenReturn(reloggedInUser)
            realKit.logEvent(MPEvent.Builder("same-mpid-relogin-event", MParticle.EventType.Other).build())
            Assert.assertEquals("cust-200", Singular.lastEventCustomUserId)
            Assert.assertEquals("cust-200", Singular.customUserIdValue)
        } finally {
            MParticle.setInstance(null)
        }
    }

    //endregion
    //region MParticle Kit Factory Tests
    //endregion
    @Throws(Exception::class)
    @Test
    fun isSingularIntegrationInFactory() {
        val options = Mockito.mock(MParticleOptions::class.java)
        val factory = KitIntegrationFactory(options)
        val integrations = factory.supportedKits.values
        val className = kit?.javaClass?.name.orEmpty()
        for (integration in integrations) {
            if (integration.name.replace("SingularKit", "MockSingularKit") == className) {
                return
            }
        }
        Assert.fail("$className not found as a known integration.")
    }

    companion object {
        private const val API_KEY = "apiKey"
        private const val API_SECRET = "secret"
        private const val DDL_TIME_OUT = "ddlTimeout"
    }
}
