package com.mparticle.internal

import android.app.Activity
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.Window
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MockMParticle
import com.mparticle.internal.Constants.MessageKey
import com.mparticle.internal.database.services.MParticleDBManager
import com.mparticle.internal.messages.BaseMPMessage
import com.mparticle.mock.MockContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.MockedStatic
import org.mockito.Mockito
import java.util.Random

class AutoScreenTrackingTest {
    private lateinit var looperStatic: MockedStatic<Looper>
    private lateinit var mainLooper: Looper
    private lateinit var context: MockContext
    private lateinit var configManager: ConfigManager
    private lateinit var appStateManager: AppStateManager
    private lateinit var messageManager: MessageManager
    private lateinit var messageHandler: MessageHandler
    private lateinit var uploadHandler: UploadHandler
    private lateinit var autoScreenTracker: AutoScreenTracker
    private lateinit var mp: MockMParticle
    private var nowMs: Long = 10_000L
    private var currentAppVersion: String = "1.0.0(1)"

    @Volatile
    private var configEnabled: Boolean = true

    @Volatile
    private var autoLogPageViewEnabled: Boolean = true

    @Volatile
    private var configOptedOut: Boolean = false
    private val pendingFrames: MutableList<Runnable> = ArrayList()
    private val pendingMainThreadRunnables: MutableList<Runnable> = ArrayList()

    open class SampleMainActivity : Activity()
    open class SampleDetailActivity : Activity()
    open class SampleExcludedActivity : Activity()
    open class SampleOverlayActivity : Activity()

    @Before
    fun setUp() {
        AutoScreenSkipList.reset()
        AutoScreenTracker.resetNavigationListeners()
        AutoScreenTracker.resetComposeScreenRegistry()
        pendingFrames.clear()
        pendingMainThreadRunnables.clear()
        looperStatic = Mockito.mockStatic(Looper::class.java)
        mainLooper = Mockito.mock(Looper::class.java)
        Mockito.`when`(Looper.getMainLooper()).thenReturn(mainLooper)
        Mockito.`when`(Looper.myLooper()).thenReturn(mainLooper)

        mp = MockMParticle()
        MParticle.setInstance(mp)
        context = MockContext()
        configEnabled = true
        autoLogPageViewEnabled = true
        configOptedOut = false
        configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(configManager.apiKey).thenReturn("test-api-key")
        Mockito.`when`(configManager.isEnabled).thenAnswer { configEnabled }
        Mockito.`when`(configManager.isAutoLogPageViewEnabled).thenAnswer { autoLogPageViewEnabled }
        Mockito.`when`(configManager.optedOut).thenAnswer { configOptedOut }
        Mockito.`when`(configManager.mpid).thenReturn(1L)
        Mockito.`when`(configManager.userStorage).thenReturn(UserStorage.create(context, Random().nextInt().toLong()))

        nowMs = 10_000L
        currentAppVersion = "1.0.0(1)"
        appStateManager = AppStateManager(context, true)
        appStateManager.clockOverrideMs = { nowMs }
        appStateManager.delayedBackgroundCheckHandler = Mockito.mock(Handler::class.java)
        appStateManager.setConfigManager(configManager)
        appStateManager.session.start(context)

        autoScreenTracker = AutoScreenTracker(context, configManager, appStateManager)
        autoScreenTracker.clockOverrideMs = { nowMs }
        autoScreenTracker.appVersionProvider = { currentAppVersion }
        autoScreenTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        autoScreenTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        autoScreenTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        autoScreenTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setAutoScreenTracker(autoScreenTracker)

        messageHandler = Mockito.mock(MessageHandler::class.java)
        uploadHandler = Mockito.mock(UploadHandler::class.java)
        Mockito.`when`(messageHandler.obtainMessage(Mockito.anyInt(), Mockito.any())).thenAnswer { invocation ->
            Message().apply {
                what = invocation.getArgument(0)
                obj = invocation.getArgument(1)
            }
        }
        Mockito.`when`(
            messageHandler.obtainMessage(
                Mockito.anyInt(),
                Mockito.anyInt(),
                Mockito.anyInt(),
                Mockito.any(),
            ),
        ).thenAnswer { invocation ->
            Message().apply {
                what = invocation.getArgument(0)
                arg1 = invocation.getArgument(1)
                arg2 = invocation.getArgument(2)
                obj = invocation.getArgument(3)
            }
        }
        Mockito.`when`(messageHandler.obtainMessage(Mockito.anyInt())).thenReturn(Message())

        messageManager = MessageManager(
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
        setMParticleField("mAutoScreenTracker", autoScreenTracker)
    }

    @After
    fun tearDown() {
        try {
            AutoScreenTracker.resetNavigationListeners()
            AutoScreenTracker.resetComposeScreenRegistry()
            AutoScreenSkipList.reset()
            MParticle.setInstance(null)
        } finally {
            if (::looperStatic.isInitialized) {
                looperStatic.close()
            }
        }
    }

    private fun <T> captureArg(captor: ArgumentCaptor<T>, fallback: T): T {
        captor.capture()
        return fallback
    }

    private fun setMParticleField(name: String, value: Any) {
        val field = MParticle::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(mp, value)
    }

    private fun flushMainThread() {
        val snapshot = ArrayList(pendingMainThreadRunnables)
        pendingMainThreadRunnables.clear()
        for (runnable in snapshot) {
            runnable.run()
        }
    }

    private fun flushSingleFrame() {
        val snapshot = ArrayList(pendingFrames)
        pendingFrames.clear()
        for (runnable in snapshot) {
            runnable.run()
        }
    }

    private fun flushFrames() {
        var iterations = 0
        while (pendingFrames.isNotEmpty()) {
            assertTrue("Exceeded frame flush bound", iterations++ < 10)
            flushSingleFrame()
        }
    }

    private fun capturedScreenMessages(): List<BaseMPMessage> {
        val captor = ArgumentCaptor.forClass(Message::class.java)
        Mockito.verify(messageHandler, Mockito.atLeast(0)).sendMessage(captor.capture())
        return captor.allValues
            .mapNotNull { it?.obj as? BaseMPMessage }
            .filter { it.optString(MessageKey.TYPE) == Constants.MessageType.SCREEN_VIEW }
    }

    @Test
    fun testConfigManagerAutoLogPageViewExactStringOnly() {
        val realConfig = ConfigManager(context)
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"true"}}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":true}}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{"flags":{"autologpageview":"True"}}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)

        realConfig.updateConfig(JSONObject("""{}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)
    }

    @Test
    fun testActivityAutoTrackingLogsWithAutoMarkerAndRespectsOptOut() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(mainActivity)
        assertEquals(1, pendingFrames.size)
        flushFrames()

        val screens = capturedScreenMessages()
        assertEquals(1, screens.size)
        assertEquals("true", screens[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("is_auto_page_view"))
        assertNotNull(screens[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))

        configEnabled = false
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(detailActivity)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
    }

    @Test
    fun testLateManualLogScreenReusesSameVisitIdAndLatchesUntilVersionChange() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()

        val afterAuto = capturedScreenMessages()
        assertEquals(1, afterAuto.size)
        val autoId = afterAuto[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(autoId)

        nowMs += 500L
        mp.logScreen(mainActivity.javaClass.simpleName)
        assertTrue(autoScreenTracker.isManualScreenLoggingDetected())

        val afterManual = capturedScreenMessages()
        assertEquals(2, afterManual.size)
        val manualId = afterManual[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertEquals(autoId, manualId)

        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(detailActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        val sameVersionTracker = AutoScreenTracker(context, configManager, appStateManager)
        sameVersionTracker.appVersionProvider = { "1.0.0(1)" }
        assertTrue(sameVersionTracker.isManualScreenLoggingDetected())

        val upgradedTracker = AutoScreenTracker(context, configManager, appStateManager)
        upgradedTracker.appVersionProvider = { "1.1.0(2)" }
        assertFalse(upgradedTracker.isManualScreenLoggingDetected())
    }

    @Test
    fun testBridgeScreenCallDoesNotTripManualLatch() {
        val bridgeEvent = MPEvent.Builder("BridgePage").build()
        mp.Internal().logScreenFromBridge(bridgeEvent)
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()

        assertEquals(2, capturedScreenMessages().size)
    }

    @Test
    fun testConfigurationChangeRotationCarriesOverVisitWhenFlagOnAndPreservesStage1WhenOff() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(1)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)

        appStateManager.onActivityResumed(oldActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)

        appStateManager.onActivityDestroyed(oldActivity)
        val newActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newActivity.taskId).thenReturn(1)
        appStateManager.onActivityCreated(newActivity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newActivity)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        autoLogPageViewEnabled = false
        val stage1Old = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(stage1Old.taskId).thenReturn(2)
        Mockito.`when`(stage1Old.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(stage1Old)
        mp.logScreen("Stage1Screen")
        appStateManager.onActivityDestroyed(stage1Old)

        val stage1New = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(stage1New.taskId).thenReturn(2)
        appStateManager.onActivityCreated(stage1New, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(stage1New)
        assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testSkipListCoversOverlaysWrappersManifestAndProgrammaticExclusions() {
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.rokt.roktsdk.ui.overlay.RoktModalActivity"))
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.stripe.android.paymentsheet.PaymentSheetActivity"))
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.android.billingclient.api.ProxyBillingActivity"))
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.google.android.play.core.common.PlayCoreDialogWrapperActivity"))
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.facebook.FacebookActivity"))
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.facebook.CustomTabMainActivity"))
        assertTrue(AutoScreenSkipList.isWrapperClassName("com.facebook.react.ReactActivity"))
        assertTrue(AutoScreenSkipList.isWrapperClassName("io.flutter.embedding.android.FlutterFragmentActivity"))
        assertTrue(AutoScreenSkipList.isWrapperClassName("crc6488302ad6e9e4df1a.MauiAppCompatActivity"))

        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)
        val excluded = Mockito.mock(SampleExcludedActivity::class.java)
        assertTrue(AutoScreenSkipList.shouldSkipActivity(excluded))

        val manifestActivity = Mockito.mock(SampleDetailActivity::class.java)
        val comp = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(comp.className).thenReturn("com.example.app.SampleDetailActivity")
        val pm = Mockito.mock(PackageManager::class.java)
        val info = ActivityInfo()
        val meta = Mockito.mock(Bundle::class.java)
        Mockito.`when`(meta.getBoolean(AutoScreenSkipList.META_DATA_NO_TRACK, false)).thenReturn(true)
        info.metaData = meta
        Mockito.`when`(manifestActivity.componentName).thenReturn(comp)
        Mockito.`when`(manifestActivity.packageManager).thenReturn(pm)
        @Suppress("DEPRECATION")
        Mockito.`when`(pm.getActivityInfo(comp, PackageManager.GET_META_DATA)).thenReturn(info)
        assertTrue(AutoScreenSkipList.shouldSkipActivity(manifestActivity))
    }

    @Test
    fun testNavigationDestinationNameResolutionAndRouteExclusion() {
        assertEquals(
            "product/{id}",
            AutoScreenTracker.resolveDestinationName("product/{id}", 123, "Localized Title") { "checkout_fragment" },
        )
        assertEquals(
            "checkout_fragment",
            AutoScreenTracker.resolveDestinationName(null, 123, "Localized Title") { "checkout_fragment" },
        )
        assertEquals(
            "Order {orderId}",
            AutoScreenTracker.resolveDestinationName(null, 123, "Order {orderId}") { "0_resource_name_obfuscated" },
        )
        assertNull(
            AutoScreenTracker.resolveDestinationName(null, 123, null) { "0_resource_name_obfuscated" },
        )

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        MParticle.Navigation.excludeRoutes("internal/splash")
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-0")
        assertEquals(0, capturedScreenMessages().size)

        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-1")
        flushFrames()
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "detail", "entry-2")
        flushFrames()
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-3")
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        val idA1 = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        val idA2 = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(idA1)
        assertNotNull(idA2)
        assertNotEquals(idA1, idA2)

        // Excluded route clears previous route's screen_view_id bound to Activity.
        assertNotNull(appStateManager.getCurrentScreenViewId())
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-4")
        assertNull(appStateManager.getCurrentScreenViewId())

        // Manual logScreen for the same screen name after an automatic Navigation view reuses visit ID
        // and stops further Navigation auto-logging.
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "cart", "entry-5")
        flushFrames()
        val cartId = appStateManager.getCurrentScreenViewId()
        assertNotNull(cartId)
        mp.logScreen("cart")
        val afterManual = capturedScreenMessages()
        assertEquals(cartId, afterManual.last().optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "checkout", "entry-6"))
        assertEquals(afterManual.size, capturedScreenMessages().size)
    }

    @Test
    fun testManualLatchSurvivesWorkspaceSwitchAndClearsOnFullReset() {
        var latchCommitCalls = 0
        var latchApplyCalls = 0
        val perFilePrefs = HashMap<String, com.mparticle.mock.MockSharedPreferences>()
        val perFileContext = object : MockContext() {
            override fun getApplicationContext(): android.content.Context = this

            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = perFilePrefs.getOrPut(name ?: "") {
                if (name == AutoScreenTracker.MANUAL_LATCH_PREFS_FILE) {
                    object : com.mparticle.mock.MockSharedPreferences() {
                        override fun commit(): Boolean {
                            latchCommitCalls += 1
                            return super.commit()
                        }

                        override fun apply() {
                            latchApplyCalls += 1
                            super.apply()
                        }
                    }
                } else {
                    com.mparticle.mock.MockSharedPreferences()
                }
            }
        }
        val tracker = AutoScreenTracker(perFileContext, configManager, appStateManager)
        tracker.appVersionProvider = { currentAppVersion }
        tracker.onNativeManualScreenLogged("ManualScreen", null)
        assertTrue(tracker.isManualScreenLoggingDetected())

        // Workspace switch clears Constants.PREFS_FILE and calls reset(clearLatch = false).
        perFileContext.getSharedPreferences(Constants.PREFS_FILE, android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val commitsBeforeSwitchReset = latchCommitCalls
        val appliesBeforeSwitchReset = latchApplyCalls
        tracker.reset(clearLatch = false)
        assertEquals(commitsBeforeSwitchReset, latchCommitCalls)
        assertEquals(appliesBeforeSwitchReset, latchApplyCalls)
        val afterSwitch = AutoScreenTracker(perFileContext, configManager, appStateManager)
        afterSwitch.appVersionProvider = { currentAppVersion }
        assertTrue(afterSwitch.isManualScreenLoggingDetected())

        // Full reset clears the dedicated manual latch prefs file synchronously via commit().
        val commitsBeforeFullReset = latchCommitCalls
        val appliesBeforeFullReset = latchApplyCalls
        afterSwitch.reset(clearLatch = true)
        assertEquals(commitsBeforeFullReset + 1, latchCommitCalls)
        assertEquals(appliesBeforeFullReset, latchApplyCalls)
        val afterFullReset = AutoScreenTracker(perFileContext, configManager, appStateManager)
        afterFullReset.appVersionProvider = { currentAppVersion }
        assertFalse(afterFullReset.isManualScreenLoggingDetected())
    }

    @Test
    fun testProgrammaticExclusionsSurviveFullReset() {
        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)
        MParticle.Navigation.excludeRoutes("internal/splash")

        autoScreenTracker.reset(clearLatch = true)

        val excludedActivity = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(excludedActivity.taskId).thenReturn(1)
        assertTrue(AutoScreenSkipList.shouldSkipActivity(excludedActivity))
        assertTrue(AutoScreenSkipList.isRouteExcluded("internal/splash"))

        appStateManager.onActivityResumed(excludedActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-0"))
        assertEquals(0, capturedScreenMessages().size)
    }

    @Test
    fun testOptedOutWhileEnabledAndConsentWithdrawnWithQueuedFrame() {
        configEnabled = true
        configOptedOut = true

        val optedOutActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(optedOutActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(optedOutActivity)
        assertEquals(0, pendingFrames.size)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        // Queue a 1-frame Activity claim while consented, then withdraw consent via onOptOutChanged.
        configOptedOut = false
        appStateManager.onActivityResumed(optedOutActivity)
        assertEquals(1, pendingFrames.size)

        configOptedOut = true
        autoScreenTracker.onOptOutChanged(true)
        assertEquals(0, pendingFrames.size)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        // Queue a 1-frame Activity claim, flip optedOut=true while isEnabled stays true, and flush.
        configOptedOut = false
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(detailActivity)
        assertEquals(1, pendingFrames.size)

        configOptedOut = true
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
    }

    @Test
    fun testUnicodeWhitespaceCallerScreenViewIdReusesAutoVisitId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val autoId = appStateManager.getCurrentScreenViewId()
        assertNotNull(autoId)

        val manualEvent = MPEvent.Builder(mainActivity.javaClass.simpleName)
            .customAttributes(mapOf("screen_view_id" to "\u2003"))
            .build()
        mp.logScreen(manualEvent)

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        val manualId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertEquals(autoId, manualId)
        assertEquals(autoId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testBridgeScreenPauseResumePreservesClaimForActivityAndDestinationPaths() {
        // Activity (SingleControllerState.None) path
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        val autoId = appStateManager.getCurrentScreenViewId()
        assertNotNull(autoId)
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgePage").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertNotEquals(autoId, bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        // Pause and resume host Activity: must not re-log host or overwrite bridge screen_view_id.
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(hostActivity)
        assertEquals(0, pendingFrames.size)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        // Navigating to another Activity clears host's binding; returning re-enables auto-tracking.
        val otherActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(otherActivity.taskId).thenReturn(1)
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(otherActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)

        appStateManager.onActivityPaused(otherActivity)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(4, capturedScreenMessages().size)

        // Destination (SingleControllerState.Destination) path
        val navHostActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(navHostActivity.taskId).thenReturn(2)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(navHostActivity)
        val dest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(dest.route).thenReturn("webview_host")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-webview")
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(navHostActivity)
        assertEquals(5, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeNavPage").build())
        val bridgeNavId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeNavId)
        assertEquals(6, capturedScreenMessages().size)

        appStateManager.onActivityPaused(navHostActivity)
        appStateManager.onActivityResumed(navHostActivity)
        flushFrames()
        assertEquals(6, capturedScreenMessages().size)
        assertEquals(bridgeNavId, appStateManager.getCurrentScreenViewId())

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testEnabledToEnabledConfigRefreshDoesNotReplayBridgeScreen() {
        val realConfig = ConfigManager(context)
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))

        val realTracker = AutoScreenTracker(context, realConfig, appStateManager)
        realTracker.clockOverrideMs = { nowMs }
        realTracker.appVersionProvider = { currentAppVersion }
        realTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        realTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        realTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        realTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setConfigManager(realConfig)
        appStateManager.setAutoScreenTracker(realTracker)
        setMParticleField("mConfigManager", realConfig)
        setMParticleField("mAutoScreenTracker", realTracker)

        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgePage").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        // Enabled -> enabled 200 config refresh must not replay onConfigUpdated or re-log host.
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertEquals(0, pendingMainThreadRunnables.size)
        flushMainThread()
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        // On -> off (including disabled resume path) -> on preserves a still-valid bridge claim.
        realConfig.updateConfig(JSONObject("""{}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(hostActivity)
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertEquals(1, pendingMainThreadRunnables.size)
        flushMainThread()
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testBridgePageWhileDisabledThenNavigateToAnotherDestinationThenEnableLogsNewDestination() {
        val realConfig = ConfigManager(context)
        realConfig.updateConfig(JSONObject("""{}"""))

        val realTracker = AutoScreenTracker(context, realConfig, appStateManager)
        realTracker.clockOverrideMs = { nowMs }
        realTracker.appVersionProvider = { currentAppVersion }
        realTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        realTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        realTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        realTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setConfigManager(realConfig)
        appStateManager.setAutoScreenTracker(realTracker)
        setMParticleField("mConfigManager", realConfig)
        setMParticleField("mAutoScreenTracker", realTracker)

        val navHostActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(navHostActivity.taskId).thenReturn(3)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(navHostActivity)
        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)

        val webDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(webDest.route).thenReturn("webview_host")
        val webLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(webLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val webEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(webEntry.id).thenReturn("entry-web")
        val webOwner: LifecycleOwner = webEntry
        Mockito.`when`(webOwner.lifecycle).thenReturn(webLifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(webDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(webEntry)

        NavigationScreenBridge.track(controller)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val listener = listenerCaptor.value

        appStateManager.onActivityResumed(navHostActivity)
        assertEquals(0, capturedScreenMessages().size)

        // Bridge page view logged while AutoLogPageView is disabled.
        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgePageWhileDisabled").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(1, capturedScreenMessages().size)

        // Navigate to a different native destination while still disabled.
        val nativeDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(nativeDest.route).thenReturn("native_detail")
        val nativeLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(nativeLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val nativeEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(nativeEntry.id).thenReturn("entry-native-detail")
        val nativeOwner: LifecycleOwner = nativeEntry
        Mockito.`when`(nativeOwner.lifecycle).thenReturn(nativeLifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(nativeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(nativeEntry)
        listener.onDestinationChanged(controller, nativeDest, null)
        assertEquals(1, capturedScreenMessages().size)

        // Enabling AutoLogPageView must log the new native destination with a fresh screen_view_id.
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertEquals(1, pendingMainThreadRunnables.size)
        flushMainThread()
        flushFrames()

        val messages = capturedScreenMessages()
        assertEquals(2, messages.size)
        assertEquals("native_detail", messages[1].optString(MessageKey.NAME))
        assertEquals("true", messages[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("is_auto_page_view"))
        val newId = appStateManager.getCurrentScreenViewId()
        assertNotNull(newId)
        assertNotEquals(bridgeId, newId)
        assertEquals(newId, messages[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testBridgeClaimCarriesOverAcrossRotationForActivityAndNavigationHosts() {
        // 1. Plain Activity WebView host rotation preserves bridge-owned screen_view_id.
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(1)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgePage").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityDestroyed(oldHost)
        val rotatedHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(rotatedHost.taskId).thenReturn(1)
        appStateManager.onActivityCreated(rotatedHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(rotatedHost)
        assertEquals(0, pendingFrames.size)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        // Subsequent pause/resume on the rotated host still preserves the bridge claim.
        appStateManager.onActivityPaused(rotatedHost)
        appStateManager.onActivityResumed(rotatedHost)
        assertEquals(0, pendingFrames.size)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        // 2. Navigation host rotation: same destination carries over bridge claim; different destination logs anew.
        val navOld = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(navOld.taskId).thenReturn(2)
        Mockito.`when`(navOld.isChangingConfigurations).thenReturn(true)
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(navOld)
        val webviewDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(webviewDest.route).thenReturn("webview_host")
        val webviewEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(webviewEntry.id).thenReturn("entry-webview")
        val webviewOwner: LifecycleOwner = webviewEntry
        Mockito.`when`(webviewOwner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(webviewDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(webviewEntry)

        NavigationScreenBridge.track(oldController)
        appStateManager.onActivityResumed(navOld)
        assertEquals(3, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeNavPage").build())
        val bridgeNavId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeNavId)
        assertEquals(4, capturedScreenMessages().size)

        // Rotate restoring the same destination -> carry over bridge claim without logging.
        appStateManager.onActivityDestroyed(navOld)
        NavigationScreenBridge.untrack(oldController)

        val navSame = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(navSame.taskId).thenReturn(2)
        Mockito.`when`(navSame.isChangingConfigurations).thenReturn(true)
        val sameController = Mockito.mock(NavController::class.java)
        Mockito.`when`(sameController.context).thenReturn(navSame)
        Mockito.`when`(sameController.currentDestination).thenReturn(webviewDest)
        Mockito.`when`(sameController.currentBackStackEntry).thenReturn(webviewEntry)
        NavigationScreenBridge.track(sameController)

        appStateManager.onActivityCreated(navSame, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(navSame)
        flushFrames()
        assertEquals(4, capturedScreenMessages().size)
        assertEquals(bridgeNavId, appStateManager.getCurrentScreenViewId())

        // Rotate to a different destination -> destination-match check rejects carry-over and logs new destination.
        appStateManager.onActivityDestroyed(navSame)
        NavigationScreenBridge.untrack(sameController)

        val navDiff = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(navDiff.taskId).thenReturn(2)
        val diffController = Mockito.mock(NavController::class.java)
        Mockito.`when`(diffController.context).thenReturn(navDiff)
        val checkoutDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(checkoutDest.route).thenReturn("checkout")
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(checkoutEntry.id).thenReturn("entry-checkout")
        val checkoutOwner: LifecycleOwner = checkoutEntry
        Mockito.`when`(checkoutOwner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(diffController.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(diffController.currentBackStackEntry).thenReturn(checkoutEntry)
        NavigationScreenBridge.track(diffController)

        appStateManager.onActivityCreated(navDiff, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(navDiff)
        flushFrames()
        assertEquals(5, capturedScreenMessages().size)
        assertNotEquals(bridgeNavId, appStateManager.getCurrentScreenViewId())

        NavigationScreenBridge.untrack(diffController)
    }

    @Test
    fun testNavigationScreenBridgeLinkageErrorFallsBackSafely() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        // 1. Registration: NavController.getContext() throwing IllegalAccessError (Navigation 2.3.5).
        val legacyTrackController = Mockito.mock(NavController::class.java)
        Mockito.`when`(legacyTrackController.context).thenThrow(IllegalAccessError("package-private in 2.3.5"))
        MParticle.Navigation.track(legacyTrackController)
        MParticle.Navigation.untrack(legacyTrackController)

        // 2. Dispatch: NavBackStackEntry.getId() throwing NoSuchMethodError (Navigation < 2.4.0).
        val dispatchController = Mockito.mock(NavController::class.java)
        Mockito.`when`(dispatchController.context).thenReturn(mainActivity)
        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        MParticle.Navigation.track(dispatchController)
        Mockito.verify(dispatchController).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val dest = Mockito.mock(NavDestination::class.java)
        val legacyEntry = Mockito.mock(NavBackStackEntry::class.java)
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val owner: LifecycleOwner = legacyEntry
        Mockito.`when`(owner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(legacyEntry.id).thenThrow(NoSuchMethodError("NavBackStackEntry.getId()"))
        Mockito.`when`(dispatchController.currentDestination).thenReturn(dest)
        Mockito.`when`(dispatchController.currentBackStackEntry).thenReturn(legacyEntry)

        listenerCaptor.value.onDestinationChanged(dispatchController, dest, null)
        Mockito.verify(dispatchController).removeOnDestinationChangedListener(listenerCaptor.value)

        // 3. Query: NavDestination.getRoute() throwing NoSuchMethodError during resume query.
        val queryController = Mockito.mock(NavController::class.java)
        Mockito.`when`(queryController.context).thenReturn(mainActivity)
        MParticle.Navigation.track(queryController)
        val legacyDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(legacyDest.route).thenThrow(NoSuchMethodError("NavDestination.getRoute()"))
        val okEntry = Mockito.mock(NavBackStackEntry::class.java)
        val okOwner: LifecycleOwner = okEntry
        Mockito.`when`(okOwner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(queryController.currentDestination).thenReturn(legacyDest)
        Mockito.`when`(queryController.currentBackStackEntry).thenReturn(okEntry)

        assertTrue(NavigationScreenBridge.querySingleControllerState(mainActivity) is AutoScreenTracker.SingleControllerState.None)

        // Activity-only fallback still logs the host Activity cleanly.
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        MParticle.Navigation.untrack(queryController)
    }

    @Test
    fun testNavigationClaimAllowsFallbackAfterReturningFromAnotherActivityAndOnDeferredAdvance() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)

        var deferredAdvanced = false
        val immediate = autoScreenTracker.onNavigationDestinationChanged(
            mainActivity,
            "home",
            "entry-1",
            onLogged = { deferredAdvanced = true },
        )
        assertFalse(immediate)
        assertFalse(deferredAdvanced)

        appStateManager.onActivityResumed(mainActivity)
        assertTrue(deferredAdvanced)
        assertEquals(1, capturedScreenMessages().size)

        // Navigate to another Activity in the same task, then return to mainActivity.
        appStateManager.onActivityResumed(detailActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
    }

    @Test
    fun testNavigationRotationCarryOverChecksDestinationChange() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(1)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)
        autoScreenTracker.onNavigationDestinationChanged(oldActivity, "home", "entry-1")
        flushFrames()
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)

        // Rotation restoring same back-stack entry carries over screen_view_id and advances onLogged.
        appStateManager.onActivityDestroyed(oldActivity)
        val sameDestActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(sameDestActivity.taskId).thenReturn(1)
        Mockito.`when`(sameDestActivity.isChangingConfigurations).thenReturn(true)
        var sameDestAdvanced = false
        autoScreenTracker.onNavigationDestinationChanged(
            sameDestActivity,
            "home",
            "entry-1",
            onLogged = { sameDestAdvanced = true },
        )
        appStateManager.onActivityCreated(sameDestActivity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(sameDestActivity)
        assertTrue(sameDestAdvanced)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(homeId, appStateManager.getCurrentScreenViewId())

        // Rotation switching to a different back-stack entry logs a new screen view.
        appStateManager.onActivityDestroyed(sameDestActivity)
        val diffDestActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(diffDestActivity.taskId).thenReturn(1)
        var diffDestAdvanced = false
        autoScreenTracker.onNavigationDestinationChanged(
            diffDestActivity,
            "checkout",
            "entry-2",
            onLogged = { diffDestAdvanced = true },
        )
        appStateManager.onActivityCreated(diffDestActivity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(diffDestActivity)
        assertTrue(diffDestAdvanced)
        assertEquals(2, capturedScreenMessages().size)
        assertNotEquals(homeId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testMockingMParticleWithoutNavigationOnClasspathSucceeds() {
        val mocked = Mockito.mock(MParticle::class.java)
        assertNotNull(mocked)
    }

    @Test
    fun testManualLogScreenWithDifferentNameDoesNotReuseAutoVisitId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val autoId = appStateManager.getCurrentScreenViewId()
        assertNotNull(autoId)

        mp.logScreen("DifferentManualScreen")
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        val manualId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(manualId)
        assertNotEquals(autoId, manualId)
    }

    @Test
    fun testKitOnlyManualScreenRotatesScreenViewIdAndLatchesManualLogging() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val autoId = appStateManager.getCurrentScreenViewId()
        assertNotNull(autoId)

        val kitOnly = MPEvent.Builder("KitOnlyScreen").shouldUploadEvent(false).build()
        mp.logScreen(kitOnly)
        assertTrue(autoScreenTracker.isManualScreenLoggingDetected())
        val kitOnlyId = appStateManager.getCurrentScreenViewId()
        assertNotNull(kitOnlyId)
        assertNotEquals(autoId, kitOnlyId)

        mp.logScreen("UploadedManualScreen")
        val manualId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualId)
        assertNotEquals(kitOnlyId, manualId)

        val secondKitOnly = MPEvent.Builder("SecondKitOnly").shouldUploadEvent(false).build()
        mp.logScreen(secondKitOnly)
        val secondKitOnlyId = appStateManager.getCurrentScreenViewId()
        assertNotNull(secondKitOnlyId)
        assertNotEquals(manualId, secondKitOnlyId)
    }

    @Test
    fun testActivityFallbackClearedOnExcludedAndUnnamedNavDestination() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        MParticle.Navigation.excludeRoutes("internal/splash")

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val fallbackId = appStateManager.getCurrentScreenViewId()
        assertNotNull(fallbackId)

        // Untracking a controller does not clear an Activity fallback visit.
        autoScreenTracker.onNavigationControllerUntracked(mainActivity, 42)
        assertEquals(fallbackId, appStateManager.getCurrentScreenViewId())

        // Entering an excluded NavController destination clears the Activity fallback binding.
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-ex", controllerId = 42))
        assertNull(appStateManager.getCurrentScreenViewId())

        // Re-bind Activity fallback and verify unnamed destination suppression clears it too.
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertNotNull(appStateManager.getCurrentScreenViewId())
        assertTrue(autoScreenTracker.onNavigationDestinationSuppressed(mainActivity, controllerId = 42))
        assertNull(appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testSuppressionDoesNotClearNonAutomaticPendingScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val reservedId = appStateManager.reservePendingScreenViewId()
        assertNotNull(reservedId)

        assertTrue(autoScreenTracker.onNavigationDestinationSuppressed(mainActivity, controllerId = 42))
        assertEquals(reservedId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testHiddenTabDispatchRules() {
        assertTrue(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.STARTED,
                isActivityResumed = true,
                hasOtherControllerOnActivity = true,
            ),
        )
        assertTrue(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.CREATED,
                isActivityResumed = true,
                hasOtherControllerOnActivity = false,
            ),
        )
        assertFalse(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.RESUMED,
                isActivityResumed = true,
                hasOtherControllerOnActivity = true,
            ),
        )
        assertFalse(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.STARTED,
                isActivityResumed = true,
                hasOtherControllerOnActivity = false,
            ),
        )
        assertFalse(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.CREATED,
                isActivityResumed = false,
                hasOtherControllerOnActivity = true,
            ),
        )
        assertTrue(
            NavigationScreenBridge.isHiddenTabDispatch(
                entryState = Lifecycle.State.DESTROYED,
                isActivityResumed = false,
                hasOtherControllerOnActivity = false,
            ),
        )
    }

    @Test
    fun testExcludedRoutePlacementPendingIdNotAdoptedByNextEligibleNavRoute() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        MParticle.Navigation.excludeRoutes("internal/splash")

        appStateManager.onActivityResumed(mainActivity)
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-0", controllerId = 7))
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-1", controllerId = 7))
        flushFrames()
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)
        assertNotEquals(excludedPlacementId, homeId)
    }

    @Test
    fun testNonRecreatedActivityInstanceDoesNotStealConfigChangeVisit() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(1)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)
        flushFrames()
        val oldId = appStateManager.getCurrentScreenViewId()
        assertNotNull(oldId)

        appStateManager.onActivityDestroyed(oldActivity)
        val freshInstance = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(freshInstance.taskId).thenReturn(1)
        appStateManager.onActivityCreated(freshInstance, null)
        appStateManager.onActivityResumed(freshInstance)
        flushFrames()

        assertEquals(2, capturedScreenMessages().size)
        val freshId = appStateManager.getCurrentScreenViewId()
        assertNotNull(freshId)
        assertNotEquals(oldId, freshId)
    }

    @Test
    fun testOnConfigUpdatedPostsEvaluationToMainThread() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        assertEquals(0, pendingFrames.size)
        assertEquals(0, capturedScreenMessages().size)

        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        assertEquals(1, pendingMainThreadRunnables.size)
        assertEquals(0, pendingFrames.size)
        assertEquals(0, capturedScreenMessages().size)

        flushMainThread()
        assertEquals(1, pendingFrames.size)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertTrue(appStateManager.currentActivity?.get() === mainActivity)
    }

    @Test
    fun testInterruptionsPauseResumeAndOverlayReturnKeepScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val overlayActivity = Mockito.mock(SampleOverlayActivity::class.java)
        Mockito.`when`(overlayActivity.taskId).thenReturn(1)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Pause and resume the same Activity: logs nothing and keeps screen_view_id.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Resume a skipped overlay over the tracked Activity and return: logs nothing and keeps screen_view_id.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityDestroyed(overlayActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testNavigationScreenBridgeBackStackDeduplicationAndNavGraphAndDestroyedSkipped() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)

        NavigationScreenBridge.track(controller)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val listener = listenerCaptor.value

        fun mockDestination(route: String): NavDestination = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn(route)
        }

        fun mockEntry(id: String, state: Lifecycle.State): NavBackStackEntry {
            val lifecycle = Mockito.mock(Lifecycle::class.java)
            Mockito.`when`(lifecycle.currentState).thenReturn(state)
            val entry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(entry.id).thenReturn(id)
            val owner: LifecycleOwner = entry
            Mockito.`when`(owner.lifecycle).thenReturn(lifecycle)
            return entry
        }

        val destA = mockDestination("home")
        val destB = mockDestination("detail")
        val entryA1 = mockEntry("entry-a1", Lifecycle.State.RESUMED)
        val entryB1 = mockEntry("entry-b1", Lifecycle.State.RESUMED)
        val entryA2 = mockEntry("entry-a2", Lifecycle.State.RESUMED)

        // A -> B -> A logs three views, and A's second view gets a new screen_view_id.
        Mockito.`when`(controller.currentDestination).thenReturn(destA)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryA1)
        listener.onDestinationChanged(controller, destA, null)

        Mockito.`when`(controller.currentDestination).thenReturn(destB)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryB1)
        listener.onDestinationChanged(controller, destB, null)

        Mockito.`when`(controller.currentDestination).thenReturn(destA)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryA2)
        listener.onDestinationChanged(controller, destA, null)
        flushFrames()

        val afterABA = capturedScreenMessages()
        assertEquals(3, afterABA.size)
        val firstAId = afterABA[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        val secondAId = afterABA[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(firstAId)
        assertNotNull(secondAId)
        assertNotEquals(firstAId, secondAId)

        // Re-delivering the current entry (entryA2) logs no new view.
        listener.onDestinationChanged(controller, destA, null)
        assertEquals(3, capturedScreenMessages().size)
        assertEquals(secondAId, appStateManager.getCurrentScreenViewId())

        // NavGraph container destination is skipped.
        val navGraph = Mockito.mock(NavGraph::class.java)
        Mockito.`when`(controller.currentDestination).thenReturn(navGraph)
        listener.onDestinationChanged(controller, navGraph, null)
        assertEquals(3, capturedScreenMessages().size)

        // DESTROYED back-stack entry is skipped.
        val destroyedEntry = mockEntry("entry-destroyed", Lifecycle.State.DESTROYED)
        Mockito.`when`(controller.currentDestination).thenReturn(destB)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(destroyedEntry)
        listener.onDestinationChanged(controller, destB, null)
        assertEquals(3, capturedScreenMessages().size)

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testBridgePageWhileDisabledThenListenerReattachedOnSameEntryThenEnablePreservesBridgeClaim() {
        val realConfig = ConfigManager(context)
        realConfig.updateConfig(JSONObject("""{}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        val realTracker = AutoScreenTracker(context, realConfig, appStateManager)
        realTracker.clockOverrideMs = { nowMs }
        realTracker.appVersionProvider = { currentAppVersion }
        realTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        realTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        realTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        realTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setConfigManager(realConfig)
        appStateManager.setAutoScreenTracker(realTracker)
        setMParticleField("mConfigManager", realConfig)
        setMParticleField("mAutoScreenTracker", realTracker)

        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(hostActivity)

        val destWeb = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(destWeb.route).thenReturn("webview_host")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entryWeb = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryWeb.id).thenReturn("entry-web-same")
        val owner: LifecycleOwner = entryWeb
        Mockito.`when`(owner.lifecycle).thenReturn(lifecycle)

        Mockito.`when`(controller.currentDestination).thenReturn(destWeb)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryWeb)

        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(hostActivity)
        assertEquals(0, capturedScreenMessages().size)

        // Log a bridge page while AutoLogPageView is disabled.
        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeDisabledSameEntry").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(1, capturedScreenMessages().size)

        // Untrack and re-track the same NavController while still on the same back-stack entry;
        // AndroidX replays the current destination to the newly attached listener.
        NavigationScreenBridge.untrack(controller)
        NavigationScreenBridge.track(controller)
        Mockito.verify(controller, Mockito.times(2)).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        listenerCaptor.allValues.last().onDestinationChanged(controller, destWeb, null)
        assertEquals(1, capturedScreenMessages().size)

        // Enabling AutoLogPageView must preserve the WebView bridge claim and not log the native host.
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertEquals(1, pendingMainThreadRunnables.size)
        flushMainThread()
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())
        assertTrue(appStateManager.currentActivity?.get() === hostActivity)

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testDeferredCreatedAndStartedDispatchesLogOnResumeAndDiscardOnDestroy() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        fun mockDestination(route: String): NavDestination = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn(route)
        }

        fun mockLifecycleEntry(id: String, initialState: Lifecycle.State): Pair<NavBackStackEntry, LifecycleRegistry> {
            val entry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(entry.id).thenReturn(id)
            val registry = LifecycleRegistry.createUnsafe(entry)
            registry.currentState = initialState
            val owner: LifecycleOwner = entry
            Mockito.`when`(owner.lifecycle).thenReturn(registry)
            return entry to registry
        }

        // Case 1: NavHost added after Activity resumed — start entry is CREATED at dispatch, then RESUMED.
        val lateController = Mockito.mock(NavController::class.java)
        Mockito.`when`(lateController.context).thenReturn(mainActivity)
        val lateCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(lateController)
        Mockito.verify(lateController).addOnDestinationChangedListener(
            captureArg(lateCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val lateDest = mockDestination("late_start")
        val (lateEntry, lateRegistry) = mockLifecycleEntry("entry-late-1", Lifecycle.State.CREATED)
        Mockito.`when`(lateController.currentDestination).thenReturn(lateDest)
        Mockito.`when`(lateController.currentBackStackEntry).thenReturn(lateEntry)

        lateCaptor.value.onDestinationChanged(lateController, lateDest, null)
        assertEquals(0, capturedScreenMessages().size)

        lateRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(0, capturedScreenMessages().size)

        lateRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        flushFrames()
        val afterLateResume = capturedScreenMessages()
        assertEquals(1, afterLateResume.size)
        assertEquals("late_start", afterLateResume[0].optString(MessageKey.NAME))

        // Case 2: Nested controller navigates while STARTED and outer controller is RESUMED, then reaches RESUMED.
        val innerController = Mockito.mock(NavController::class.java)
        Mockito.`when`(innerController.context).thenReturn(mainActivity)
        val innerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(innerController)
        Mockito.verify(innerController).addOnDestinationChangedListener(
            captureArg(innerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val innerDest = mockDestination("inner_detail")
        val (innerEntry, innerRegistry) = mockLifecycleEntry("entry-inner-1", Lifecycle.State.STARTED)
        Mockito.`when`(innerController.currentDestination).thenReturn(innerDest)
        Mockito.`when`(innerController.currentBackStackEntry).thenReturn(innerEntry)

        innerCaptor.value.onDestinationChanged(innerController, innerDest, null)
        assertEquals(1, capturedScreenMessages().size)

        innerRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        flushFrames()
        val afterInnerResume = capturedScreenMessages()
        assertEquals(2, afterInnerResume.size)
        assertEquals("inner_detail", afterInnerResume[1].optString(MessageKey.NAME))

        // Case 3: Hidden tab capped at STARTED then DESTROYED is discarded and never logged.
        val hiddenController = Mockito.mock(NavController::class.java)
        Mockito.`when`(hiddenController.context).thenReturn(mainActivity)
        val hiddenCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(hiddenController)
        Mockito.verify(hiddenController).addOnDestinationChangedListener(
            captureArg(hiddenCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val hiddenDest = mockDestination("hidden_tab")
        val (hiddenEntry, hiddenRegistry) = mockLifecycleEntry("entry-hidden-1", Lifecycle.State.STARTED)
        Mockito.`when`(hiddenController.currentDestination).thenReturn(hiddenDest)
        Mockito.`when`(hiddenController.currentBackStackEntry).thenReturn(hiddenEntry)

        hiddenCaptor.value.onDestinationChanged(hiddenController, hiddenDest, null)
        assertEquals(2, capturedScreenMessages().size)

        hiddenRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(0, hiddenRegistry.observerCount)

        NavigationScreenBridge.untrack(hiddenController)
        NavigationScreenBridge.untrack(innerController)
        NavigationScreenBridge.untrack(lateController)

        // Case 4: If a WebView bridge screen logs before a deferred entry resumes,
        // the deferred ON_RESUME replay preserves the bridge claim without double-logging.
        val webController = Mockito.mock(NavController::class.java)
        Mockito.`when`(webController.context).thenReturn(mainActivity)
        val webCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(webController)
        Mockito.verify(webController).addOnDestinationChangedListener(
            captureArg(webCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val webDest = mockDestination("webview_host")
        val (webEntry, webRegistry) = mockLifecycleEntry("entry-web-deferred", Lifecycle.State.CREATED)
        Mockito.`when`(webController.currentDestination).thenReturn(webDest)
        Mockito.`when`(webController.currentBackStackEntry).thenReturn(webEntry)

        webCaptor.value.onDestinationChanged(webController, webDest, null)
        assertEquals(2, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeBeforeDeferredResume").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(3, capturedScreenMessages().size)

        webRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertEquals(3, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        NavigationScreenBridge.untrack(webController)
    }

    @Test
    fun testComposeNavigationRotationCarryOverAfterActivityResumed() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(1)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(oldActivity, "home", "entry-1", controllerId = 10))
        flushFrames()
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)
        assertEquals(1, capturedScreenMessages().size)

        // Compose recreates the Activity and resumes before NavController is created during composition.
        appStateManager.onActivityDestroyed(oldActivity)
        val recreatedSame = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedSame.taskId).thenReturn(1)
        Mockito.`when`(recreatedSame.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityCreated(recreatedSame, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedSame)

        // Even if the 1-frame window elapses before Compose attaches its NavController, the
        // bounded TTL fallback is scheduled and does not log a fallback Activity screen inside TTL.
        assertEquals(1, pendingFrames.size)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        // Late Compose NavController dispatch for the same destination carries over homeId without logging a duplicate.
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(recreatedSame, "home", "entry-1", controllerId = 11))
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(homeId, appStateManager.getCurrentScreenViewId())

        // Rotation where Compose later dispatches a different destination logs a new screen view.
        appStateManager.onActivityDestroyed(recreatedSame)
        val recreatedDiff = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedDiff.taskId).thenReturn(1)
        Mockito.`when`(recreatedDiff.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityCreated(recreatedDiff, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedDiff)
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(recreatedDiff, "checkout", "entry-2", controllerId = 12))
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val checkoutId = appStateManager.getCurrentScreenViewId()
        assertNotNull(checkoutId)
        assertNotEquals(homeId, checkoutId)

        // After TTL expires, carry-over does not apply and a new screen view is logged.
        appStateManager.onActivityDestroyed(recreatedDiff)
        val recreatedExpired = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedExpired.taskId).thenReturn(1)
        appStateManager.onActivityCreated(recreatedExpired, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedExpired)
        nowMs += 6000L
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(recreatedExpired, "checkout", "entry-2", controllerId = 13))
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
        assertNotEquals(checkoutId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testDirectRotationNavigationFallbackLogsAfterTtlWhenNoControllerAttaches() {
        val mockHandler = Mockito.mock(Handler::class.java)
        val delayedCalls = ArrayList<Pair<Runnable, Long>>()
        Mockito.`when`(mockHandler.postDelayed(Mockito.any(), Mockito.anyLong())).thenAnswer { invocation ->
            delayedCalls.add(Pair(invocation.getArgument(0), invocation.getArgument(1)))
            true
        }
        autoScreenTracker.frameScheduler = null
        autoScreenTracker.frameCanceller = null
        autoScreenTracker.mainHandler = mockHandler

        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(1)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(oldActivity, "home", "entry-1", controllerId = 10))
        delayedCalls.last().first.run()
        assertEquals(0, capturedScreenMessages().size)
        delayedCalls.last().first.run()
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)
        assertEquals(1, capturedScreenMessages().size)

        // Direct config-change rotation where no NavController attaches after resume schedules
        // the Activity fallback at CONFIG_CHANGE_TTL_MS + 1L (5001 ms) and logs once TTL expires.
        delayedCalls.clear()
        appStateManager.onActivityDestroyed(oldActivity)
        val recreatedNoNav = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedNoNav.taskId).thenReturn(1)
        appStateManager.onActivityCreated(recreatedNoNav, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedNoNav)

        assertEquals(1, delayedCalls.size)
        val fallbackCall = delayedCalls[0]
        assertEquals(5002L, fallbackCall.second)
        nowMs += 5002L
        fallbackCall.first.run()

        val messages = capturedScreenMessages()
        assertEquals(2, messages.size)
        assertEquals(SampleMainActivity::class.java.simpleName, messages[1].optString(MessageKey.NAME))
        val fallbackId = appStateManager.getCurrentScreenViewId()
        assertNotNull(fallbackId)
        assertNotEquals(homeId, fallbackId)
    }

    @Test
    fun testSkipListedInterstitialReturnKeepsHostScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(1)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)
        assertTrue(AutoScreenSkipList.shouldSkipActivity(billingInterstitial))
        assertFalse(appStateManager.isOverlayActivity(billingInterstitial))

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Opening a non-Rokt skip-listed interstitial does not log and does not inherit host ID.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingInterstitial)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())
        // Even if the interstitial requests placements or emits a navigation callback while open,
        // returning to the host restores originalId.
        appStateManager.getOrCreateScreenViewIdForPlacement()
        assertTrue(
            autoScreenTracker.onNavigationDestinationChanged(
                billingInterstitial,
                "billing/sheet",
                "entry-billing-sheet",
                controllerId = 71,
            ),
        )
        flushFrames()

        // Closing the interstitial and returning to the host keeps originalId without re-logging.
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(billingInterstitial)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())

        // Navigating from the interstitial to a different non-skipped Activity clears host and logs the new screen.
        val nextActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(nextActivity.taskId).thenReturn(1)
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityResumed(nextActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        val nextId = appStateManager.getCurrentScreenViewId()
        assertNotNull(nextId)
        assertNotEquals(originalId, nextId)
    }

    @Test
    fun testSkipListedInterstitialReturnSurvivesHostConfigChangeRotation() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.isChangingConfigurations).thenReturn(true)
        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(1)
        Mockito.`when`(billingInterstitial.isChangingConfigurations).thenReturn(true)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Open skip-listed interstitial, then rotate while it is in the foreground.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(mainActivity)
        appStateManager.onActivityDestroyed(billingInterstitial)

        val recreatedInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(recreatedInterstitial.taskId).thenReturn(1)
        Mockito.`when`(recreatedInterstitial.componentName).thenReturn(billingComponent)
        appStateManager.onActivityCreated(recreatedInterstitial, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedInterstitial)
        appStateManager.onActivityPaused(recreatedInterstitial)
        appStateManager.onActivityDestroyed(recreatedInterstitial)

        // Host Activity is recreated after the interstitial closes and keeps originalId without re-logging.
        val recreatedMain = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedMain.taskId).thenReturn(1)
        appStateManager.onActivityCreated(recreatedMain, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedMain)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeNavigationSkipListedInterstitialReturnSurvivesHostConfigChangeRotation() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.isChangingConfigurations).thenReturn(true)
        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(1)
        Mockito.`when`(billingInterstitial.isChangingConfigurations).thenReturn(true)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(mainActivity)
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-home-1", controllerId = 11))
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Open skip-listed interstitial, then rotate while it is in the foreground.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(mainActivity)
        appStateManager.onActivityDestroyed(billingInterstitial)

        val recreatedInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(recreatedInterstitial.taskId).thenReturn(1)
        Mockito.`when`(recreatedInterstitial.componentName).thenReturn(billingComponent)
        appStateManager.onActivityCreated(recreatedInterstitial, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedInterstitial)
        appStateManager.onActivityPaused(recreatedInterstitial)
        appStateManager.onActivityDestroyed(recreatedInterstitial)

        // Recreated Compose host resumes before its NavController is attached; the bounded TTL
        // fallback is scheduled, and while inside TTL it does not log a duplicate Activity screen.
        val recreatedMain = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedMain.taskId).thenReturn(1)
        Mockito.`when`(recreatedMain.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityCreated(recreatedMain, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedMain)
        assertEquals(1, pendingFrames.size)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(recreatedMain, "home", "entry-home-1", controllerId = 22))
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())

        // If a rotated host never recreates its NavController after interstitial return,
        // the bounded fallback logs the Activity once TTL expires.
        appStateManager.onActivityPaused(recreatedMain)
        val secondInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(secondInterstitial.taskId).thenReturn(1)
        Mockito.`when`(secondInterstitial.componentName).thenReturn(billingComponent)
        appStateManager.onActivityResumed(secondInterstitial)
        appStateManager.onActivityPaused(secondInterstitial)
        appStateManager.onActivityDestroyed(recreatedMain)
        appStateManager.onActivityDestroyed(secondInterstitial)

        val fallbackMain = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(fallbackMain.taskId).thenReturn(1)
        appStateManager.onActivityCreated(fallbackMain, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(fallbackMain)
        assertEquals(1, pendingFrames.size)
        nowMs += 5001L
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val fallbackId = appStateManager.getCurrentScreenViewId()
        assertNotNull(fallbackId)
        assertNotEquals(originalId, fallbackId)
    }

    @Test
    fun testActivityFallbackWaitsForDecorViewPostBeforeSchedulingOneFrameDelay() {
        val mockHandler = Mockito.mock(Handler::class.java)
        val delayedCalls = ArrayList<Pair<Runnable, Long>>()
        Mockito.`when`(mockHandler.postDelayed(Mockito.any(), Mockito.anyLong())).thenAnswer { invocation ->
            delayedCalls.add(Pair(invocation.getArgument(0), invocation.getArgument(1)))
            true
        }
        autoScreenTracker.frameScheduler = null
        autoScreenTracker.frameCanceller = null
        autoScreenTracker.mainHandler = mockHandler

        // Compose host: Navigation attaches before decorView.post completes, so no Activity fallback runs.
        val composeHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(composeHost.taskId).thenReturn(1)
        val composeWindow = Mockito.mock(Window::class.java)
        val composeDecor = Mockito.mock(View::class.java)
        val composeDecorRunnables = ArrayList<Runnable>()
        Mockito.`when`(composeHost.window).thenReturn(composeWindow)
        Mockito.`when`(composeWindow.decorView).thenReturn(composeDecor)
        Mockito.`when`(composeDecor.post(Mockito.any())).thenAnswer { invocation ->
            composeDecorRunnables.add(invocation.getArgument(0))
            true
        }

        appStateManager.onActivityResumed(composeHost)
        assertEquals(1, composeDecorRunnables.size)
        assertEquals(1, delayedCalls.size)
        assertEquals(500L, delayedCalls[0].second)

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(composeHost, "home", "entry-1", controllerId = 10))
        Mockito.verify(composeDecor).removeCallbacks(composeDecorRunnables[0])
        Mockito.verify(mockHandler).removeCallbacks(delayedCalls[0].first)
        composeDecorRunnables[0].run()
        assertEquals(2, delayedCalls.size)
        assertEquals(16L, delayedCalls[1].second)
        delayedCalls[1].first.run()
        assertEquals(3, delayedCalls.size)
        assertEquals(16L, delayedCalls[2].second)
        assertEquals(0, capturedScreenMessages().size)
        delayedCalls[2].first.run()
        assertEquals(1, capturedScreenMessages().size)

        // Plain Activity: decorView.post replaces the 500 ms ceiling with the 16 ms 1-frame fallback.
        val plainActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(plainActivity.taskId).thenReturn(1)
        val plainWindow = Mockito.mock(Window::class.java)
        val plainDecor = Mockito.mock(View::class.java)
        val plainDecorRunnables = ArrayList<Runnable>()
        Mockito.`when`(plainActivity.window).thenReturn(plainWindow)
        Mockito.`when`(plainWindow.decorView).thenReturn(plainDecor)
        Mockito.`when`(plainDecor.post(Mockito.any())).thenAnswer { invocation ->
            plainDecorRunnables.add(invocation.getArgument(0))
            true
        }

        appStateManager.onActivityResumed(plainActivity)
        assertEquals(1, plainDecorRunnables.size)
        assertEquals(4, delayedCalls.size)
        assertEquals(500L, delayedCalls[3].second)

        plainDecorRunnables[0].run()
        assertEquals(5, delayedCalls.size)
        assertEquals(16L, delayedCalls[4].second)
        delayedCalls[4].first.run()
        assertEquals(2, capturedScreenMessages().size)
    }

    @Test
    fun testSkipListedInterstitialReturnDoesNotRestoreExpiredSessionScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(1)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val oldSessionScreenId = appStateManager.getCurrentScreenViewId()
        assertNotNull(oldSessionScreenId)
        assertEquals(1, capturedScreenMessages().size)

        // Open skip-listed interstitial, then expire the session while the interstitial is active.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.endSession()
        appStateManager.startSession()

        // Returning to the host in the new session must log a fresh screen view with a new screen_view_id.
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(billingInterstitial)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val newSessionScreenId = appStateManager.getCurrentScreenViewId()
        assertNotNull(newSessionScreenId)
        assertNotEquals(oldSessionScreenId, newSessionScreenId)

        // Ending a session clears pending configuration-change carry-over visits even before a new session starts.
        Mockito.`when`(mainActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityDestroyed(mainActivity)
        appStateManager.endSession()
        val recreatedAfterSessionEnd = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedAfterSessionEnd.taskId).thenReturn(1)
        appStateManager.onActivityCreated(recreatedAfterSessionEnd, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedAfterSessionEnd)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
        val afterEndId = appStateManager.getCurrentScreenViewId()
        assertNotNull(afterEndId)
        assertNotEquals(newSessionScreenId, afterEndId)

        // Starting a new session directly also clears pending configuration-change carry-over visits.
        Mockito.`when`(recreatedAfterSessionEnd.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityDestroyed(recreatedAfterSessionEnd)
        appStateManager.startSession()
        val recreatedAfterSessionStart = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedAfterSessionStart.taskId).thenReturn(1)
        appStateManager.onActivityCreated(recreatedAfterSessionStart, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedAfterSessionStart)
        flushFrames()
        assertEquals(4, capturedScreenMessages().size)
        assertNotEquals(afterEndId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testNavigationScreenBridgeRuntimeExceptionDoesNotLogIncompatibleRuntime() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val warnings = ArrayList<String>()
        val previousHandler = Logger.getLogHandler()
        Logger.setLogHandler(
            object : Logger.DefaultLogHandler() {
                override fun log(priority: MParticle.LogLevel, error: Throwable?, messages: String?) {
                    if (priority == MParticle.LogLevel.WARNING && messages != null) {
                        warnings.add(messages)
                    }
                }
            },
        )
        try {
            val controller = Mockito.mock(NavController::class.java)
            Mockito.`when`(controller.context).thenReturn(mainActivity)
            val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
            MParticle.Navigation.track(controller)
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            val dest = Mockito.mock(NavDestination::class.java)
            Mockito.`when`(controller.currentDestination).thenThrow(IllegalStateException("boom"))

            listenerCaptor.value.onDestinationChanged(controller, dest, null)

            assertEquals(1, warnings.size)
            assertFalse(warnings[0].contains("requires androidx.navigation:navigation-runtime 2.4.0"))
            assertTrue(warnings[0].contains("failed unexpectedly"))
            MParticle.Navigation.untrack(controller)
        } finally {
            Logger.setLogHandler(previousHandler)
        }
    }

    @Test
    fun testDeferredStartEntryInvalidatesPreDeferralNullDestinationBridgeClaim() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Bridge logs a page before any NavController is tracked, so the bridge claim has a null destination.
        mp.Internal().logScreenFromBridge(MPEvent.Builder("PreNavBridgePage").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(1, capturedScreenMessages().size)

        // App adds a NavHostFragment after onResume; start entry is CREATED and deferred until ON_RESUME.
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val dest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(dest.route).thenReturn("native_home")
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-start-1")
        val registry = LifecycleRegistry.createUnsafe(entry)
        registry.currentState = Lifecycle.State.CREATED
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(registry)
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        listenerCaptor.value.onDestinationChanged(controller, dest, null)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        // On ON_RESUME, the deferred native start entry invalidates the pre-deferral null-destination bridge claim.
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("native_home", msgs[1].optString(MessageKey.NAME))
        val nativeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(nativeId)
        assertNotEquals(bridgeId, nativeId)

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testBridgeScreenBindOffMainThreadPostsNavControllerReadToMainLooper() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val dest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(dest.route).thenReturn("web_host")
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-web-1")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)
        NavigationScreenBridge.track(controller)

        // Simulate WebView JavaBridge background thread (Looper.myLooper() == null).
        Mockito.`when`(Looper.myLooper()).thenReturn(null)
        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeOffMain").build())
        val bridgeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(bridgeId)
        assertEquals(bridgeId, autoScreenTracker.activeBridgeClaimId(mainActivity))
        Mockito.verify(controller, Mockito.never()).currentDestination
        assertEquals(1, pendingMainThreadRunnables.size)

        // Running the posted main-thread refinement binds the current NavController destination identity.
        Mockito.`when`(Looper.myLooper()).thenReturn(mainLooper)
        flushMainThread()
        // A deferred replay for the same entry is suppressed only because refinement populated destinationIdentity.
        assertTrue(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "web_host",
                destinationIdentity = "entry-web-1",
                deferredPriorBridgeClaimId = bridgeId,
                isDeferredReplay = true,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getCurrentScreenViewId())

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testComposeScreenClaimLogsOnceWithAttributesAndDoesNotSetManualLatch() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val claimToken = Any()
        val claimed = autoScreenTracker.onComposeScreenClaimed(
            activity = mainActivity,
            claimToken = claimToken,
            screenName = "ComposeHome",
            attributes = mapOf("tab" to "featured"),
            id = "v1",
        )
        assertTrue(claimed)
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())

        // Pending 1-frame Activity fallback was cancelled; flushing frames must not log Activity.
        flushFrames()
        var msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("ComposeHome", msgs[0].optString(MessageKey.NAME))
        val attrs = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)
        assertNotNull(attrs)
        assertEquals("featured", attrs?.optString("tab"))
        assertFalse(attrs?.has(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY) == true)
        val firstScreenViewId = appStateManager.getCurrentScreenViewId()
        assertNotNull(firstScreenViewId)

        // Foregrounding alone (pause -> resume while claim stays active) must not re-log.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals(firstScreenViewId, appStateManager.getCurrentScreenViewId())

        // Disposal releases the claim and clears the bound screen_view_id.
        autoScreenTracker.onComposeScreenReleased(mainActivity, claimToken)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testComposeScreenClaimVisitKeyChangeAndNewerClaimProtection() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val token1 = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = token1,
                screenName = "ProductDetail",
                attributes = mapOf("sku" to "101"),
                id = "101",
            ),
        )
        val firstId = appStateManager.getCurrentScreenViewId()
        assertNotNull(firstId)

        // New id claims before old claim disposes: logs a new visit with a fresh screen_view_id.
        val token2 = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = token2,
                screenName = "ProductDetail",
                attributes = mapOf("sku" to "202"),
                id = "202",
            ),
        )
        val secondId = appStateManager.getCurrentScreenViewId()
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)

        // Releasing the superseded claim must not clear the newer claim's bound screen_view_id.
        autoScreenTracker.onComposeScreenReleased(mainActivity, token1)
        assertEquals(secondId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("ProductDetail", msgs[0].optString(MessageKey.NAME))
        assertEquals("ProductDetail", msgs[1].optString(MessageKey.NAME))
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())
    }

    @Test
    fun testComposeScreenClaimLogsWhenConfigEnablesAutoLogPageView() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val token = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = token,
                screenName = "DeferredComposeScreen",
                attributes = mapOf("source" to "cold_start"),
                id = null,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // /config arrives enabling AutoLogPageView: should log the claimed Compose screen, not Activity.
        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        flushMainThread()
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("DeferredComposeScreen", msgs[0].optString(MessageKey.NAME))
        assertEquals("cold_start", msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("source"))
    }

    @Test
    fun testComposeScreenClaimCarriesOverAcrossConfigChangeRotation() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(7)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)

        val oldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = oldActivity,
                claimToken = oldToken,
                screenName = "Checkout",
                attributes = null,
                id = "cart-1",
            ),
        )
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Rotation: compose disposes while isChangingConfigurations is true, then Activity destroys.
        autoScreenTracker.onComposeScreenReleased(oldActivity, oldToken)
        appStateManager.onActivityPaused(oldActivity)
        appStateManager.onActivityDestroyed(oldActivity)

        val newActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newActivity.taskId).thenReturn(7)
        Mockito.`when`(newActivity.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newActivity, Bundle())
        appStateManager.onActivityResumed(newActivity)

        val newToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = newActivity,
                claimToken = newToken,
                screenName = "Checkout",
                attributes = null,
                id = "cart-1",
            ),
        )
        flushFrames()

        // Same screen_view_id carried over with zero duplicate screen views.
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeScreenClaimRelogsWhenReturningAfterAnotherActivityClearedBinding() {
        val activityA = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activityA.taskId).thenReturn(1)
        val activityB = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(activityB.taskId).thenReturn(1)

        appStateManager.onActivityResumed(activityA)
        val tokenA = Any()
        var currentAttrs = mapOf("stage" to "initial")
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = activityA,
                claimToken = tokenA,
                screenName = "ComposeA",
                attributes = null,
                id = null,
                attributesProvider = { currentAttrs },
            ),
        )
        val firstIdA = appStateManager.getCurrentScreenViewId()
        assertNotNull(firstIdA)

        // Update attributes while still composed, then visit Activity B and return.
        currentAttrs = mapOf("stage" to "updated")
        appStateManager.onActivityPaused(activityA)
        appStateManager.onActivityResumed(activityB)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        // Returning to Activity A must re-log ComposeA with latest attributes, no is_auto_page_view, and fresh id.
        appStateManager.onActivityPaused(activityB)
        appStateManager.onActivityResumed(activityA)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("ComposeA", msgs[2].optString(MessageKey.NAME))
        assertEquals("updated", msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("stage"))
        assertFalse(msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.has(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY) == true)
        val returnedIdA = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedIdA)
        assertNotEquals(firstIdA, returnedIdA)
    }

    @Test
    fun testComposeScreenClaimFallsBackToActivityAfterRotationWithNoClaim() {
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(9)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)

        val oldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = oldActivity,
                claimToken = oldToken,
                screenName = "PortraitOnly",
                attributes = null,
                id = null,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)

        autoScreenTracker.onComposeScreenReleased(oldActivity, oldToken)
        appStateManager.onActivityPaused(oldActivity)
        appStateManager.onActivityDestroyed(oldActivity)

        val newActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newActivity.taskId).thenReturn(9)
        Mockito.`when`(newActivity.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newActivity, Bundle())
        appStateManager.onActivityResumed(newActivity)

        // No TrackScreen claims in the rotated layout; once TTL elapses, bounded fallback logs the Activity.
        nowMs += 6_000L
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("SampleMainActivity", msgs[1].optString(MessageKey.NAME))
        assertNotNull(appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeScreenReleaseHandsBackToUnderlyingClaimDialogOrder() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val screenToken = Any()
        var screenAttrs = mapOf("state" to "before_dialog")
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = screenToken,
                screenName = "Home",
                attributesProvider = { screenAttrs },
            ),
        )
        val homeId1 = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId1)

        val dialogToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = dialogToken,
                screenName = "PromoDialog",
            ),
        )
        val dialogId = appStateManager.getCurrentScreenViewId()
        assertNotNull(dialogId)
        assertNotEquals(homeId1, dialogId)

        // Dismiss dialog while Home remains mounted: Home must be re-logged and bound on main-thread hand-back.
        screenAttrs = mapOf("state" to "after_dialog")
        autoScreenTracker.onComposeScreenReleased(mainActivity, dialogToken)
        flushMainThread()

        val homeId2 = appStateManager.getBoundScreenViewIdForActivity(mainActivity)
        assertNotNull(homeId2)
        assertNotEquals(dialogId, homeId2)

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("Home", msgs[0].optString(MessageKey.NAME))
        assertEquals("PromoDialog", msgs[1].optString(MessageKey.NAME))
        assertEquals("Home", msgs[2].optString(MessageKey.NAME))
        assertEquals("after_dialog", msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("state"))
        assertFalse(msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.has(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY) == true)

        // Subsequent foregrounding must not re-log Home because it is already bound.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
        assertEquals(homeId2, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testComposeScreenReleaseHandsBackToUnderlyingClaimCancelledBackOrder() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val detailsToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = detailsToken,
                screenName = "Details",
            ),
        )
        val detailsId1 = appStateManager.getCurrentScreenViewId()
        assertNotNull(detailsId1)

        // Predictive back composes the previous destination, which claims and logs.
        val previousToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = previousToken,
                screenName = "List",
            ),
        )
        val listId = appStateManager.getCurrentScreenViewId()
        assertNotNull(listId)
        assertNotEquals(detailsId1, listId)

        // Predictive back is cancelled and the previous destination disposes: Details must be restored.
        autoScreenTracker.onComposeScreenReleased(mainActivity, previousToken)
        flushMainThread()

        val detailsId2 = appStateManager.getBoundScreenViewIdForActivity(mainActivity)
        assertNotNull(detailsId2)
        assertNotEquals(listId, detailsId2)
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("Details", msgs[0].optString(MessageKey.NAME))
        assertEquals("List", msgs[1].optString(MessageKey.NAME))
        assertEquals("Details", msgs[2].optString(MessageKey.NAME))
    }

    @Test
    fun testComposeClaimRegisteredBeforeTrackerInitIsAdoptedOnStart() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        // Simulate TrackScreen composing before MParticle.start (no active instance).
        MParticle.setInstance(null)
        val earlyToken = Any()
        var dynamicAttrs = mapOf("phase" to "before_start")
        AutoScreenTracker.registerComposeScreenClaim(
            activity = mainActivity,
            claimToken = earlyToken,
            screenName = "EarlyComposeScreen",
            attributesProvider = { dynamicAttrs },
            id = "e1",
        )

        // Now start a fresh tracker (simulating MParticle.start or workspace switch).
        val freshTracker = AutoScreenTracker(context, configManager, appStateManager)
        freshTracker.clockOverrideMs = { nowMs }
        freshTracker.appVersionProvider = { currentAppVersion }
        freshTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        freshTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        freshTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        freshTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setAutoScreenTracker(freshTracker)
        setMParticleField("mAutoScreenTracker", freshTracker)
        MParticle.setInstance(mp)

        dynamicAttrs = mapOf("phase" to "after_start")
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("EarlyComposeScreen", msgs[0].optString(MessageKey.NAME))
        assertEquals("after_start", msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("phase"))
        assertFalse(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY) == true)

        AutoScreenTracker.unregisterComposeScreenClaim(mainActivity, earlyToken)
    }

    @Test
    fun testComposeExclusionSuppressesActivityFallbackAndNavWithoutBlockingManualLog() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        val outerExclusion = Any()
        val innerExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, outerExclusion)
        autoScreenTracker.onComposeScreenExcluded(mainActivity, innerExclusion)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        // Navigation destination while excluded is suppressed.
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "checkout", "entry-1", controllerId = 5))
        assertEquals(0, capturedScreenMessages().size)

        // Releasing one nested exclusion keeps suppression active (reference-counted).
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, innerExclusion)
        flushMainThread()
        flushFrames()
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "payment", "entry-2", controllerId = 5))
        assertEquals(0, capturedScreenMessages().size)

        // Releasing the final exclusion re-evaluates the resumed Activity fallback.
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, outerExclusion)
        flushMainThread()
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("SampleMainActivity", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // Manual logScreen still works while excluded.
        val manualExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, manualExclusion)
        mp.logScreen("ManualDuringExclude")
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("ManualDuringExclude", msgs[1].optString(MessageKey.NAME))
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, manualExclusion)
    }

    @Test
    fun testComposeClaimRespectsNavOwnershipOnResumeAndDoesNotReLogScaffoldClaim() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val scaffoldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = scaffoldToken,
                screenName = "ScaffoldMain",
            ),
        )
        assertEquals(1, capturedScreenMessages().size)

        // NavHost destination logs on the next frame and takes over active visit ownership.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/home", "entry-1", controllerId = 9))
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("route/home", capturedScreenMessages()[1].optString(MessageKey.NAME))

        // Simulate NavController still reporting route/home on resume: scaffold claim must NOT re-log.
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                AutoScreenTracker.SingleControllerState.Destination(
                    controllerId = 9,
                    screenName = "route/home",
                    destinationIdentity = "entry-1",
                    onLogged = {},
                )
            },
        )
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
    }

    @Test
    fun testResetClearsStaticComposeRegistrySoWorkspaceSwitchDoesNotLeakAttributes() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        val token = Any()
        AutoScreenTracker.registerComposeScreenClaim(
            activity = mainActivity,
            claimToken = token,
            screenName = "WorkspaceAScreen",
            attributesProvider = { mapOf("tenant" to "workspace_a") },
        )

        // Workspace switch calls reset(false): must clear static registry so new tracker does not adopt workspace A's attributes.
        autoScreenTracker.reset(false)
        val workspaceBTracker = AutoScreenTracker(context, configManager, appStateManager)
        workspaceBTracker.clockOverrideMs = { nowMs }
        workspaceBTracker.appVersionProvider = { currentAppVersion }
        workspaceBTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        workspaceBTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        workspaceBTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        workspaceBTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setAutoScreenTracker(workspaceBTracker)
        setMParticleField("mAutoScreenTracker", workspaceBTracker)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleMainActivity", msgs[0].optString(MessageKey.NAME))
        assertFalse(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has("tenant") == true)
    }

    @Test
    fun testResetPreservesLiveComposeExclusionsAcrossWorkspaceSwitch() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)

        val exclusionToken = Any()
        val claimToken = Any()
        AutoScreenTracker.registerComposeScreenExclusion(
            activity = mainActivity,
            exclusionToken = exclusionToken,
        )
        AutoScreenTracker.registerComposeScreenClaim(
            activity = mainActivity,
            claimToken = claimToken,
            screenName = "WorkspaceAScreen",
            attributesProvider = { mapOf("tenant" to "workspace_a") },
        )

        // Workspace switch resets the old tracker: claims are cleared, but live exclusions survive.
        autoScreenTracker.reset(false)
        val workspaceBTracker = AutoScreenTracker(context, configManager, appStateManager)
        workspaceBTracker.clockOverrideMs = { nowMs }
        workspaceBTracker.appVersionProvider = { currentAppVersion }
        workspaceBTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        workspaceBTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        workspaceBTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        workspaceBTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setAutoScreenTracker(workspaceBTracker)
        setMParticleField("mAutoScreenTracker", workspaceBTracker)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        // Tracked navigation destinations remain suppressed by the surviving exclusion.
        assertTrue(workspaceBTracker.onNavigationDestinationChanged(mainActivity, "route/payment", "entry-1", controllerId = 15))
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)

        // Once the still-composed exclusion is released, Activity fallback resumes cleanly without workspace A's claim.
        AutoScreenTracker.unregisterComposeScreenExclusion(mainActivity, exclusionToken)
        flushMainThread()
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleMainActivity", msgs[0].optString(MessageKey.NAME))
        assertFalse(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has("tenant") == true)
    }

    @Test
    fun testComposeExclusionInsideNavDestinationSuppressesDeferredRouteLog() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // First navigate to a normal route so an active screen_view_id is bound.
        var homeAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/home",
                destinationIdentity = "entry-home",
                controllerId = 12,
                onLogged = { homeAdvanced = true },
            ),
        )
        flushFrames()
        assertTrue(homeAdvanced)
        assertEquals(1, capturedScreenMessages().size)
        assertNotNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        // Navigate to a destination whose content wraps itself in ExcludeFromScreenTracking.
        // NavigationScreenBridge dispatches synchronously before the destination composes.
        val paymentOwner = Any()
        var paymentAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/payment",
                destinationIdentity = "entry-payment",
                controllerId = 12,
                onLogged = { paymentAdvanced = true },
                destinationOwner = paymentOwner,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)

        // Destination composes on the next frame and registers its exclusion before the deferred route log fires.
        val paymentExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, paymentExclusion, owner = paymentOwner)
        flushFrames()

        assertTrue(paymentAdvanced)
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, paymentExclusion)
    }

    @Test
    fun testTrackScreenInsideTrackedNavDestinationLogsSingleScreenView() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Navigation fires synchronously during navigate(); TrackScreen inside the destination composes next frame.
        var navAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/product/42",
                destinationIdentity = "entry-product-42",
                controllerId = 14,
                onLogged = { navAdvanced = true },
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        val productToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = productToken,
                screenName = "ProductDetail",
                attributes = mapOf("sku" to "42"),
                id = "42",
            ),
        )
        // Pending deferred nav log is superseded and its onLogged callback advanced.
        flushFrames()
        assertTrue(navAdvanced)

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("ProductDetail", msgs[0].optString(MessageKey.NAME))
        assertEquals("42", msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("sku"))
        assertFalse(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY) == true)

        // Background/foreground keeps the single Compose claim without duplicating the route.
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                AutoScreenTracker.SingleControllerState.Destination(
                    controllerId = 14,
                    screenName = "route/product/42",
                    destinationIdentity = "entry-product-42",
                    onLogged = {},
                )
            },
        )
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
    }

    @Test
    fun testComposeOverlayReleaseOverTrackedNavHostWithScaffoldClaimHandsBackToNavRoute() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Scaffold-level TrackScreen logs first.
        val scaffoldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = scaffoldToken,
                screenName = "ScaffoldMain",
            ),
        )

        // Tracked NavHost logs "route/home" and takes ownership of the active visit.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/home", "entry-home", controllerId = 9))
        flushFrames()
        var navHandbackLogged = 0
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                AutoScreenTracker.SingleControllerState.Destination(
                    controllerId = 9,
                    screenName = "route/home",
                    destinationIdentity = "entry-home",
                    onLogged = { navHandbackLogged += 1 },
                )
            },
        )

        // Nested TrackScreen overlay opens over the NavHost destination and supersedes it.
        val overlayToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = overlayToken,
                screenName = "PromoOverlay",
            ),
        )

        // Dismissing the overlay must hand back to "route/home", NOT "ScaffoldMain".
        autoScreenTracker.onComposeScreenReleased(mainActivity, overlayToken)
        flushMainThread()

        val msgs = capturedScreenMessages()
        assertEquals(4, msgs.size)
        assertEquals("ScaffoldMain", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/home", msgs[1].optString(MessageKey.NAME))
        assertEquals("PromoOverlay", msgs[2].optString(MessageKey.NAME))
        assertEquals("route/home", msgs[3].optString(MessageKey.NAME))
        assertEquals(1, navHandbackLogged)

        // Subsequent background/foreground must keep "route/home" without re-logging "ScaffoldMain".
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(4, capturedScreenMessages().size)
    }

    @Test
    fun testRapidNavDestinationsBeforeFrameAllLogAndPlacementGetsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/first", "entry-1", controllerId = 20))
        flushFrames()
        val firstId = appStateManager.getBoundScreenViewIdForActivity(mainActivity)
        assertNotNull(firstId)

        // Dispatch two rapid destinations before the next frame runs, and request a placement immediately after the second.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/second", "entry-2", controllerId = 20))
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/third", "entry-3", controllerId = 20))
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)
        assertNotEquals(firstId, placementId)

        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("route/first", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/second", msgs[1].optString(MessageKey.NAME))
        assertEquals("route/third", msgs[2].optString(MessageKey.NAME))
        assertEquals(placementId, msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testNavDeferralUsesChoreographerFrameCallbackAndPostsAfterVsync() {
        val mockChoreographer = Mockito.mock(android.view.Choreographer::class.java)
        val frameCallbacks = ArrayList<android.view.Choreographer.FrameCallback>()
        Mockito.doAnswer { invocation ->
            frameCallbacks.add(invocation.getArgument(0))
            null
        }.`when`(mockChoreographer).postFrameCallback(Mockito.any())
        val mockHandler = Mockito.mock(Handler::class.java)
        val postedRunnables = ArrayList<Runnable>()
        Mockito.`when`(mockHandler.post(Mockito.any())).thenAnswer { invocation ->
            postedRunnables.add(invocation.getArgument(0))
            true
        }
        autoScreenTracker.frameScheduler = null
        autoScreenTracker.frameCanceller = null
        autoScreenTracker.choreographerProvider = { mockChoreographer }
        autoScreenTracker.mainHandler = mockHandler

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        Mockito.clearInvocations(mockHandler)

        var advanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/home",
                destinationIdentity = "entry-home",
                controllerId = 21,
                onLogged = { advanced = true },
            ),
        )
        assertEquals(1, frameCallbacks.size)
        Mockito.verify(mockHandler, Mockito.never()).postDelayed(Mockito.any(), Mockito.anyLong())
        assertEquals(0, capturedScreenMessages().size)

        // First Choreographer vsync posts the first tick onto mainHandler, which decrements
        // the Compose destination's settle counter and schedules the second Choreographer frame.
        frameCallbacks[0].doFrame(16_666_667L)
        assertEquals(1, postedRunnables.size)
        postedRunnables[0].run()
        assertEquals(2, frameCallbacks.size)
        assertEquals(0, capturedScreenMessages().size)

        // Second vsync posts the final evaluation runnable onto mainHandler and logs the route.
        frameCallbacks[1].doFrame(33_333_334L)
        assertEquals(2, postedRunnables.size)
        postedRunnables[1].run()

        assertTrue(advanced)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("route/home", capturedScreenMessages()[0].optString(MessageKey.NAME))
    }

    @Test
    fun testComposeTrackScreenClaimArrivingOnSecondVsyncSupersedesNavRoute() {
        val mockChoreographer = Mockito.mock(android.view.Choreographer::class.java)
        val frameCallbacks = ArrayList<android.view.Choreographer.FrameCallback>()
        Mockito.doAnswer { invocation ->
            frameCallbacks.add(invocation.getArgument(0))
            null
        }.`when`(mockChoreographer).postFrameCallback(Mockito.any())
        val mockHandler = Mockito.mock(Handler::class.java)
        val postedRunnables = ArrayList<Runnable>()
        Mockito.`when`(mockHandler.post(Mockito.any())).thenAnswer { invocation ->
            postedRunnables.add(invocation.getArgument(0))
            true
        }
        autoScreenTracker.frameScheduler = null
        autoScreenTracker.frameCanceller = null
        autoScreenTracker.choreographerProvider = { mockChoreographer }
        autoScreenTracker.mainHandler = mockHandler

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        Mockito.clearInvocations(mockHandler)

        val promoEntryOwner = Any()
        var promoAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "promo",
                destinationIdentity = "entry-promo",
                controllerId = 21,
                destinationOwner = promoEntryOwner,
                onLogged = { promoAdvanced = true },
            ),
        )
        assertEquals(1, frameCallbacks.size)

        // Frame 1 delivers collectAsState() in Compose; route must not log yet.
        frameCallbacks[0].doFrame(16_666_667L)
        assertEquals(1, postedRunnables.size)
        postedRunnables[0].run()
        assertEquals(2, frameCallbacks.size)
        assertEquals(0, capturedScreenMessages().size)

        // Frame 2 fires its Choreographer callback (posting evaluation to mainHandler),
        // then Compose finishes the frame and runs TrackScreen's DisposableEffect before
        // the posted evaluation runs.
        frameCallbacks[1].doFrame(33_333_334L)
        assertEquals(2, postedRunnables.size)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "PromoBanner",
                owner = promoEntryOwner,
            ),
        )
        postedRunnables[1].run()

        assertTrue(promoAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("PromoBanner", msgs[0].optString(MessageKey.NAME))
        assertFalse(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has("is_auto_page_view") == true)
    }

    @Test
    fun testScaffoldTrackScreenBesideNavHostFlushesStartRouteInsteadOfSwallowingIt() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val homeEntryOwner = Any()
        var homeAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/home",
                destinationIdentity = "entry-home",
                controllerId = 22,
                onLogged = { homeAdvanced = true },
                destinationOwner = homeEntryOwner,
            ),
        )

        // Scaffold-level TrackScreen has Activity as LocalLifecycleOwner, not homeEntryOwner.
        // It must leave "route/home" queued so "route/home" still logs on the next frame (and
        // any destination-level TrackScreen/ExcludeFromScreenTracking can still run first).
        val scaffoldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = scaffoldToken,
                screenName = "ScaffoldMain",
                owner = mainActivity,
            ),
        )
        flushFrames()

        assertTrue(homeAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("ScaffoldMain", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/home", msgs[1].optString(MessageKey.NAME))
    }

    @Test
    fun testActivityWideExclusionSuppressesQueuedNavRouteWhenControllerHoistedOutside() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val homeEntryOwner = Mockito.mock(NavBackStackEntry::class.java)
        var homeAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/home",
                destinationIdentity = "entry-home",
                controllerId = 23,
                onLogged = { homeAdvanced = true },
                destinationOwner = homeEntryOwner,
                requiresExactDestinationOwner = true,
            ),
        )

        // ExcludeFromScreenTracking wrapping NavHost with rememberTrackedNavController() hoisted
        // outside has owner = mainActivity; it must suppress the queued start route rather than flush it.
        val outerExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, outerExclusion, owner = mainActivity)
        flushFrames()

        assertTrue(homeAdvanced)
        assertEquals(0, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, outerExclusion)
    }

    @Test
    fun testFragmentNavDestinationTrackScreenInsideComposeViewLogsSingleScreenView() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val navEntry = Mockito.mock(NavBackStackEntry::class.java)
        var navAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/fragment_home",
                destinationIdentity = "entry-fragment-home",
                controllerId = 27,
                onLogged = { navAdvanced = true },
                destinationOwner = navEntry,
                requiresExactDestinationOwner = false,
            ),
        )

        // Fragment destination hosting a ComposeView provides FragmentViewLifecycleOwner (not
        // NavBackStackEntry and not Activity); TrackScreen must replace the queued route.
        val fragmentViewOwner = Mockito.mock(LifecycleOwner::class.java)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "FragmentHome",
                owner = fragmentViewOwner,
            ),
        )
        flushFrames()

        assertTrue(navAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("FragmentHome", msgs[0].optString(MessageKey.NAME))
    }

    @Test
    fun testDifferentNavBackStackEntryDoesNotSwallowQueuedFragmentNavRoute() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val queuedEntry = Mockito.mock(NavBackStackEntry::class.java)
        val otherEntry = Mockito.mock(NavBackStackEntry::class.java)
        var navAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/fragment_target",
                destinationIdentity = "entry-fragment-target",
                controllerId = 28,
                onLogged = { navAdvanced = true },
                destinationOwner = queuedEntry,
                requiresExactDestinationOwner = false,
            ),
        )

        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "OtherComposeDestination",
                owner = otherEntry,
            ),
        )
        flushFrames()

        assertTrue(navAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("OtherComposeDestination", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/fragment_target", msgs[1].optString(MessageKey.NAME))
    }

    @Test
    fun testComposableDestinationRejectsNonMatchingLifecycleOwner() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val composableEntry = Mockito.mock(NavBackStackEntry::class.java)
        val unrelatedOwner = Mockito.mock(LifecycleOwner::class.java)
        var navAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/compose_home",
                destinationIdentity = "entry-compose-home",
                controllerId = 29,
                onLogged = { navAdvanced = true },
                destinationOwner = composableEntry,
                requiresExactDestinationOwner = true,
            ),
        )

        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "UnrelatedClaim",
                owner = unrelatedOwner,
            ),
        )
        flushFrames()

        assertTrue(navAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("UnrelatedClaim", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/compose_home", msgs[1].optString(MessageKey.NAME))
    }

    @Test
    fun testNavigationScreenBridgeRequiresExactOwnerForNonFragmentDestinations() {
        assertTrue(
            NavigationScreenBridge.isFragmentDestinationClassName(
                "androidx.navigation.fragment.FragmentNavigator\$Destination",
            ),
        )
        assertTrue(
            NavigationScreenBridge.isFragmentDestinationClassName(
                "androidx.navigation.fragment.DialogFragmentNavigator\$Destination",
            ),
        )
        assertFalse(
            NavigationScreenBridge.isFragmentDestinationClassName(
                "androidx.navigation.compose.ComposeNavigator\$Destination",
            ),
        )
        assertFalse(
            NavigationScreenBridge.isFragmentDestinationClassName(
                "androidx.navigation.compose.DialogNavigator\$Destination",
            ),
        )
        assertFalse(
            NavigationScreenBridge.isFragmentDestinationClassName(
                "com.google.accompanist.navigation.material.BottomSheetNavigator\$Destination",
            ),
        )
        assertFalse(NavigationScreenBridge.isFragmentBackedDestination(NavDestination("dialog")))
        assertFalse(NavigationScreenBridge.isFragmentBackedDestination(NavDestination("bottomSheet")))
    }

    @Test
    fun testComposeDialogDestinationNotSwallowedByFragmentScaffoldTrackScreen() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val dialogEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(dialogEntry.id).thenReturn("entry-compose-dialog")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(dialogEntry.lifecycle).thenReturn(lifecycle)

        val dialogDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(dialogDest.route).thenReturn("route/compose_dialog")
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        Mockito.`when`(controller.currentDestination).thenReturn(dialogDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(dialogEntry)

        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        listenerCaptor.value.onDestinationChanged(controller, dialogDest, null)

        // Scaffold TrackScreen inside a Fragment's ComposeView uses FragmentViewLifecycleOwner
        // (neither Activity nor NavBackStackEntry). A Compose dialog destination must require an
        // exact NavBackStackEntry match so the scaffold claim cannot swallow the dialog route.
        val fragmentScaffoldOwner = Mockito.mock(LifecycleOwner::class.java)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "ScaffoldMain",
                owner = fragmentScaffoldOwner,
            ),
        )
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("ScaffoldMain", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/compose_dialog", msgs[1].optString(MessageKey.NAME))
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testActivityPauseBeforeDeferredNavLogFlushesWithBoundScreenViewIdAndAdvancesBridge() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        var navAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/checkout",
                destinationIdentity = "entry-checkout",
                controllerId = 24,
                onLogged = { navAdvanced = true },
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // Pausing the Activity before the next frame flushes the route while mainActivity is
        // still current, minting and binding a real screen_view_id and advancing the bridge.
        appStateManager.onActivityPaused(mainActivity)

        assertTrue(navAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("route/checkout", msgs[0].optString(MessageKey.NAME))
        val checkoutId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(checkoutId)
        assertTrue(checkoutId!!.isNotBlank())
        assertEquals(checkoutId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testOneFramePopBackToAlreadyLoggedDestinationRestoresBoundVisitAndScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Destination X is logged and bound.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/x", "entry-x", controllerId = 25))
        flushFrames()
        val xId = appStateManager.getBoundScreenViewIdForActivity(mainActivity)
        assertNotNull(xId)
        assertEquals(1, capturedScreenMessages().size)

        // Navigate to Y (clears X's binding and queues Y), then Y pops back to X within one frame.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/y", "entry-y", controllerId = 25))
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        autoScreenTracker.clearPendingNavigation(mainActivity, controllerId = 25)
        flushFrames()

        // X's original screen_view_id is restored without duplicating a screen view.
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(xId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        // If a placement minted a fresh pending ID during the 1-frame bounce before popBackStack,
        // cancelling Y re-logs X adopting that placement ID so the placement is correlated.
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/y2", "entry-y2", controllerId = 25))
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)
        assertNotEquals(xId, placementId)
        autoScreenTracker.clearPendingNavigation(mainActivity, controllerId = 25)
        flushFrames()

        assertEquals(2, capturedScreenMessages().size)
        assertEquals("route/x", capturedScreenMessages()[1].optString(MessageKey.NAME))
        assertEquals(placementId, capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testRapidNavDestinationsBeforeTrackScreenClaimAdoptsPendingPlacementId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val secondOwner = Any()
        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/first", "entry-1", controllerId = 26))
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/second",
                destinationIdentity = "entry-2",
                controllerId = 26,
                destinationOwner = secondOwner,
            ),
        )
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)

        // TrackScreen inside the second destination flushes "route/first" (adoptPending=false)
        // and must still adopt placementId for its own claim.
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "SecondScreen",
                owner = secondOwner,
            ),
        )
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("route/first", msgs[0].optString(MessageKey.NAME))
        assertNotEquals(placementId, msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals("SecondScreen", msgs[1].optString(MessageKey.NAME))
        assertEquals(placementId, msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testInjectedFrameSchedulerRunsTwoFrameComposeSettleAndOneFrameFragmentSettle() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/fragment",
                destinationIdentity = "entry-fragment",
                controllerId = 30,
                requiresExactDestinationOwner = false,
            ),
        )
        flushSingleFrame()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("route/fragment", capturedScreenMessages()[0].optString(MessageKey.NAME))
        assertEquals(0, pendingFrames.size)

        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/compose",
                destinationIdentity = "entry-compose",
                controllerId = 30,
                requiresExactDestinationOwner = true,
            ),
        )
        flushSingleFrame()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingFrames.size)

        flushSingleFrame()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("route/compose", capturedScreenMessages()[1].optString(MessageKey.NAME))
        assertEquals(0, pendingFrames.size)
    }

    @Test
    fun testSecondFramePopBackToComposeRouteSkipsFlushedOnLoggedAndRelogsDisplayedRoute() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/x", "entry-x", controllerId = 31))
        flushFrames()
        val xId = appStateManager.getBoundScreenViewIdForActivity(mainActivity)
        assertNotNull(xId)
        assertEquals(1, capturedScreenMessages().size)

        var yAdvanced = false
        assertFalse(
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "route/y",
                destinationIdentity = "entry-y",
                controllerId = 31,
                onLogged = { yAdvanced = true },
            ),
        )

        // Advance one frame so route/y is visible (remainingFrames < initialFrames) but not yet logged.
        flushSingleFrame()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingFrames.size)

        // Popping back to route/x during the second settle frame flushes route/y without advancing
        // the bridge to the popped entry, then re-logs route/x as the displayed visit.
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)
        autoScreenTracker.clearPendingNavigation(mainActivity, controllerId = 31)
        flushFrames()

        assertFalse(yAdvanced)
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("route/x", msgs[0].optString(MessageKey.NAME))
        assertEquals("route/y", msgs[1].optString(MessageKey.NAME))
        assertEquals("route/x", msgs[2].optString(MessageKey.NAME))
        assertNotEquals(placementId, msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(placementId, msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
    }

    @Test
    fun testPartnerExcludedActivityReturnLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val excludedActivity = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(excludedActivity.taskId).thenReturn(1)
        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER,
            AutoScreenSkipList.classifyActivitySkip(excludedActivity),
        )

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(excludedActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(excludedActivity)
        appStateManager.onActivityDestroyed(excludedActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testManifestNoTrackActivityReturnLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val manifestActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(manifestActivity.taskId).thenReturn(1)
        val comp = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(comp.className).thenReturn("com.example.app.NoTrackActivity")
        val pm = Mockito.mock(PackageManager::class.java)
        val info = ActivityInfo()
        val meta = Mockito.mock(Bundle::class.java)
        Mockito.`when`(meta.getBoolean(AutoScreenSkipList.META_DATA_NO_TRACK, false)).thenReturn(true)
        info.metaData = meta
        Mockito.`when`(manifestActivity.componentName).thenReturn(comp)
        Mockito.`when`(manifestActivity.packageManager).thenReturn(pm)
        @Suppress("DEPRECATION")
        Mockito.`when`(pm.getActivityInfo(comp, PackageManager.GET_META_DATA)).thenReturn(info)
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER,
            AutoScreenSkipList.classifyActivitySkip(manifestActivity),
        )

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(manifestActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(manifestActivity)
        appStateManager.onActivityDestroyed(manifestActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testWrapperHostActivityReturnLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val wrapperActivity = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(wrapperActivity.taskId).thenReturn(1)
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER,
            AutoScreenSkipList.classifyActivitySkip(wrapperActivity),
        )

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(wrapperActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        // Same-instance pause/resume of a wrapper host preserves a placement-minted screen_view_id.
        val wrapperPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(wrapperPlacementId)
        appStateManager.onActivityPaused(wrapperActivity)
        appStateManager.onActivityResumed(wrapperActivity)
        flushFrames()
        assertEquals(wrapperPlacementId, appStateManager.getCurrentScreenViewId())
        assertEquals(wrapperPlacementId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(wrapperActivity)
        appStateManager.onActivityDestroyed(wrapperActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testExcludedRouteReturnLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        MParticle.Navigation.excludeRoutes("internal/splash")
        appStateManager.onActivityResumed(mainActivity)

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/home", "entry-home", controllerId = 41))
        flushFrames()
        val firstHomeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(firstHomeId)
        assertEquals(1, capturedScreenMessages().size)

        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "internal/splash", "entry-splash", controllerId = 41))
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        // Same-Activity pause/resume on an excluded route preserves a placement-minted screen_view_id
        // across both Destination and Suppressed controller states without falling back to Activity logging.
        var currentControllerState: AutoScreenTracker.SingleControllerState =
            AutoScreenTracker.SingleControllerState.Destination(
                controllerId = 41,
                screenName = "internal/splash",
                destinationIdentity = "entry-splash",
                onLogged = {},
            )
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { currentControllerState },
        )
        val excludedRoutePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedRoutePlacementId)
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(excludedRoutePlacementId, appStateManager.getCurrentScreenViewId())
        assertEquals(excludedRoutePlacementId, appStateManager.getOrCreateScreenViewIdForPlacement())

        currentControllerState = AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 41)
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(excludedRoutePlacementId, appStateManager.getCurrentScreenViewId())
        assertEquals(excludedRoutePlacementId, appStateManager.getOrCreateScreenViewIdForPlacement())
        AutoScreenTracker.resetNavigationListeners()

        assertFalse(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "route/home", "entry-home", controllerId = 41))
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val secondHomeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(secondHomeId)
        assertNotEquals(firstHomeId, secondHomeId)
    }

    @Test
    fun testExcludeFromScreenTrackingSameActivityAndCrossActivityReturnLogFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val catalogToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = catalogToken,
                screenName = "Catalog",
            ),
        )
        val firstId = appStateManager.getCurrentScreenViewId()
        assertNotNull(firstId)
        assertEquals(1, capturedScreenMessages().size)

        // Same-Activity ExcludeFromScreenTracking composition clears a placement-only pending ID
        // even before an auto-logged visit owns the binding.
        val placementActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(placementActivity.taskId).thenReturn(2)
        appStateManager.onActivityResumed(placementActivity)
        val pendingPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(pendingPlacementId)
        assertEquals(pendingPlacementId, appStateManager.getBoundScreenViewIdForActivity(placementActivity))
        val placementExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(placementActivity, placementExclusion)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(placementActivity))
        autoScreenTracker.onComposeScreenExclusionReleased(placementActivity, placementExclusion)
        appStateManager.onActivityPaused(placementActivity)
        appStateManager.onActivityDestroyed(placementActivity)

        // Same-Activity ExcludeFromScreenTracking composition clears bound screen_view_id even with no pending nav logs.
        appStateManager.onActivityResumed(mainActivity)
        val sameActivityExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sameActivityExclusion)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        assertEquals(1, capturedScreenMessages().size)

        // Disposing ExcludeFromScreenTracking re-logs the active Compose screen with a fresh screen_view_id.
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sameActivityExclusion)
        flushMainThread()
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val secondId = appStateManager.getCurrentScreenViewId()
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)

        // Cross-Activity ExcludeFromScreenTracking screen never promotes lastPausedActiveVisit to interstitial return.
        val excludedComposeActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(excludedComposeActivity.taskId).thenReturn(1)
        val crossActivityExclusion = Any()
        appStateManager.onActivityPaused(mainActivity)
        autoScreenTracker.onComposeScreenExcluded(excludedComposeActivity, crossActivityExclusion)
        appStateManager.onActivityResumed(excludedComposeActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(excludedComposeActivity)
        autoScreenTracker.onComposeScreenExclusionReleased(excludedComposeActivity, crossActivityExclusion)
        appStateManager.onActivityDestroyed(excludedComposeActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
        val thirdId = appStateManager.getCurrentScreenViewId()
        assertNotNull(thirdId)
        assertNotEquals(secondId, thirdId)
    }

    @Test
    fun testSdkPrefixedActivityWithManifestNoTrackReturnLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val billingNoTrack = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingNoTrack.taskId).thenReturn(1)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        val pm = Mockito.mock(PackageManager::class.java)
        val info = ActivityInfo()
        val meta = Mockito.mock(Bundle::class.java)
        Mockito.`when`(meta.getBoolean(AutoScreenSkipList.META_DATA_NO_TRACK, false)).thenReturn(true)
        info.metaData = meta
        Mockito.`when`(billingNoTrack.componentName).thenReturn(billingComponent)
        Mockito.`when`(billingNoTrack.packageManager).thenReturn(pm)
        @Suppress("DEPRECATION")
        Mockito.`when`(pm.getActivityInfo(billingComponent, PackageManager.GET_META_DATA)).thenReturn(info)
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER,
            AutoScreenSkipList.classifyActivitySkip(billingNoTrack),
        )

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(billingNoTrack)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(billingNoTrack)
        appStateManager.onActivityDestroyed(billingNoTrack)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testExcludedOverlayActivityClearsInheritedBindingAndHostLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val overlayActivity = Mockito.mock(SampleOverlayActivity::class.java)
        Mockito.`when`(overlayActivity.taskId).thenReturn(1)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }
        MParticle.Navigation.excludeActivities(SampleOverlayActivity::class.java)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())
        assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityDestroyed(overlayActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testExclusionUpdateWhileInterstitialReturnVisitSavedInvalidatesReturn() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val overlayActivity = Mockito.mock(SampleOverlayActivity::class.java)
        Mockito.`when`(overlayActivity.taskId).thenReturn(1)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        // Excluding the overlay while it is resumed clears the inherited visit and saved return record.
        MParticle.Navigation.excludeActivities(SampleOverlayActivity::class.java)
        assertNull(appStateManager.getCurrentScreenViewId())
        assertNull(appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityDestroyed(overlayActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testPartnerExcludedNestedOverlayPreservesLiveOverlayBindingAndHostLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val overlayActivity = Mockito.mock(SampleOverlayActivity::class.java)
        Mockito.`when`(overlayActivity.taskId).thenReturn(1)
        val nestedOverlay = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(nestedOverlay.taskId).thenReturn(1)
        val nestedComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(nestedComponent.className).thenReturn("com.stripe.android.paymentsheet.PaymentSheetActivity")
        Mockito.`when`(nestedOverlay.componentName).thenReturn(nestedComponent)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }
        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityResumed(nestedOverlay)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        assertNull(appStateManager.getOverlayPartnerForAutoTracking(nestedOverlay))
        assertEquals(mainActivity, appStateManager.getOverlayPartnerForAutoTracking(overlayActivity))

        appStateManager.onActivityPaused(nestedOverlay)
        appStateManager.onActivityDestroyed(nestedOverlay)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityDestroyed(overlayActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testRuntimeExclusionOfNestedOverlayPreservesLiveOverlayBindingAndHostLogsFreshScreenViewId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val overlayActivity = Mockito.mock(SampleOverlayActivity::class.java)
        Mockito.`when`(overlayActivity.taskId).thenReturn(1)
        val nestedOverlay = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(nestedOverlay.taskId).thenReturn(1)
        val nestedComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(nestedComponent.className).thenReturn("com.stripe.android.paymentsheet.PaymentSheetActivity")
        Mockito.`when`(nestedOverlay.componentName).thenReturn(nestedComponent)
        appStateManager.overlayActivityPredicate = { it === overlayActivity }

        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityResumed(nestedOverlay)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        assertNull(appStateManager.getOverlayPartnerForAutoTracking(nestedOverlay))
        assertEquals(mainActivity, appStateManager.getOverlayPartnerForAutoTracking(overlayActivity))

        appStateManager.onActivityPaused(nestedOverlay)
        appStateManager.onActivityDestroyed(nestedOverlay)
        appStateManager.onActivityResumed(overlayActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(overlayActivity)
        appStateManager.onActivityDestroyed(overlayActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val returnedId = appStateManager.getCurrentScreenViewId()
        assertNotNull(returnedId)
        assertNotEquals(originalId, returnedId)
    }

    @Test
    fun testWrapperRouteRespectsFlagOffAndOptOutGatesAndColdStartConfigFlip() {
        val hostActivity = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        assertTrue(AutoScreenSkipList.isWrapperHostActivity(hostActivity))

        autoLogPageViewEnabled = false
        appStateManager.onActivityResumed(hostActivity)
        mp.Internal().reportWrapperRoute("/home", "/home", mapOf("tab" to "feed"), hostActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("/home"))

        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        flushMainThread()
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("/home", msgs[0].optString(MessageKey.NAME))
        val attrs = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)
        assertNotNull(attrs)
        assertEquals("true", attrs?.optString(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY))
        assertEquals("feed", attrs?.optString("tab"))
        val emittedId = attrs?.optString("screen_view_id")
        assertNotNull(emittedId)
        assertFalse(emittedId.isNullOrBlank())
        assertEquals(emittedId, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(emittedId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertEquals(emittedId, mp.Internal().resolveWrapperRouteScreenViewId("/home"))
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())

        configOptedOut = true
        autoScreenTracker.onOptOutChanged(true)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("/home"))
        mp.Internal().reportWrapperRoute("/private-opted-out", "/private-opted-out", mapOf("secret" to "no"), hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        configOptedOut = false
        autoScreenTracker.onOptOutChanged(false)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
    }

    @Test
    fun testWrapperRouteDoesNotTripManualLatchAndManualLatchLogsSingleDebugWarning() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().reportWrapperRoute("/catalog", "/catalog", mapOf("section" to "deals"), hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("/catalog", capturedScreenMessages()[0].optString(MessageKey.NAME))
        assertEquals("true", capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY))
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())

        mp.logScreen("ManualCheckout")
        assertTrue(autoScreenTracker.isManualScreenLoggingDetected())
        assertEquals(2, capturedScreenMessages().size)

        val debugLogs = ArrayList<String>()
        val previousHandler = Logger.getLogHandler()
        val previousMinLevel = Logger.getMinLogLevel()
        try {
            Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
            Logger.setLogHandler(
                object : Logger.DefaultLogHandler() {
                    override fun isADBLoggable(tag: String?, logLevel: Int): Boolean = true

                    override fun debug(error: Throwable?, message: String?) {
                        if (message != null) {
                            debugLogs.add(message)
                        }
                    }
                },
            )
            mp.Internal().reportWrapperRoute("/profile", "/profile", null, hostActivity)
            mp.Internal().reportWrapperRoute("/settings", "/settings", null, hostActivity)
            mp.Internal().reportWrapperRoute("/orders", "/orders", null, hostActivity)
            flushFrames()
        } finally {
            Logger.setLogHandler(previousHandler)
            Logger.setMinLogLevel(previousMinLevel, true)
        }

        assertEquals(2, capturedScreenMessages().size)
        val latchWarnings = debugLogs.filter { it.contains(AutoScreenTracker.WRAPPER_MANUAL_LATCH_WARNING) }
        assertEquals(1, latchWarnings.size)
    }

    @Test
    fun testWrapperRouteDeduplicatesByRouteKeyAndScreenNameAndMintsFreshIdOnNewRouteKey() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().reportWrapperRoute("/product/:id", "/product/1", mapOf("sku" to "1"), hostActivity)
        flushFrames()
        val id1 = appStateManager.getBoundScreenViewIdForActivity(hostActivity)
        assertNotNull(id1)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(id1, appStateManager.getOrCreateScreenViewIdForPlacement())

        mp.Internal().reportWrapperRoute("/product/:id", "/product/1", mapOf("sku" to "1"), hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(id1, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(id1, appStateManager.getOrCreateScreenViewIdForPlacement())

        mp.Internal().reportWrapperRoute("/product/:id", "/product/2", mapOf("sku" to "2"), hostActivity)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        val id2 = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(id2)
        assertNotEquals(id1, id2)
        assertEquals(id2, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(id2, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testWrapperRouteShortBackgroundNoOpVsRealNewSessionReLog() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().reportWrapperRoute("/cart", "/cart", mapOf("items" to "2"), hostActivity)
        flushFrames()
        val id1 = appStateManager.getBoundScreenViewIdForActivity(hostActivity)
        assertNotNull(id1)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(id1, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(id1, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(hostActivity)
        appStateManager.endSession()
        appStateManager.startSession()
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("/cart", msgs[1].optString(MessageKey.NAME))
        val id2 = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(id2)
        assertNotEquals(id1, id2)
        assertEquals(id2, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(id2, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testWrapperRouteMixedAppNativeActivityReturnReEmitsWithFreshScreenViewId() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        val nativeActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        Mockito.`when`(nativeActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(hostActivity)
        mp.Internal().reportWrapperRoute("/checkout", "/checkout/step-1", mapOf("step" to "1"), hostActivity)
        flushFrames()
        val id1 = appStateManager.getBoundScreenViewIdForActivity(hostActivity)
        assertNotNull(id1)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(nativeActivity)
        flushFrames()
        val nativeId = appStateManager.getBoundScreenViewIdForActivity(nativeActivity)
        assertNotNull(nativeId)
        assertNotEquals(id1, nativeId)
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("SampleDetailActivity", capturedScreenMessages()[1].optString(MessageKey.NAME))

        appStateManager.onActivityPaused(nativeActivity)
        appStateManager.onActivityDestroyed(nativeActivity)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("/checkout", msgs[2].optString(MessageKey.NAME))
        val attrs = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)
        assertEquals("true", attrs?.optString(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY))
        assertEquals("1", attrs?.optString("step"))
        val id2 = attrs?.optString("screen_view_id")
        assertNotNull(id2)
        assertNotEquals(id1, id2)
        assertNotEquals(nativeId, id2)
        assertEquals(id2, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
        assertEquals(id2, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testWrapperRouteRequiresMainThreadAndNonNullHostWithoutLoggingAttributeValues() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        val logMessages = ArrayList<String>()
        val previousHandler = Logger.getLogHandler()
        Logger.setLogHandler(
            object : Logger.DefaultLogHandler() {
                override fun log(priority: MParticle.LogLevel, error: Throwable?, messages: String) {
                    logMessages.add(messages)
                }
            },
        )
        val bgLooper = Mockito.mock(Looper::class.java)
        try {
            Mockito.`when`(Looper.myLooper()).thenReturn(bgLooper)
            try {
                mp.Internal().reportWrapperRoute("/bg-route", "/bg-route", mapOf("token" to "synthetic-off-main-value"), hostActivity)
            } finally {
                Mockito.`when`(Looper.myLooper()).thenReturn(mainLooper)
            }

            assertEquals(0, pendingMainThreadRunnables.size)
            flushMainThread()
            flushFrames()
            val afterBg = capturedScreenMessages()
            assertEquals(1, afterBg.size)
            assertEquals("SampleMainActivity", afterBg[0].optString(MessageKey.NAME))
            assertNull(mp.Internal().resolveWrapperRouteScreenViewId("/bg-route"))
            assertTrue(logMessages.none { it.contains("synthetic-off-main-value") })

            autoScreenTracker.onWrapperRouteReported("/null-host", "/null-host", mapOf("token" to "synthetic-null-host"), null)
            flushFrames()
            val afterNullHost = capturedScreenMessages()
            assertEquals(1, afterNullHost.size)
            assertEquals("SampleMainActivity", afterNullHost[0].optString(MessageKey.NAME))
            assertNull(mp.Internal().resolveWrapperRouteScreenViewId("/null-host"))
            assertTrue(logMessages.none { it.contains("synthetic-null-host") })
        } finally {
            Logger.setLogHandler(previousHandler)
        }
    }

    @Test
    fun testResolveWrapperRouteScreenViewIdTracksMultipleRoutesAndClearsOnSessionReset() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().reportWrapperRoute("/screen-a", "route-a", null, hostActivity)
        val idA = mp.Internal().resolveWrapperRouteScreenViewId("route-a")
        assertNotNull(idA)

        mp.Internal().reportWrapperRoute("/screen-b", "route-b", null, hostActivity)
        val idB = mp.Internal().resolveWrapperRouteScreenViewId("route-b")
        assertNotNull(idB)
        assertNotEquals(idA, idB)
        assertEquals(idA, mp.Internal().resolveWrapperRouteScreenViewId("route-a"))
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-unknown"))

        autoLogPageViewEnabled = false
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-b"))
        autoLogPageViewEnabled = true
        assertEquals(idB, mp.Internal().resolveWrapperRouteScreenViewId("route-b"))

        appStateManager.endSession()
        appStateManager.startSession()
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-a"))
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-b"))
    }

    @Test
    fun testAutoScreenEnabledListenerNotifiesOnConfigOptOutAndManualLatchChanges() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        autoLogPageViewEnabled = false
        assertFalse(mp.Internal().isAutoScreenTrackingActive())

        val events = ArrayList<Boolean>()
        val listener = MParticle.AutoScreenEnabledListener { enabled -> events.add(enabled) }
        mp.Internal().addAutoScreenEnabledListener(listener)

        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        autoScreenTracker.onConfigUpdated()
        assertTrue(mp.Internal().isAutoScreenTrackingActive())
        assertEquals(listOf(true), events)

        configOptedOut = true
        autoScreenTracker.onOptOutChanged(true)
        assertFalse(mp.Internal().isAutoScreenTrackingActive())
        configOptedOut = false
        autoScreenTracker.onOptOutChanged(false)
        assertTrue(mp.Internal().isAutoScreenTrackingActive())
        assertEquals(listOf(true, false, true), events)

        mp.Internal().removeAutoScreenEnabledListener(listener)
        autoLogPageViewEnabled = false
        autoScreenTracker.onConfigUpdated()
        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        assertEquals(listOf(true, false, true), events)

        val latchEvents = ArrayList<Boolean>()
        val latchListener = MParticle.AutoScreenEnabledListener { enabled -> latchEvents.add(enabled) }
        mp.Internal().addAutoScreenEnabledListener(latchListener)
        mp.logScreen("ManualScreen")
        assertFalse(mp.Internal().isAutoScreenTrackingActive())
        assertEquals(listOf(false), latchEvents)
    }

    @Test
    fun testWrapperRouteSuppressedByComposeExclusionOnDirectReportAndReplay() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        val directExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(hostActivity, directExclusion, null)
        mp.Internal().reportWrapperRoute("/excluded-direct", "/excluded-direct", null, hostActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(hostActivity))

        autoScreenTracker.onComposeScreenExclusionReleased(hostActivity, directExclusion)
        flushMainThread()
        mp.Internal().reportWrapperRoute("/cached-before-exclusion", "/cached-before-exclusion", null, hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("/cached-before-exclusion", capturedScreenMessages()[0].optString(MessageKey.NAME))

        val replayExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(hostActivity, replayExclusion, null)
        appStateManager.onActivityPaused(hostActivity)
        appStateManager.clearScreenViewIds()
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(hostActivity))
    }

    @Test
    fun testWrapperRouteRespectsLiveWebViewBridgeClaimOnDirectReport() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeScreen").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(hostActivity)
        assertNotNull(bridgeId)
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().reportWrapperRoute("/wrapper-over-bridge", "/wrapper-over-bridge", null, hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(hostActivity))

        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
    }

    @Test
    fun testWrapperRouteDuringNativeActivityAndPauseResumeGapUpdatesActualWrapperHost() {
        val hostActivity = Mockito.mock(crc64SampleWrapperActivity::class.java)
        val nativeActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        Mockito.`when`(nativeActivity.taskId).thenReturn(1)

        appStateManager.onActivityResumed(hostActivity)
        mp.Internal().reportWrapperRoute("/tab-a", "/tab-a", null, hostActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(hostActivity)
        appStateManager.onActivityResumed(nativeActivity)
        flushFrames()
        val nativeId = appStateManager.getBoundScreenViewIdForActivity(nativeActivity)
        assertNotNull(nativeId)
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("SampleDetailActivity", capturedScreenMessages()[1].optString(MessageKey.NAME))

        mp.Internal().reportWrapperRoute("/tab-b", "/tab-b", mapOf("from" to "native-foreground"), hostActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(nativeId, appStateManager.getBoundScreenViewIdForActivity(nativeActivity))

        appStateManager.onActivityPaused(nativeActivity)
        appStateManager.onActivityResumed(nativeActivity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(nativeId, appStateManager.getBoundScreenViewIdForActivity(nativeActivity))

        appStateManager.onActivityPaused(nativeActivity)
        appStateManager.onActivityDestroyed(nativeActivity)
        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
        assertEquals("/tab-b", capturedScreenMessages()[2].optString(MessageKey.NAME))
        assertEquals("native-foreground", capturedScreenMessages()[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("from"))

        appStateManager.onActivityPaused(hostActivity)
        mp.Internal().reportWrapperRoute("/tab-c", "/tab-c", mapOf("from" to "pause-gap"), hostActivity)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)

        appStateManager.onActivityResumed(hostActivity)
        flushFrames()
        assertEquals(4, capturedScreenMessages().size)
        assertEquals("/tab-c", capturedScreenMessages()[3].optString(MessageKey.NAME))
        assertEquals("pause-gap", capturedScreenMessages()[3].optJSONObject(MessageKey.ATTRIBUTES)?.optString("from"))
    }

    @Test
    fun testWrapperRouteCancelsPendingNavigationBetweenSettleFrames() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        autoScreenTracker.onNavigationDestinationChanged(hostActivity, "NativeNavDest", "entry-nav-1", controllerId = 15)
        mp.Internal().reportWrapperRoute("/wrapper-wins", "/wrapper-wins", null, hostActivity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("/wrapper-wins", msgs[0].optString(MessageKey.NAME))
        val wrapperId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(wrapperId)
        assertEquals(wrapperId, appStateManager.getBoundScreenViewIdForActivity(hostActivity))
    }

    @Test
    fun testWrapperRouteRotationTransfersStateAndRestoresVisitIdWithAndWithoutImmediateReport() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(1)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/checkout", "/checkout/1", mapOf("step" to "1"), oldHost)
        flushFrames()
        val originalId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val recreatedWithoutReport = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedWithoutReport.taskId).thenReturn(1)
        Mockito.`when`(recreatedWithoutReport.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityCreated(recreatedWithoutReport, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedWithoutReport)
        nowMs += 6_000L
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(recreatedWithoutReport))
        assertEquals(originalId, appStateManager.getOrCreateScreenViewIdForPlacement())

        appStateManager.onActivityPaused(recreatedWithoutReport)
        appStateManager.onActivityDestroyed(recreatedWithoutReport)

        val recreatedWithSameReport = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(recreatedWithSameReport.taskId).thenReturn(1)
        Mockito.`when`(recreatedWithSameReport.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(recreatedWithSameReport, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(recreatedWithSameReport)
        mp.Internal().reportWrapperRoute("/checkout", "/checkout/1", mapOf("step" to "1"), recreatedWithSameReport)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(recreatedWithSameReport))

        mp.Internal().reportWrapperRoute("/checkout", "/checkout/2", mapOf("step" to "2"), recreatedWithSameReport)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("/checkout", msgs[1].optString(MessageKey.NAME))
        val nextId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(nextId)
        assertNotEquals(originalId, nextId)
        assertEquals(nextId, appStateManager.getBoundScreenViewIdForActivity(recreatedWithSameReport))
    }

    @Test
    fun testWrapperRouteRespectsExplicitActivityExclusionAndRestoresBridgeVisitOnRotation() {
        val excludedActivity = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(excludedActivity.taskId).thenReturn(1)
        AutoScreenSkipList.excludeActivities(SampleExcludedActivity::class.java)
        appStateManager.onActivityResumed(excludedActivity)
        mp.Internal().reportWrapperRoute("/should-not-log", "/should-not-log", null, excludedActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(excludedActivity))

        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(2)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/initial-wrapper", "/initial-wrapper", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeTakeover").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(2)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        assertEquals(2, capturedScreenMessages().size)
        assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
    }

    @Test
    fun testWrapperRouteSkipsDirectReportAndReplayWhenManifestLookupThrows() {
        val directHost = Mockito.mock(SampleMainActivity::class.java)
        val directComp = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(directComp.className).thenReturn("com.example.app.DirectThrowingHost")
        val directPm = Mockito.mock(PackageManager::class.java)
        Mockito.`when`(directHost.taskId).thenReturn(1)
        Mockito.`when`(directHost.componentName).thenReturn(directComp)
        Mockito.`when`(directHost.packageManager).thenReturn(directPm)
        @Suppress("DEPRECATION")
        Mockito.`when`(directPm.getActivityInfo(directComp, PackageManager.GET_META_DATA))
            .thenThrow(PackageManager.NameNotFoundException("lookup failed"))

        appStateManager.onActivityResumed(directHost)
        mp.Internal().reportWrapperRoute("/direct-unverified", "/direct-unverified", mapOf("k" to "v"), directHost)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(directHost))

        val replayHost = Mockito.mock(SampleDetailActivity::class.java)
        val replayComp = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(replayComp.className).thenReturn("com.example.app.ReplayThrowingHost")
        val replayPm = Mockito.mock(PackageManager::class.java)
        Mockito.`when`(replayHost.taskId).thenReturn(2)
        Mockito.`when`(replayHost.componentName).thenReturn(replayComp)
        Mockito.`when`(replayHost.packageManager).thenReturn(replayPm)
        @Suppress("DEPRECATION")
        Mockito.`when`(replayPm.getActivityInfo(replayComp, PackageManager.GET_META_DATA))
            .thenReturn(ActivityInfo())

        appStateManager.onActivityPaused(directHost)
        appStateManager.onActivityResumed(replayHost)
        mp.Internal().reportWrapperRoute("/cached-before-pm-fail", "/cached-before-pm-fail", null, replayHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(replayHost)
        AutoScreenSkipList.reset()
        @Suppress("DEPRECATION")
        Mockito.`when`(replayPm.getActivityInfo(replayComp, PackageManager.GET_META_DATA))
            .thenThrow(RuntimeException("PackageManager died"))

        appStateManager.onActivityResumed(replayHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(replayHost))
    }

    @Test
    fun testWrapperRouteRotationRestoresNavDestinationBridgeVisitWithoutReplayingWrapperRoute() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(10)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(oldHost)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("webview_host")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-bridge-rot-1")
        val oldOwner: LifecycleOwner = oldEntry
        Mockito.`when`(oldOwner.lifecycle).thenReturn(oldLifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(oldDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(oldEntry)

        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cached-wrapper", "/cached-wrapper", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        NavigationScreenBridge.track(oldController)
        try {
            mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeNavTakeover").build())
            flushFrames()
            val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
            assertNotNull(bridgeId)
            assertEquals(2, capturedScreenMessages().size)

            appStateManager.onActivityPaused(oldHost)
            appStateManager.onActivityDestroyed(oldHost)
            NavigationScreenBridge.untrack(oldController)

            val newHost = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(newHost.taskId).thenReturn(10)
            Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)

            val newController = Mockito.mock(NavController::class.java)
            Mockito.`when`(newController.context).thenReturn(newHost)
            val newDest = Mockito.mock(NavDestination::class.java)
            Mockito.`when`(newDest.route).thenReturn("webview_host")
            val newLifecycle = Mockito.mock(Lifecycle::class.java)
            Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
            val newEntry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(newEntry.id).thenReturn("entry-bridge-rot-1")
            val newOwner: LifecycleOwner = newEntry
            Mockito.`when`(newOwner.lifecycle).thenReturn(newLifecycle)
            Mockito.`when`(newController.currentDestination).thenReturn(newDest)
            Mockito.`when`(newController.currentBackStackEntry).thenReturn(newEntry)

            NavigationScreenBridge.track(newController)
            try {
                appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
                appStateManager.onActivityResumed(newHost)
                flushFrames()

                assertEquals(2, capturedScreenMessages().size)
                assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
            } finally {
                NavigationScreenBridge.untrack(newController)
            }
        } finally {
            NavigationScreenBridge.untrack(oldController)
        }
    }

    @Test
    fun testWrapperRouteRotationDoesNotRestoreDestinationlessBridgeVisitIntoNewDestination() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(11)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cached-wrapper", "/cached-wrapper", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("DestinationlessBridge").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(11)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)

        val newController = Mockito.mock(NavController::class.java)
        Mockito.`when`(newController.context).thenReturn(newHost)
        val newDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(newDest.route).thenReturn("checkout")
        val newLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val newEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(newEntry.id).thenReturn("entry-checkout")
        val newOwner: LifecycleOwner = newEntry
        Mockito.`when`(newOwner.lifecycle).thenReturn(newLifecycle)
        Mockito.`when`(newController.currentDestination).thenReturn(newDest)
        Mockito.`when`(newController.currentBackStackEntry).thenReturn(newEntry)

        NavigationScreenBridge.track(newController)
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNotEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals("checkout", capturedScreenMessages().last().optString(MessageKey.NAME))
        } finally {
            NavigationScreenBridge.untrack(newController)
        }

        val oldHostQueued = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(oldHostQueued.taskId).thenReturn(12)
        Mockito.`when`(oldHostQueued.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(newHost)
        appStateManager.onActivityResumed(oldHostQueued)
        mp.Internal().reportWrapperRoute("/cached-wrapper-2", "/cached-wrapper-2", null, oldHostQueued)
        flushFrames()

        mp.Internal().logScreenFromBridge(MPEvent.Builder("DestinationlessBridge2").build())
        flushFrames()
        val bridgeId2 = appStateManager.getBoundScreenViewIdForActivity(oldHostQueued)
        assertNotNull(bridgeId2)

        appStateManager.onActivityPaused(oldHostQueued)
        appStateManager.onActivityDestroyed(oldHostQueued)

        val newHostQueued = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(newHostQueued.taskId).thenReturn(12)
        Mockito.`when`(newHostQueued.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHostQueued, Mockito.mock(Bundle::class.java))
        autoScreenTracker.onNavigationDestinationChanged(newHostQueued, "checkout", "entry-queued-1")
        appStateManager.onActivityResumed(newHostQueued)
        flushFrames()

        assertNotEquals(bridgeId2, appStateManager.getBoundScreenViewIdForActivity(newHostQueued))
        assertEquals("checkout", capturedScreenMessages().last().optString(MessageKey.NAME))
    }

    @Test
    fun testWrapperRouteTwoPlainHostsInSameTaskKeepIndependentRoutesAndAttributes() {
        val firstPlainHost = Mockito.mock(SampleMainActivity::class.java)
        val secondPlainHost = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(firstPlainHost.taskId).thenReturn(1)
        Mockito.`when`(secondPlainHost.taskId).thenReturn(1)

        appStateManager.onActivityResumed(firstPlainHost)
        mp.Internal().reportWrapperRoute("/first-screen", "/first-screen", mapOf("surface" to "first"), firstPlainHost)
        flushFrames()
        val firstId = appStateManager.getBoundScreenViewIdForActivity(firstPlainHost)
        assertNotNull(firstId)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("/first-screen", capturedScreenMessages()[0].optString(MessageKey.NAME))

        appStateManager.onActivityPaused(firstPlainHost)
        appStateManager.onActivityResumed(secondPlainHost)
        mp.Internal().reportWrapperRoute("/second-screen", "/second-screen", mapOf("surface" to "second"), secondPlainHost)
        flushFrames()
        val secondId = appStateManager.getBoundScreenViewIdForActivity(secondPlainHost)
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("/second-screen", capturedScreenMessages()[1].optString(MessageKey.NAME))
        assertEquals("second", capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("surface"))

        appStateManager.onActivityPaused(secondPlainHost)
        appStateManager.onActivityDestroyed(secondPlainHost)
        appStateManager.onActivityResumed(firstPlainHost)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("/first-screen", msgs[2].optString(MessageKey.NAME))
        assertEquals("first", msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("surface"))
    }

    @Test
    fun testWrapperRouteRotationMergesChangedRouteReportedBeforeReplacementResume() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(31)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-rotate", "/before-rotate", mapOf("step" to "1"), oldHost)
        flushFrames()
        val oldId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(oldId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(31)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/after-rotate", "/after-rotate", mapOf("step" to "2"), newHost)
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("/after-rotate", msgs[1].optString(MessageKey.NAME))
        assertEquals("2", msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("step"))
        val newId = appStateManager.getBoundScreenViewIdForActivity(newHost)
        assertNotNull(newId)
        assertNotEquals(oldId, newId)
    }

    @Test
    fun testWrapperRouteRotationLateNavControllerAttachmentPreservesBridgeVisit() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(32)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(oldHost)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("cart")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-late-cart-1")
        val oldOwner: LifecycleOwner = oldEntry
        Mockito.`when`(oldOwner.lifecycle).thenReturn(oldLifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(oldDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(oldEntry)

        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cached-wrapper", "/cached-wrapper", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        NavigationScreenBridge.track(oldController)
        try {
            mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeCartLate").build())
            flushFrames()
            val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
            assertNotNull(bridgeId)
            assertEquals(2, capturedScreenMessages().size)

            appStateManager.onActivityPaused(oldHost)
            appStateManager.onActivityDestroyed(oldHost)
            NavigationScreenBridge.untrack(oldController)

            val newHost = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(newHost.taskId).thenReturn(32)
            Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            assertEquals(2, capturedScreenMessages().size)

            val newController = Mockito.mock(NavController::class.java)
            Mockito.`when`(newController.context).thenReturn(newHost)
            val newDest = Mockito.mock(NavDestination::class.java)
            Mockito.`when`(newDest.route).thenReturn("cart")
            val newLifecycle = Mockito.mock(Lifecycle::class.java)
            Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
            val newEntry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(newEntry.id).thenReturn("entry-late-cart-1")
            val newOwner: LifecycleOwner = newEntry
            Mockito.`when`(newOwner.lifecycle).thenReturn(newLifecycle)
            Mockito.`when`(newController.currentDestination).thenReturn(newDest)
            Mockito.`when`(newController.currentBackStackEntry).thenReturn(newEntry)

            NavigationScreenBridge.track(newController)
            try {
                flushFrames()
                assertEquals(2, capturedScreenMessages().size)
                assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
            } finally {
                NavigationScreenBridge.untrack(newController)
            }
        } finally {
            NavigationScreenBridge.untrack(oldController)
        }
    }

    @Test
    fun testWrapperRouteUnrelatedExclusionPreservesRecognizedHostVisitAndPreventsDuplicateOnResume() {
        val wrapperHost = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(wrapperHost.taskId).thenReturn(1)

        appStateManager.onActivityResumed(wrapperHost)
        mp.Internal().reportWrapperRoute("/home", "/home", mapOf("tab" to "feed"), wrapperHost)
        flushFrames()
        val visitId = appStateManager.getBoundScreenViewIdForActivity(wrapperHost)
        assertNotNull(visitId)
        assertEquals(1, capturedScreenMessages().size)

        AutoScreenSkipList.excludeRoutes("/unrelated-route")
        assertEquals(visitId, appStateManager.getBoundScreenViewIdForActivity(wrapperHost))

        appStateManager.onActivityPaused(wrapperHost)
        appStateManager.onActivityResumed(wrapperHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(visitId, appStateManager.getBoundScreenViewIdForActivity(wrapperHost))
    }
}

@Suppress("ClassName", "ktlint:standard:class-naming")
internal open class crc64SampleWrapperActivity : Activity()
