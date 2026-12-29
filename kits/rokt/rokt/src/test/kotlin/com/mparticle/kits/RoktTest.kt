package com.mparticle.kits

import android.app.Activity
import android.graphics.Typeface
import android.os.Looper
import android.os.SystemClock
import com.mparticle.MParticle
import com.mparticle.Session
import com.mparticle.TypedUserAttributeListener
import com.mparticle.UserAttributeListenerType
import com.mparticle.identity.IdentityApi
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.AppStateManager
import com.mparticle.internal.KitManager
import com.rokt.roktsdk.PlacementOptions
import com.rokt.roktsdk.RoktConfig
import com.rokt.roktsdk.RoktEvent
import com.rokt.roktsdk.payment.PaymentExtension
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.mockito.MockitoAnnotations
import org.powermock.core.classloader.annotations.PrepareForTest
import org.powermock.modules.junit4.PowerMockRunner
import java.lang.ref.WeakReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(PowerMockRunner::class)
@PrepareForTest(Looper::class, SystemClock::class)
class RoktTest {
    @Mock
    lateinit var kitManager: KitManager

    @Mock
    lateinit var identityApi: IdentityApi

    @Mock
    lateinit var mParticle: MParticle

    @Mock
    lateinit var mParticleUser: MParticleUser

    private lateinit var roktKit: KitIntegration
    private lateinit var roktListener: RoktKitBridge

    private lateinit var configManager: FakeConfigManager
    private lateinit var rokt: Rokt

    private data class RoktFacadeFixture(
        val mParticle: MParticle,
        val roktListener: RoktKitBridge,
    )

    class FakeConfigManager(var enabled: Boolean = true) {
        fun isEnabled(): Boolean = enabled
    }

    // Helpers to make Mockito matchers work in Kotlin with non-nullable types.
    // Mockito matchers return null, which Kotlin rejects for non-nullable params.
    // These helpers call the matcher (to register it) then return a cast null.
    private fun <T> capture(captor: ArgumentCaptor<T>): T {
        captor.capture()
        @Suppress("UNCHECKED_CAST")
        return null as T
    }

    private fun <T> any(): T {
        ArgumentMatchers.any<T>()
        @Suppress("UNCHECKED_CAST")
        return null as T
    }

    private fun <T> eq(value: T): T {
        ArgumentMatchers.eq(value)
        @Suppress("UNCHECKED_CAST")
        return null as T
    }

    @Before
    fun setUp() {
        MockitoAnnotations.initMocks(this)
        configManager = FakeConfigManager(enabled = true)
        roktKit =
            org.mockito.Mockito.mock(
                KitIntegration::class.java,
                withSettings().extraInterfaces(RoktKitBridge::class.java),
            )
        roktListener = roktKit as RoktKitBridge
        MParticle.setInstance(mParticle)
        `when`(mParticle.Identity()).thenReturn(identityApi)
        `when`(identityApi.currentUser).thenReturn(mParticleUser)
        `when`(kitManager.isKitActive(MParticle.ServiceProviders.ROKT)).thenReturn(true)
        `when`(kitManager.getKitInstance(MParticle.ServiceProviders.ROKT)).thenReturn(roktKit)
        `when`(kitManager.isEnabled).thenAnswer { configManager.enabled }
        rokt = Rokt(kitManager)
    }

    @Test
    fun testSelectPlacements_withFullParams_whenEnabled() {
        configManager.enabled = true

        val attributes = mutableMapOf<String, String>()
        attributes["key"] = "value"

        val placeholders: Map<String, WeakReference<RoktEmbeddedView>> = HashMap()
        val fonts: Map<String, WeakReference<Typeface>> = HashMap()

        val config = RoktConfig.Builder().colorMode(RoktConfig.ColorMode.DARK).build()

        rokt.selectPlacements(
            identifier = "testView",
            attributes = attributes,
            embeddedViews = placeholders,
            fontTypefaces = fonts,
            config = config,
        )

        verify(roktListener).selectPlacements(
            eq("testView"),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
        )
    }

    @Test
    fun testSelectPlacements_withBasicParams_whenEnabled() {
        configManager.enabled = true

        val attributes = mutableMapOf<String, String>()
        attributes["a"] = "b"

        rokt.selectPlacements(attributes = attributes, identifier = "basicView")

        verify(roktListener).selectPlacements(
            eq("basicView"),
            any(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            any(),
        )
    }

    @Test
    fun testSelectPlacements_withBasicParams_whenDisabled() {
        configManager.enabled = false

        rokt.selectPlacements(
            identifier = "basicView",
            attributes = HashMap(),
        )

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testRoktSetWrapperSdk_whenDisabled_kitManagerNotCalled() {
        configManager.enabled = false

        rokt.selectPlacements(
            identifier = "basicView",
            attributes = HashMap(),
        )

        verify(kitManager, never()).setWrapperSdkVersion(any())
    }

    @Test
    fun testReportConversion_withBasicParams_whenEnabled() {
        configManager.enabled = true

        val attributes = mutableMapOf<String, String>()
        attributes["a"] = "b"

        rokt.purchaseFinalized("132", "1111", true)

        verify(roktListener).purchaseFinalized("132", "1111", true)
    }

    @Test
    fun testReportConversion_withBasicParams_whenDisabled() {
        configManager.enabled = false

        rokt.purchaseFinalized("132", "1111", true)

        verify(roktListener, never()).purchaseFinalized("132", "1111", true)
    }

    @Test
    fun testEvents_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true

        val testIdentifier = "test-identifier"
        val expectedFlow: Flow<RoktEvent> = flowOf()
        `when`(roktListener.events(testIdentifier)).thenReturn(expectedFlow)

        val result = rokt.events(testIdentifier)

        verify(roktListener).events(testIdentifier)
        assertEquals(expectedFlow, result)
    }

    @Test
    fun testEvents_whenDisabled_returnsEmptyFlow() {
        configManager.enabled = false

        val testIdentifier = "test-identifier"

        val result = rokt.events(testIdentifier)

        verify(roktListener, never()).events(any())
        runTest {
            val elements = result.toList()
            assertTrue(elements.isEmpty())
        }
    }

    @Test
    fun testRegisterPaymentExtension_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        val paymentExtension = org.mockito.Mockito.mock(PaymentExtension::class.java)
        `when`(roktListener.registerPaymentExtension(paymentExtension)).thenReturn(true)

        val result = rokt.registerPaymentExtension(paymentExtension)

        assertTrue(result)
        verify(roktListener).registerPaymentExtension(paymentExtension)
    }

    @Test
    fun testRegisterPaymentExtension_whenDisabled_returnsFalse() {
        configManager.enabled = false
        val paymentExtension = org.mockito.Mockito.mock(PaymentExtension::class.java)

        val result = rokt.registerPaymentExtension(paymentExtension)

        assertFalse(result)
        verify(roktListener, never()).registerPaymentExtension(any())
    }

    @Test
    fun testRegisterPaymentExtension_whenRoktKitMissing_returnsFalse() {
        val paymentExtension = org.mockito.Mockito.mock(PaymentExtension::class.java)
        `when`(kitManager.isKitActive(MParticle.ServiceProviders.ROKT)).thenReturn(false)

        val result = rokt.registerPaymentExtension(paymentExtension)

        assertFalse(result)
        verify(roktListener, never()).registerPaymentExtension(any())
    }

    @Test
    fun testSelectShoppableAds_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        val attributes = mapOf("key" to "value")
        val config = RoktConfig.Builder().colorMode(RoktConfig.ColorMode.DARK).build()

        rokt.selectShoppableAds(
            identifier = "shoppableView",
            attributes = attributes,
            config = config,
        )

        verify(roktListener).selectShoppableAds(
            eq("shoppableView"),
            any(),
            any(),
            eq(config),
        )
    }

    @Test
    fun testSelectShoppableAds_whenDisabled_doesNotCallKitManager() {
        configManager.enabled = false

        rokt.selectShoppableAds(
            identifier = "shoppableView",
            attributes = emptyMap(),
        )

        verify(roktListener, never()).selectShoppableAds(any(), any(), any(), any())
    }

    @Test
    fun testClearSession_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        rokt.clearSession()
        verify(roktListener).clearSession()
    }

    @Test
    fun testClearSession_whenDisabled_doesNotCallKitManager() {
        configManager.enabled = false
        rokt.clearSession()
        verify(roktListener, never()).clearSession()
    }

    @Test
    fun testSetSession_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        val session = com.mparticle.rokt.RoktSession("sid", "jwt", 123L)
        rokt.setSession(session)
        verify(roktListener).setSession(session)
    }

    @Test
    fun testSetSession_whenDisabled_doesNotCallKitManager() {
        configManager.enabled = false
        val session = com.mparticle.rokt.RoktSession("sid", "jwt", 123L)
        rokt.setSession(session)
        verify(roktListener, never()).setSession(any())
    }

    @Test
    fun testSetSession_whenRoktKitMissing_doesNotCallKitManager() {
        `when`(kitManager.isKitActive(MParticle.ServiceProviders.ROKT)).thenReturn(false)
        val session = com.mparticle.rokt.RoktSession("sid", "jwt")

        rokt.setSession(session)

        verify(roktListener, never()).setSession(any())
    }

    @Test
    fun testGetSession_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        val expected = com.mparticle.rokt.RoktSession("sid", "jwt", 123L)
        `when`(roktListener.getSession()).thenReturn(expected)
        val result = rokt.getSession()
        verify(roktListener).getSession()
        assertEquals(expected, result)
    }

    @Test
    fun testGetSession_whenDisabled_returnsNull() {
        configManager.enabled = false
        val result = rokt.getSession()
        verify(roktListener, never()).getSession()
        assertNull(result)
    }

    @Test
    fun testGetSession_whenRoktKitMissing_returnsNull() {
        `when`(kitManager.isKitActive(MParticle.ServiceProviders.ROKT)).thenReturn(false)

        val result = rokt.getSession()

        verify(roktListener, never()).getSession()
        assertNull(result)
    }

    @Test
    fun testSetSessionId_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        rokt.setSessionId("test-session-id")
        verify(roktListener).setSessionId("test-session-id")
    }

    @Test
    fun testSetSessionId_whenDisabled_doesNotCallKitManager() {
        configManager.enabled = false
        rokt.setSessionId("test-session-id")
        verify(roktListener, never()).setSessionId(any())
    }

    @Test
    fun testGetSessionId_whenEnabled_delegatesToKitManager() {
        configManager.enabled = true
        `when`(roktListener.getSessionId()).thenReturn("expected-session-id")
        val result = rokt.getSessionId()
        verify(roktListener).getSessionId()
        assertEquals("expected-session-id", result)
    }

    @Test
    fun testGetSessionId_whenDisabled_returnsNull() {
        configManager.enabled = false
        val result = rokt.getSessionId()
        verify(roktListener, never()).getSessionId()
        assertNull(result)
    }

    @Test
    fun testSelectPlacements_withOptions_whenEnabled() {
        configManager.enabled = true
        val currentTimeMillis = System.currentTimeMillis()

        val attributes = mutableMapOf<String, String>()

        rokt.selectPlacements(
            identifier = "testView",
            attributes = attributes,
        )

        // Verify call is forwarded
        val optionsCaptor = ArgumentCaptor.forClass(PlacementOptions::class.java)
        verify(roktListener).selectPlacements(
            eq("testView"),
            any(),
            isNull(),
            isNull(),
            any(),
            isNull(),
            capture(optionsCaptor),
        )
        assertTrue(optionsCaptor.value.jointSdkSelectPlacements >= currentTimeMillis)
    }

    @Test
    fun testMParticleRoktExtensionEvents_delegatesToCurrentInstance() {
        val fixture = createMParticleWithRoktKit()
        MParticle.setInstance(fixture.mParticle)
        val expectedFlow: Flow<RoktEvent> = flowOf()
        `when`(fixture.roktListener.events("identifier")).thenReturn(expectedFlow)

        val result = MParticle.getInstance()!!.rokt.events("identifier")

        verify(fixture.roktListener).events("identifier")
        assertEquals(expectedFlow, result)
    }

    @Test
    fun testMParticleRoktExtensionUsesNewFacadeAfterInstanceChanges() {
        val firstFixture = createMParticleWithRoktKit()
        val secondFixture = createMParticleWithRoktKit()
        val firstFlow: Flow<RoktEvent> = flowOf()
        val secondFlow: Flow<RoktEvent> = flowOf()
        `when`(firstFixture.roktListener.events("first")).thenReturn(firstFlow)
        `when`(secondFixture.roktListener.events("second")).thenReturn(secondFlow)

        MParticle.setInstance(firstFixture.mParticle)
        val firstResult = MParticle.getInstance()!!.rokt.events("first")

        MParticle.setInstance(secondFixture.mParticle)
        val secondResult = MParticle.getInstance()!!.rokt.events("second")

        assertEquals(firstFlow, firstResult)
        assertEquals(secondFlow, secondResult)
        verify(firstFixture.roktListener).events("first")
        verify(secondFixture.roktListener).events("second")
        verify(firstFixture.roktListener, never()).events("second")
    }

    private fun createMParticleWithRoktKit(): RoktFacadeFixture {
        val mParticle = org.mockito.Mockito.mock(MParticle::class.java)
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val kitManager =
            org.mockito.Mockito.mock(MParticle.Internal::class.java.getMethod("getKitManager").returnType) as KitManager
        val roktKit =
            org.mockito.Mockito.mock(
                KitIntegration::class.java,
                withSettings().extraInterfaces(RoktKitBridge::class.java),
            )
        val roktListener = roktKit as RoktKitBridge

        `when`(mParticle.Internal()).thenReturn(internal)
        org.mockito.Mockito.doReturn(kitManager).`when`(internal).kitManager
        `when`(kitManager.isEnabled).thenReturn(true)
        `when`(kitManager.isKitActive(MParticle.ServiceProviders.ROKT)).thenReturn(true)
        `when`(kitManager.getKitInstance(MParticle.ServiceProviders.ROKT)).thenReturn(roktKit)

        return RoktFacadeFixture(mParticle, roktListener)
    }

    @Test
    fun testSelectPlacements_capturesScreenViewIdAtEntryBeforeAttributePrep() {
        val mainLooper = org.mockito.Mockito.mock(Looper::class.java)
        org.powermock.api.mockito.PowerMockito.mockStatic(Looper::class.java)
        `when`(Looper.getMainLooper()).thenReturn(mainLooper)
        `when`(Looper.myLooper()).thenReturn(mainLooper)

        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        val session = org.mockito.Mockito.mock(Session::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(mParticle.currentSession).thenReturn(session)
        `when`(session.sessionUUID).thenReturn("SESSION-1")
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-screen-1")
        var pendingListener: TypedUserAttributeListener? = null
        `when`(mParticleUser.getUserAttributes(any()))
            .thenAnswer { invocation ->
                val listener = invocation.getArgument<UserAttributeListenerType>(0)
                if (listener is TypedUserAttributeListener) {
                    pendingListener = listener
                }
                null
            }
        var observedSnapshot: ScreenViewIdSnapshot? = null
        org.mockito.Mockito.doAnswer {
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        rokt.selectPlacements(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
        )

        // Simulate navigation after selectPlacements returns, before async profile read completes.
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-screen-2")
        assertNull(observedSnapshot)
        pendingListener!!.onUserAttributesReceived(emptyMap(), emptyMap(), 1L)

        assertEquals("sv-screen-1", observedSnapshot?.value)
        assertEquals(mParticle, observedSnapshot?.instance)
        assertEquals("SESSION-1", observedSnapshot?.sessionUuid)
        assertNull(RoktKit.currentCapturedScreenViewId())
    }

    @Test
    fun testSelectShoppableAds_capturesScreenViewIdAtEntryBeforeAttributePrep() {
        val mainLooper = org.mockito.Mockito.mock(Looper::class.java)
        org.powermock.api.mockito.PowerMockito.mockStatic(Looper::class.java)
        `when`(Looper.getMainLooper()).thenReturn(mainLooper)
        `when`(Looper.myLooper()).thenReturn(mainLooper)

        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-shoppable-1")
        var pendingListener: TypedUserAttributeListener? = null
        `when`(mParticleUser.getUserAttributes(any()))
            .thenAnswer { invocation ->
                val listener = invocation.getArgument<UserAttributeListenerType>(0)
                if (listener is TypedUserAttributeListener) {
                    pendingListener = listener
                }
                null
            }
        var observedSnapshot: ScreenViewIdSnapshot? = null
        org.mockito.Mockito.doAnswer {
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            null
        }.`when`(roktListener).selectShoppableAds(any(), any(), any(), any())

        rokt.selectShoppableAds(
            identifier = "shoppable",
            attributes = mapOf("cart_value" to "10.00"),
        )

        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-shoppable-2")
        assertNull(observedSnapshot)
        pendingListener!!.onUserAttributesReceived(emptyMap(), emptyMap(), 1L)

        assertEquals("sv-shoppable-1", observedSnapshot?.value)
        assertNull(RoktKit.currentCapturedScreenViewId())
    }

    @Test
    fun testSelectPlacements_whenCallerSuppliesScreenViewId_doesNotMintCoreScreenViewId() {
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)

        rokt.selectPlacements(
            identifier = "checkout",
            attributes = mapOf("screen_view_id" to "caller-explicit-id"),
        )

        verify(appStateManager, never()).getOrCreateScreenViewIdForPlacement()
    }

    @Test
    fun testSelectPlacements_whenMappingRenamesCallerScreenViewId_capturesCoreScreenViewId() {
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        val kitConfig = org.mockito.Mockito.mock(KitConfiguration::class.java)
        val mapping = org.json.JSONArray()
            .put(org.json.JSONObject().put("map", "screen_view_id").put("value", "custom_screen_id"))
        `when`(roktKit.configuration).thenReturn(kitConfig)
        `when`(kitConfig.placementAttributesMapping).thenReturn(mapping)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-core-after-rename")
        var observedSnapshot: ScreenViewIdSnapshot? = null
        org.mockito.Mockito.doAnswer {
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        rokt.selectPlacements(
            identifier = "checkout",
            attributes = mapOf("screen_view_id" to "caller-renamed-id"),
        )

        assertEquals("sv-core-after-rename", observedSnapshot?.value)
    }

    @Test
    fun testSelectPlacements_duringIdleForegroundSession_capturesScreenViewIdAndCoreSessionGenerations() {
        val mainLooper = org.mockito.Mockito.mock(Looper::class.java)
        org.powermock.api.mockito.PowerMockito.mockStatic(Looper::class.java)
        `when`(Looper.getMainLooper()).thenReturn(mainLooper)
        `when`(Looper.myLooper()).thenReturn(mainLooper)

        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(mParticle.currentSession).thenReturn(null)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-idle-screen-1")
        var pendingListener: TypedUserAttributeListener? = null
        `when`(mParticleUser.getUserAttributes(any()))
            .thenAnswer { invocation ->
                val listener = invocation.getArgument<UserAttributeListenerType>(0)
                if (listener is TypedUserAttributeListener) {
                    pendingListener = listener
                }
                null
            }
        var observedSnapshot: ScreenViewIdSnapshot? = null
        org.mockito.Mockito.doAnswer {
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        val startGenAtEntry = RoktKit.currentCoreSessionStartGeneration()
        val endGenAtEntry = RoktKit.currentCoreSessionEndGeneration()
        rokt.selectPlacements(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
        )

        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-idle-screen-2")
        pendingListener!!.onUserAttributesReceived(emptyMap(), emptyMap(), 1L)

        assertEquals("sv-idle-screen-1", observedSnapshot?.value)
        assertNull(observedSnapshot?.sessionUuid)
        assertEquals(startGenAtEntry, observedSnapshot?.coreSessionStartGeneration)
        assertEquals(endGenAtEntry, observedSnapshot?.coreSessionEndGeneration)
        assertNull(RoktKit.currentCapturedScreenViewId())
    }

    @Test
    fun testSelectPlacements_caseInsensitiveTreeMapMixedCaseScreenViewId_capturesCoreScreenViewId() {
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-core-fallback")
        var observedSnapshot: ScreenViewIdSnapshot? = null
        var dispatchedAttributes: Map<String, String>? = null
        org.mockito.Mockito.doAnswer { invocation ->
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            @Suppress("UNCHECKED_CAST")
            dispatchedAttributes = invocation.getArgument<Map<String, String>>(1)
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        val callerAttributes = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
            put("Screen_View_Id", "caller-mixed-case")
        }

        rokt.selectPlacements(
            identifier = "checkout",
            attributes = callerAttributes,
        )

        assertEquals("sv-core-fallback", observedSnapshot?.value)
        assertEquals("caller-mixed-case", dispatchedAttributes?.get("Screen_View_Id"))
        assertNull(dispatchedAttributes?.get("screen_view_id"))
    }

    @Test
    fun testSelectShoppableAds_caseInsensitiveTreeMapMixedCaseScreenViewId_capturesCoreScreenViewId() {
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-shoppable-fallback")
        var observedSnapshot: ScreenViewIdSnapshot? = null
        var dispatchedAttributes: Map<String, String>? = null
        org.mockito.Mockito.doAnswer { invocation ->
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            @Suppress("UNCHECKED_CAST")
            dispatchedAttributes = invocation.getArgument<Map<String, String>>(1)
            null
        }.`when`(roktListener).selectShoppableAds(any(), any(), any(), any())

        val callerAttributes = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
            put("Screen_View_Id", "caller-mixed-case")
        }

        rokt.selectShoppableAds(
            identifier = "shoppable",
            attributes = callerAttributes,
        )

        assertEquals("sv-shoppable-fallback", observedSnapshot?.value)
        assertEquals("caller-mixed-case", dispatchedAttributes?.get("Screen_View_Id"))
        assertNull(dispatchedAttributes?.get("screen_view_id"))
    }

    private class FakeTimeoutScheduler {
        data class Entry(
            val delayMs: Long,
            val runnable: Runnable,
            var cancelled: Boolean = false,
        )

        val entries = mutableListOf<Entry>()

        val schedule: (Long, Runnable) -> (() -> Unit) = { delayMs, runnable ->
            val entry = Entry(delayMs, runnable)
            entries.add(entry)
            ({ entry.cancelled = true })
        }

        fun fireAll() {
            entries.toList().filterNot { it.cancelled }.forEach { it.runnable.run() }
        }
    }

    private class WrapperFixture(
        val rokt: Rokt,
        val wrapper: com.mparticle.internal.KitFrameworkWrapper,
        val completeKitLoad: () -> Unit,
    )

    private fun newWrapperBackedRokt(
        kitsLoaded: Boolean,
        roktActiveAfterLoad: Boolean,
        scheduler: FakeTimeoutScheduler,
    ): WrapperFixture {
        val wrapper = org.mockito.Mockito.mock(com.mparticle.internal.KitFrameworkWrapper::class.java)
        var loaded = kitsLoaded
        val listeners = mutableListOf<com.mparticle.internal.KitsLoadedListener>()
        `when`(wrapper.kitsLoaded).thenAnswer { loaded }
        `when`(wrapper.isEnabled).thenAnswer { configManager.enabled }
        `when`(wrapper.isKitActive(MParticle.ServiceProviders.ROKT)).thenAnswer { loaded && roktActiveAfterLoad }
        `when`(wrapper.getKitInstance(MParticle.ServiceProviders.ROKT)).thenAnswer {
            if (loaded && roktActiveAfterLoad) roktKit else null
        }
        org.mockito.Mockito.doAnswer { invocation ->
            val listener = invocation.getArgument<com.mparticle.internal.KitsLoadedListener>(0)
            if (loaded) {
                listener.onKitsLoaded()
            } else {
                listeners.add(listener)
            }
            null
        }.`when`(wrapper).addKitsLoadedListener(any())

        val queuedRokt = Rokt(wrapper)
        queuedRokt.scheduleTimeout = scheduler.schedule
        return WrapperFixture(
            rokt = queuedRokt,
            wrapper = wrapper,
            completeKitLoad = {
                loaded = true
                val copy = ArrayList(listeners)
                listeners.clear()
                copy.forEach { it.onKitsLoaded() }
            },
        )
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_queuesWithSnapshottedInputsAndForwardsOnLoad() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        val queuedRokt = fixture.rokt
        queuedRokt.elapsedTimeMs = { 1_000L }
        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-cold-start")

        var observedSnapshot: ScreenViewIdSnapshot? = null
        var dispatchedAttributes: Map<String, String>? = null
        org.mockito.Mockito.doAnswer { invocation ->
            observedSnapshot = RoktKit.currentCapturedScreenViewId()
            @Suppress("UNCHECKED_CAST")
            dispatchedAttributes = invocation.getArgument<Map<String, String>>(1)
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        val attributes = mutableMapOf("email" to "a@example.com")
        queuedRokt.selectPlacements(identifier = "coldStartView", attributes = attributes)
        attributes["email"] = "mutated@example.com"
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-later")

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        assertEquals(1, scheduler.entries.size)
        assertEquals(COLD_START_TIMEOUT_MS, scheduler.entries[0].delayMs)

        fixture.completeKitLoad()

        assertTrue(scheduler.entries[0].cancelled)
        verify(roktListener).selectPlacements(eq("coldStartView"), any(), any(), any(), any(), any(), any())
        assertEquals("a@example.com", dispatchedAttributes?.get("email"))
        assertEquals("sv-cold-start", observedSnapshot?.value)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_whenTimeoutExpires_dropsCallAndDoesNotForwardLater() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "coldStartView", attributes = mapOf("k" to "v"))
        scheduler.fireAll()
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_whenKitsLoadWithoutRokt_doesNotForward() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = false,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "coldStartView", attributes = emptyMap())
        fixture.completeKitLoad()

        assertTrue(scheduler.entries[0].cancelled)
        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_whenKitsAlreadyLoadedAndRoktMissing_doesNotQueue() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = true,
            roktActiveAfterLoad = false,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "missingView", attributes = emptyMap())

        assertTrue(scheduler.entries.isEmpty())
        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_whenClearSessionCalled_cancelsQueuedCall() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "coldStartView", attributes = mapOf("k" to "v"))
        fixture.rokt.clearSession()
        fixture.completeKitLoad()

        assertTrue(scheduler.entries[0].cancelled)
        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectShoppableAds_beforeKitsLoaded_queuesAndForwardsOnLoad() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectShoppableAds(identifier = "shoppableCold", attributes = mapOf("k" to "v"))
        verify(roktListener, never()).selectShoppableAds(any(), any(), any(), any())

        fixture.completeKitLoad()

        assertTrue(scheduler.entries[0].cancelled)
        verify(roktListener).selectShoppableAds(eq("shoppableCold"), any(), any(), isNull())
    }

    @Test
    fun testEvents_beforeKitsLoaded_waitsAndEmitsOnceKitsLoad() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(roktListener.events("coldEvents")).thenReturn(flowOf(RoktEvent.ShowLoadingIndicator))

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("coldEvents").collect { collected.add(it) }
        }
        runCurrent()
        assertTrue(collected.isEmpty())

        fixture.completeKitLoad()
        job.join()

        assertEquals(listOf<RoktEvent>(RoktEvent.ShowLoadingIndicator), collected)
    }

    @Test
    fun testEvents_beforeKitsLoaded_timesOutCleanly() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 50L

        val collected = fixture.rokt.events("coldEvents").toList()

        assertTrue(collected.isEmpty())
    }

    @Test
    fun testColdStartDefaultTimeout_isThreeSeconds() {
        assertEquals(3_000L, COLD_START_TIMEOUT_MS)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_timesOutEmitsPlacementFailureOnceOnEvents() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.elapsedTimeMs = { 1_000L }

        fixture.rokt.selectPlacements(identifier = "coldTimeout", attributes = emptyMap())
        assertEquals(3_000L, scheduler.entries[0].delayMs)
        scheduler.entries[0].runnable.run()

        val collected = fixture.rokt.events("coldTimeout").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("coldTimeout")), collected)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_activityChanged_dropsAndEmitsPlacementFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val activityA = org.mockito.Mockito.mock(Activity::class.java)
        val activityB = org.mockito.Mockito.mock(Activity::class.java)
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(WeakReference(activityA))

        fixture.rokt.selectPlacements(identifier = "pageChanged", attributes = emptyMap())
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(WeakReference(activityB))
        `when`(roktListener.events("pageChanged")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        val collected = fixture.rokt.events("pageChanged").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("pageChanged")), collected)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_unknownActivity_keepsAndForwardsOnLoad() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(null)

        fixture.rokt.selectPlacements(identifier = "unknownPage", attributes = mapOf("k" to "v"))
        fixture.completeKitLoad()

        verify(roktListener).selectPlacements(eq("unknownPage"), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_twoCallsWhileHeld_onlyFirstRunsAndSecondEmitsPlacementFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "firstHeld", attributes = emptyMap())
        fixture.rokt.selectPlacements(identifier = "secondHeld", attributes = emptyMap())
        `when`(roktListener.events("secondHeld")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener).selectPlacements(eq("firstHeld"), any(), any(), any(), any(), any(), any())
        verify(roktListener, never()).selectPlacements(eq("secondHeld"), any(), any(), any(), any(), any(), any())
        val secondEvents = fixture.rokt.events("secondHeld").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("secondHeld")), secondEvents)
    }

    @Test
    fun testSelectPlacements_twoCallsSameIdentifierWhileHeld_onlyFirstRunsAndNoFalseFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "dupSame", attributes = emptyMap())
        fixture.rokt.selectPlacements(identifier = "dupSame", attributes = emptyMap())
        `when`(roktListener.events("dupSame")).thenReturn(flowOf(RoktEvent.ShowLoadingIndicator))
        fixture.completeKitLoad()

        verify(roktListener, org.mockito.Mockito.times(1))
            .selectPlacements(eq("dupSame"), any(), any(), any(), any(), any(), any())
        val events = fixture.rokt.events("dupSame").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.ShowLoadingIndicator), events)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_setSessionCalled_dropsAndEmitsPlacementFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )

        fixture.rokt.selectPlacements(identifier = "sessionChanged", attributes = emptyMap())
        fixture.rokt.setSession(com.mparticle.rokt.RoktSession("sid", "stoken"))
        `when`(roktListener.events("sessionChanged")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        val events = fixture.rokt.events("sessionChanged").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("sessionChanged")), events)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_firstIdentifyFromNull_keepsAndForwardsOnLoad() {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        val identity = org.mockito.Mockito.mock(com.mparticle.identity.IdentityApi::class.java)
        val firstUser = org.mockito.Mockito.mock(com.mparticle.identity.MParticleUser::class.java)
        `when`(mParticle.Identity()).thenReturn(identity)
        `when`(identity.currentUser).thenReturn(null)
        `when`(firstUser.id).thenReturn(42L)

        fixture.rokt.selectPlacements(identifier = "firstInstall", attributes = emptyMap())
        `when`(identity.currentUser).thenReturn(firstUser)
        fixture.completeKitLoad()

        verify(roktListener).selectPlacements(eq("firstInstall"), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_userIdChanged_dropsAndEmitsPlacementFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        val identity = org.mockito.Mockito.mock(com.mparticle.identity.IdentityApi::class.java)
        val userA = org.mockito.Mockito.mock(com.mparticle.identity.MParticleUser::class.java)
        val userB = org.mockito.Mockito.mock(com.mparticle.identity.MParticleUser::class.java)
        `when`(mParticle.Identity()).thenReturn(identity)
        `when`(userA.id).thenReturn(1L)
        `when`(userB.id).thenReturn(2L)
        `when`(identity.currentUser).thenReturn(userA)

        fixture.rokt.selectPlacements(identifier = "userChanged", attributes = emptyMap())
        `when`(identity.currentUser).thenReturn(userB)
        `when`(roktListener.events("userChanged")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        val events = fixture.rokt.events("userChanged").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("userChanged")), events)
    }

    @Test
    fun testEvents_timesOutBeforeLateSelectPlacements_dropsHeldPlacementAndDoesNotReplay() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 50L

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("earlyEvents").collect { collected.add(it) }
        }
        runCurrent()
        fixture.rokt.selectPlacements(identifier = "earlyEvents", attributes = emptyMap())
        job.join()
        fixture.completeKitLoad()

        assertTrue(scheduler.entries[0].cancelled)
        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("earlyEvents")), collected)
    }

    @Test
    fun testEvents_waitsUntilHeldPlacementDeadline_andForwardsWhenKitLoadsInTime() = runTest {
        val scheduler = FakeTimeoutScheduler()
        var nowMs = 1_000L
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 50L
        fixture.rokt.elapsedTimeMs = { nowMs }
        `when`(roktListener.events("extendedEvents")).thenReturn(flowOf(RoktEvent.ShowLoadingIndicator))

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("extendedEvents").collect { collected.add(it) }
        }
        runCurrent()
        nowMs = 1_025L
        fixture.rokt.selectPlacements(identifier = "extendedEvents", attributes = emptyMap())
        nowMs = 1_050L
        advanceTimeBy(50L)
        runCurrent()

        assertTrue(job.isActive)
        assertFalse(scheduler.entries[0].cancelled)
        assertTrue(collected.isEmpty())

        fixture.completeKitLoad()
        job.join()

        verify(roktListener).selectPlacements(eq("extendedEvents"), any(), any(), any(), any(), any(), any())
        assertEquals(listOf<RoktEvent>(RoktEvent.ShowLoadingIndicator), collected)
    }

    @Test
    fun testOnKitsLoaded_whenReplayThrows_emitsPlacementFailureAndReleasesWaiters() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        org.mockito.Mockito.doThrow(IllegalStateException("boom"))
            .`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        `when`(roktListener.events("throwingReplay")).thenReturn(flowOf())

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("throwingReplay").collect { collected.add(it) }
        }
        runCurrent()
        fixture.rokt.selectPlacements(identifier = "throwingReplay", attributes = emptyMap())
        fixture.completeKitLoad()
        job.join()

        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("throwingReplay")), collected)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_activityPaused_keepsAndForwardsOnLoad() {
        val scheduler = FakeTimeoutScheduler()
        val activityA = org.mockito.Mockito.mock(Activity::class.java)
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(WeakReference(activityA))

        fixture.rokt.selectPlacements(identifier = "pausedPage", attributes = emptyMap())
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(null)
        fixture.completeKitLoad()

        verify(roktListener).selectPlacements(eq("pausedPage"), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_activityFinishing_dropsAndEmitsPlacementFailure() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val activityA = org.mockito.Mockito.mock(Activity::class.java)
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(WeakReference(activityA))

        fixture.rokt.selectPlacements(identifier = "finishingPage", attributes = emptyMap())
        `when`(activityA.isFinishing).thenReturn(true)
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(null)
        `when`(roktListener.events("finishingPage")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        val collected = fixture.rokt.events("finishingPage").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("finishingPage")), collected)
    }

    @Test
    fun testSelectPlacements_beforeKitsLoaded_staleBufferedFailureExpiresAfterTimeout() = runTest {
        val scheduler = FakeTimeoutScheduler()
        var nowMs = 1_000L
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 3_000L
        fixture.rokt.elapsedTimeMs = { nowMs }
        `when`(roktListener.events("staleFailure")).thenReturn(flowOf(RoktEvent.ShowLoadingIndicator))

        fixture.rokt.selectPlacements(identifier = "staleFailure", attributes = emptyMap())
        scheduler.entries[0].runnable.run()
        fixture.completeKitLoad()
        nowMs = 4_000L

        val collected = fixture.rokt.events("staleFailure").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.ShowLoadingIndicator), collected)
    }

    @Test
    fun testEvents_beforeKitsLoaded_kitsLoadWithoutRokt_withNoPlacementCall_emitsNothing() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = false,
            scheduler = scheduler,
        )

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("missingKit").collect { collected.add(it) }
        }
        runCurrent()
        fixture.completeKitLoad()
        runCurrent()
        assertTrue(job.isCompleted)

        assertTrue(collected.isEmpty())
    }

    @Test
    fun testEvents_beforeKitsLoaded_kitsLoadWithoutRokt_withHeldPlacement_emitsPlacementFailureOnce() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = false,
            scheduler = scheduler,
        )

        val collected = mutableListOf<RoktEvent>()
        val job = launch {
            fixture.rokt.events("missingKit").collect { collected.add(it) }
        }
        runCurrent()
        fixture.rokt.selectPlacements(identifier = "missingKit", attributes = emptyMap())
        fixture.completeKitLoad()
        job.join()

        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("missingKit")), collected)
    }

    @Test
    fun testEvents_beforeKitsLoaded_countsTimeoutFromEventsCallTime() = runTest {
        val scheduler = FakeTimeoutScheduler()
        var nowMs = 1_000L
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 3_000L
        fixture.rokt.elapsedTimeMs = { nowMs }

        val flow = fixture.rokt.events("delayedCollect")
        fixture.rokt.selectPlacements(identifier = "delayedCollect", attributes = emptyMap())
        nowMs = 4_500L
        val collected = flow.toList()
        assertTrue(scheduler.entries[0].cancelled)
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(any(), any(), any(), any(), any(), any(), any())
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("delayedCollect")), collected)
    }

    @Test
    fun testEvents_expiredFlowDoesNotCancelFreshPlacementWithSameIdentifier() = runTest {
        val scheduler = FakeTimeoutScheduler()
        var nowMs = 1_000L
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 3_000L
        fixture.rokt.elapsedTimeMs = { nowMs }

        val staleFlow = fixture.rokt.events("reusedId")
        nowMs = 5_000L
        fixture.rokt.selectPlacements(identifier = "reusedId", attributes = emptyMap())
        val collected = staleFlow.toList()

        assertTrue(collected.isEmpty())
        assertFalse(scheduler.entries[0].cancelled)
        fixture.completeKitLoad()
        verify(roktListener).selectPlacements(eq("reusedId"), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun testSelectPlacements_activityPausedBeforeNextActivityCreates_replacesHeldCall() = runTest {
        val scheduler = FakeTimeoutScheduler()
        val activityA = org.mockito.Mockito.mock(Activity::class.java)
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(WeakReference(activityA))

        fixture.rokt.selectPlacements(identifier = "fromA", attributes = emptyMap())
        `when`(fixture.wrapper.getCurrentActivity()).thenReturn(null)
        fixture.rokt.selectPlacements(identifier = "fromB", attributes = emptyMap())
        `when`(roktListener.events("fromA")).thenReturn(flowOf())
        fixture.completeKitLoad()

        verify(roktListener, never()).selectPlacements(eq("fromA"), any(), any(), any(), any(), any(), any())
        verify(roktListener).selectPlacements(eq("fromB"), any(), any(), any(), any(), any(), any())
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("fromA")), fixture.rokt.events("fromA").toList())
    }

    @Test
    fun testBufferedFailures_expireIndividuallyByTimestamp() = runTest {
        val scheduler = FakeTimeoutScheduler()
        var nowMs = 1_000L
        val fixture = newWrapperBackedRokt(
            kitsLoaded = false,
            roktActiveAfterLoad = true,
            scheduler = scheduler,
        )
        fixture.rokt.coldStartTimeoutMs = 3_000L
        fixture.rokt.elapsedTimeMs = { nowMs }
        `when`(roktListener.events("mixedAge")).thenReturn(flowOf())

        fixture.rokt.selectPlacements(identifier = "mixedAge", attributes = emptyMap())
        scheduler.entries[0].runnable.run()
        nowMs = 3_000L
        fixture.rokt.selectPlacements(identifier = "mixedAge", attributes = emptyMap())
        scheduler.entries[1].runnable.run()
        nowMs = 4_500L
        fixture.completeKitLoad()

        val collected = fixture.rokt.events("mixedAge").toList()
        assertEquals(listOf<RoktEvent>(RoktEvent.PlacementFailure("mixedAge")), collected)
    }

    @Test
    fun testColdStartDefaultTimeout_hasNoPublicCompanion() {
        assertFalse(Rokt::class.java.declaredClasses.any { it.simpleName == "Companion" })
    }

    @Test
    fun testSelectPlacementsForWrapperRoute_doesNotSeedFallbackIdWhenNonFallbackOrError() {
        val mainLooper = org.mockito.Mockito.mock(Looper::class.java)
        org.powermock.api.mockito.PowerMockito.mockStatic(Looper::class.java)
        `when`(Looper.getMainLooper()).thenReturn(mainLooper)
        `when`(Looper.myLooper()).thenReturn(mainLooper)

        val internal = org.mockito.Mockito.mock(MParticle.Internal::class.java)
        val appStateManager = org.mockito.Mockito.mock(AppStateManager::class.java)
        val session = org.mockito.Mockito.mock(Session::class.java)
        `when`(mParticle.Internal()).thenReturn(internal)
        `when`(internal.appStateManager).thenReturn(appStateManager)
        `when`(mParticle.currentSession).thenReturn(session)
        `when`(session.sessionUUID).thenReturn("SESSION-1")
        `when`(appStateManager.getOrCreateScreenViewIdForPlacement()).thenReturn("sv-previous-page")
        `when`(internal.resolveWrapperRouteScreenViewIdResult("route-unknown")).thenReturn(
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            ),
        )
        `when`(internal.resolveWrapperRouteScreenViewIdResult("route-resolved")).thenReturn(
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.RESOLVED,
                "sv-current-page",
            ),
        )
        `when`(internal.resolveWrapperRouteScreenViewIdResult("route-error")).thenThrow(
            RuntimeException("lookup failed"),
        )
        `when`(internal.resolveWrapperRouteScreenViewIdResult("route-linkage-error")).thenThrow(
            NoSuchMethodError("inner linkage failure"),
        )
        `when`(internal.resolveWrapperRouteScreenViewIdResult("route-fallback")).thenReturn(
            com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult(
                com.mparticle.internal.AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
            ),
        )

        val capturedSnapshots = mutableListOf<ScreenViewIdSnapshot?>()
        `when`(mParticleUser.getUserAttributes(any()))
            .thenAnswer { invocation ->
                val listener = invocation.getArgument<UserAttributeListenerType>(0)
                if (listener is TypedUserAttributeListener) {
                    listener.onUserAttributesReceived(emptyMap(), emptyMap(), 1L)
                }
                null
            }
        org.mockito.Mockito.doAnswer {
            capturedSnapshots.add(RoktKit.currentCapturedScreenViewId())
            null
        }.`when`(roktListener).selectPlacements(any(), any(), any(), any(), any(), any(), any())

        rokt.selectPlacementsForWrapperRoute(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
            routeKey = "route-unknown",
        )
        rokt.selectPlacementsForWrapperRoute(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
            routeKey = "route-resolved",
        )
        rokt.selectPlacementsForWrapperRoute(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
            routeKey = "route-error",
        )
        rokt.selectPlacementsForWrapperRoute(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
            routeKey = "route-linkage-error",
        )
        assertEquals(4, capturedSnapshots.size)
        assertNull(capturedSnapshots[0]?.value)
        assertEquals("route-unknown", capturedSnapshots[0]?.routeKey)
        assertNull(capturedSnapshots[1]?.value)
        assertEquals("route-resolved", capturedSnapshots[1]?.routeKey)
        assertNull(capturedSnapshots[2]?.value)
        assertEquals("route-error", capturedSnapshots[2]?.routeKey)
        assertNull(capturedSnapshots[3]?.value)
        assertEquals("route-linkage-error", capturedSnapshots[3]?.routeKey)
        verify(appStateManager, never()).getOrCreateScreenViewIdForPlacement()

        rokt.selectPlacementsForWrapperRoute(
            identifier = "checkout",
            attributes = mapOf("cart_value" to "42.00"),
            routeKey = "route-fallback",
        )
        assertEquals(5, capturedSnapshots.size)
        assertEquals("sv-previous-page", capturedSnapshots[4]?.value)
        assertEquals("route-fallback", capturedSnapshots[4]?.routeKey)
    }
}
