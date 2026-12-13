package com.mparticle.internal

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MockMParticle
import com.mparticle.internal.Constants.MessageKey
import com.mparticle.internal.database.services.MParticleDBManager
import com.mparticle.internal.messages.BaseMPMessage
import com.mparticle.mock.MockContext
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.MockedStatic
import org.mockito.Mockito
import java.lang.ref.WeakReference
import java.util.Random

class ScreenViewIdTest {
    private lateinit var looperStatic: MockedStatic<Looper>
    private lateinit var context: MockContext
    private lateinit var configManager: ConfigManager
    private lateinit var appStateManager: AppStateManager
    private lateinit var messageManager: MessageManager
    private lateinit var messageHandler: MessageHandler
    private lateinit var uploadHandler: UploadHandler
    private lateinit var mp: MockMParticle
    private var nowMs: Long = 10_000L

    @Before
    fun setUp() {
        looperStatic = Mockito.mockStatic(Looper::class.java)
        val looper: Looper = Mockito.mock(Looper::class.java)
        Mockito.`when`(Looper.getMainLooper()).thenReturn(looper)

        mp = MockMParticle()
        MParticle.setInstance(mp)
        context = MockContext()
        configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(configManager.apiKey).thenReturn("test-api-key")
        Mockito.`when`(configManager.isEnabled).thenReturn(true)
        Mockito.`when`(configManager.mpid).thenReturn(1L)
        Mockito
            .`when`(configManager.userStorage)
            .thenReturn(UserStorage.create(context, Random().nextInt().toLong()))

        nowMs = 10_000L
        appStateManager = AppStateManager(context, true)
        appStateManager.clockOverrideMs = { nowMs }
        appStateManager.delayedBackgroundCheckHandler = Mockito.mock(Handler::class.java)
        appStateManager.setConfigManager(configManager)
        appStateManager.session.start(context)

        messageHandler = Mockito.mock(MessageHandler::class.java)
        uploadHandler = Mockito.mock(UploadHandler::class.java)
        Mockito
            .`when`(messageHandler.obtainMessage(Mockito.anyInt(), Mockito.any()))
            .thenAnswer { invocation ->
                Message().apply {
                    what = invocation.getArgument(0)
                    obj = invocation.getArgument(1)
                }
            }
        Mockito.`when`(messageHandler.obtainMessage(Mockito.anyInt())).thenReturn(Message())

        messageManager =
            MessageManager(
                context,
                configManager,
                MParticle.InstallType.AutoDetect,
                appStateManager,
                Mockito.mock(MParticleDBManager::class.java),
                messageHandler,
                uploadHandler,
            )
        messageManager.attachScreenViewId = true
        appStateManager.setMessageManager(messageManager)
        setMParticleField("mAppStateManager", appStateManager)
        setMParticleField("mConfigManager", configManager)
        setMParticleField("mMessageManager", messageManager)
    }

    private fun setMParticleField(name: String, value: Any) {
        val field = MParticle::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(mp, value)
    }

    private fun mockActivityWithComponent(className: String, callingClassName: String? = null): Activity {
        val activity = Mockito.mock(Activity::class.java)
        val component = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(component.className).thenReturn(className)
        Mockito.`when`(activity.componentName).thenReturn(component)
        if (callingClassName != null) {
            val caller = Mockito.mock(ComponentName::class.java)
            Mockito.`when`(caller.className).thenReturn(callingClassName)
            Mockito.`when`(activity.callingActivity).thenReturn(caller)
        }
        return activity
    }

    @After
    fun tearDown() {
        looperStatic.close()
    }

    @Test
    fun testMintOrAdoptScreenViewIdMintsDistinctIdsPerScreen() {
        val homeActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(homeActivity)

        val firstId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(firstId)
        Assert.assertEquals(firstId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(firstId, appStateManager.getOrCreateScreenViewIdForPlacement())

        val secondId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(secondId)
        Assert.assertNotEquals(firstId, secondId)
        Assert.assertEquals(secondId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testPendingScreenViewIdAdoptedWithinWindowOnSameActivity() {
        val checkoutActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(checkoutActivity)

        val reservedId = appStateManager.reservePendingScreenViewId()
        nowMs += 16L
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        val adoptedId = appStateManager.mintOrAdoptScreenViewId()

        Assert.assertEquals(reservedId, placementId)
        Assert.assertEquals(reservedId, adoptedId)
        Assert.assertEquals(reservedId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testPlacementBeforeLogScreenOnSameActivitySharesScreenViewIdWithinTtl() {
        val productActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(productActivity)

        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        nowMs += 500L
        val adoptedId = appStateManager.mintOrAdoptScreenViewId()

        Assert.assertEquals(placementId, adoptedId)
        Assert.assertEquals(placementId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testPendingScreenViewIdRejectedAfterTtlExpires() {
        val homeActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(homeActivity)

        val pendingId = appStateManager.reservePendingScreenViewId()
        nowMs += 2_001L
        val mintedId = appStateManager.mintOrAdoptScreenViewId()

        Assert.assertNotEquals(pendingId, mintedId)
        Assert.assertEquals(mintedId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testPendingScreenViewIdRejectedWhenActivityChanges() {
        val homeActivity = Mockito.mock(Activity::class.java)
        val settingsActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(homeActivity)

        val homePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        nowMs += 100L
        appStateManager.currentActivity = WeakReference(settingsActivity)

        val settingsScreenId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotEquals(homePlacementId, settingsScreenId)
        Assert.assertEquals(settingsScreenId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testMessageManagerAttachesScreenViewIdToUploadedMessageWithoutMutatingEvent() {
        val checkoutActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(checkoutActivity)

        val screenViewId = appStateManager.mintOrAdoptScreenViewId()
        val event =
            MPEvent
                .Builder("Checkout")
                .customAttributes(mapOf("step" to "payment"))
                .build()

        val message = messageManager.logScreen(event, true)!!
        val attrs = message.getJSONObject(MessageKey.ATTRIBUTES)
        Assert.assertEquals("payment", attrs.getString("step"))
        Assert.assertEquals(screenViewId, attrs.getString("screen_view_id"))
        Assert.assertFalse(event.customAttributeStrings?.containsKey("screen_view_id") ?: false)
    }

    @Test
    fun testMessageManagerAttachesScreenViewIdWhenEventHasNoCustomAttributes() {
        val homeActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(homeActivity)
        val screenViewId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenViewId)
        val event = MPEvent.Builder("Home").build()

        val message = messageManager.logScreen(event, true)!!
        val attrs = message.getJSONObject(MessageKey.ATTRIBUTES)
        Assert.assertEquals(screenViewId, attrs.getString("screen_view_id"))
        Assert.assertNull(event.customAttributeStrings)
    }

    @Test
    fun testMessageManagerPreservesCallerProvidedScreenViewIdAndSkipsStoppedEvents() {
        val customActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(customActivity)
        appStateManager.mintOrAdoptScreenViewId()
        val customEvent =
            MPEvent
                .Builder("CustomScreen")
                .customAttributes(mapOf("screen_view_id" to "caller-supplied-id"))
                .build()

        val startedMessage = messageManager.logScreen(customEvent, true)!!
        Assert.assertEquals(
            "caller-supplied-id",
            startedMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )

        val stoppedEvent = MPEvent.Builder("StoppedScreen").build()
        val stoppedMessage = messageManager.logScreen(stoppedEvent, false)!!
        Assert.assertFalse(stoppedMessage.has(MessageKey.ATTRIBUTES))
    }

    @Test
    fun testEndSessionShutdownAndOptOutClearScreenViewIdState() {
        val activity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(activity)
        val firstId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertEquals(firstId, appStateManager.getCurrentScreenViewId())

        appStateManager.endSession()
        Assert.assertNull(appStateManager.getCurrentScreenViewId())

        val secondId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(secondId)
        appStateManager.shutdown()
        Assert.assertNull(appStateManager.getCurrentScreenViewId())

        val thirdId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(thirdId)
        var optedOutState = false
        Mockito.`when`(configManager.optedOut).thenAnswer { optedOutState }
        Mockito
            .doAnswer { invocation ->
                optedOutState = invocation.getArgument(0)
                null
            }.`when`(configManager)
            .setOptOut(Mockito.anyBoolean())
        MParticle.getInstance()!!.setOptOut(true)
        Assert.assertTrue(optedOutState)
        Assert.assertTrue(configManager.isEnabled)
        Assert.assertNull(appStateManager.getCurrentScreenViewId())
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
        Assert.assertNull(appStateManager.reservePendingScreenViewId())
        Assert.assertNull(appStateManager.mintOrAdoptScreenViewId())
        Assert.assertNull(appStateManager.mintOrAdoptScreenViewId("caller-opted-out-id"))
        Assert.assertNull(appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testEarlyLogScreenBeforeResumeOmitsInferredIdAndSuppressesPlacementReplacement() {
        val activityA = Mockito.mock(Activity::class.java)
        val activityB = Mockito.mock(Activity::class.java)

        appStateManager.onActivityResumed(activityA)
        val screenAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenAId)
        appStateManager.onActivityPaused(activityA)
        Assert.assertNull(appStateManager.currentActivity)

        // Activity B logs an ID-less screen in onCreate before onActivityResumed runs.
        appStateManager.onActivityCreated(activityB, null)
        Assert.assertNull(appStateManager.mintOrAdoptScreenViewId())

        // Resuming Activity B does not bind an inferred ID or manufacture a placement-only replacement.
        appStateManager.onActivityResumed(activityB)
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())

        // Normal correlation resumes on a positively identified screen entry.
        val screenBId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenBId)
        Assert.assertNotEquals(screenAId, screenBId)
        Assert.assertEquals(screenBId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testEarlyLogScreenWithExplicitCallerIdBeforeResumeBindsForPlacement() {
        val activityA = Mockito.mock(Activity::class.java)
        val activityB = Mockito.mock(Activity::class.java)
        val recreatedActivity = Mockito.mock(Activity::class.java)
        val savedInstanceState = Mockito.mock(Bundle::class.java)

        appStateManager.onActivityResumed(activityA)
        val screenAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenAId)
        appStateManager.onActivityPaused(activityA)
        Assert.assertNull(appStateManager.currentActivity)

        // Activity B passes an explicit screen_view_id to logScreen in onCreate before onResume.
        appStateManager.onActivityCreated(activityB, null)
        val earlyEvent =
            MPEvent
                .Builder("EarlyExplicitScreen")
                .customAttributes(mapOf("screen_view_id" to "caller-early-id"))
                .build()
        MParticle.getInstance()!!.logScreen(earlyEvent)

        val messageCaptor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeastOnce()).sendMessage(messageCaptor.capture())
        val earlyScreenMessage =
            messageCaptor.allValues
                .mapNotNull { it.obj as? BaseMPMessage }
                .first { it.optString("n") == "EarlyExplicitScreen" }
        Assert.assertEquals(
            "caller-early-id",
            earlyScreenMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )

        // Resuming Activity B preserves the caller-supplied ID for placements.
        appStateManager.onActivityResumed(activityB)
        Assert.assertEquals("caller-early-id", appStateManager.getCurrentScreenViewId())
        Assert.assertEquals("caller-early-id", appStateManager.getOrCreateScreenViewIdForPlacement())

        // A recreated Activity passing an explicit screen_view_id in onStart also binds it for placements.
        appStateManager.onActivityPaused(activityB)
        appStateManager.onActivityCreated(recreatedActivity, savedInstanceState)
        appStateManager.onActivityStarted(recreatedActivity)
        val recreatedEvent =
            MPEvent
                .Builder("RecreatedExplicitScreen")
                .customAttributes(mapOf("screen_view_id" to "caller-recreated-id"))
                .build()
        MParticle.getInstance()!!.logScreen(recreatedEvent)
        appStateManager.onActivityResumed(recreatedActivity)
        Assert.assertEquals("caller-recreated-id", appStateManager.getCurrentScreenViewId())
        Assert.assertEquals("caller-recreated-id", appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testSingleTopOnNewIntentExplicitScreenViewIdCorrelatesWithPlacementAfterResume() {
        val singleTopActivity = Mockito.mock(Activity::class.java)
        val otherActivity = Mockito.mock(Activity::class.java)

        appStateManager.onActivityResumed(singleTopActivity)
        val initialId = appStateManager.mintOrAdoptScreenViewId("initial-screen-id")
        Assert.assertEquals("initial-screen-id", initialId)
        Assert.assertEquals("initial-screen-id", appStateManager.getCurrentScreenViewId())
        Assert.assertEquals("initial-screen-id", appStateManager.getOrCreateScreenViewIdForPlacement())

        // Foreground singleTop deep link: Android pauses the Activity, calls onNewIntent, then resumes it.
        appStateManager.onActivityPaused(singleTopActivity)
        Assert.assertNull(appStateManager.currentActivity)

        val deepLinkEvent =
            MPEvent
                .Builder("SingleTopDeepLinkScreen")
                .customAttributes(mapOf("screen_view_id" to "single-top-deeplink-id"))
                .build()
        MParticle.getInstance()!!.logScreen(deepLinkEvent)

        val messageCaptor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeastOnce()).sendMessage(messageCaptor.capture())
        val deepLinkMessage =
            messageCaptor.allValues
                .mapNotNull { it.obj as? BaseMPMessage }
                .first { it.optString("n") == "SingleTopDeepLinkScreen" }
        Assert.assertEquals(
            "single-top-deeplink-id",
            deepLinkMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )

        appStateManager.onActivityResumed(singleTopActivity)
        Assert.assertEquals("single-top-deeplink-id", appStateManager.getCurrentScreenViewId())
        Assert.assertEquals("single-top-deeplink-id", appStateManager.getOrCreateScreenViewIdForPlacement())

        // If a different Activity resumes after a pause-time explicit ID, it does not inherit that ID.
        appStateManager.onActivityPaused(singleTopActivity)
        appStateManager.mintOrAdoptScreenViewId("paused-only-id")
        appStateManager.onActivityResumed(otherActivity)
        val otherPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(otherPlacementId)
        Assert.assertNotEquals("paused-only-id", otherPlacementId)
        Assert.assertNotEquals("single-top-deeplink-id", otherPlacementId)
    }

    @Test
    fun testSingleTopOnNewIntentWithoutCallerIdDropsBindingAndSuppressesPlacementsUntilResumedLogScreen() {
        val singleTopActivity = Mockito.mock(Activity::class.java)
        val otherActivity = Mockito.mock(Activity::class.java)

        appStateManager.onActivityResumed(singleTopActivity)
        val initialId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(initialId)
        Assert.assertEquals(initialId, appStateManager.getCurrentScreenViewId())

        // Foreground singleTop deep link without a caller-supplied screen_view_id.
        appStateManager.onActivityPaused(singleTopActivity)
        Assert.assertNull(appStateManager.currentActivity)

        MParticle.getInstance()!!.logScreen("SingleTopDeepLinkNoCallerIdScreen")

        val messageCaptor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeastOnce()).sendMessage(messageCaptor.capture())
        val deepLinkMessage =
            messageCaptor.allValues
                .mapNotNull { it.obj as? BaseMPMessage }
                .first { it.optString("n") == "SingleTopDeepLinkNoCallerIdScreen" }
        val attrs = deepLinkMessage.optJSONObject(MessageKey.ATTRIBUTES)
        Assert.assertTrue(attrs == null || !attrs.has("screen_view_id"))

        appStateManager.onActivityResumed(singleTopActivity)
        Assert.assertNull(appStateManager.getCurrentScreenViewId())
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())

        val resumedId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(resumedId)
        Assert.assertNotEquals(initialId, resumedId)
        Assert.assertEquals(resumedId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(resumedId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Visiting another Activity in the same task clears suppression on the prior visit.
        appStateManager.onActivityPaused(singleTopActivity)
        MParticle.getInstance()!!.logScreen("SingleTopDeepLinkBeforeNavigation")
        appStateManager.onActivityResumed(singleTopActivity)
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(singleTopActivity)
        appStateManager.onActivityResumed(otherActivity)
        appStateManager.onActivityPaused(otherActivity)
        appStateManager.onActivityResumed(singleTopActivity)
        val returnedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(returnedPlacementId)
        Assert.assertEquals(returnedPlacementId, appStateManager.mintOrAdoptScreenViewId())
    }

    @Test
    fun testRecreatedActivityDoesNotInheritPreviousIdOrManufacturePlacementReplacement() {
        val originalActivity = Mockito.mock(Activity::class.java)
        val recreatedActivity = Mockito.mock(Activity::class.java)
        val savedInstanceState = Mockito.mock(Bundle::class.java)

        appStateManager.onActivityResumed(originalActivity)
        val originalId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(originalId)

        appStateManager.onActivityPaused(originalActivity)
        appStateManager.onActivityDestroyed(originalActivity)
        appStateManager.onActivityCreated(recreatedActivity, savedInstanceState)
        appStateManager.onActivityResumed(recreatedActivity)

        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())

        val freshId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(freshId)
        Assert.assertNotEquals(originalId, freshId)
        Assert.assertEquals(freshId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testOverlayPlacementReusesUnderlyingPartnerIdAndOmitsWhenUnknown() {
        val checkoutActivity = Mockito.mock(Activity::class.java)
        val overlayActivity = Mockito.mock(Activity::class.java)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }

        // Overlay with no established partner visit omits inferred ID.
        appStateManager.onActivityResumed(overlayActivity)
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
        appStateManager.onActivityPaused(overlayActivity)

        // Partner Activity establishes a visit, then overlay opens and requests a placement.
        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(overlayActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Returning to the partner Activity keeps the same visit ID.
        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityResumed(checkoutActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Destroying the partner Activity clears the overlay's copied visit ID.
        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(overlayActivity)
        appStateManager.onActivityDestroyed(checkoutActivity)
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testNestedPaymentActivitiesFromOverlayPreservePartnerVisitIdOnReturn() {
        val checkoutActivity = mockActivityWithComponent("com.example.app.CheckoutActivity")
        val roktOverlayActivity = mockActivityWithComponent("com.rokt.roktsdk.ui.overlay.RoktModalActivity")
        val roktPaymentActivity = mockActivityWithComponent("com.rokt.payment.extension.RoktStripePaymentActivity")
        val paymentSheetActivity =
            mockActivityWithComponent(
                className = "com.stripe.android.paymentsheet.PaymentSheetActivity",
                callingClassName = "com.rokt.payment.extension.RoktStripePaymentActivity",
            )
        val paymentAuthActivity =
            mockActivityWithComponent(
                className = "com.example.payment.ChallengeActivity",
                callingClassName = "com.stripe.android.paymentsheet.PaymentSheetActivity",
            )
        val nextPartnerActivity = mockActivityWithComponent("com.example.app.NextPartnerActivity")
        appStateManager.overlayActivityPredicate = { it === roktOverlayActivity || it === roktPaymentActivity }

        // Partner checkout establishes a visit ID.
        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Rokt overlay and payment Activity open, then launch nested third-party payment UIs.
        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(roktPaymentActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(roktPaymentActivity)
        appStateManager.onActivityResumed(paymentSheetActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(paymentSheetActivity)
        appStateManager.onActivityResumed(paymentAuthActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Full return sequence back to the originating checkout Activity.
        appStateManager.onActivityPaused(paymentAuthActivity)
        appStateManager.onActivityResumed(paymentSheetActivity)
        appStateManager.onActivityDestroyed(paymentAuthActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(paymentSheetActivity)
        appStateManager.onActivityResumed(roktPaymentActivity)
        appStateManager.onActivityDestroyed(paymentSheetActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(roktPaymentActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityDestroyed(roktPaymentActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(checkoutActivity)
        appStateManager.onActivityDestroyed(roktOverlayActivity)
        Assert.assertEquals(checkoutId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Navigating onward from checkout to a different partner Activity still starts a new visit.
        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(nextPartnerActivity)
        val nextPartnerId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(nextPartnerId)
        Assert.assertNotEquals(checkoutId, nextPartnerId)
    }

    @Test
    fun testRecreatedNestedPaymentActivityAndDeepLinkedHostActivityDuringOverlay() {
        val checkoutActivity = mockActivityWithComponent("com.example.app.CheckoutActivity")
        val roktOverlayActivity = mockActivityWithComponent("com.rokt.roktsdk.ui.overlay.RoktModalActivity")
        val paymentSheetOriginal =
            mockActivityWithComponent(
                className = "com.stripe.android.paymentsheet.PaymentSheetActivity",
                callingClassName = "com.rokt.roktsdk.ui.overlay.RoktModalActivity",
            )
        val paymentSheetRecreated =
            mockActivityWithComponent(
                className = "com.stripe.android.paymentsheet.PaymentSheetActivity",
                callingClassName = "com.rokt.roktsdk.ui.overlay.RoktModalActivity",
            )
        val deepLinkHostActivity = mockActivityWithComponent("com.example.app.DeepLinkHostActivity")
        val savedInstanceState = Mockito.mock(Bundle::class.java)
        appStateManager.overlayActivityPredicate = { it === roktOverlayActivity }

        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)

        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(paymentSheetOriginal)

        // Foreground payment Activity is destroyed and recreated while checkout and overlay stay alive.
        appStateManager.onActivityPaused(paymentSheetOriginal)
        appStateManager.onActivityDestroyed(paymentSheetOriginal)
        appStateManager.onActivityCreated(paymentSheetRecreated, savedInstanceState)
        appStateManager.onActivityResumed(paymentSheetRecreated)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Returning to checkout still preserves its visit ID.
        appStateManager.onActivityPaused(paymentSheetRecreated)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityDestroyed(paymentSheetRecreated)
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(checkoutActivity)
        Assert.assertEquals(checkoutId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // A host Activity opened via same-task deep link while the modal stays alive in the back
        // stack mints its own pending ID when a placement resolves before logScreen and reuses it.
        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(deepLinkHostActivity)
        val deepLinkPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(deepLinkPlacementId)
        Assert.assertNotEquals(checkoutId, deepLinkPlacementId)
        Assert.assertEquals(deepLinkPlacementId, appStateManager.getCurrentScreenViewId())
        nowMs += 100L
        val deepLinkId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertEquals(deepLinkPlacementId, deepLinkId)
        Assert.assertEquals(deepLinkId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(deepLinkId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Closing the deep-linked host back to the live modal and launching Stripe payment still
        // preserves the modal's captured checkout visit ID even after the host partner entry is gone.
        appStateManager.onActivityPaused(deepLinkHostActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityDestroyed(deepLinkHostActivity)
        val postDeepLinkPayment =
            mockActivityWithComponent(
                className = "com.stripe.android.paymentsheet.PaymentSheetActivity",
                callingClassName = "com.rokt.roktsdk.ui.overlay.RoktModalActivity",
            )
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(postDeepLinkPayment)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testHostActivityOpenedFromFinishingOverlayGetsFreshVisitIdOnceOverlayDestroys() {
        val checkoutActivity = Mockito.mock(Activity::class.java)
        val roktOverlayActivity = Mockito.mock(Activity::class.java)
        val hostActivity = Mockito.mock(Activity::class.java)
        val nextHostActivity = Mockito.mock(Activity::class.java)
        appStateManager.overlayActivityPredicate = { it === roktOverlayActivity }

        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)

        // Overlay opens a host Activity and finishes (destroyed after host resumes).
        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        Mockito.`when`(roktOverlayActivity.isFinishing).thenReturn(true)
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(hostActivity)

        // Host placement before overlay destruction mints a fresh ID and logScreen adopts it.
        val hostId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(hostId)
        Assert.assertNotEquals(checkoutId, hostId)
        Assert.assertEquals(hostId, appStateManager.getCurrentScreenViewId())

        nowMs += 100L
        Assert.assertEquals(hostId, appStateManager.mintOrAdoptScreenViewId())

        // Destroying the finishing overlay preserves the host Activity's correlated visit ID.
        appStateManager.onActivityDestroyed(roktOverlayActivity)
        Assert.assertEquals(hostId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(hostId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Later Activities reached from the host Activity also get their own visit IDs.
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(nextHostActivity)
        val nextHostId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(nextHostId)
        Assert.assertNotEquals(checkoutId, nextHostId)
        Assert.assertNotEquals(hostId, nextHostId)

        // Returning to the original checkout Activity after host visits starts a fresh visit.
        appStateManager.onActivityPaused(nextHostActivity)
        appStateManager.onActivityResumed(checkoutActivity)
        val returnedCheckoutId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(returnedCheckoutId)
        Assert.assertNotEquals(checkoutId, returnedCheckoutId)
    }

    @Test
    fun testNextHostActivityAfterFinishingOverlayWithoutIntermediatePlacementGetsFreshVisitId() {
        val checkoutActivity = Mockito.mock(Activity::class.java)
        val roktOverlayActivity = Mockito.mock(Activity::class.java)
        val hostActivity = Mockito.mock(Activity::class.java)
        val nextHostActivity = Mockito.mock(Activity::class.java)
        appStateManager.overlayActivityPredicate = { it === roktOverlayActivity }

        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)

        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(roktOverlayActivity)
        appStateManager.onActivityPaused(roktOverlayActivity)
        appStateManager.onActivityResumed(hostActivity)
        appStateManager.onActivityDestroyed(roktOverlayActivity)

        // Host Activity navigates to another Activity without calling placement or logScreen.
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(nextHostActivity)
        val nextHostId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(nextHostId)
        Assert.assertNotEquals(checkoutId, nextHostId)
    }

    @Test
    fun testRecreatedRecognizedOverlayRebindsPartnerBeforeNestedPaymentResumes() {
        val checkoutActivity = mockActivityWithComponent("com.example.app.CheckoutActivity")
        val overlayOriginal = mockActivityWithComponent("com.rokt.payment.extension.RoktStripePaymentActivity")
        val overlayRecreated = mockActivityWithComponent("com.rokt.payment.extension.RoktStripePaymentActivity")
        val paymentAuthActivity =
            mockActivityWithComponent(
                className = "com.stripe.android.payments.paymentlauncher.PaymentLauncherConfirmationActivity",
                callingClassName = "com.rokt.payment.extension.RoktStripePaymentActivity",
            )
        val savedInstanceState = Mockito.mock(Bundle::class.java)
        appStateManager.overlayActivityPredicate = { it === overlayOriginal || it === overlayRecreated }

        appStateManager.onActivityResumed(checkoutActivity)
        val checkoutId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(checkoutId)

        appStateManager.onActivityPaused(checkoutActivity)
        appStateManager.onActivityResumed(overlayOriginal)
        appStateManager.onActivityPaused(overlayOriginal)
        appStateManager.onActivityDestroyed(overlayOriginal)
        appStateManager.onActivityCreated(overlayRecreated, savedInstanceState)

        // Nested payment Activity resumes while recreated overlay is created but not yet resumed.
        appStateManager.onActivityResumed(paymentAuthActivity)
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Returning to checkout preserves its original visit ID.
        appStateManager.onActivityPaused(paymentAuthActivity)
        appStateManager.onActivityResumed(overlayRecreated)
        appStateManager.onActivityDestroyed(paymentAuthActivity)
        appStateManager.onActivityPaused(overlayRecreated)
        appStateManager.onActivityResumed(checkoutActivity)
        appStateManager.onActivityDestroyed(overlayRecreated)
        Assert.assertEquals(checkoutId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(checkoutId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testReturningToEarlierPartnerActivityClearsStaleBoundId() {
        val activityA = Mockito.mock(Activity::class.java)
        val activityB = Mockito.mock(Activity::class.java)

        appStateManager.onActivityResumed(activityA)
        val firstAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(firstAId)

        appStateManager.onActivityPaused(activityA)
        appStateManager.onActivityResumed(activityB)
        val bId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotEquals(firstAId, bId)

        appStateManager.onActivityPaused(activityB)
        appStateManager.onActivityResumed(activityA)
        val placementBeforeLogScreen = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(placementBeforeLogScreen)
        Assert.assertNotEquals(firstAId, placementBeforeLogScreen)
        Assert.assertEquals(placementBeforeLogScreen, appStateManager.mintOrAdoptScreenViewId())
    }

    @Test
    fun testScreenViewIdIsUploadedOnlyWhenRoktKitIsOnClasspath() {
        // The core unit-test classpath has no Rokt kit.
        Assert.assertFalse(MessageManager().attachScreenViewId)

        val homeActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(homeActivity)
        messageManager.attachScreenViewId = false
        val screenViewId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenViewId)
        val message = messageManager.logScreen(MPEvent.Builder("Home").build(), true, screenViewId)!!
        Assert.assertFalse(message.has(MessageKey.ATTRIBUTES))
    }

    @Test
    fun testUnboundPlacementBeforeResumeReturnsNull() {
        val activityA = Mockito.mock(Activity::class.java)
        val activityB = Mockito.mock(Activity::class.java)

        appStateManager.onActivityResumed(activityA)
        val screenAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenAId)
        appStateManager.onActivityPaused(activityA)

        // Placement runs before Activity B is resumed while currentActivity is null.
        nowMs += 50L
        Assert.assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())

        nowMs += 50L
        appStateManager.onActivityResumed(activityB)
        val screenBId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(screenBId)
        Assert.assertNotEquals(screenAId, screenBId)
        Assert.assertEquals(screenBId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testColdSessionPlacementBeforeMParticleLogScreenPreservesPendingReservation() {
        val launchActivity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(launchActivity)
        appStateManager.session = InternalSession()
        Assert.assertFalse(appStateManager.session.isActive)

        val reservedId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(reservedId)
        nowMs += 100L

        val event = MPEvent.Builder("LaunchScreen").build()
        MParticle.getInstance()!!.logScreen(event)

        Assert.assertTrue(appStateManager.session.isActive)
        Assert.assertEquals(reservedId, appStateManager.getCurrentScreenViewId())

        val messageCaptor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeastOnce()).sendMessage(messageCaptor.capture())
        val screenViewMessage =
            messageCaptor.allValues
                .mapNotNull { it.obj as? BaseMPMessage }
                .first { it.optString("n") == "LaunchScreen" }
        Assert.assertEquals(
            reservedId,
            screenViewMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )
    }

    @Test
    fun testBackgroundTransitionRetainsCurrentScreenViewIdForSameVisit() {
        val homeActivity = Mockito.mock(Activity::class.java)
        appStateManager.onActivityResumed(homeActivity)

        val firstVisitId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(firstVisitId)
        Assert.assertEquals(firstVisitId, appStateManager.getCurrentScreenViewId())

        val runnableCaptor = ArgumentCaptor.forClass(Runnable::class.java)
        appStateManager.onActivityPaused(homeActivity)
        Mockito
            .verify(appStateManager.delayedBackgroundCheckHandler)
            .postDelayed(runnableCaptor.capture(), Mockito.eq(AppStateManager.ACTIVITY_DELAY))

        nowMs += AppStateManager.ACTIVITY_DELAY + 10L
        runnableCaptor.value.run()
        Assert.assertNull(appStateManager.getCurrentScreenViewId())

        nowMs += 200L
        appStateManager.onActivityResumed(homeActivity)
        Assert.assertEquals(firstVisitId, appStateManager.getCurrentScreenViewId())
        Assert.assertEquals(firstVisitId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testInterleavedMintAndMessageManagerLogScreenPreservesEachScreenViewId() {
        val activity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(activity)

        val firstId = appStateManager.mintOrAdoptScreenViewId()
        val secondId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotEquals(firstId, secondId)

        val firstEvent = MPEvent.Builder("FirstScreen").build()
        val secondEvent = MPEvent.Builder("SecondScreen").build()

        val firstMessage = messageManager.logScreen(firstEvent, true, firstId)!!
        val secondMessage = messageManager.logScreen(secondEvent, true, secondId)!!

        Assert.assertEquals(
            firstId,
            firstMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )
        Assert.assertEquals(
            secondId,
            secondMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )
    }

    @Test
    fun testCallerSuppliedScreenViewIdAdoptsIntoAppStateManagerAndBlankFallsBackToMintedId() {
        val activity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(activity)

        val callerEvent =
            MPEvent
                .Builder("CallerScreen")
                .customAttributes(mapOf("screen_view_id" to "caller-screen-42"))
                .build()
        MParticle.getInstance()!!.logScreen(callerEvent)
        Assert.assertEquals("caller-screen-42", appStateManager.getCurrentScreenViewId())
        Assert.assertEquals("caller-screen-42", appStateManager.getOrCreateScreenViewIdForPlacement())

        val blankEvent =
            MPEvent
                .Builder("BlankScreen")
                .customAttributes(mapOf("screen_view_id" to "   "))
                .build()
        val mintedForBlank = appStateManager.mintOrAdoptScreenViewId("   ")
        Assert.assertNotNull(mintedForBlank)
        Assert.assertTrue(mintedForBlank!!.isNotBlank())
        val blankMessage = messageManager.logScreen(blankEvent, true, mintedForBlank)!!
        Assert.assertEquals(
            mintedForBlank,
            blankMessage.getJSONObject(MessageKey.ATTRIBUTES).getString("screen_view_id"),
        )
    }

    @Test
    fun testSingleActivityNavigationOrderingAndPendingReservation() {
        val singleActivity = Mockito.mock(Activity::class.java)
        appStateManager.onActivityResumed(singleActivity)

        // Screen A: logScreen on screen entry followed by placement selection.
        val screenAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertEquals(screenAId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Screen B on the same Activity: logScreen on screen entry followed by placement selection.
        val screenBId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotEquals(screenAId, screenBId)
        Assert.assertEquals(screenBId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Screen C on the same Activity: navigation hook reserves pending ID before placement and logScreen.
        val reservedCId = appStateManager.reservePendingScreenViewId()
        Assert.assertNotEquals(screenBId, reservedCId)
        Assert.assertEquals(reservedCId, appStateManager.getOrCreateScreenViewIdForPlacement())
        Assert.assertEquals(reservedCId, appStateManager.mintOrAdoptScreenViewId())
    }

    @Test
    fun testSingleActivityDestinationsShareBindingUntilNextLogScreen() {
        val singleActivity = Mockito.mock(Activity::class.java)
        appStateManager.onActivityResumed(singleActivity)

        // Destination A starts a placement before logging a screen, then navigates to B which calls logScreen.
        // Because both destinations share the Activity's binding, B adopts the pending ID from A's placement.
        val destinationAPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        Assert.assertNotNull(destinationAPlacementId)
        nowMs += 100L
        val destinationBId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertEquals(destinationAPlacementId, destinationBId)

        // Returning from B to A without a new logScreen leaves A's placements with B's ID.
        nowMs += 3_000L
        Assert.assertEquals(destinationBId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Logging a screen on back navigation to A replaces the shared binding with a fresh ID.
        val returnedAId = appStateManager.mintOrAdoptScreenViewId()
        Assert.assertNotNull(returnedAId)
        Assert.assertNotEquals(destinationBId, returnedAId)
        Assert.assertEquals(returnedAId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testOversizedCallerScreenViewIdIsIgnoredAndReplacedWithMintedId() {
        val activity = Mockito.mock(Activity::class.java)
        appStateManager.currentActivity = WeakReference(activity)

        val oversizedCallerId = "x".repeat(Constants.LIMIT_ATTR_VALUE + 1)
        val oversizedEvent =
            MPEvent
                .Builder("OversizedScreen")
                .customAttributes(mapOf("screen_view_id" to oversizedCallerId, "valid_key" to "valid_value"))
                .build()

        MParticle.getInstance()!!.logScreen(oversizedEvent)

        val resolvedId = appStateManager.getCurrentScreenViewId()
        Assert.assertNotNull(resolvedId)
        Assert.assertNotEquals(oversizedCallerId, resolvedId)
        Assert.assertTrue(resolvedId!!.length <= Constants.LIMIT_ATTR_VALUE)
        Assert.assertEquals(resolvedId, appStateManager.getOrCreateScreenViewIdForPlacement())

        val messageCaptor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeastOnce()).sendMessage(messageCaptor.capture())
        val screenViewMessage =
            messageCaptor.allValues
                .mapNotNull { it.obj as? BaseMPMessage }
                .first { it.optString("n") == "OversizedScreen" }
        val attrs = screenViewMessage.getJSONObject(MessageKey.ATTRIBUTES)
        Assert.assertEquals("valid_value", attrs.getString("valid_key"))
        Assert.assertEquals(resolvedId, attrs.getString("screen_view_id"))
    }
}
