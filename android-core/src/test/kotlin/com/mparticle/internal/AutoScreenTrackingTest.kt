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

    private fun flushFrames() {
        val snapshot = ArrayList(pendingFrames)
        pendingFrames.clear()
        for (runnable in snapshot) {
            runnable.run()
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
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "detail", "entry-2")
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-3")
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
        val immediate = autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-1") {
            deferredAdvanced = true
        }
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
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)

        // Rotation restoring same back-stack entry carries over screen_view_id and advances onLogged.
        appStateManager.onActivityDestroyed(oldActivity)
        val sameDestActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(sameDestActivity.taskId).thenReturn(1)
        Mockito.`when`(sameDestActivity.isChangingConfigurations).thenReturn(true)
        var sameDestAdvanced = false
        autoScreenTracker.onNavigationDestinationChanged(sameDestActivity, "home", "entry-1") {
            sameDestAdvanced = true
        }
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
        autoScreenTracker.onNavigationDestinationChanged(diffDestActivity, "checkout", "entry-2") {
            diffDestAdvanced = true
        }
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

        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-1", controllerId = 7))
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
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(oldActivity, "home", "entry-1", controllerId = 10))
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
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(recreatedDiff, "checkout", "entry-2", controllerId = 12))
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
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(recreatedExpired, "checkout", "entry-2", controllerId = 13))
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
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(oldActivity, "home", "entry-1", controllerId = 10))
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
        assertEquals(5001L, fallbackCall.second)
        nowMs += 5001L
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
        // Even if the interstitial requests placements while open, returning to the host restores originalId.
        appStateManager.getOrCreateScreenViewIdForPlacement()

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
        assertTrue(autoScreenTracker.onNavigationDestinationChanged(mainActivity, "home", "entry-home-1", controllerId = 11))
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

        assertTrue(autoScreenTracker.onNavigationDestinationChanged(composeHost, "home", "entry-1", controllerId = 10))
        Mockito.verify(composeDecor).removeCallbacks(composeDecorRunnables[0])
        Mockito.verify(mockHandler).removeCallbacks(delayedCalls[0].first)
        composeDecorRunnables[0].run()
        assertEquals(1, delayedCalls.size)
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
        assertEquals(2, delayedCalls.size)
        assertEquals(500L, delayedCalls[1].second)

        plainDecorRunnables[0].run()
        assertEquals(3, delayedCalls.size)
        assertEquals(16L, delayedCalls[2].second)
        delayedCalls[2].first.run()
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
}
