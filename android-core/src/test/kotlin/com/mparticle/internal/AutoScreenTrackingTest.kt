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
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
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
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.MockedStatic
import org.mockito.Mockito
import java.io.File
import java.lang.ref.WeakReference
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
    private val pendingDelayedRunnables: MutableList<Pair<Runnable, Long>> = ArrayList()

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
        pendingDelayedRunnables.clear()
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
        autoScreenTracker.delayedMainThreadPoster = { runnable, delayMs -> pendingDelayedRunnables.add(runnable to delayMs) }
        autoScreenTracker.delayedMainThreadCanceller = { runnable -> pendingDelayedRunnables.removeAll { it.first === runnable } }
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
    fun testConfigManagerClearsAutoLogPageViewAndNotifiesOnMalformedFlagsOrLaterJsonException() {
        val realConfig = ConfigManager(context)
        val trackerMock = Mockito.mock(AutoScreenTracker::class.java)
        var lockHeldDuringNotify: Boolean? = null
        Mockito.doAnswer {
            lockHeldDuringNotify = Thread.holdsLock(realConfig)
            null
        }.`when`(trackerMock).onConfigUpdated()
        setMParticleField("mAutoScreenTracker", trackerMock)

        val payloads =
            listOf(
                """{"flags":"not-an-object"}""",
                """{"flags":[]}""",
                """{"flags":123}""",
                """{"flags":true}""",
                """{"flags":null}""",
                """{"flags":{"AutoLogPageView":"false","AudienceAPI":"not-a-boolean"}}""",
                """{"flags":{"AudienceAPI":"not-a-boolean"}}""",
                """{"oo":"not-a-boolean"}""",
                """{"flags":{"AutoLogPageView":"false"},"oo":"not-a-boolean"}""",
            )

        for (payload in payloads) {
            realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
            assertTrue(realConfig.isAutoLogPageViewEnabled)
            Mockito.clearInvocations(trackerMock)
            lockHeldDuringNotify = null

            try {
                realConfig.updateConfig(JSONObject(payload))
                fail("Expected JSONException for updateConfig payload: $payload")
            } catch (_: JSONException) {
            }
            assertFalse("Expected AutoLogPageView cleared for updateConfig payload: $payload", realConfig.isAutoLogPageViewEnabled)
            Mockito.verify(trackerMock).onConfigUpdated()
            assertEquals(false, lockHeldDuringNotify)

            realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
            assertTrue(realConfig.isAutoLogPageViewEnabled)
            Mockito.clearInvocations(trackerMock)
            lockHeldDuringNotify = null

            try {
                realConfig.reloadCoreConfig(JSONObject(payload))
                fail("Expected JSONException for reloadCoreConfig payload: $payload")
            } catch (_: JSONException) {
            }
            assertFalse("Expected AutoLogPageView cleared for reloadCoreConfig payload: $payload", realConfig.isAutoLogPageViewEnabled)
            Mockito.verify(trackerMock).onConfigUpdated()
            assertEquals(false, lockHeldDuringNotify)
        }
    }

    @Test
    fun testConfigManagerDoesNotEnableAutoLogPageViewOnLaterJsonException() {
        val realConfig = ConfigManager(context)
        val trackerMock = Mockito.mock(AutoScreenTracker::class.java)
        setMParticleField("mAutoScreenTracker", trackerMock)
        assertFalse(realConfig.isAutoLogPageViewEnabled)

        val payload = """{"flags":{"AutoLogPageView":"True"},"oo":"not-a-boolean"}"""
        try {
            realConfig.updateConfig(JSONObject(payload))
            fail("Expected JSONException for updateConfig payload: $payload")
        } catch (_: JSONException) {
        }
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock, Mockito.never()).onConfigUpdated()

        try {
            realConfig.reloadCoreConfig(JSONObject(payload))
            fail("Expected JSONException for reloadCoreConfig payload: $payload")
        } catch (_: JSONException) {
        }
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock, Mockito.never()).onConfigUpdated()
    }

    @Test
    fun testConfigManagerClearsAutoLogPageViewOnNonArrayEmbeddedKitsAndPreservesPrimaryFailure() {
        val realConfig = ConfigManager(context)
        val trackerMock = Mockito.mock(AutoScreenTracker::class.java)
        var lockHeldDuringNotify: Boolean? = null
        Mockito.doAnswer {
            lockHeldDuringNotify = Thread.holdsLock(realConfig)
            null
        }.`when`(trackerMock).onConfigUpdated()
        setMParticleField("mAutoScreenTracker", trackerMock)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)
        Mockito.clearInvocations(trackerMock)
        lockHeldDuringNotify = null

        val badEmbeddedKitsPayload = """{"flags":{"AutoLogPageView":"false"},"${ConfigManager.KEY_EMBEDDED_KITS}":"not-an-array"}"""
        try {
            realConfig.updateConfig(JSONObject(badEmbeddedKitsPayload))
            fail("Expected ClassCastException for non-array embedded kits")
        } catch (_: ClassCastException) {
        }
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
        assertEquals(false, lockHeldDuringNotify)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)
        Mockito.clearInvocations(trackerMock)
        Mockito.doThrow(IllegalStateException("tracker notify failed")).`when`(trackerMock).onConfigUpdated()
        try {
            realConfig.updateConfig(JSONObject("""{"flags":"not-an-object"}"""))
            fail("Expected JSONException to be preserved when tracker notification throws")
        } catch (_: JSONException) {
        }
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
    }

    @Test
    fun testConfigManagerNotifiesTrackerOnValidEnableAndDisableTransitionsOnly() {
        val realConfig = ConfigManager(context)
        val trackerMock = Mockito.mock(AutoScreenTracker::class.java)
        var lockHeldDuringNotify: Boolean? = null
        Mockito.doAnswer {
            lockHeldDuringNotify = Thread.holdsLock(realConfig)
            null
        }.`when`(trackerMock).onConfigUpdated()
        setMParticleField("mAutoScreenTracker", trackerMock)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
        assertEquals(false, lockHeldDuringNotify)

        Mockito.clearInvocations(trackerMock)
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        assertTrue(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock, Mockito.never()).onConfigUpdated()

        Mockito.clearInvocations(trackerMock)
        lockHeldDuringNotify = null
        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"false"}}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
        assertEquals(false, lockHeldDuringNotify)

        realConfig.updateConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        Mockito.clearInvocations(trackerMock)
        lockHeldDuringNotify = null
        realConfig.updateConfig(JSONObject("""{}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
        assertEquals(false, lockHeldDuringNotify)

        realConfig.reloadCoreConfig(JSONObject("""{"flags":{"AutoLogPageView":"True"}}"""))
        Mockito.clearInvocations(trackerMock)
        lockHeldDuringNotify = null
        realConfig.reloadCoreConfig(JSONObject("""{}"""))
        assertFalse(realConfig.isAutoLogPageViewEnabled)
        Mockito.verify(trackerMock).onConfigUpdated()
        assertEquals(false, lockHeldDuringNotify)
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
    fun testLateManualLogScreenMintsNewVisitIdAndLatchesUntilVersionChange() {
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
        assertNotNull(manualId)
        assertTrue(manualId!!.isNotEmpty())
        assertNotEquals(autoId, manualId)
        assertEquals(manualId, appStateManager.getCurrentScreenViewId())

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
    fun testSkipListSkipsReactNativeInAppBrowserPackageOnly() {
        val inAppBrowserActivity = Mockito.mock(SampleDetailActivity::class.java)
        val inAppBrowserComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(inAppBrowserComponent.className).thenReturn("com.proyecto26.inappbrowser.SampleBrowserActivity")
        Mockito.`when`(inAppBrowserActivity.componentName).thenReturn(inAppBrowserComponent)
        assertTrue(AutoScreenSkipList.isSkippedByClassName("com.proyecto26.inappbrowser.SampleBrowserActivity"))
        assertTrue(AutoScreenSkipList.shouldSkipActivity(inAppBrowserActivity))
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL,
            AutoScreenSkipList.classifyActivitySkip(inAppBrowserActivity),
        )

        val siblingActivity = Mockito.mock(SampleDetailActivity::class.java)
        val siblingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(siblingComponent.className).thenReturn("com.proyecto26.inappbrowserextra.SampleActivity")
        Mockito.`when`(siblingActivity.componentName).thenReturn(siblingComponent)
        assertFalse(AutoScreenSkipList.isSkippedByClassName("com.proyecto26.inappbrowserextra.SampleActivity"))
        assertFalse(AutoScreenSkipList.shouldSkipActivity(siblingActivity))
        assertEquals(
            AutoScreenSkipList.ActivitySkipReason.NONE,
            AutoScreenSkipList.classifyActivitySkip(siblingActivity),
        )
    }

    @Test
    fun testConsumerProguardKeepsAllWrapperExactClasses() {
        val skipListFile = resolveAndroidCoreFile("src/main/kotlin/com/mparticle/internal/AutoScreenSkipList.kt")
        val skipListWithoutComments = skipListFile
            .readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .lineSequence()
            .joinToString("\n") { it.substringBefore("//") }
        val wrapperSetRegex = Regex("""val\s+wrapperExactClasses\b[^=]*=\s*setOf\(([^)]*)\)""")
        val wrapperSetMatch = wrapperSetRegex.find(skipListWithoutComments)
        assertNotNull("Could not find wrapperExactClasses set in ${skipListFile.path}", wrapperSetMatch)
        val wrapperClasses = Regex("\"([^\"]+)\"").findAll(wrapperSetMatch!!.groupValues[1]).map { it.groupValues[1] }.toSet()
        assertTrue("Expected wrapperExactClasses to be non-empty", wrapperClasses.isNotEmpty())
        assertTrue("Expected wrapperExactClasses to include ReactActivity", "com.facebook.react.ReactActivity" in wrapperClasses)

        val proguardFile = resolveAndroidCoreFile("consumer-proguard.pro")
        val activeRules = proguardFile
            .readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val keptClassRegex = Regex("""^-keepnames\s+class\s+([^\s{]+)\s*$""")
        val keptClassNames = activeRules
            .mapNotNull { line -> keptClassRegex.matchEntire(line)?.groupValues?.get(1) }
            .toSet()
        val missing = wrapperClasses.filterNot { it in keptClassNames }.sorted()
        assertEquals("Missing -keepnames rules in ${proguardFile.path} for AutoScreenSkipList.wrapperExactClasses", emptyList<String>(), missing)

        val expectedMauiRules = listOf(
            "-keepnames class microsoft.maui.** extends android.app.Activity",
            "-keepnames class crc64*.** extends android.app.Activity",
            "-keepnames class md5*.** extends android.app.Activity",
            "-keepnames class **.crc64* extends android.app.Activity",
            "-keepnames class **.md5* extends android.app.Activity",
        )
        val missingMauiRules = expectedMauiRules.filterNot { it in activeRules }
        assertEquals("Missing MAUI -keepnames rules in ${proguardFile.path}", emptyList<String>(), missingMauiRules)
    }

    private fun resolveAndroidCoreFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.isFile) {
            return direct
        }
        val fromRoot = File("android-core", relativePath)
        check(fromRoot.isFile) { "Missing $relativePath (checked ${direct.absolutePath} and ${fromRoot.absolutePath})" }
        return fromRoot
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

        // Manual logScreen for the same screen name after an automatic Navigation view mints a new
        // visit ID and stops further Navigation auto-logging.
        autoScreenTracker.onNavigationDestinationChanged(mainActivity, "cart", "entry-5")
        flushFrames()
        val cartId = appStateManager.getCurrentScreenViewId()
        assertNotNull(cartId)
        mp.logScreen("cart")
        val afterManual = capturedScreenMessages()
        val manualCartId = afterManual.last().optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(manualCartId)
        assertTrue(manualCartId!!.isNotEmpty())
        assertNotEquals(cartId, manualCartId)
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
    fun testUnicodeWhitespaceCallerScreenViewIdMintsFreshVisitId() {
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
        assertNotNull(manualId)
        assertNotEquals("\u2003", manualId)
        assertNotEquals(autoId, manualId)
        assertEquals(manualId, appStateManager.getCurrentScreenViewId())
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
    fun testNavigationTrackFragmentBackNavigationEarlyOfferWhileEntryCreatedReturnsFreshIdAndAdopts() {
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

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            val homeDest = mockDestination("home")
            val (homeEntry, homeRegistry) = mockLifecycleEntry("entry-home-back-1", Lifecycle.State.RESUMED)
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)
            flushFrames()
            val homeInitialId = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertNotNull(homeInitialId)

            val detailDest = mockDestination("detail")
            val (detailEntry, _) = mockLifecycleEntry("entry-detail-back-1", Lifecycle.State.RESUMED)
            homeRegistry.currentState = Lifecycle.State.CREATED
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            captor.value.onDestinationChanged(controller, detailDest, null)
            flushFrames()
            val detailId = capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertNotNull(detailId)
            assertNotEquals(homeInitialId, detailId)

            // Pop back to Home: NavController dispatches Home while its entry is still CREATED (view recreating).
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)

            // Early offer requested in Home.onViewCreated while entry is CREATED.
            val createdOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(createdOfferId)
            assertNotEquals("Expected CREATED returning destination offer not to carry Detail's ID", detailId, createdOfferId)

            // Second early offer requested once entry reaches STARTED before ON_RESUME replay fires.
            homeRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            val startedOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertEquals(createdOfferId, startedOfferId)

            homeRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("home", msgs[2].optString(MessageKey.NAME))
            val returnedHomeId = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertEquals(createdOfferId, returnedHomeId)
            assertEquals(returnedHomeId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testNavigationTrackFragmentBackNavigationEarlyOfferBeforeCallbackWhileEntryCreatedReturnsFreshIdAndAdopts() {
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

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            val homeDest = mockDestination("home")
            val (homeEntry, homeRegistry) = mockLifecycleEntry("entry-home-pre-cb", Lifecycle.State.RESUMED)
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)
            flushFrames()

            val detailDest = mockDestination("detail")
            val (detailEntry, _) = mockLifecycleEntry("entry-detail-pre-cb", Lifecycle.State.RESUMED)
            homeRegistry.currentState = Lifecycle.State.CREATED
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            captor.value.onDestinationChanged(controller, detailDest, null)
            flushFrames()
            val detailId = capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertNotNull(detailId)

            // Current entry has switched back to Home (CREATED) before OnDestinationChangedListener fires.
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)

            val preCallbackOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(preCallbackOfferId)
            assertNotEquals("Expected pre-callback CREATED returning destination offer not to carry Detail's ID", detailId, preCallbackOfferId)

            captor.value.onDestinationChanged(controller, homeDest, null)
            homeRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            homeRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("home", msgs[2].optString(MessageKey.NAME))
            val returnedHomeId = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertEquals(preCallbackOfferId, returnedHomeId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testNavigationTrackCancelledBackNavigationDropsReservationAndKeepsDetailBound() {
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

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            val homeDest = mockDestination("home")
            val (homeEntry, homeRegistry) = mockLifecycleEntry("entry-home-cancel", Lifecycle.State.RESUMED)
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)
            flushFrames()

            val detailDest = mockDestination("detail")
            val (detailEntry, _) = mockLifecycleEntry("entry-detail-cancel", Lifecycle.State.RESUMED)
            homeRegistry.currentState = Lifecycle.State.CREATED
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            captor.value.onDestinationChanged(controller, detailDest, null)
            flushFrames()
            val detailId = capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertNotNull(detailId)

            // Returning Home starts at CREATED and reserves a separate ID without replacing Detail's bound ID.
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)
            val tentativeHomeId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(tentativeHomeId)
            assertNotEquals(detailId, tentativeHomeId)
            assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))

            // Back navigation cancelled: Detail stays current and resumes ownership cleanly.
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            assertEquals(detailId, appStateManager.getOrCreateScreenViewIdForPlacement())
            assertNull(appStateManager.peekPendingScreenViewIdForActivity(mainActivity))
            assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
            assertEquals(2, capturedScreenMessages().size)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testNavigationTrackStoppedSingleControllerCreatedEntryWithoutTransitionIsIgnoredForPlacement() {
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

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            val homeDest = mockDestination("home")
            val (homeEntry, homeRegistry) = mockLifecycleEntry("entry-home-stopped", Lifecycle.State.RESUMED)
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)
            flushFrames()

            // Simulate the NavHostFragment being stopped/detached under a plain Fragment with no Nav transition in flight.
            homeRegistry.currentState = Lifecycle.State.CREATED
            assertTrue(NavigationScreenBridge.queryPlacementControllerState(mainActivity) is AutoScreenTracker.SingleControllerState.None)
            assertEquals(0, autoScreenTracker.resolvePlacementReservationOwner(mainActivity).controllerId)

            // Navigate to detail, defer a pop to home (CREATED), then revert to detail stopped at CREATED:
            // the stale deferred observer belongs to homeEntry, not detailEntry.
            val detailDest = mockDestination("detail")
            val (detailEntry, detailRegistry) = mockLifecycleEntry("entry-detail-stopped", Lifecycle.State.RESUMED)
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            captor.value.onDestinationChanged(controller, detailDest, null)
            flushFrames()

            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            captor.value.onDestinationChanged(controller, homeDest, null)

            detailRegistry.currentState = Lifecycle.State.CREATED
            Mockito.`when`(controller.currentDestination).thenReturn(detailDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(detailEntry)
            assertTrue(NavigationScreenBridge.queryPlacementControllerState(mainActivity) is AutoScreenTracker.SingleControllerState.None)
            assertEquals(0, autoScreenTracker.resolvePlacementReservationOwner(mainActivity).controllerId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testDeferredCreatedAndStartedAdoptsPlacementIdReservedBetweenStartAndResume() {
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

        val lateController = Mockito.mock(NavController::class.java)
        Mockito.`when`(lateController.context).thenReturn(mainActivity)
        val lateCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(lateController)
        try {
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

            val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementId)
            val owner = appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)
            assertNotNull(owner)
            assertEquals(System.identityHashCode(lateController), owner?.controllerId)
            assertEquals("entry-late-1", owner?.destinationIdentity)
            assertFalse(owner?.fromExcludedRoute ?: true)

            lateRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertEquals(placementId, appStateManager.peekPendingScreenViewIdForActivity(mainActivity))
            flushFrames()

            val afterLateResume = capturedScreenMessages()
            assertEquals(1, afterLateResume.size)
            assertEquals("late_start", afterLateResume[0].optString(MessageKey.NAME))
            assertEquals(placementId, afterLateResume[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
            assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        } finally {
            NavigationScreenBridge.untrack(lateController)
        }
    }

    @Test
    fun testDeferredReplayClearsPlacementReservationFromDifferentController() {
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

        val controllerA = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)
        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        try {
            val destA = mockDestination("route_a")
            val (entryA, registryA) = mockLifecycleEntry("entry-a-1", Lifecycle.State.CREATED)
            Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
            Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
            registryA.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val placementIdA = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementIdA)
            assertEquals(
                System.identityHashCode(controllerA),
                appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)?.controllerId,
            )

            assertFalse(
                autoScreenTracker.onNavigationDestinationChanged(
                    activity = mainActivity,
                    screenName = "route_b",
                    destinationIdentity = "entry-b-1",
                    controllerId = System.identityHashCode(controllerB),
                    isDeferredReplay = true,
                ),
            )
            assertNull(appStateManager.peekPendingScreenViewIdForActivity(mainActivity))
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("route_b", msgs[0].optString(MessageKey.NAME))
            val routeBId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertFalse(routeBId.isNullOrBlank())
            assertNotEquals(placementIdA, routeBId)
        } finally {
            NavigationScreenBridge.untrack(controllerB)
            NavigationScreenBridge.untrack(controllerA)
        }
    }

    @Test
    fun testDeferredReplayClearsPlacementReservationFromExcludedRoute() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        MParticle.Navigation.excludeRoutes("internal/excluded")
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val excludedDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("internal/excluded")
        }
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-excluded-1")
        val registry = LifecycleRegistry.createUnsafe(entry)
        registry.currentState = Lifecycle.State.STARTED
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(registry)
        Mockito.`when`(controller.currentDestination).thenReturn(excludedDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        NavigationScreenBridge.track(controller)
        try {
            val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(excludedPlacementId)
            val reservationOwner = appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)
            assertTrue(reservationOwner?.fromExcludedRoute == true)

            assertFalse(
                autoScreenTracker.onNavigationDestinationChanged(
                    activity = mainActivity,
                    screenName = "home",
                    destinationIdentity = "entry-home-1",
                    controllerId = System.identityHashCode(controller),
                    isDeferredReplay = true,
                ),
            )
            assertNull(appStateManager.peekPendingScreenViewIdForActivity(mainActivity))
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("home", msgs[0].optString(MessageKey.NAME))
            val homeId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertFalse(homeId.isNullOrBlank())
            assertNotEquals(excludedPlacementId, homeId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testEvaluatePendingActivityAdoptsExactControllerReservation() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val dest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("late_start")
        }
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-eval-1")
        val registry = LifecycleRegistry.createUnsafe(entry)
        registry.currentState = Lifecycle.State.CREATED
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(registry)
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            // Drive AndroidX's initial callback while CREATED so deferral leaves evaluatePendingActivity armed.
            captor.value.onDestinationChanged(controller, dest, null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementId)
            val reservationOwner = appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)
            assertEquals(System.identityHashCode(controller), reservationOwner?.controllerId)
            assertEquals("entry-eval-1", reservationOwner?.destinationIdentity)

            flushFrames()
            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("late_start", msgs[0].optString(MessageKey.NAME))
            assertEquals(placementId, msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
            assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testEvaluatePendingActivityRejectsUnownedPreGraphReservation() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val preGraphPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(preGraphPlacementId)
        assertEquals(0, appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)?.controllerId)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val dest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-eval-2")
        val registry = LifecycleRegistry.createUnsafe(entry)
        registry.currentState = Lifecycle.State.CREATED
        val owner: LifecycleOwner = entry
        Mockito.`when`(owner.lifecycle).thenReturn(registry)
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            captor.value.onDestinationChanged(controller, dest, null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

            flushFrames()
            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("home", msgs[0].optString(MessageKey.NAME))
            val homeId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertFalse(homeId.isNullOrBlank())
            assertNotEquals(preGraphPlacementId, homeId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testEvaluatePendingActivityRejectsReservationFromDifferentController() {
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

        val controllerA = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        val destA = mockDestination("tab_a")
        val (entryA, registryA) = mockLifecycleEntry("entry-eval-a", Lifecycle.State.CREATED)
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)

        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)
        val destB = mockDestination("tab_b")
        val (entryB, _) = mockLifecycleEntry("entry-eval-b", Lifecycle.State.RESUMED)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        val captorA = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controllerA)
        try {
            Mockito.verify(controllerA).addOnDestinationChangedListener(
                captureArg(captorA, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            captorA.value.onDestinationChanged(controllerA, destA, null)
            registryA.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val tabAPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(tabAPlacementId)
            val ownerA = appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)
            assertEquals(System.identityHashCode(controllerA), ownerA?.controllerId)
            assertEquals("entry-eval-a", ownerA?.destinationIdentity)

            // Intentionally omit controllerB's listener replay so evaluatePendingActivity runs directly
            // and exercises its exact-controller guard against controllerA's pending reservation.
            NavigationScreenBridge.track(controllerB)
            try {
                flushFrames()
                val msgs = capturedScreenMessages()
                assertEquals(1, msgs.size)
                assertEquals("tab_b", msgs[0].optString(MessageKey.NAME))
                val tabBId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
                assertFalse(tabBId.isNullOrBlank())
                assertNotEquals(tabAPlacementId, tabBId)
            } finally {
                NavigationScreenBridge.untrack(controllerB)
            }
        } finally {
            NavigationScreenBridge.untrack(controllerA)
        }
    }

    @Test
    fun testDeferredReplayClearsPlacementReservationFromDifferentEntryOnSameController() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("route_a")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-same-ctrl-a")
        val registryA = LifecycleRegistry.createUnsafe(entryA)
        registryA.currentState = Lifecycle.State.CREATED
        val ownerA: LifecycleOwner = entryA
        Mockito.`when`(ownerA.lifecycle).thenReturn(registryA)
        Mockito.`when`(controller.currentDestination).thenReturn(destA)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryA)

        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            captor.value.onDestinationChanged(controller, destA, null)
            registryA.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val placementIdA = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementIdA)
            val reservationOwner = appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)
            assertEquals(System.identityHashCode(controller), reservationOwner?.controllerId)
            assertEquals("entry-same-ctrl-a", reservationOwner?.destinationIdentity)

            assertFalse(
                autoScreenTracker.onNavigationDestinationChanged(
                    activity = mainActivity,
                    screenName = "route_b",
                    destinationIdentity = "entry-same-ctrl-b",
                    controllerId = System.identityHashCode(controller),
                    isDeferredReplay = true,
                ),
            )
            assertNull(appStateManager.peekPendingScreenViewIdForActivity(mainActivity))
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("route_b", msgs[0].optString(MessageKey.NAME))
            val routeBId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertFalse(routeBId.isNullOrBlank())
            assertNotEquals(placementIdA, routeBId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testEvaluatePendingActivityRejectsPlacementReservationFromDifferentEntryOnSameController() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("route_a")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-eval-same-ctrl-a")
        val registryA = LifecycleRegistry.createUnsafe(entryA)
        registryA.currentState = Lifecycle.State.CREATED
        val ownerA: LifecycleOwner = entryA
        Mockito.`when`(ownerA.lifecycle).thenReturn(registryA)
        Mockito.`when`(controller.currentDestination).thenReturn(destA)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryA)

        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            captor.value.onDestinationChanged(controller, destA, null)
            registryA.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val placementIdA = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementIdA)

            val destB = Mockito.mock(NavDestination::class.java).also {
                Mockito.`when`(it.route).thenReturn("route_b")
            }
            val entryB = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(entryB.id).thenReturn("entry-eval-same-ctrl-b")
            val registryB = LifecycleRegistry.createUnsafe(entryB)
            registryB.currentState = Lifecycle.State.STARTED
            val ownerB: LifecycleOwner = entryB
            Mockito.`when`(ownerB.lifecycle).thenReturn(registryB)
            Mockito.`when`(controller.currentDestination).thenReturn(destB)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryB)

            flushFrames()
            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.size)
            assertEquals("route_b", msgs[0].optString(MessageKey.NAME))
            val routeBId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
            assertFalse(routeBId.isNullOrBlank())
            assertNotEquals(placementIdA, routeBId)
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testPlacementReservationNotReusedAcrossEntriesOnSameController() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("route_a")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-reuse-a")
        val registryA = LifecycleRegistry.createUnsafe(entryA)
        registryA.currentState = Lifecycle.State.CREATED
        val ownerA: LifecycleOwner = entryA
        Mockito.`when`(ownerA.lifecycle).thenReturn(registryA)
        Mockito.`when`(controller.currentDestination).thenReturn(destA)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryA)

        val captor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        try {
            Mockito.verify(controller).addOnDestinationChangedListener(
                captureArg(captor, NavController.OnDestinationChangedListener { _, _, _ -> }),
            )
            captor.value.onDestinationChanged(controller, destA, null)
            registryA.handleLifecycleEvent(Lifecycle.Event.ON_START)

            val placementIdA = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(placementIdA)
            assertEquals(placementIdA, appStateManager.getOrCreateScreenViewIdForPlacement())

            val destB = Mockito.mock(NavDestination::class.java).also {
                Mockito.`when`(it.route).thenReturn("route_b")
            }
            val entryB = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(entryB.id).thenReturn("entry-reuse-b")
            val registryB = LifecycleRegistry.createUnsafe(entryB)
            registryB.currentState = Lifecycle.State.STARTED
            val ownerB: LifecycleOwner = entryB
            Mockito.`when`(ownerB.lifecycle).thenReturn(registryB)
            Mockito.`when`(controller.currentDestination).thenReturn(destB)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(entryB)

            val placementIdB = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertFalse(placementIdB.isNullOrBlank())
            assertNotEquals(placementIdA, placementIdB)
            assertEquals(
                "entry-reuse-b",
                appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)?.destinationIdentity,
            )
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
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
    fun testComposeScreenClaimLogsWhenFlagOffWithoutAutoMarkerOrManualLatch() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val token = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = token,
                screenName = "FlagOffComposeScreen",
                attributes = mapOf("source" to "cold_start"),
                id = null,
            ),
        )
        val claimId = appStateManager.getCurrentScreenViewId()
        assertNotNull(claimId)
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())

        val initialMsgs = capturedScreenMessages()
        assertEquals(1, initialMsgs.size)
        assertEquals("FlagOffComposeScreen", initialMsgs[0].optString(MessageKey.NAME))
        assertEquals("cold_start", initialMsgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("source"))
        assertFalse(initialMsgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.has("is_auto_page_view") == true)

        // /config arrives enabling AutoLogPageView: must not duplicate the already-logged claim or log Activity.
        autoLogPageViewEnabled = true
        autoScreenTracker.onConfigUpdated()
        flushMainThread()
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(claimId, appStateManager.getCurrentScreenViewId())

        // Turning AutoLogPageView back off preserves the active Compose claim binding.
        autoLogPageViewEnabled = false
        autoScreenTracker.onConfigUpdated()
        flushMainThread()
        flushFrames()
        assertEquals(claimId, appStateManager.getCurrentScreenViewId())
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

        currentControllerState = AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 41, isExcludedRoute = true)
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
    fun testManualLogScreenAdoptsPlacementFirstPendingIdBeforeAnyScreenViewLogged() {
        // Stage 1 adoption with AutoLogPageView off: placement mints pending ID, manual logScreen adopts it.
        autoLogPageViewEnabled = false
        val flagOffActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(flagOffActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(flagOffActivity)
        val flagOffPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(flagOffPlacementId)

        mp.logScreen("FlagOffManualScreen")
        val flagOffMsgs = capturedScreenMessages()
        assertEquals(1, flagOffMsgs.size)
        assertEquals(flagOffPlacementId, flagOffMsgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(flagOffPlacementId, appStateManager.getCurrentScreenViewId())

        // Stage 1 adoption with AutoLogPageView on before the 1-frame automatic Activity timer fires.
        autoScreenTracker.reset(clearLatch = true)
        autoLogPageViewEnabled = true
        val earlyActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(earlyActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(earlyActivity)
        val earlyPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(earlyPlacementId)

        mp.logScreen("EarlyManualScreen")
        flushFrames()
        val afterEarlyMsgs = capturedScreenMessages()
        assertEquals(2, afterEarlyMsgs.size)
        assertEquals(earlyPlacementId, afterEarlyMsgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(earlyPlacementId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeScreenClaimLogsAfterManualSwitchOffWithoutAutoMarkerAndRespectsOptOut() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)
        flushFrames()

        // Manual screen call trips the manual switch-off latch.
        mp.logScreen("ManualHome")
        assertTrue(autoScreenTracker.isManualScreenLoggingDetected())
        val manualId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualId)

        // Compose claim still logs after manual switch-off, without is_auto_page_view.
        val baseToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = baseToken,
                screenName = "ComposeAfterManual",
                attributes = mapOf("tab" to "deals"),
            ),
        )
        val baseId = appStateManager.getCurrentScreenViewId()
        assertNotNull(baseId)
        assertNotEquals(manualId, baseId)

        val afterBase = capturedScreenMessages()
        assertEquals("ComposeAfterManual", afterBase.last().optString(MessageKey.NAME))
        assertEquals("deals", afterBase.last().optJSONObject(MessageKey.ATTRIBUTES)?.optString("tab"))
        assertFalse(afterBase.last().optJSONObject(MessageKey.ATTRIBUTES)?.has("is_auto_page_view") == true)

        // Nested overlay claim logs and hands back to underlying Compose claim when released.
        val overlayToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = overlayToken,
                screenName = "ComposeOverlay",
            ),
        )
        val overlayId = appStateManager.getCurrentScreenViewId()
        assertNotNull(overlayId)
        assertNotEquals(baseId, overlayId)

        autoScreenTracker.onComposeScreenReleased(mainActivity, overlayToken)
        flushMainThread()
        val afterHandback = capturedScreenMessages()
        assertEquals("ComposeAfterManual", afterHandback.last().optString(MessageKey.NAME))
        assertFalse(afterHandback.last().optJSONObject(MessageKey.ATTRIBUTES)?.has("is_auto_page_view") == true)
        val handbackId = appStateManager.getCurrentScreenViewId()
        assertNotNull(handbackId)
        assertNotEquals(overlayId, handbackId)

        // Automatic Activity fallback on another Activity remains switched off by the manual latch.
        val countBeforeDetail = capturedScreenMessages().size
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(detailActivity)
        flushFrames()
        assertEquals(countBeforeDetail, capturedScreenMessages().size)

        // Compose claims still respect SDK opt-out.
        configOptedOut = true
        autoScreenTracker.onOptOutChanged(true)
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = detailActivity,
                claimToken = Any(),
                screenName = "ComposeWhileOptedOut",
            ),
        )
        assertEquals(countBeforeDetail, capturedScreenMessages().size)
    }

    @Test
    fun testManualLogScreenWhileOptedOutDoesNotSetManualSwitchOffLatch() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Opt out before calling manual logScreen (with both isEnabled=false and isEnabled=true).
        configOptedOut = true
        configEnabled = false
        autoScreenTracker.onOptOutChanged(true)
        mp.logScreen("OptedOutManualScreen1")
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())
        assertEquals(0, capturedScreenMessages().size)

        // When sendOoEvents keeps isEnabled=true while optedOut=true, manual logScreen still
        // emits the screen message, but must not trip or persist the manual switch-off latch.
        configEnabled = true
        mp.logScreen("OptedOutManualScreen2")
        assertFalse(autoScreenTracker.isManualScreenLoggingDetected())
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("OptedOutManualScreen2", capturedScreenMessages()[0].optString(MessageKey.NAME))
        val freshTracker = AutoScreenTracker(context, configManager, appStateManager)
        freshTracker.appVersionProvider = { "1.0.0(1)" }
        assertFalse(freshTracker.isManualScreenLoggingDetected())

        // After opting back in, automatic Activity screen tracking resumes normally.
        configOptedOut = false
        autoScreenTracker.onOptOutChanged(false)
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(detailActivity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals(detailActivity.javaClass.simpleName, msgs[1].optString(MessageKey.NAME))
        assertEquals("true", msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("is_auto_page_view"))
    }

    @Test
    fun testExcludedScreenPlacementIdNotAdoptedByNextScreen() {
        // 1. Partner-excluded Activity: placement gets an ID, next Activity mints a fresh ID.
        MParticle.Navigation.excludeActivities(SampleExcludedActivity::class.java)
        val excludedActivity = Mockito.mock(SampleExcludedActivity::class.java)
        Mockito.`when`(excludedActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(excludedActivity)
        flushFrames()
        assertEquals(0, capturedScreenMessages().size)
        val excludedActivityPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedActivityPlacementId)

        val nextActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(nextActivity.taskId).thenReturn(1)
        appStateManager.onActivityPaused(excludedActivity)
        appStateManager.onActivityResumed(nextActivity)
        flushFrames()
        val afterNextActivity = capturedScreenMessages()
        assertEquals(1, afterNextActivity.size)
        val nextActivityId = afterNextActivity[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(nextActivityId)
        assertTrue(nextActivityId!!.isNotEmpty())
        assertNotEquals(excludedActivityPlacementId, nextActivityId)

        // 2. Same-Activity ExcludeFromScreenTracking: placement gets an ID, releasing exclusion
        // and logging the next Compose screen does not adopt the excluded screen's placement ID.
        val claimToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = nextActivity,
                claimToken = claimToken,
                screenName = "ComposeHome",
            ),
        )
        val exclusionToken = Any()
        autoScreenTracker.onComposeScreenExcluded(nextActivity, exclusionToken)
        val excludedComposePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedComposePlacementId)

        autoScreenTracker.onComposeScreenExclusionReleased(nextActivity, exclusionToken)
        flushMainThread()
        flushFrames()
        val afterComposeReturn = capturedScreenMessages()
        assertEquals(3, afterComposeReturn.size)
        val returnedComposeId = afterComposeReturn[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(returnedComposeId)
        assertNotEquals(excludedComposePlacementId, returnedComposeId)
        assertEquals(returnedComposeId, appStateManager.getCurrentScreenViewId())

        // 3. Same-Activity ExcludeFromScreenTracking with AutoLogPageView off: next TrackScreen
        // still does not adopt the excluded screen's placement ID.
        autoLogPageViewEnabled = false
        val flagOffExclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(nextActivity, flagOffExclusion)
        val flagOffExcludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(flagOffExcludedPlacementId)

        autoScreenTracker.onComposeScreenExclusionReleased(nextActivity, flagOffExclusion)
        val nextClaimToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = nextActivity,
                claimToken = nextClaimToken,
                screenName = "NextComposeAfterExclusion",
            ),
        )
        val nextComposeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(nextComposeId)
        assertTrue(nextComposeId!!.isNotEmpty())
        assertNotEquals(flagOffExcludedPlacementId, nextComposeId)

        // 4. With AutoLogPageView off, a placement-first pending ID minted BEFORE a temporary
        // ExcludeFromScreenTracking is preserved when the exclusion closes for manual adoption.
        val preExclActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(preExclActivity.taskId).thenReturn(2)
        appStateManager.onActivityResumed(preExclActivity)
        val preExclPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(preExclPlacementId)
        val tempExcl = Any()
        autoScreenTracker.onComposeScreenExcluded(preExclActivity, tempExcl)
        autoScreenTracker.onComposeScreenExclusionReleased(preExclActivity, tempExcl)
        mp.logScreen("ManualAfterTempExclusion")
        assertEquals(preExclPlacementId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testExcludedRouteWithFlagOffOrManualLatchClearsComposeIdAndPreventsAdoption() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val cartToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = cartToken,
                screenName = "Cart",
            ),
        )
        val cartId = appStateManager.getCurrentScreenViewId()
        assertNotNull(cartId)

        // Navigating to an excluded route clears Cart's bound ID so checkout's placement gets a fresh ID.
        val checkoutOwner = Any()
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout",
            controllerId = 1,
            destinationOwner = checkoutOwner,
        )
        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)
        assertNotEquals(cartId, checkoutPlacementId)

        // TrackScreen inside the excluded route must not log or adopt checkout's placement ID (flag off).
        val countBeforeExcludedClaim = capturedScreenMessages().size
        val excludedClaimToken = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = excludedClaimToken,
                screenName = "CheckoutCompose",
                owner = checkoutOwner,
            ),
        )
        assertEquals(countBeforeExcludedClaim, capturedScreenMessages().size)
        autoScreenTracker.onComposeScreenReleased(mainActivity, excludedClaimToken)

        // A TrackScreen belonging to a different NavHost owner on the same Activity is not blocked
        // and must not adopt the excluded host's pending placement ID.
        val otherNavHostOwner = Any()
        val otherHostToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = otherHostToken,
                screenName = "SidebarCompose",
                owner = otherNavHostOwner,
            ),
        )
        val sidebarId = appStateManager.getCurrentScreenViewId()
        assertNotNull(sidebarId)
        assertNotEquals(checkoutPlacementId, sidebarId)
        autoScreenTracker.onComposeScreenReleased(mainActivity, otherHostToken)

        // Navigating from the excluded route to Summary clears checkout's pending placement ID so
        // Summary's TrackScreen mints its own fresh ID instead of adopting checkout's placement ID.
        autoScreenTracker.onComposeScreenReleased(mainActivity, cartToken)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "summary",
            destinationIdentity = "entry-summary",
            controllerId = 1,
        )
        val summaryToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = summaryToken,
                screenName = "Summary",
            ),
        )
        val summaryId = appStateManager.getCurrentScreenViewId()
        assertNotNull(summaryId)
        assertNotEquals(checkoutPlacementId, summaryId)
        assertNotEquals(cartId, summaryId)

        // Manual-latched case: navigating to an excluded route suspends the preceding manual
        // binding so placements inside the route do not carry it, while allowing a new manual
        // logScreen call inside the route; a TrackScreen on the excluded route still does not log.
        autoLogPageViewEnabled = true
        mp.logScreen("ManualCheckout")
        val manualCheckoutId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualCheckoutId)
        val checkoutOwner2 = Any()
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-2",
            controllerId = 1,
            destinationOwner = checkoutOwner2,
        )
        val excludedRoutePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedRoutePlacementId)
        assertNotEquals(manualCheckoutId, excludedRoutePlacementId)
        val countBeforeManualLatchedClaim = capturedScreenMessages().size
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "CheckoutComposeLatched",
                owner = checkoutOwner2,
            ),
        )
        assertEquals(countBeforeManualLatchedClaim, capturedScreenMessages().size)
        mp.logScreen("ManualInsideCheckout")
        val manualInsideId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualInsideId)
        assertNotEquals(manualCheckoutId, manualInsideId)
        assertEquals(manualInsideId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testResumeAfterManualLogScreenDoesNotRelogVisibleComposeClaim() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val homeToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = homeToken,
                screenName = "Home",
            ),
        )
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)

        // Manual logScreen replaces the active screen view ID on the same Activity.
        mp.logScreen("Promo")
        val manualId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualId)
        assertNotEquals(homeId, manualId)
        val countAfterManual = capturedScreenMessages().size

        // Foreground return or system dialog dismissal must not re-log Home or overwrite Promo's ID.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushMainThread()
        flushFrames()
        assertEquals(countAfterManual, capturedScreenMessages().size)
        assertEquals(manualId, appStateManager.getCurrentScreenViewId())

        // Navigating to another Activity and returning clears the manual binding and re-logs Home.
        val detailActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(detailActivity.taskId).thenReturn(1)
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(detailActivity)
        mp.logScreen("Detail")
        appStateManager.onActivityPaused(detailActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushMainThread()
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals("Home", msgs.last().optString(MessageKey.NAME))
        assertNotEquals(manualId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeTransitionPreservesNextScreenPlacementIdWhileExclusionAnimatesOut() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Excluded screen is composed while the user initiates a transition to NextDestination.
        val exclToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, exclToken)

        // Next TrackScreen enters composition during animated transition while exclusion is still active.
        val nextToken = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = nextToken,
                screenName = "NextDestination",
            ),
        )

        // Next screen requests a placement before the old excluded screen finishes animating out.
        val nextPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(nextPlacementId)

        // Excluded screen disposes; re-evaluated NextDestination adopts nextPlacementId.
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, exclToken)
        flushMainThread()
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("NextDestination", msgs[0].optString(MessageKey.NAME))
        assertEquals(nextPlacementId, msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(nextPlacementId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testOverlappingComposeExclusionsDropExcludedPlacementIdWhenReleasedOutOfOrder() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val exclA = Any()
        val exclB = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, exclA)
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)

        // Order 1: release A before B.
        autoScreenTracker.onComposeScreenExcluded(mainActivity, exclB)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, exclA)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, exclB)

        val nextToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = nextToken,
                screenName = "AfterOverlappingExclusionsAB",
            ),
        )
        val nextId = appStateManager.getCurrentScreenViewId()
        assertNotNull(nextId)
        assertNotEquals(excludedPlacementId, nextId)
        autoScreenTracker.onComposeScreenReleased(mainActivity, nextToken)

        // Order 2: release B before A.
        val exclC = Any()
        val exclD = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, exclC)
        val excludedPlacementId2 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId2)
        autoScreenTracker.onComposeScreenExcluded(mainActivity, exclD)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, exclD)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, exclC)

        val nextToken2 = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = nextToken2,
                screenName = "AfterOverlappingExclusionsDC",
            ),
        )
        val nextId2 = appStateManager.getCurrentScreenViewId()
        assertNotNull(nextId2)
        assertNotEquals(excludedPlacementId2, nextId2)
    }

    @Test
    fun testComposeExclusionSuspendsManualBindingAndAllowsManualLogInsideExclusion() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        // Manual screen binds ID M and sets the manual latch.
        mp.logScreen("ManualBase")
        val manualBaseId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualBaseId)

        // Entering a Compose exclusion suspends M so an excluded placement mints a fresh ID.
        val excl1 = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, excl1)
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)
        assertNotEquals(manualBaseId, excludedPlacementId)

        // Releasing the exclusion clears the excluded placement ID and restores M, even if
        // another transient Activity resumed while the exclusion was open.
        val transientActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(transientActivity.taskId).thenReturn(1)
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(transientActivity)
        appStateManager.onActivityPaused(transientActivity)
        appStateManager.onActivityResumed(mainActivity)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, excl1)
        assertEquals(manualBaseId, appStateManager.getCurrentScreenViewId())

        // Explicit manual logScreen inside an exclusion still works and is not overwritten on release.
        val excl2 = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, excl2)
        mp.logScreen("ManualInsideExclusion")
        val manualInsideId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualInsideId)
        assertNotEquals(manualBaseId, manualInsideId)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, excl2)
        assertEquals(manualInsideId, appStateManager.getCurrentScreenViewId())

        // Session clear while excluded drops the suspended manual binding so release does not resurrect it.
        val excl3 = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, excl3)
        autoScreenTracker.onScreenViewIdsCleared()
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, excl3)
        assertNull(appStateManager.getCurrentScreenViewId())

        // Fragment-backed excluded route blocks ComposeView TrackScreen with FragmentViewLifecycleOwner.
        MParticle.Navigation.excludeRoutes("fragment_checkout")
        autoLogPageViewEnabled = false
        val fakeBackStackEntry = FakeBackStackEntry()
        val fakeFragmentViewOwner = FakeFragmentViewOwner()
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "fragment_checkout",
            destinationIdentity = "entry-frag-checkout",
            controllerId = 2,
            destinationOwner = fakeBackStackEntry,
            requiresExactDestinationOwner = false,
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "FragmentCheckoutCompose",
                owner = fakeFragmentViewOwner,
            ),
        )
    }

    @Test
    fun testComposeExclusionClearsExpiredExcludedPlacementBindingOnRelease() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val excl = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, excl)
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)

        // Advance past the 2000ms pending-ID TTL and request another placement while still excluded.
        nowMs += 3_000L
        assertEquals(excludedPlacementId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Releasing the exclusion clears the residual excluded binding so the next placement mints fresh.
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, excl)
        val postReleasePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(postReleasePlacementId)
        assertNotEquals(excludedPlacementId, postReleasePlacementId)
    }

    @Test
    fun testMultiNavControllerExcludedFragmentRouteMatchesPreAndPostNav26AndPreservesOtherTab() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("fragment_checkout")
        val controllerA = Any()
        val controllerB = Any()
        val trackedNestedController = Any()
        val untrackedNestedController = Any()
        val trackedControllers = setOf(controllerA, controllerB, trackedNestedController)
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Multiple },
            isTrackedCallback = { controller -> trackedControllers.contains(controller) },
        )

        val tabAViewOwner = FakeFragmentViewOwner()
        val tabBViewOwner = FakeFragmentViewOwner()

        // Navigation 2.4-2.5: FragmentNavigator adds destination fragment without entry.id tag,
        // setting it as the owning NavHostFragment's primaryNavigationFragment.
        val tabAChildViewOwner = FakeFragmentViewOwner()
        val tabAChildFragment = FakeDestinationFragment(
            tag = null,
            viewOwner = tabAChildViewOwner,
            navController = controllerA,
        )
        val untrackedNestedStepViewOwner = FakeFragmentViewOwner()
        val untrackedNestedStepFragment = FakeDestinationFragment(tag = null, viewOwner = untrackedNestedStepViewOwner)
        val untrackedNestedHost = FakeNavHostFragment(
            controller = untrackedNestedController,
            childManager = FakeFragmentManager(
                fragments = listOf(untrackedNestedStepFragment),
                primary = untrackedNestedStepFragment,
            ),
        )
        val trackedNestedStepViewOwner = FakeFragmentViewOwner()
        val trackedNestedStepFragment = FakeDestinationFragment(tag = null, viewOwner = trackedNestedStepViewOwner)
        val trackedNestedHost = FakeNavHostFragment(
            controller = trackedNestedController,
            childManager = FakeFragmentManager(
                fragments = listOf(trackedNestedStepFragment),
                primary = trackedNestedStepFragment,
            ),
        )
        val tabAFragmentNoTag = FakeDestinationFragment(
            tag = null,
            viewOwner = tabAViewOwner,
            childMgr = FakeFragmentManager(
                fragments = listOf(tabAChildFragment, untrackedNestedHost, trackedNestedHost),
                primary = null,
            ),
        )
        val tabBFragmentNoTag = FakeDestinationFragment(tag = null, viewOwner = tabBViewOwner)
        val hostA = FakeNavHostFragment(
            controller = controllerA,
            childManager = FakeFragmentManager(
                fragments = listOf(tabAFragmentNoTag),
                primary = tabAFragmentNoTag,
            ),
        )
        val hostB = FakeNavHostFragment(
            controller = controllerB,
            childManager = FakeFragmentManager(
                fragments = listOf(tabBFragmentNoTag),
                primary = tabBFragmentNoTag,
            ),
        )
        val rootManager = FakeFragmentManager(fragments = listOf(hostA, hostB), primary = hostA)
        val mainActivity = Mockito.mock(FakeMultiHostFragmentActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(rootManager)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "fragment_checkout",
            destinationIdentity = "entry-pre26",
            controllerId = System.identityHashCode(controllerA),
            destinationOwner = FakeBackStackEntry(),
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-pre26",
            destinationController = controllerA,
            destinationClassName = FakeDestinationFragment::class.java.name,
        )

        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabACheckoutCompose",
                owner = tabAViewOwner,
            ),
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabACheckoutChildCompose",
                owner = tabAChildViewOwner,
            ),
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabACheckoutUntrackedNestedHostCompose",
                owner = untrackedNestedStepViewOwner,
            ),
        )
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabACheckoutTrackedNestedHostCompose",
                owner = trackedNestedStepViewOwner,
            ),
        )
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabBHomeCompose",
                owner = tabBViewOwner,
            ),
        )

        // Navigation 2.6+: destination fragment carries tag == entry.id.
        val tabAViewOwner26 = FakeFragmentViewOwner()
        val tabAFragmentTagged = FakeDestinationFragment(tag = "entry-nav26", viewOwner = tabAViewOwner26)
        val hostA26 = FakeNavHostFragment(
            controller = controllerA,
            childManager = FakeFragmentManager(
                fragments = listOf(tabAFragmentTagged),
                primary = null,
            ),
        )
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(
            FakeFragmentManager(fragments = listOf(hostA26, hostB), primary = hostA26),
        )
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "fragment_checkout",
            destinationIdentity = "entry-nav26",
            controllerId = System.identityHashCode(controllerA),
            destinationOwner = FakeBackStackEntry(),
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-nav26",
            destinationController = controllerA,
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "TabACheckoutCompose26",
                owner = tabAViewOwner26,
            ),
        )
    }

    @Test
    fun testComposeClaimCarriesOverAcrossRecreationWithNavControllerWhenManualLatchSet() {
        autoLogPageViewEnabled = true
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                AutoScreenTracker.SingleControllerState.Destination(
                    controllerId = 7,
                    screenName = "route/home",
                    destinationIdentity = "entry-home",
                    onLogged = {},
                )
            },
        )

        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(11)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)

        // Set the manual latch while AutoLogPageView remains on.
        mp.logScreen("InitialManual")
        val oldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = oldActivity,
                claimToken = oldToken,
                screenName = "ComposeDetail",
                id = "item-1",
            ),
        )
        val composeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(composeId)
        val countBeforeRotation = capturedScreenMessages().size

        // Rotation 1: Compose claim arrives after onActivityResumed while NavController reports a destination.
        autoScreenTracker.onComposeScreenReleased(oldActivity, oldToken)
        appStateManager.onActivityPaused(oldActivity)
        appStateManager.onActivityDestroyed(oldActivity)

        val newActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newActivity.taskId).thenReturn(11)
        Mockito.`when`(newActivity.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newActivity, Bundle())
        appStateManager.onActivityResumed(newActivity)

        val newToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = newActivity,
                claimToken = newToken,
                screenName = "ComposeDetail",
                id = "item-1",
            ),
        )
        flushFrames()
        assertEquals(countBeforeRotation, capturedScreenMessages().size)
        assertEquals(composeId, appStateManager.getCurrentScreenViewId())

        // Rotation 2: Compose claim is already registered before onActivityResumed.
        Mockito.`when`(newActivity.isChangingConfigurations).thenReturn(true)
        autoScreenTracker.onComposeScreenReleased(newActivity, newToken)
        appStateManager.onActivityPaused(newActivity)
        appStateManager.onActivityDestroyed(newActivity)

        val thirdActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(thirdActivity.taskId).thenReturn(11)
        Mockito.`when`(thirdActivity.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(thirdActivity, Bundle())
        val thirdToken = Any()
        autoScreenTracker.onComposeScreenClaimed(
            activity = thirdActivity,
            claimToken = thirdToken,
            screenName = "ComposeDetail",
            id = "item-1",
        )
        appStateManager.onActivityResumed(thirdActivity)
        flushFrames()
        assertEquals(countBeforeRotation, capturedScreenMessages().size)
        assertEquals(composeId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeExclusionDetachesAndRestoresPreExclusionPendingIdWithFlagOff() {
        autoLogPageViewEnabled = false

        // 1. Flag off -> placement (P1) -> enter exclusion -> placement (P2 != P1) -> exit -> logScreen within 2s adopts P1.
        val activity1 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activity1.taskId).thenReturn(1)
        appStateManager.onActivityResumed(activity1)

        val p1 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p1)

        val excl1 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity1, excl1)
        val p2 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p2)
        assertNotEquals(p1, p2)

        autoScreenTracker.onComposeScreenExclusionReleased(activity1, excl1)
        nowMs += 500L
        mp.logScreen("ScreenAfterExclusion")
        assertEquals(p1, appStateManager.getCurrentScreenViewId())

        // 2. TTL expiry during exclusion: P3's binding is restored for placements on the same screen,
        //    but the expired pending ID is not restored so a manual screen does not adopt P3.
        val activity2 = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(activity2.taskId).thenReturn(2)
        appStateManager.onActivityResumed(activity2)
        val p3 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p3)
        val excl2 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity2, excl2)
        nowMs += 2_500L
        autoScreenTracker.onComposeScreenExclusionReleased(activity2, excl2)
        assertEquals(p3, appStateManager.getOrCreateScreenViewIdForPlacement())
        mp.logScreen("ScreenAfterTtlExpiry")
        assertNotEquals(p3, appStateManager.getCurrentScreenViewId())

        // 3. Session clear while excluded drops the suspended pending ID.
        val activity3 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activity3.taskId).thenReturn(3)
        appStateManager.onActivityResumed(activity3)
        val p4 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p4)
        val excl3 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity3, excl3)
        appStateManager.clearScreenViewIds()
        autoScreenTracker.onComposeScreenExclusionReleased(activity3, excl3)
        mp.logScreen("ScreenAfterSessionClear")
        assertNotEquals(p4, appStateManager.getCurrentScreenViewId())

        // 4. Opt-out while excluded drops the suspended pending ID.
        val activity4 = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(activity4.taskId).thenReturn(4)
        appStateManager.onActivityResumed(activity4)
        val p5 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p5)
        val excl4 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity4, excl4)
        configOptedOut = true
        autoScreenTracker.onOptOutChanged(true)
        configOptedOut = false
        autoScreenTracker.onComposeScreenExclusionReleased(activity4, excl4)
        mp.logScreen("ScreenAfterOptOut")
        assertNotEquals(p5, appStateManager.getCurrentScreenViewId())

        // 5. Explicit manual logScreen inside exclusion works and is not overwritten on exit.
        val activity5 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activity5.taskId).thenReturn(5)
        appStateManager.onActivityResumed(activity5)
        val p6 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p6)
        val excl5 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity5, excl5)
        mp.logScreen("ManualInsideExclusion")
        val manualInsideId = appStateManager.getCurrentScreenViewId()
        assertNotNull(manualInsideId)
        assertNotEquals(p6, manualInsideId)
        autoScreenTracker.onComposeScreenExclusionReleased(activity5, excl5)
        assertEquals(manualInsideId, appStateManager.getCurrentScreenViewId())

        // 6. Exclusion opening after the 2s pending TTL still preserves the placement-only binding on exit.
        val activity6 = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(activity6.taskId).thenReturn(6)
        appStateManager.onActivityResumed(activity6)
        val p7 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p7)
        nowMs += 2_500L
        val excl6 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity6, excl6)
        val p8 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(p8)
        assertNotEquals(p7, p8)
        autoScreenTracker.onComposeScreenExclusionReleased(activity6, excl6)
        assertEquals(p7, appStateManager.getOrCreateScreenViewIdForPlacement())
        mp.logScreen("ScreenAfterExpiredExclusion")
        assertNotEquals(p7, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testComposeExclusionSeparatesOutgoingAndIncomingPlacementReservationsWithFlagOff() {
        autoLogPageViewEnabled = false

        // Order 1: placement requested on excluded screen, then incoming claim registers, then exclusion disposes within 2s.
        val activity1 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activity1.taskId).thenReturn(1)
        appStateManager.onActivityResumed(activity1)

        val excl1 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity1, excl1)
        val outgoingPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(outgoingPlacementId)

        val incomingToken1 = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = activity1,
                claimToken = incomingToken1,
                screenName = "IncomingAfterOutgoingPlacement",
            ),
        )
        autoScreenTracker.onComposeScreenExclusionReleased(activity1, excl1)
        flushMainThread()
        flushFrames()
        val msgs1 = capturedScreenMessages()
        assertEquals(1, msgs1.size)
        assertEquals("IncomingAfterOutgoingPlacement", msgs1[0].optString(MessageKey.NAME))
        val incomingId1 = msgs1[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(incomingId1)
        assertNotEquals(outgoingPlacementId, incomingId1)

        // Order 2: incoming claim registers first, then placement requested, then exclusion disposes within 2s.
        val activity2 = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(activity2.taskId).thenReturn(2)
        appStateManager.onActivityResumed(activity2)

        val excl2 = Any()
        autoScreenTracker.onComposeScreenExcluded(activity2, excl2)
        val incomingToken2 = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = activity2,
                claimToken = incomingToken2,
                screenName = "IncomingBeforePlacement",
            ),
        )
        val incomingPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(incomingPlacementId)
        autoScreenTracker.onComposeScreenExclusionReleased(activity2, excl2)
        flushMainThread()
        flushFrames()
        val msgs2 = capturedScreenMessages()
        assertEquals(2, msgs2.size)
        assertEquals("IncomingBeforePlacement", msgs2[1].optString(MessageKey.NAME))
        assertEquals(incomingPlacementId, msgs2[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
    }

    @Test
    fun testTwoRegisteredFragmentNavHostsWithOneResumedEntryDoNotEnableLooseOwnerMatching() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("fragment_checkout")

        val tabAViewOwner = FakeFragmentViewOwner()
        val tabBViewOwner = FakeFragmentViewOwner()
        val tabAFragment = FakeDestinationFragment(tag = "entry-host-a", viewOwner = tabAViewOwner)
        val tabBFragment = FakeDestinationFragment(tag = "entry-host-b", viewOwner = tabBViewOwner)

        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        val hostA = FakeNavHostFragment(
            controller = controllerA,
            childManager = FakeFragmentManager(fragments = listOf(tabAFragment), primary = tabAFragment),
        )
        val hostB = FakeNavHostFragment(
            controller = controllerB,
            childManager = FakeFragmentManager(fragments = listOf(tabBFragment), primary = tabBFragment),
        )
        val rootManager = FakeFragmentManager(fragments = listOf(hostA, hostB), primary = hostA)
        val mainActivity = Mockito.mock(FakeMultiHostFragmentActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(rootManager)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)

        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("fragment_checkout")
        }
        val destB = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("fragment_home")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-a")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val entryB = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-b")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.STARTED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        appStateManager.onActivityResumed(mainActivity)

        // Bridge single-destination query picks the single RESUMED entry, but host multiplicity
        // must still disable loose owner matching so Host B's valid claim is not suppressed.
        assertTrue(NavigationScreenBridge.hasMultipleControllersOnActivity(mainActivity))
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "fragment_checkout",
            destinationIdentity = "entry-host-a",
            controllerId = System.identityHashCode(controllerA),
            destinationOwner = entryA,
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-host-a",
            destinationController = controllerA,
        )

        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "HostAExcludedCompose",
                owner = tabAViewOwner,
            ),
        )
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "HostBValidCompose",
                owner = tabBViewOwner,
            ),
        )

        NavigationScreenBridge.untrack(controllerA)
        NavigationScreenBridge.untrack(controllerB)
    }

    @Test
    fun testExcludedRouteClearsExpiredPlacementBindingOnExitSuppressionAndUntrack() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        fun assertExpiredExcludedBindingCleared(onLeave: (Activity, Int) -> Unit) {
            val activity = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(activity.taskId).thenReturn(1)
            appStateManager.onActivityResumed(activity)

            autoScreenTracker.onNavigationDestinationChanged(
                activity = activity,
                screenName = "checkout",
                destinationIdentity = "entry-checkout",
                controllerId = 42,
                destinationOwner = Any(),
            )
            val excludedId1 = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(excludedId1)
            nowMs += 2_500L
            val excludedId2 = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertEquals(excludedId1, excludedId2)

            onLeave(activity, 42)
            val afterLeaveId = appStateManager.getOrCreateScreenViewIdForPlacement()
            assertNotNull(afterLeaveId)
            assertNotEquals(excludedId1, afterLeaveId)
        }

        // 1. Route exit to non-excluded route.
        assertExpiredExcludedBindingCleared { activity, controllerId ->
            autoScreenTracker.onNavigationDestinationChanged(
                activity = activity,
                screenName = "home",
                destinationIdentity = "entry-home",
                controllerId = controllerId,
            )
        }
        // 2. Destination suppression.
        assertExpiredExcludedBindingCleared { activity, controllerId ->
            autoScreenTracker.onNavigationDestinationSuppressed(activity, controllerId)
        }
        // 3. Controller untracking.
        assertExpiredExcludedBindingCleared { activity, controllerId ->
            autoScreenTracker.onNavigationControllerUntracked(activity, controllerId)
        }
    }

    @Test
    fun testOptInOnExcludedRouteRefreshesExclusionOwnershipWithoutAnotherNavigation() {
        autoLogPageViewEnabled = false
        configOptedOut = true
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val dest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val entry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-optout-checkout")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        listenerCaptor.value.onDestinationChanged(controller, dest, null)

        // Opt back in without another navigation, then register a Compose claim on the excluded route.
        configOptedOut = false
        autoScreenTracker.onOptOutChanged(false)
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "CheckoutAfterOptIn",
                owner = entry,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testPreStartupComposeClaimPreservesOwnerAcrossSiblingHostExclusion() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val ownerA = Any()
        val ownerB = Any()
        val preStartupToken = Any()

        // Register the claim while no MParticle instance is active so it enters the process registry.
        MParticle.setInstance(null)
        AutoScreenTracker.registerComposeScreenClaim(
            activity = mainActivity,
            claimToken = preStartupToken,
            screenName = "PreStartupTabB",
            attributesProvider = { null },
            owner = ownerB,
        )
        MParticle.setInstance(mp)

        // Create a fresh tracker that adopts the pre-startup claim from the registry.
        val adoptedTracker = AutoScreenTracker(context, configManager, appStateManager)
        adoptedTracker.clockOverrideMs = { nowMs }
        adoptedTracker.appVersionProvider = { currentAppVersion }
        adoptedTracker.mainThreadPoster = { runnable -> pendingMainThreadRunnables.add(runnable) }
        adoptedTracker.mainThreadCanceller = { runnable -> pendingMainThreadRunnables.remove(runnable) }
        adoptedTracker.frameScheduler = { runnable -> pendingFrames.add(runnable) }
        adoptedTracker.frameCanceller = { runnable -> pendingFrames.remove(runnable) }
        appStateManager.setAutoScreenTracker(adoptedTracker)
        setMParticleField("mAutoScreenTracker", adoptedTracker)

        // Host A is on an excluded route with ownerA; resuming must still log Host B's claim.
        adoptedTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout",
            controllerId = 1,
            destinationOwner = ownerA,
        )
        appStateManager.onActivityResumed(mainActivity)
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("PreStartupTabB", msgs[0].optString(MessageKey.NAME))
        AutoScreenTracker.unregisterComposeScreenClaim(mainActivity, preStartupToken)
    }

    @Test
    fun testMultiNavControllerExcludedFragmentRouteMatchesFifthLevelChildAndPreservesSiblingHost() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("fragment_checkout")
        val controllerA = Any()
        val controllerB = Any()
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Multiple },
            isTrackedCallback = { it === controllerA || it === controllerB },
            hasMultipleControllersCallback = { true },
        )

        val level5Owner = FakeFragmentViewOwner()
        val level5 = FakeDestinationFragment(tag = null, viewOwner = level5Owner)
        val level4 = FakeDestinationFragment(
            tag = null,
            viewOwner = FakeFragmentViewOwner(),
            childMgr = FakeFragmentManager(fragments = listOf(level5), primary = level5),
        )
        val level3 = FakeDestinationFragment(
            tag = null,
            viewOwner = FakeFragmentViewOwner(),
            childMgr = FakeFragmentManager(fragments = listOf(level4), primary = level4),
        )
        val level2 = FakeDestinationFragment(
            tag = null,
            viewOwner = FakeFragmentViewOwner(),
            childMgr = FakeFragmentManager(fragments = listOf(level3), primary = level3),
        )
        val level1 = FakeDestinationFragment(
            tag = null,
            viewOwner = FakeFragmentViewOwner(),
            childMgr = FakeFragmentManager(fragments = listOf(level2), primary = level2),
        )
        val rootDestA = FakeDestinationFragment(
            tag = "entry-depth5",
            viewOwner = FakeFragmentViewOwner(),
            childMgr = FakeFragmentManager(fragments = listOf(level1), primary = level1),
        )
        val siblingOwner = FakeFragmentViewOwner()
        val siblingDestB = FakeDestinationFragment(tag = "entry-sibling", viewOwner = siblingOwner)
        val hostA = FakeNavHostFragment(
            controller = controllerA,
            childManager = FakeFragmentManager(fragments = listOf(rootDestA), primary = rootDestA),
        )
        val hostB = FakeNavHostFragment(
            controller = controllerB,
            childManager = FakeFragmentManager(fragments = listOf(siblingDestB), primary = siblingDestB),
        )
        val mainActivity = Mockito.mock(FakeMultiHostFragmentActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(
            FakeFragmentManager(fragments = listOf(hostA, hostB), primary = hostA),
        )
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "fragment_checkout",
            destinationIdentity = "entry-depth5",
            controllerId = System.identityHashCode(controllerA),
            destinationOwner = FakeBackStackEntry(),
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-depth5",
            destinationController = controllerA,
        )

        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "FifthLevelChildCompose",
                owner = level5Owner,
            ),
        )
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "SiblingHostCompose",
                owner = siblingOwner,
            ),
        )
    }

    @Test
    fun testRejectedExcludedRouteClaimPreservesEligibleSiblingHostActiveVisitAndBinding() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Multiple },
            hasMultipleControllersCallback = { true },
        )

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val hostAOwner = Any()
        val hostBOwner = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "EligibleHostA",
                owner = hostAOwner,
            ),
        )
        val hostAId = appStateManager.getCurrentScreenViewId()
        assertNotNull(hostAId)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-host-b-checkout",
            controllerId = 2,
            destinationOwner = hostBOwner,
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "ExcludedHostB",
                owner = hostBOwner,
            ),
        )
        assertEquals(hostAId, appStateManager.getCurrentScreenViewId())
        assertEquals(hostAId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testExcludingCurrentTrackedRouteByNameSuspendsManualBinding() {
        autoLogPageViewEnabled = false
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val dest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val entry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-current-checkout")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(dest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(entry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        val manualId = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(manualId)
        autoScreenTracker.onNativeManualScreenLogged("ManualScreen", null)

        // Exclude the current route by name without navigating.
        MParticle.Navigation.excludeRoutes("checkout")
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)
        assertNotEquals(manualId, excludedPlacementId)

        // Leaving the excluded route restores the suspended manual ID.
        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            destinationController = controller,
        )
        assertEquals(manualId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testOverlappingNavRouteAndComposeExclusionsDeferManualRestoreUntilBothEnd() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        // Order A: nav exclusion entered first, Compose exclusion entered second; nav exits first.
        val activityA = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activityA.taskId).thenReturn(1)
        appStateManager.onActivityResumed(activityA)
        val manualIdA = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(manualIdA)
        autoScreenTracker.onNativeManualScreenLogged("ManualScreen", null)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = activityA,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-a",
            controllerId = 10,
            destinationOwner = Any(),
        )
        val composeTokenA = Any()
        autoScreenTracker.onComposeScreenExcluded(activityA, composeTokenA)

        // Leave excluded nav route while Compose exclusion still remains.
        autoScreenTracker.onNavigationDestinationChanged(
            activity = activityA,
            screenName = "home",
            destinationIdentity = "entry-home-a",
            controllerId = 10,
            destinationOwner = Any(),
        )
        val placementDuringRemainingCompose = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementDuringRemainingCompose)
        assertNotEquals(manualIdA, placementDuringRemainingCompose)

        // Release Compose exclusion: now both exclusions have ended and manual ID restores.
        autoScreenTracker.onComposeScreenExclusionReleased(activityA, composeTokenA)
        assertEquals(manualIdA, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Order B: Compose exclusion entered first, nav exclusion entered second; Compose exits first.
        val activityB = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(activityB.taskId).thenReturn(2)
        appStateManager.onActivityResumed(activityB)
        val manualIdB = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(manualIdB)
        autoScreenTracker.onNativeManualScreenLogged("ManualScreen", null)

        val composeTokenB = Any()
        autoScreenTracker.onComposeScreenExcluded(activityB, composeTokenB)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = activityB,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-b",
            controllerId = 20,
            destinationOwner = Any(),
        )

        // Release Compose exclusion while excluded nav route still remains.
        autoScreenTracker.onComposeScreenExclusionReleased(activityB, composeTokenB)
        val placementDuringRemainingNav = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementDuringRemainingNav)
        assertNotEquals(manualIdB, placementDuringRemainingNav)

        // Leave excluded nav route: now both exclusions have ended and manual ID restores.
        autoScreenTracker.onNavigationDestinationChanged(
            activity = activityB,
            screenName = "home",
            destinationIdentity = "entry-home-b",
            controllerId = 20,
            destinationOwner = Any(),
        )
        assertEquals(manualIdB, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testFirstExcludedRouteEntryDetachesResidualPlacementBindingAfterPendingTtl() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(mainActivity)

        val firstPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(firstPlacementId)
        nowMs += 3_000L
        val secondPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertEquals(firstPlacementId, secondPlacementId)

        // Enter the first excluded route after reservation TTL expired.
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-first-checkout",
            controllerId = 30,
            destinationOwner = Any(),
        )
        val excludedPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(excludedPlacementId)
        assertNotEquals(firstPlacementId, excludedPlacementId)
    }

    @Test
    fun testResumeWhileExcludedNavigationDialogCoversComposedScreenDoesNotRelogUnderlyingClaim() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout_dialog")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val dialogDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout_dialog")
        }
        lateinit var homeLifecycle: LifecycleRegistry
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-under-dialog")
            homeLifecycle = LifecycleRegistry.createUnsafe(it)
            homeLifecycle.currentState = Lifecycle.State.STARTED
            Mockito.`when`(it.lifecycle).thenReturn(homeLifecycle)
        }
        val dialogEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-excluded-dialog")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        val homeVisitId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeVisitId)
        assertEquals(1, capturedScreenMessages().size)

        // Open excluded Navigation dialog over Home in the same controller.
        Mockito.`when`(controller.currentDestination).thenReturn(dialogDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(dialogEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout_dialog",
            destinationIdentity = "entry-excluded-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = dialogEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-excluded-dialog",
            destinationController = controller,
        )

        // Pause and resume while the excluded dialog is still visible.
        autoScreenTracker.onActivityPaused(mainActivity)
        autoScreenTracker.onActivityResumed(mainActivity)

        assertEquals(1, capturedScreenMessages().size)
        val dialogPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(dialogPlacementId)
        assertNotEquals(homeVisitId, dialogPlacementId)

        // Dismiss the excluded Navigation dialog back to Home while Home remains composed.
        homeLifecycle.currentState = Lifecycle.State.RESUMED
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-under-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-home-under-dialog",
            destinationController = controller,
        )
        flushMainThread()

        val msgsAfterDismiss = capturedScreenMessages()
        assertEquals(2, msgsAfterDismiss.size)
        assertEquals("Home", msgsAfterDismiss[1].optString(MessageKey.NAME))
        val reloggedHomeId = msgsAfterDismiss[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(reloggedHomeId)
        assertNotEquals(dialogPlacementId, reloggedHomeId)
        assertEquals(reloggedHomeId, appStateManager.getCurrentScreenViewId())
        assertEquals(reloggedHomeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testFlagOffHostBPlacementAdoptedWhenHostAIsOnExcludedRoute() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)

        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val destB = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("homeB")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-a-excluded")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.STARTED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val entryB = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-b-home")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        appStateManager.onActivityResumed(mainActivity)

        // Leave Host A on an excluded route.
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-host-a-excluded",
            controllerId = System.identityHashCode(controllerA),
            destinationOwner = entryA,
            destinationController = controllerA,
        )

        // Request placement in Host B immediately before Host B's screen claim.
        val hostBPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(hostBPlacementId)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "HomeB",
                owner = entryB,
            ),
        )
        assertEquals(hostBPlacementId, appStateManager.getCurrentScreenViewId())
        NavigationScreenBridge.untrack(controllerA)
        NavigationScreenBridge.untrack(controllerB)
    }

    @Test
    fun testFlagOnHostAExcludedPlacementDuringHostBSettleWindowIsNotAdoptedByHostB() {
        autoLogPageViewEnabled = true
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)

        val destA = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val destB = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("homeB")
        }
        val entryA = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-a-excl-settle")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val entryB = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-host-b-settle")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        val listenerACaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        val listenerBCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        appStateManager.onActivityResumed(mainActivity)
        Mockito.verify(controllerA).addOnDestinationChangedListener(
            captureArg(listenerACaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        Mockito.verify(controllerB).addOnDestinationChangedListener(
            captureArg(listenerBCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )

        // Keep Host A excluded (dispatched and marked active).
        listenerACaptor.value.onDestinationChanged(controllerA, destA, null)
        // Navigate Host B (queues PendingNavLog in B's settle window).
        listenerBCaptor.value.onDestinationChanged(controllerB, destB, null)

        // Request a placement from Host A during Host B's settle window.
        val hostAPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(hostAPlacementId)

        // Compose Host B, superseding B's queued nav event: B must NOT adopt A's placement ID.
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "HomeB",
                owner = entryB,
            ),
        )
        val hostBScreenViewId = appStateManager.getCurrentScreenViewId()
        assertNotNull(hostBScreenViewId)
        assertNotEquals(hostAPlacementId, hostBScreenViewId)
        NavigationScreenBridge.untrack(controllerA)
        NavigationScreenBridge.untrack(controllerB)
    }

    @Test
    fun testTrackedScreenPlacementWithinTtlAfterExcludedRouteReplacesPendingAndAdopts() {
        autoLogPageViewEnabled = true
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)

        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java)
        val checkoutLifecycle = LifecycleRegistry.createUnsafe(checkoutEntry)
        checkoutLifecycle.currentState = Lifecycle.State.RESUMED
        Mockito.`when`(checkoutEntry.id).thenReturn("entry-checkout-ttl")
        Mockito.`when`(checkoutEntry.lifecycle).thenReturn(checkoutLifecycle)

        val homeEntry = Mockito.mock(NavBackStackEntry::class.java)
        val homeLifecycle = LifecycleRegistry.createUnsafe(homeEntry)
        homeLifecycle.currentState = Lifecycle.State.STARTED
        Mockito.`when`(homeEntry.id).thenReturn("entry-home-ttl")
        Mockito.`when`(homeEntry.lifecycle).thenReturn(homeLifecycle)

        Mockito.`when`(controllerA.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(checkoutEntry)
        Mockito.`when`(controllerB.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        appStateManager.onActivityResumed(mainActivity)

        // Mint a pending ID owned by the excluded checkout controller.
        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)

        // Switch active host to tracked Home within PENDING_SCREEN_VIEW_ID_TTL_MS while checkout's pending ID is still live.
        checkoutLifecycle.currentState = Lifecycle.State.STARTED
        homeLifecycle.currentState = Lifecycle.State.RESUMED

        val firstHomePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        val secondHomePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(firstHomePlacementId)
        assertNotEquals(checkoutPlacementId, firstHomePlacementId)
        assertEquals(firstHomePlacementId, secondHomePlacementId)

        // TrackScreen on Home adopts the replaced pending reservation and emits it on the screen view.
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        val homeScreenMessages = capturedScreenMessages()
        assertEquals(1, homeScreenMessages.size)
        assertEquals(
            firstHomePlacementId,
            homeScreenMessages[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"),
        )
        NavigationScreenBridge.untrack(controllerA)
        NavigationScreenBridge.untrack(controllerB)
    }

    @Test
    fun testUnnamedNavigationDestinationTrackScreenAdoptsPlacementFirstScreenViewId() {
        autoLogPageViewEnabled = true

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val unnamedDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn(null)
            Mockito.`when`(it.label).thenReturn(null)
            Mockito.`when`(it.id).thenReturn(0)
        }
        val unnamedEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-unnamed-dest")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(unnamedDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(unnamedEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "UnnamedScreen",
                owner = unnamedEntry,
            ),
        )
        assertEquals(placementId, appStateManager.getCurrentScreenViewId())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testManualScreenOnExcludedNavRouteRestoredAfterComposeExclusionCloses() {
        autoLogPageViewEnabled = true
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-manual")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-manual",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            destinationController = controller,
        )

        val manualCheckoutId = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(manualCheckoutId)
        autoScreenTracker.onNativeManualScreenLogged("Checkout", null)
        assertEquals(manualCheckoutId, appStateManager.getCurrentScreenViewId())

        val sheetToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sheetToken)
        val sheetPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(sheetPlacementId)
        assertNotEquals(manualCheckoutId, sheetPlacementId)

        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sheetToken)
        assertEquals(manualCheckoutId, appStateManager.getCurrentScreenViewId())
        assertEquals(manualCheckoutId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testExcludedRoutePlacementAfterTtlAndComposeExclusionDoesNotLeakOntoHome() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-after-sheet")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-after-ttl")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        val homeManualId = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(homeManualId)
        autoScreenTracker.onNativeManualScreenLogged("Home", null)
        assertEquals(homeManualId, appStateManager.getCurrentScreenViewId())

        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-after-ttl",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            destinationController = controller,
        )

        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)
        assertNotEquals(homeManualId, checkoutPlacementId)

        nowMs += 3_000L

        val sheetToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sheetToken)
        val sheetPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(sheetPlacementId)
        assertNotEquals(checkoutPlacementId, sheetPlacementId)
        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sheetToken)
        assertEquals(checkoutPlacementId, appStateManager.getOrCreateScreenViewIdForPlacement())

        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-after-sheet",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            destinationController = controller,
        )

        assertEquals(homeManualId, appStateManager.getCurrentScreenViewId())
        assertEquals(homeManualId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testLeavingExcludedRouteBeforeComposeExclusionReleaseRestoresHomeAndDropsExcludedPlacement() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-nav-first")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-nav-first")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        val homeManualId = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(homeManualId)
        autoScreenTracker.onNativeManualScreenLogged("Home", null)
        assertEquals(homeManualId, appStateManager.getCurrentScreenViewId())

        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-nav-first",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            destinationController = controller,
        )

        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)
        assertNotEquals(homeManualId, checkoutPlacementId)

        nowMs += 3_000L

        val sheetToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sheetToken)

        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-nav-first",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            destinationController = controller,
        )

        val duringSheetPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(duringSheetPlacementId)
        assertNotEquals(homeManualId, duringSheetPlacementId)
        assertNotEquals(checkoutPlacementId, duringSheetPlacementId)

        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sheetToken)

        assertEquals(homeManualId, appStateManager.getCurrentScreenViewId())
        assertEquals(homeManualId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testLeavingExcludedRouteWithoutPriorHomeBeforeComposeExclusionReleaseDropsExcludedPlacement() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-no-prior")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-no-prior")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-no-prior",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            destinationController = controller,
        )

        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)

        nowMs += 3_000L

        val sheetToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sheetToken)

        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-no-prior",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            destinationController = controller,
        )

        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sheetToken)

        assertNull(appStateManager.getCurrentScreenViewId())
        val homePlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(homePlacementId)
        assertNotEquals(checkoutPlacementId, homePlacementId)
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testManualScreenDuringComposeExclusionSurvivesExcludedRouteRoundTrip() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-manual-during-sheet")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-manual-during-sheet")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        val sheetToken = Any()
        autoScreenTracker.onComposeScreenExcluded(mainActivity, sheetToken)

        val manualPromoId = appStateManager.mintOrAdoptScreenViewId()
        assertNotNull(manualPromoId)
        autoScreenTracker.onNativeManualScreenLogged("Promo", null)
        assertEquals(manualPromoId, appStateManager.getCurrentScreenViewId())

        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-checkout-manual-during-sheet",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            destinationController = controller,
        )

        val checkoutPlacementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(checkoutPlacementId)
        assertNotEquals(manualPromoId, checkoutPlacementId)

        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-manual-during-sheet",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            destinationController = controller,
        )

        assertEquals(manualPromoId, appStateManager.getCurrentScreenViewId())
        assertEquals(manualPromoId, appStateManager.getOrCreateScreenViewIdForPlacement())

        autoScreenTracker.onComposeScreenExclusionReleased(mainActivity, sheetToken)

        assertEquals(manualPromoId, appStateManager.getCurrentScreenViewId())
        assertEquals(manualPromoId, appStateManager.getOrCreateScreenViewIdForPlacement())
        NavigationScreenBridge.untrack(controller)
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
    fun testResolveWrapperRouteScreenViewIdResultDistinguishesOutcomes() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        mp.Internal().reportWrapperRoute("/screen-a", "route-known", null, hostActivity)
        val knownResult = mp.Internal().resolveWrapperRouteScreenViewIdResult("route-known")
        assertEquals(AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.RESOLVED, knownResult.status)
        assertNotNull(knownResult.screenViewId)

        // 1. Unknown routeKey with AutoLogPageView on (no manual log, not opted out) -> UNKNOWN_ROUTE_KEY.
        val unknownResult = mp.Internal().resolveWrapperRouteScreenViewIdResult("route-unknown")
        assertEquals(AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY, unknownResult.status)
        assertNull(unknownResult.screenViewId)

        // 2. Blank / null routeKey -> FALLBACK_ALLOWED.
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
            mp.Internal().resolveWrapperRouteScreenViewIdResult(null).status,
        )
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("   ").status,
        )

        // 3. Unknown routeKey with AutoLogPageView off -> FALLBACK_ALLOWED.
        autoLogPageViewEnabled = false
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-unknown").status,
        )
        autoLogPageViewEnabled = true

        // 4. Opted out -> OPTED_OUT.
        configOptedOut = true
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.OPTED_OUT,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-known").status,
        )
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.OPTED_OUT,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-unknown").status,
        )
        configOptedOut = false

        // 5. Stale session routeKey -> UNKNOWN_ROUTE_KEY.
        appStateManager.endSession()
        appStateManager.startSession()
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-known").status,
        )

        // 6. Unknown routeKey after manual logScreen -> FALLBACK_ALLOWED.
        mp.logScreen("ManualScreen")
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.FALLBACK_ALLOWED,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-unknown").status,
        )
    }

    @Test
    fun testDroppedWrapperRouteReportClearsCachedScreenViewId() {
        val hostActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)
        appStateManager.onActivityResumed(hostActivity)

        // Drop due to Compose exclusion (blocked host).
        mp.Internal().reportWrapperRoute("/home", "route-blocked", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blocked"))
        val exclusion = Any()
        autoScreenTracker.onComposeScreenExcluded(hostActivity, exclusion, null)
        mp.Internal().reportWrapperRoute("/home-blocked", "route-blocked", null, hostActivity)
        autoScreenTracker.onComposeScreenExclusionReleased(hostActivity, exclusion)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blocked"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-blocked").status,
        )

        // Drop due to blank screenName.
        mp.Internal().reportWrapperRoute("/cart", "route-blank-name", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blank-name"))
        mp.Internal().reportWrapperRoute("", "route-blank-name", null, hostActivity)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blank-name"))

        // Drop due to opted-out state.
        mp.Internal().reportWrapperRoute("/profile", "route-optout-drop", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-optout-drop"))
        configOptedOut = true
        mp.Internal().reportWrapperRoute("/profile-2", "route-optout-drop", null, hostActivity)
        configOptedOut = false
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-optout-drop"))

        // Drop due to null hostActivity via SPI: preserves a key owned by a live host, and clears an unowned key.
        mp.Internal().reportWrapperRoute("/orders", "route-null-host", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-null-host"))
        mp.Internal().reportWrapperRoute("/orders-2", "route-null-host", null, null)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-null-host"))
        val recordMethod = AutoScreenTracker::class.java.getDeclaredMethod(
            "recordWrapperRouteScreenViewIdLocked",
            String::class.java,
            String::class.java,
            android.app.Activity::class.java,
        )
        recordMethod.isAccessible = true
        recordMethod.invoke(autoScreenTracker, "route-null-unowned", "sv-unowned", null)
        assertEquals("sv-unowned", mp.Internal().resolveWrapperRouteScreenViewId("route-null-unowned"))
        mp.Internal().reportWrapperRoute("/orders-3", "route-null-unowned", null, null)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-null-unowned"))

        // Inactive other host reporting an earlier routeKey owned by the visible host (after A emits X then Y)
        // must not erase A's cached ID for X.
        val otherHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(otherHost.taskId).thenReturn(2)
        mp.Internal().reportWrapperRoute("/visible-x", "route-shared-x", null, hostActivity)
        val ownerIdX = mp.Internal().resolveWrapperRouteScreenViewId("route-shared-x")
        assertNotNull(ownerIdX)
        mp.Internal().reportWrapperRoute("/visible-y", "route-shared-y", null, hostActivity)
        mp.Internal().reportWrapperRoute("/other-host-drop", "route-shared-x", null, otherHost)
        assertEquals(ownerIdX, mp.Internal().resolveWrapperRouteScreenViewId("route-shared-x"))

        // Drop due to blank screenName clears both cache and duplicate state so the next valid report re-emits.
        mp.Internal().reportWrapperRoute("/cart", "route-blank-name", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blank-name"))
        mp.Internal().reportWrapperRoute("", "route-blank-name", null, hostActivity)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blank-name"))
        mp.Internal().reportWrapperRoute("/cart", "route-blank-name", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-blank-name"))

        // Drop due to finishing hostActivity.
        mp.Internal().reportWrapperRoute("/checkout", "route-finishing", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-finishing"))
        Mockito.`when`(hostActivity.isFinishing).thenReturn(true)
        mp.Internal().reportWrapperRoute("/checkout-2", "route-finishing", null, hostActivity)
        Mockito.`when`(hostActivity.isFinishing).thenReturn(false)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-finishing"))

        // Drop due to AutoLogPageView disabled; stays cleared when re-enabled.
        mp.Internal().reportWrapperRoute("/settings", "route-flag-off-drop", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-flag-off-drop"))
        autoLogPageViewEnabled = false
        mp.Internal().reportWrapperRoute("/settings-2", "route-flag-off-drop", null, hostActivity)
        autoLogPageViewEnabled = true
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-flag-off-drop"))

        // Drop due to manual log latch: verify the cache entry itself is removed (not just masked by the latch).
        mp.Internal().reportWrapperRoute("/account", "route-manual-drop", null, hostActivity)
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-manual-drop"))
        mp.logScreen("ManualScreen")
        mp.Internal().reportWrapperRoute("/account-2", "route-manual-drop", null, hostActivity)
        val cacheField = AutoScreenTracker::class.java.getDeclaredField("wrapperRouteScreenViewIds")
        cacheField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val cacheMap = cacheField.get(autoScreenTracker) as Map<String, *>
        assertFalse(cacheMap.containsKey("route-manual-drop"))
    }

    @Test
    fun testWrapperRouteRotationTransfersCacheOwnershipAndDropFromReplacementClearsId() {
        val cacheField = AutoScreenTracker::class.java.getDeclaredField("wrapperRouteScreenViewIds")
        cacheField.isAccessible = true
        val recordMethod = AutoScreenTracker::class.java.getDeclaredMethod(
            "recordWrapperRouteScreenViewIdLocked",
            String::class.java,
            String::class.java,
            Activity::class.java,
        )
        recordMethod.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val cacheMap = cacheField.get(autoScreenTracker) as MutableMap<String, Any>

        fun cachedOwnerOf(routeKey: String): Activity? {
            val entry = cacheMap[routeKey] ?: return null
            val ownerRefField = entry.javaClass.getDeclaredField("ownerHostRef")
            ownerRefField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val ownerRef = ownerRefField.get(entry) as? WeakReference<Activity>
            return ownerRef?.get()
        }

        fun cachedScreenViewIdOf(routeKey: String): String? {
            val entry = cacheMap[routeKey] ?: return null
            val idField = entry.javaClass.getDeclaredField("screenViewId")
            idField.isAccessible = true
            return idField.get(entry) as? String
        }

        // 1. Rotation transfers ownerHostRef to replacement; stale old-host drop preserves it;
        // replacement drop clears it even while oldHost stays strongly referenced.
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(1)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/checkout", "route-rotate-drop", mapOf("step" to "1"), oldHost)
        flushFrames()
        val originalId = mp.Internal().resolveWrapperRouteScreenViewId("route-rotate-drop")
        assertNotNull(originalId)
        assertSame(oldHost, cachedOwnerOf("route-rotate-drop"))

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(1)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        assertSame(newHost, cachedOwnerOf("route-rotate-drop"))
        assertEquals(originalId, mp.Internal().resolveWrapperRouteScreenViewId("route-rotate-drop"))

        // Late drop against destroyed oldHost must not clear newHost's transferred live entry.
        mp.Internal().reportWrapperRoute("", "route-rotate-drop", null, oldHost)
        assertEquals(originalId, mp.Internal().resolveWrapperRouteScreenViewId("route-rotate-drop"))

        // Drop against replacement newHost clears the cached ID even with oldHost still referenced.
        mp.Internal().reportWrapperRoute("", "route-rotate-drop", null, newHost)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-rotate-drop"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-rotate-drop").status,
        )
        assertNotNull(oldHost)

        // 2. Evicted or dropped cache entry is not resurrected when replacement resumes.
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/cart", "route-evicted", null, newHost)
        flushFrames()
        val evictedOriginalId = mp.Internal().resolveWrapperRouteScreenViewId("route-evicted")
        assertNotNull(evictedOriginalId)
        appStateManager.onActivityPaused(newHost)
        appStateManager.onActivityDestroyed(newHost)
        cacheMap.remove("route-evicted")

        val afterEvictHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(afterEvictHost.taskId).thenReturn(1)
        Mockito.`when`(afterEvictHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(afterEvictHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(afterEvictHost)
        flushFrames()

        assertEquals(evictedOriginalId, appStateManager.getBoundScreenViewIdForActivity(afterEvictHost))
        assertFalse(cacheMap.containsKey("route-evicted"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-evicted").status,
        )

        // 3a. Mismatched screenViewId (same owner) is not overwritten on rotation transfer.
        Mockito.`when`(afterEvictHost.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/details", "route-mismatch-id", null, afterEvictHost)
        flushFrames()
        assertNotNull(mp.Internal().resolveWrapperRouteScreenViewId("route-mismatch-id"))
        appStateManager.onActivityPaused(afterEvictHost)
        appStateManager.onActivityDestroyed(afterEvictHost)
        recordMethod.invoke(autoScreenTracker, "route-mismatch-id", "sv-other-id", afterEvictHost)

        val afterMismatchIdHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(afterMismatchIdHost.taskId).thenReturn(1)
        Mockito.`when`(afterMismatchIdHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(afterMismatchIdHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(afterMismatchIdHost)
        flushFrames()

        assertEquals("sv-other-id", cachedScreenViewIdOf("route-mismatch-id"))
        assertSame(afterEvictHost, cachedOwnerOf("route-mismatch-id"))

        // 3b. Matching screenViewId owned by another live host is not stolen on rotation transfer.
        val otherLiveHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(otherLiveHost.taskId).thenReturn(2)
        Mockito.`when`(afterMismatchIdHost.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/summary", "route-mismatch-owner", null, afterMismatchIdHost)
        flushFrames()
        val matchingId = mp.Internal().resolveWrapperRouteScreenViewId("route-mismatch-owner")!!
        appStateManager.onActivityPaused(afterMismatchIdHost)
        appStateManager.onActivityDestroyed(afterMismatchIdHost)
        recordMethod.invoke(autoScreenTracker, "route-mismatch-owner", matchingId, otherLiveHost)

        val afterMismatchOwnerHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(afterMismatchOwnerHost.taskId).thenReturn(1)
        Mockito.`when`(afterMismatchOwnerHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(afterMismatchOwnerHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(afterMismatchOwnerHost)
        flushFrames()

        assertEquals(matchingId, cachedScreenViewIdOf("route-mismatch-owner"))
        assertSame(otherLiveHost, cachedOwnerOf("route-mismatch-owner"))

        // 4. Unchanged route reported on replacement before resume preserves cache entry through handoff.
        Mockito.`when`(afterMismatchOwnerHost.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/profile", "route-pre-resume-same", null, afterMismatchOwnerHost)
        flushFrames()
        val preResumeId = mp.Internal().resolveWrapperRouteScreenViewId("route-pre-resume-same")!!
        appStateManager.onActivityPaused(afterMismatchOwnerHost)
        appStateManager.onActivityDestroyed(afterMismatchOwnerHost)

        val preResumeReplacement = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(preResumeReplacement.taskId).thenReturn(1)
        Mockito.`when`(preResumeReplacement.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(preResumeReplacement, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/profile", "route-pre-resume-same", null, preResumeReplacement)
        assertEquals(preResumeId, mp.Internal().resolveWrapperRouteScreenViewId("route-pre-resume-same"))
        appStateManager.onActivityResumed(preResumeReplacement)
        flushFrames()

        assertEquals(preResumeId, mp.Internal().resolveWrapperRouteScreenViewId("route-pre-resume-same"))
        assertSame(preResumeReplacement, cachedOwnerOf("route-pre-resume-same"))

        // 5. Different route reported before replacement resume rejects carry-over, keeps old key owner,
        // and logs a fresh ID for the new route.
        Mockito.`when`(preResumeReplacement.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/old", "route-diff-old", null, preResumeReplacement)
        flushFrames()
        val diffOldId = mp.Internal().resolveWrapperRouteScreenViewId("route-diff-old")!!
        appStateManager.onActivityPaused(preResumeReplacement)
        appStateManager.onActivityDestroyed(preResumeReplacement)

        val diffReplacement = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(diffReplacement.taskId).thenReturn(1)
        Mockito.`when`(diffReplacement.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(diffReplacement, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/new", "route-diff-new", null, diffReplacement)
        appStateManager.onActivityResumed(diffReplacement)
        flushFrames()

        assertSame(preResumeReplacement, cachedOwnerOf("route-diff-old"))
        val diffNewId = appStateManager.getBoundScreenViewIdForActivity(diffReplacement)
        assertNotNull(diffNewId)
        assertNotEquals(diffOldId, diffNewId)
        assertEquals(diffNewId, mp.Internal().resolveWrapperRouteScreenViewId("route-diff-new"))

        // 6. Destroyed host reporting a different key before replacement reports the original route
        // preserves the original cached ID through handoff.
        Mockito.`when`(diffReplacement.isChangingConfigurations).thenReturn(true)
        mp.Internal().reportWrapperRoute("/orig", "route-orig-after-change", null, diffReplacement)
        flushFrames()
        val origAfterChangeId = mp.Internal().resolveWrapperRouteScreenViewId("route-orig-after-change")!!
        appStateManager.onActivityPaused(diffReplacement)
        appStateManager.onActivityDestroyed(diffReplacement)
        mp.Internal().reportWrapperRoute("/temp", "route-temp-key", null, diffReplacement)

        val restoredOrigReplacement = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(restoredOrigReplacement.taskId).thenReturn(1)
        Mockito.`when`(restoredOrigReplacement.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(restoredOrigReplacement, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/orig", "route-orig-after-change", null, restoredOrigReplacement)
        assertEquals(origAfterChangeId, mp.Internal().resolveWrapperRouteScreenViewId("route-orig-after-change"))
        appStateManager.onActivityResumed(restoredOrigReplacement)
        flushFrames()

        assertEquals(origAfterChangeId, mp.Internal().resolveWrapperRouteScreenViewId("route-orig-after-change"))
        assertSame(restoredOrigReplacement, cachedOwnerOf("route-orig-after-change"))
    }

    @Test
    fun testDroppedWrapperRouteClearsEntryWithDestroyedOrFinishingOwner() {
        val destroyedOwner = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(destroyedOwner.taskId).thenReturn(1)
        Mockito.`when`(destroyedOwner.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityResumed(destroyedOwner)
        mp.Internal().reportWrapperRoute("/dead", "route-dead-owner", null, destroyedOwner)
        flushFrames()
        val deadOwnerId = mp.Internal().resolveWrapperRouteScreenViewId("route-dead-owner")
        assertNotNull(deadOwnerId)
        appStateManager.onActivityPaused(destroyedOwner)
        appStateManager.onActivityDestroyed(destroyedOwner)

        // Ignored hostless report keeps a destroyed owner's cached ID intact.
        mp.Internal().reportWrapperRoute("/ignored", "route-dead-owner", null, null)
        assertEquals(deadOwnerId, mp.Internal().resolveWrapperRouteScreenViewId("route-dead-owner"))

        val inactiveHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(inactiveHost.taskId).thenReturn(4)
        // Ignored nonblank report from an inactive host keeps a destroyed owner's cached ID intact.
        mp.Internal().reportWrapperRoute("/ignored", "route-dead-owner", null, inactiveHost)
        assertEquals(deadOwnerId, mp.Internal().resolveWrapperRouteScreenViewId("route-dead-owner"))

        val otherHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(otherHost.taskId).thenReturn(2)
        appStateManager.onActivityResumed(otherHost)
        mp.Internal().reportWrapperRoute("", "route-dead-owner", null, otherHost)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-dead-owner"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-dead-owner").status,
        )
        assertNotNull(destroyedOwner)

        val finishingOwner = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(finishingOwner.taskId).thenReturn(3)
        appStateManager.onActivityPaused(otherHost)
        appStateManager.onActivityResumed(finishingOwner)
        mp.Internal().reportWrapperRoute("/finishing", "route-finishing-owner", null, finishingOwner)
        flushFrames()
        val finishingId = mp.Internal().resolveWrapperRouteScreenViewId("route-finishing-owner")
        assertNotNull(finishingId)
        Mockito.`when`(finishingOwner.isFinishing).thenReturn(true)
        // Ignored hostless report keeps a finishing owner's cached ID intact.
        mp.Internal().reportWrapperRoute("/ignored", "route-finishing-owner", null, null)
        assertEquals(finishingId, mp.Internal().resolveWrapperRouteScreenViewId("route-finishing-owner"))
        // Ignored nonblank report from an inactive host keeps a finishing owner's cached ID intact.
        mp.Internal().reportWrapperRoute("/ignored", "route-finishing-owner", null, otherHost)
        assertEquals(finishingId, mp.Internal().resolveWrapperRouteScreenViewId("route-finishing-owner"))
        mp.Internal().reportWrapperRoute("", "route-finishing-owner", null, otherHost)
        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-finishing-owner"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-finishing-owner").status,
        )
        assertNotNull(finishingOwner)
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
    fun testWrapperContextInvalidatedClearsPendingConfigChangeAndPreventsPreviousPageCarryOver() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(71)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cart", "route-cart", null, oldHost)
        flushFrames()
        val oldCartId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(oldCartId)
        assertEquals(oldCartId, mp.Internal().resolveWrapperRouteScreenViewId("route-cart"))

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)
        mp.Internal().clearWrapperRouteState(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(71)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-cart"))
        assertEquals(
            AutoScreenTracker.WrapperRouteScreenViewIdResult.Status.UNKNOWN_ROUTE_KEY,
            mp.Internal().resolveWrapperRouteScreenViewIdResult("route-cart").status,
        )
        assertNotEquals(oldCartId, appStateManager.getBoundScreenViewIdForActivity(newHost))
        val pendingField = AutoScreenTracker::class.java.getDeclaredField("pendingConfigChangeVisit").apply { isAccessible = true }
        assertNull(pendingField.get(autoScreenTracker))

        mp.Internal().reportWrapperRoute("/home", "route-home", null, newHost)
        flushFrames()
        val homeId = appStateManager.getBoundScreenViewIdForActivity(newHost)
        assertNotNull(homeId)
        assertNotEquals(oldCartId, homeId)
        assertEquals(homeId, mp.Internal().resolveWrapperRouteScreenViewId("route-home"))
    }

    @Test
    fun testWrapperContextInvalidatedClearsCurrentHostStateWithoutRecreationAndPreservesForeignLiveHost() {
        val otherHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(otherHost.taskId).thenReturn(72)
        appStateManager.onActivityResumed(otherHost)
        mp.Internal().reportWrapperRoute("/other", "route-other", null, otherHost)
        flushFrames()
        val otherId = mp.Internal().resolveWrapperRouteScreenViewId("route-other")
        assertNotNull(otherId)

        val rnHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(rnHost.taskId).thenReturn(73)
        appStateManager.onActivityResumed(rnHost)
        mp.Internal().reportWrapperRoute("/home", "route-home-reload", null, rnHost)
        flushFrames()
        val oldHomeId = appStateManager.getBoundScreenViewIdForActivity(rnHost)
        assertNotNull(oldHomeId)

        mp.Internal().clearWrapperRouteState(rnHost)

        assertNull(mp.Internal().resolveWrapperRouteScreenViewId("route-home-reload"))
        assertNull(appStateManager.getBoundScreenViewIdForActivity(rnHost))
        assertEquals(otherId, mp.Internal().resolveWrapperRouteScreenViewId("route-other"))

        mp.Internal().reportWrapperRoute("/home", "route-home-reload", null, rnHost)
        flushFrames()
        val newHomeId = appStateManager.getBoundScreenViewIdForActivity(rnHost)
        assertNotNull(newHomeId)
        assertNotEquals(oldHomeId, newHomeId)
        assertEquals(newHomeId, mp.Internal().resolveWrapperRouteScreenViewId("route-home-reload"))
    }

    @Test
    fun testWrapperContextInvalidatedPreservesPlainNativeVisitNullHostAndRotatingForeignOwner() {
        // 1. Null host is a no-op and preserves pending wrapper rotation state.
        val rotatingHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(rotatingHost.taskId).thenReturn(75)
        Mockito.`when`(rotatingHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(rotatingHost)
        mp.Internal().reportWrapperRoute("/shared-rot", "route-shared-rot", null, rotatingHost)
        flushFrames()
        val rotatingId = mp.Internal().resolveWrapperRouteScreenViewId("route-shared-rot")
        assertNotNull(rotatingId)

        appStateManager.onActivityPaused(rotatingHost)
        appStateManager.onActivityDestroyed(rotatingHost)
        mp.Internal().clearWrapperRouteState(null)
        assertEquals(rotatingId, mp.Internal().resolveWrapperRouteScreenViewId("route-shared-rot"))

        // 2. Non-recreated same-class Activity in same task does not clear foreign pending wrapper rotation.
        val unrelatedSameClassHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(unrelatedSameClassHost.taskId).thenReturn(75)
        mp.Internal().clearWrapperRouteState(unrelatedSameClassHost)
        assertEquals(rotatingId, mp.Internal().resolveWrapperRouteScreenViewId("route-shared-rot"))

        // 3. Invalidating a host that never reported a wrapper route preserves its plain native visit binding.
        val plainNativeHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(plainNativeHost.taskId).thenReturn(76)
        appStateManager.onActivityResumed(plainNativeHost)
        flushFrames()
        val nativeId = appStateManager.getBoundScreenViewIdForActivity(plainNativeHost)
        assertNotNull(nativeId)
        mp.Internal().clearWrapperRouteState(plainNativeHost)
        assertEquals(nativeId, appStateManager.getBoundScreenViewIdForActivity(plainNativeHost))
    }

    @Test
    fun testWrapperContextInvalidatedProtectsRotatingNewerOwnerWithSameRouteKey() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(77)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/dup", "route-dup", null, oldHost)
        flushFrames()

        val newerHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newerHost.taskId).thenReturn(78)
        Mockito.`when`(newerHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(newerHost)
        mp.Internal().reportWrapperRoute("/dup", "route-dup", null, newerHost)
        flushFrames()
        val newerId = mp.Internal().resolveWrapperRouteScreenViewId("route-dup")
        assertNotNull(newerId)

        appStateManager.onActivityPaused(newerHost)
        appStateManager.onActivityDestroyed(newerHost)

        // Clearing oldHost must not delete newerHost's pending rotation cache entry for the same routeKey.
        mp.Internal().clearWrapperRouteState(oldHost)
        assertEquals(newerId, mp.Internal().resolveWrapperRouteScreenViewId("route-dup"))
    }

    @Test
    fun testWrapperRouteRotationWithChangedRouteBeforeResumeDoesNotSeedPreviousEmittedId() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(74)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cart", "route-cart-before", null, oldHost)
        flushFrames()
        val oldCartId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(oldCartId)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(74)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/home", "route-home-after", null, newHost)
        appStateManager.onActivityResumed(newHost)

        val pendingField = AutoScreenTracker::class.java.getDeclaredField("pendingConfigChangeVisit").apply { isAccessible = true }
        assertNull(pendingField.get(autoScreenTracker))

        val routesField = AutoScreenTracker::class.java.getDeclaredField("wrapperHostRoutes").apply { isAccessible = true }
        val routes = routesField.get(autoScreenTracker) as List<*>
        val newEntry = routes.first { entry ->
            val ref = entry!!.javaClass.getDeclaredField("activityRef").apply { isAccessible = true }.get(entry) as java.lang.ref.WeakReference<*>
            ref.get() === newHost
        }
        val lastEmittedId = newEntry!!.javaClass.getDeclaredField("lastEmittedScreenViewId").apply { isAccessible = true }.get(newEntry)
        val immediateNewHomeId = appStateManager.getBoundScreenViewIdForActivity(newHost)
        assertNotNull(immediateNewHomeId)
        assertNotEquals(oldCartId, immediateNewHomeId)
        assertEquals(immediateNewHomeId, lastEmittedId)

        flushFrames()
        val newHomeId = appStateManager.getBoundScreenViewIdForActivity(newHost)
        assertNotNull(newHomeId)
        assertNotEquals(oldCartId, newHomeId)
        assertEquals(newHomeId, mp.Internal().resolveWrapperRouteScreenViewId("route-home-after"))
    }

    @Test
    fun testWrapperRouteRotationWithExcludedChangedRouteBeforeResumeLeavesLastEmittedNull() {
        AutoScreenSkipList.excludeRoutes("/excluded-after")
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(74)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cart", "route-cart-before-excl", null, oldHost)
        flushFrames()
        val oldCartId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(oldCartId)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(74)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/excluded-after", "route-excluded-after", null, newHost)
        appStateManager.onActivityResumed(newHost)

        val pendingField = AutoScreenTracker::class.java.getDeclaredField("pendingConfigChangeVisit").apply { isAccessible = true }
        assertNull(pendingField.get(autoScreenTracker))

        val routesField = AutoScreenTracker::class.java.getDeclaredField("wrapperHostRoutes").apply { isAccessible = true }
        val routes = routesField.get(autoScreenTracker) as List<*>
        val newEntry = routes.first { entry ->
            val ref = entry!!.javaClass.getDeclaredField("activityRef").apply { isAccessible = true }.get(entry) as java.lang.ref.WeakReference<*>
            ref.get() === newHost
        }
        val lastEmittedId = newEntry!!.javaClass.getDeclaredField("lastEmittedScreenViewId").apply { isAccessible = true }.get(newEntry)
        assertNull(lastEmittedId)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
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

    @Test
    fun testWrapperHostSkipsSecondPageViewAfterSkippedInterstitialReturn() {
        val wrapperHost = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(wrapperHost.taskId).thenReturn(1)
        val browserActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(browserActivity.taskId).thenReturn(1)
        val browserComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(browserComponent.className).thenReturn("com.proyecto26.inappbrowser.SampleBrowserActivity")
        Mockito.`when`(browserActivity.componentName).thenReturn(browserComponent)
        assertTrue(AutoScreenSkipList.isWrapperHostActivity(wrapperHost))
        assertTrue(AutoScreenSkipList.shouldSkipActivity(browserActivity))
        assertFalse(appStateManager.isOverlayActivity(browserActivity))

        appStateManager.onActivityResumed(wrapperHost)
        mp.Internal().reportWrapperRoute("/home", "/home", mapOf("tab" to "feed"), wrapperHost)
        flushFrames()
        val visitId = appStateManager.getBoundScreenViewIdForActivity(wrapperHost)
        assertNotNull(visitId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(wrapperHost)
        appStateManager.onActivityResumed(browserActivity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(browserActivity)
        appStateManager.onActivityDestroyed(browserActivity)
        appStateManager.onActivityResumed(wrapperHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(visitId, appStateManager.getBoundScreenViewIdForActivity(wrapperHost))
        assertEquals(visitId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testWrapperHostLogsNewRouteAfterSkippedInterstitialWhenRouteChanges() {
        val wrapperHost = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(wrapperHost.taskId).thenReturn(1)
        val browserActivity = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(browserActivity.taskId).thenReturn(1)
        val browserComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(browserComponent.className).thenReturn("com.proyecto26.inappbrowser.SampleBrowserActivity")
        Mockito.`when`(browserActivity.componentName).thenReturn(browserComponent)

        appStateManager.onActivityResumed(wrapperHost)
        mp.Internal().reportWrapperRoute("/home", "/home", mapOf("tab" to "feed"), wrapperHost)
        flushFrames()
        val visitId = appStateManager.getBoundScreenViewIdForActivity(wrapperHost)
        assertNotNull(visitId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(wrapperHost)
        appStateManager.onActivityResumed(browserActivity)
        flushFrames()
        mp.Internal().reportWrapperRoute("/details", "/details", null, wrapperHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(browserActivity)
        appStateManager.onActivityDestroyed(browserActivity)
        appStateManager.onActivityResumed(wrapperHost)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("/details", msgs[1].optString(MessageKey.NAME))
        val newVisitId = appStateManager.getBoundScreenViewIdForActivity(wrapperHost)
        assertNotNull(newVisitId)
        assertNotEquals(visitId, newVisitId)
    }

    @Test
    fun testFlagOffPoppingExcludedRouteDoesNotLogExcludedDestinationsOwnTrackScreen() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-back-target")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-excluded-checkout")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-excluded-checkout",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-excluded-checkout",
            destinationController = controller,
        )
        val checkoutClaimToken = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = checkoutClaimToken,
                screenName = "Checkout",
                owner = checkoutEntry,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // Pop back to Home (which has no TrackScreen) while Checkout's rejected claim is still mounted.
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-back-target",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-home-back-target",
            destinationController = controller,
        )
        flushMainThread()

        assertEquals(0, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        // Also verify that if Home had a mounted TrackScreen under an excluded Checkout that called TrackScreen,
        // popping back to Home re-logs Home and never Checkout.
        autoScreenTracker.onComposeScreenReleased(mainActivity, checkoutClaimToken)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)

        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(homeEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-excluded-checkout",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-excluded-checkout",
            destinationController = controller,
        )
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Checkout",
                owner = checkoutEntry,
            ),
        )

        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-back-target",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-home-back-target",
            destinationController = controller,
        )
        flushMainThread()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("Home", msgs[1].optString(MessageKey.NAME))
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testTrackScreenRegisteredUnderExcludedComposeDialogLogsWhenDialogCloses() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-under-dialog")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.STARTED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-excluded-dialog")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-excluded-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-excluded-dialog",
            destinationController = controller,
        )

        // Home's TrackScreen registers while covered by the excluded dialog (e.g. after a rotation).
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // Dialog's own TrackScreen is also rejected and marked as owned by the excluded route.
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Checkout",
                owner = checkoutEntry,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // Pausing and resuming while the excluded dialog is still open must not log Home.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushMainThread()
        assertEquals(0, capturedScreenMessages().size)

        // Closing the dialog re-evaluates and logs Home (never Checkout) and binds its screen_view_id.
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-under-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-home-under-dialog",
            destinationController = controller,
        )
        flushMainThread()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("Home", msgs[0].optString(MessageKey.NAME))
        assertNotNull(appStateManager.getCurrentScreenViewId())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testRedispatchingCurrentExcludedRoutePreservesPlacementAndManualBindings() {
        assertRedispatchingCurrentExcludedRoutePreservesBindings(
            flagEnabled = true,
            setManualLatchBeforeEntry = false,
            includeManualLogOnExcludedRoute = true,
        )
    }

    @Test
    fun testRedispatchingCurrentExcludedRoutePreservesPlacementAndManualBindingsWithFlagOff() {
        assertRedispatchingCurrentExcludedRoutePreservesBindings(
            flagEnabled = false,
            setManualLatchBeforeEntry = false,
            includeManualLogOnExcludedRoute = true,
        )
    }

    @Test
    fun testRedispatchingCurrentExcludedRoutePreservesPlacementAndManualBindingsWithManualLatchBeforeEntry() {
        assertRedispatchingCurrentExcludedRoutePreservesBindings(
            flagEnabled = true,
            setManualLatchBeforeEntry = true,
            includeManualLogOnExcludedRoute = true,
        )
    }

    @Test
    fun testRedispatchingCurrentExcludedRoutePlacementOnlyPreservesBindingWithFlagOff() {
        assertRedispatchingCurrentExcludedRoutePreservesBindings(
            flagEnabled = false,
            setManualLatchBeforeEntry = false,
            includeManualLogOnExcludedRoute = false,
        )
    }

    @Test
    fun testRedispatchingCurrentExcludedRoutePlacementOnlyPreservesBindingWithManualLatchBeforeEntry() {
        assertRedispatchingCurrentExcludedRoutePreservesBindings(
            flagEnabled = true,
            setManualLatchBeforeEntry = true,
            includeManualLogOnExcludedRoute = false,
        )
    }

    private fun assertRedispatchingCurrentExcludedRoutePreservesBindings(
        flagEnabled: Boolean,
        setManualLatchBeforeEntry: Boolean,
        includeManualLogOnExcludedRoute: Boolean,
    ) {
        autoLogPageViewEnabled = flagEnabled
        MParticle.Navigation.excludeRoutes("checkout")

        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-before-excluded")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-checkout-single-top")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        if (setManualLatchBeforeEntry) {
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        } else {
            Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        }

        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(controller)
        Mockito.verify(controller).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        val listener = listenerCaptor.value

        appStateManager.onActivityResumed(mainActivity)
        var priorManualId: String? = null
        if (setManualLatchBeforeEntry) {
            mp.logScreen("Home")
            priorManualId = appStateManager.getCurrentScreenViewId()
            assertNotNull(priorManualId)
            nowMs += 3_000L
            Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        }
        listener.onDestinationChanged(controller, checkoutDest, null)

        // Placement-minted binding on the excluded route survives a singleTop re-dispatch of the same entry.
        val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(placementId)
        if (priorManualId != null) {
            assertNotEquals(priorManualId, placementId)
        }
        listener.onDestinationChanged(controller, checkoutDest, null)
        assertEquals(placementId, appStateManager.getCurrentScreenViewId())
        assertEquals(placementId, appStateManager.getOrCreateScreenViewIdForPlacement())

        if (includeManualLogOnExcludedRoute) {
            // Manual logScreen binding on the excluded route also survives a singleTop re-dispatch of the same entry.
            nowMs += 3_000L
            mp.logScreen("Checkout")
            val manualId = appStateManager.getCurrentScreenViewId()
            assertNotNull(manualId)
            assertNotEquals(placementId, manualId)
            listener.onDestinationChanged(controller, checkoutDest, null)
            assertEquals(manualId, appStateManager.getCurrentScreenViewId())
            assertEquals(manualId, appStateManager.getOrCreateScreenViewIdForPlacement())
        }

        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testTrackScreenRegisteredUnderExcludedDialogFragmentLogsWhenDialogCloses() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("checkout")

        val homeViewOwner = FakeFragmentViewOwner()
        val dialogViewOwner = FakeFragmentViewOwner()
        val homeFragment = FakeDestinationFragment(tag = "entry-home-under-dialog-fragment", viewOwner = homeViewOwner)
        val dialogFragment = FakeDestinationFragment(tag = "entry-excluded-dialog-fragment", viewOwner = dialogViewOwner)
        val controller = Mockito.mock(NavController::class.java)
        val host = FakeNavHostFragment(
            controller = controller,
            childManager = FakeFragmentManager(
                fragments = listOf(homeFragment, dialogFragment),
                primary = homeFragment,
            ),
        )
        val rootManager = FakeFragmentManager(fragments = listOf(host), primary = host)
        val mainActivity = Mockito.mock(FakeMultiHostFragmentActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(rootManager)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val homeDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("home")
        }
        val checkoutDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("checkout")
        }
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-home-under-dialog-fragment")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.STARTED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-excluded-dialog-fragment")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(homeEntry)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout",
            destinationIdentity = "entry-excluded-dialog-fragment",
            controllerId = System.identityHashCode(controller),
            destinationOwner = checkoutEntry,
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-excluded-dialog-fragment",
            destinationController = controller,
            isDialogDestination = true,
        )

        // Covered Home Fragment's TrackScreen registers while the excluded DialogFragment is open.
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = homeViewOwner,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // DialogFragment's own TrackScreen is also rejected and marked as owned by the excluded route.
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Checkout",
                owner = dialogViewOwner,
            ),
        )
        assertEquals(0, capturedScreenMessages().size)

        // Pausing and resuming while the excluded DialogFragment is still open must not log Home.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushMainThread()
        assertEquals(0, capturedScreenMessages().size)

        // Closing the DialogFragment re-evaluates and logs Home (never Checkout) and binds its screen_view_id.
        Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-under-dialog-fragment",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-home-under-dialog-fragment",
            destinationController = controller,
            isDialogDestination = false,
        )
        flushMainThread()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("Home", msgs[0].optString(MessageKey.NAME))
        assertNotNull(appStateManager.getCurrentScreenViewId())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testExcludedSameClassDialogOpeningAsyncDoesNotDropLowerDialogTrackScreen() {
        autoLogPageViewEnabled = false
        MParticle.Navigation.excludeRoutes("excluded_sheet")

        val lowerViewOwner = FakeFragmentViewOwner()
        val upperViewOwner = FakeFragmentViewOwner()
        val lowerDialogFragment = FakeDestinationFragment(tag = "entry-filters-dialog", viewOwner = lowerViewOwner)
        val upperDialogFragment = FakeDestinationFragment(tag = "entry-excluded-dialog", viewOwner = upperViewOwner)
        val dialogFragments = mutableListOf<Any>(lowerDialogFragment)
        val controller = Mockito.mock(NavController::class.java)
        val host = FakeNavHostFragment(
            controller = controller,
            childManager = FakeFragmentManager(
                fragments = dialogFragments,
                primary = null,
            ),
        )
        val rootManager = FakeFragmentManager(fragments = listOf(host), primary = host)
        val mainActivity = Mockito.mock(FakeMultiHostFragmentActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(1)
        Mockito.`when`(mainActivity.getSupportFragmentManager()).thenReturn(rootManager)
        Mockito.`when`(controller.context).thenReturn(mainActivity)

        val filtersDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("filters")
        }
        val excludedDest = Mockito.mock(NavDestination::class.java).also {
            Mockito.`when`(it.route).thenReturn("excluded_sheet")
        }
        val filtersEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-filters-dialog")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        val excludedEntry = Mockito.mock(NavBackStackEntry::class.java).also {
            Mockito.`when`(it.id).thenReturn("entry-excluded-dialog")
            val lifecycle = LifecycleRegistry.createUnsafe(it)
            lifecycle.currentState = Lifecycle.State.RESUMED
            Mockito.`when`(it.lifecycle).thenReturn(lifecycle)
        }
        Mockito.`when`(controller.currentDestination).thenReturn(filtersDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(filtersEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)

        NavigationScreenBridge.track(controller)
        appStateManager.onActivityResumed(mainActivity)

        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "Filters",
                owner = lowerViewOwner,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("Filters", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // Destination listener fires synchronously while DialogFragment.show() has not yet added upperDialogFragment.
        Mockito.`when`(controller.currentDestination).thenReturn(excludedDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(excludedEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(filtersEntry)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "excluded_sheet",
            destinationIdentity = "entry-excluded-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = excludedEntry,
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-excluded-dialog",
            destinationController = controller,
            destinationClassName = FakeDestinationFragment::class.java.name,
            isDialogDestination = true,
        )

        // Once the upper DialogFragment commits, its own TrackScreen is rejected and marked as owned by the excluded route.
        dialogFragments.add(upperDialogFragment)
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = Any(),
                screenName = "ExcludedSheet",
                owner = upperViewOwner,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)

        // Resuming while the excluded dialog is still visible must not re-log Filters.
        appStateManager.onActivityPaused(mainActivity)
        appStateManager.onActivityResumed(mainActivity)
        flushMainThread()
        assertEquals(1, capturedScreenMessages().size)

        // Closing the excluded dialog re-evaluates and re-logs Filters (never ExcludedSheet).
        dialogFragments.remove(upperDialogFragment)
        Mockito.`when`(controller.currentDestination).thenReturn(filtersDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(filtersEntry)
        Mockito.`when`(controller.previousBackStackEntry).thenReturn(null)
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "filters",
            destinationIdentity = "entry-filters-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = filtersEntry,
            requiresExactDestinationOwner = false,
            destinationEntryId = "entry-filters-dialog",
            destinationController = controller,
            destinationClassName = FakeDestinationFragment::class.java.name,
            isDialogDestination = true,
        )
        flushMainThread()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("Filters", msgs[0].optString(MessageKey.NAME))
        assertEquals("Filters", msgs[1].optString(MessageKey.NAME))
        assertNotNull(appStateManager.getCurrentScreenViewId())
        NavigationScreenBridge.untrack(controller)
    }

    @Test
    fun testWrapperRouteRotationSuppressedDestinationDoesNotReplayWrapperRoute() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(41)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(oldHost)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("cart")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-suppressed-rot-1")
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
            mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeCartSuppressed").build())
            flushFrames()
            assertEquals(2, capturedScreenMessages().size)

            appStateManager.onActivityPaused(oldHost)
            appStateManager.onActivityDestroyed(oldHost)
            NavigationScreenBridge.untrack(oldController)

            AutoScreenSkipList.excludeRoutes("excluded_dest")
            val newHost = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(newHost.taskId).thenReturn(41)
            Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)

            val newController = Mockito.mock(NavController::class.java)
            Mockito.`when`(newController.context).thenReturn(newHost)
            val newDest = Mockito.mock(NavDestination::class.java)
            Mockito.`when`(newDest.route).thenReturn("excluded_dest")
            val newLifecycle = Mockito.mock(Lifecycle::class.java)
            Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
            val newEntry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(newEntry.id).thenReturn("entry-suppressed-dest")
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
                assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            } finally {
                NavigationScreenBridge.untrack(newController)
            }
        } finally {
            NavigationScreenBridge.untrack(oldController)
        }
    }

    @Test
    fun testWrapperRouteDoubleRotationDuringLateBridgeCarryOverPreservesBridgeVisit() {
        val host1 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(host1.taskId).thenReturn(42)
        Mockito.`when`(host1.isChangingConfigurations).thenReturn(true)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(host1)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("cart")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-double-1")
        val oldOwner: LifecycleOwner = oldEntry
        Mockito.`when`(oldOwner.lifecycle).thenReturn(oldLifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(oldDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(oldEntry)

        appStateManager.onActivityResumed(host1)
        mp.Internal().reportWrapperRoute("/cached-wrapper", "/cached-wrapper", null, host1)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        NavigationScreenBridge.track(oldController)
        try {
            mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeDoubleRotate").build())
            flushFrames()
            val bridgeId = appStateManager.getBoundScreenViewIdForActivity(host1)
            assertNotNull(bridgeId)
            assertEquals(2, capturedScreenMessages().size)

            appStateManager.onActivityPaused(host1)
            appStateManager.onActivityDestroyed(host1)
            NavigationScreenBridge.untrack(oldController)

            val host2 = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(host2.taskId).thenReturn(42)
            Mockito.`when`(host2.isChangingConfigurations).thenReturn(true)
            appStateManager.onActivityCreated(host2, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(host2)
            appStateManager.onActivityPaused(host2)
            appStateManager.onActivityDestroyed(host2)

            val host3 = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(host3.taskId).thenReturn(42)
            Mockito.`when`(host3.isChangingConfigurations).thenReturn(false)

            val newController = Mockito.mock(NavController::class.java)
            Mockito.`when`(newController.context).thenReturn(host3)
            val newDest = Mockito.mock(NavDestination::class.java)
            Mockito.`when`(newDest.route).thenReturn("cart")
            val newLifecycle = Mockito.mock(Lifecycle::class.java)
            Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
            val newEntry = Mockito.mock(NavBackStackEntry::class.java)
            Mockito.`when`(newEntry.id).thenReturn("entry-double-1")
            val newOwner: LifecycleOwner = newEntry
            Mockito.`when`(newOwner.lifecycle).thenReturn(newLifecycle)
            Mockito.`when`(newController.currentDestination).thenReturn(newDest)
            Mockito.`when`(newController.currentBackStackEntry).thenReturn(newEntry)

            NavigationScreenBridge.track(newController)
            try {
                appStateManager.onActivityCreated(host3, Mockito.mock(Bundle::class.java))
                appStateManager.onActivityResumed(host3)
                flushFrames()

                assertEquals(2, capturedScreenMessages().size)
                assertEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(host3))
            } finally {
                NavigationScreenBridge.untrack(newController)
            }
        } finally {
            NavigationScreenBridge.untrack(oldController)
        }
    }

    @Test
    fun testWrapperRouteRotationChangedPreResumeReportOverridesDestinationlessBridgeVisit() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(43)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-rotate", "/before-rotate", mapOf("step" to "1"), oldHost)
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
        Mockito.`when`(newHost.taskId).thenReturn(43)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        mp.Internal().reportWrapperRoute("/after-rotate", "/after-rotate", mapOf("step" to "2"), newHost)
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("/after-rotate", msgs.last().optString(MessageKey.NAME))
        assertEquals("2", msgs.last().optJSONObject(MessageKey.ATTRIBUTES)?.optString("step"))
        assertNotEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
    }

    @Test
    fun testWrapperRouteReportAgainstDestroyedRotatingHostUpdatesReplacement() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(44)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-rotate", "/before-rotate", mapOf("step" to "1"), oldHost)
        flushFrames()
        val oldId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(oldId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        mp.Internal().reportWrapperRoute("/after-rotate", "/after-rotate", mapOf("step" to "2"), oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(44)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("/after-rotate", msgs[1].optString(MessageKey.NAME))
        assertEquals("2", msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("step"))
        val newId = appStateManager.getBoundScreenViewIdForActivity(newHost)
        assertNotNull(newId)
        assertNotEquals(oldId, newId)

        // Reports against a finishing destroyed host must still be dropped.
        Mockito.`when`(newHost.isFinishing).thenReturn(true)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(newHost)
        appStateManager.onActivityDestroyed(newHost)
        mp.Internal().reportWrapperRoute("/finishing-drop", "/finishing-drop", null, newHost)
        val afterFinish = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(afterFinish.taskId).thenReturn(44)
        Mockito.`when`(afterFinish.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(afterFinish, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(afterFinish)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
    }

    @Test
    fun testTwoResumedNavHostsHostBPlacementDuringSettleWindowAdoptsHostBId() {
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(45)
        appStateManager.onActivityResumed(mainActivity)

        val controllerA = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(mainActivity)
        val destA = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(destA.route).thenReturn("route/a")
        val lifecycleA = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycleA.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-a")
        val ownerA: LifecycleOwner = entryA
        Mockito.`when`(ownerA.lifecycle).thenReturn(lifecycleA)
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)

        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerB.context).thenReturn(mainActivity)
        val destB = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(destB.route).thenReturn("route/b")
        val lifecycleB = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycleB.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entryB = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryB.id).thenReturn("entry-b")
        val ownerB: LifecycleOwner = entryB
        Mockito.`when`(ownerB.lifecycle).thenReturn(lifecycleB)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        NavigationScreenBridge.track(controllerA)
        try {
            flushFrames()
            assertEquals(1, capturedScreenMessages().size)
            assertEquals("route/a", capturedScreenMessages()[0].optString(MessageKey.NAME))

            NavigationScreenBridge.track(controllerB)
            try {
                // Capture listener behavior: mock NavController does not fire addOnDestinationChangedListener automatically.
                val controllerBId = System.identityHashCode(controllerB)
                autoScreenTracker.onNavigationDestinationChanged(
                    activity = mainActivity,
                    screenName = "route/b",
                    destinationIdentity = "entry-b",
                    controllerId = controllerBId,
                    destinationOwner = entryB,
                    requiresExactDestinationOwner = true,
                )
                // During host B's settle window, placement must belong to host B, not host A.
                val placementId = appStateManager.getOrCreateScreenViewIdForPlacement()
                assertNotNull(placementId)
                assertEquals(
                    controllerBId,
                    appStateManager.peekPendingScreenViewIdOwnerForActivity(mainActivity)?.controllerId,
                )
                flushFrames()

                val msgs = capturedScreenMessages()
                assertEquals(2, msgs.size)
                assertEquals("route/b", msgs[1].optString(MessageKey.NAME))
                val routeBId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
                assertEquals(placementId, routeBId)
                assertEquals(placementId, appStateManager.getBoundScreenViewIdForActivity(mainActivity))
            } finally {
                NavigationScreenBridge.untrack(controllerB)
            }
        } finally {
            NavigationScreenBridge.untrack(controllerA)
        }
    }

    @Test
    fun testFlagOnClosingDialogLogsMountedTrackScreenNameNotRouteName() {
        autoLogPageViewEnabled = true
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(46)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val homeEntry = FakeBackStackEntry()
        val dialogEntry = FakeBackStackEntry()

        val homeClaimToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = homeClaimToken,
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("Home", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // 1. Non-excluded dialog opens and closes back to mounted TrackScreen.
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "confirm_dialog",
            destinationIdentity = "entry-confirm-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = dialogEntry,
            requiresExactDestinationOwner = true,
            isDialogDestination = true,
        )
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("confirm_dialog", capturedScreenMessages()[1].optString(MessageKey.NAME))

        var onLoggedCalled = false
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            onLogged = { onLoggedCalled = true },
        )
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("Home", msgs[2].optString(MessageKey.NAME))
        assertNull(msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY)?.takeIf { it.isNotEmpty() })
        assertTrue(onLoggedCalled)

        // 2. Excluded dialog opens and closes back to mounted TrackScreen.
        AutoScreenSkipList.excludeRoutes("checkout_dialog")
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "checkout_dialog",
            destinationIdentity = "entry-checkout-dialog",
            controllerId = System.identityHashCode(controller),
            destinationOwner = dialogEntry,
            requiresExactDestinationOwner = true,
            isDialogDestination = true,
        )
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)

        var onLoggedAfterExcluded = false
        autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            onLogged = { onLoggedAfterExcluded = true },
        )
        flushFrames()

        val msgsAfterExcluded = capturedScreenMessages()
        assertEquals(4, msgsAfterExcluded.size)
        assertEquals("Home", msgsAfterExcluded[3].optString(MessageKey.NAME))
        assertNull(
            msgsAfterExcluded[3].optJSONObject(MessageKey.ATTRIBUTES)?.optString(AutoScreenTracker.IS_AUTO_PAGE_VIEW_KEY)?.takeIf { it.isNotEmpty() },
        )
        assertTrue(onLoggedAfterExcluded)
    }

    @Test
    fun testFlagOnExcludedRouteMarksOwnedClaimAndDoesNotLogAfterPop() {
        autoLogPageViewEnabled = true
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(47)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val checkoutDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(checkoutDest.route).thenReturn("checkout")
        val homeDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(homeDest.route).thenReturn("home")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(checkoutEntry.id).thenReturn("entry-checkout-excl")
        val checkoutOwner: LifecycleOwner = checkoutEntry
        Mockito.`when`(checkoutOwner.lifecycle).thenReturn(lifecycle)
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(homeEntry.id).thenReturn("entry-home-excl")
        val homeOwner: LifecycleOwner = homeEntry
        Mockito.`when`(homeOwner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)

        NavigationScreenBridge.track(controller)
        try {
            val checkoutToken = Any()
            assertTrue(
                autoScreenTracker.onComposeScreenClaimed(
                    activity = mainActivity,
                    claimToken = checkoutToken,
                    screenName = "Checkout",
                    owner = checkoutEntry,
                ),
            )
            flushFrames()
            assertEquals(1, capturedScreenMessages().size)
            assertEquals("Checkout", capturedScreenMessages()[0].optString(MessageKey.NAME))

            // Dynamically exclude checkout while its TrackScreen claim is mounted (refreshExcludedNavRouteMarksFromBridge path).
            AutoScreenSkipList.excludeRoutes("checkout")
            autoScreenTracker.onExclusionsUpdated()
            flushMainThread()
            assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

            // Pop away to home while checkout's claim is still mounted during exit transition; resume must not re-log Checkout.
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "home",
                destinationIdentity = "entry-home-excl",
                controllerId = System.identityHashCode(controller),
                destinationOwner = homeEntry,
                requiresExactDestinationOwner = true,
            )
            appStateManager.onActivityPaused(mainActivity)
            appStateManager.onActivityResumed(mainActivity)
            flushFrames()

            val afterPopNames = capturedScreenMessages().map { it.optString(MessageKey.NAME) }
            assertEquals(1, afterPopNames.count { it == "Checkout" })

            // Second sub-case: claim submitted while paused (unlogged) before entering an excluded route must not log after popping.
            val unloggedEntry = FakeBackStackEntry()
            val unloggedToken = Any()
            appStateManager.onActivityPaused(mainActivity)
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = unloggedToken,
                screenName = "SecretSheet",
                owner = unloggedEntry,
            )
            val countBefore = capturedScreenMessages().size
            AutoScreenSkipList.excludeRoutes("secret_sheet")
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "secret_sheet",
                destinationIdentity = "entry-secret-sheet",
                controllerId = System.identityHashCode(controller),
                destinationOwner = unloggedEntry,
                requiresExactDestinationOwner = true,
                isDialogDestination = true,
            )
            autoScreenTracker.onNavigationDestinationChanged(
                activity = mainActivity,
                screenName = "home",
                destinationIdentity = "entry-home-excl",
                controllerId = System.identityHashCode(controller),
                destinationOwner = homeEntry,
                requiresExactDestinationOwner = true,
            )
            appStateManager.onActivityResumed(mainActivity)
            flushFrames()
            assertTrue(capturedScreenMessages().drop(countBefore).none { it.optString(MessageKey.NAME) == "SecretSheet" })
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testWrapperHostWithoutRouteLogsSingleDebugWarningAfterDelayAndResetsPerSession() {
        val hostActivity = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)

        val debugLogs = ArrayList<String>()
        val previousHandler = Logger.getLogHandler()
        val previousMinLevel = Logger.getMinLogLevel()
        val explicitField = Logger::class.java.getDeclaredField("sExplicitlySet").apply { isAccessible = true }
        val previousExplicit = explicitField.getBoolean(null)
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

            // When DEBUG is filtered out, firing the timer does not consume the session warning.
            Logger.setMinLogLevel(MParticle.LogLevel.WARNING, true)
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            pendingDelayedRunnables.removeAt(0).first.run()
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            assertEquals(AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING_DELAY_MS, pendingDelayedRunnables[0].second)
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            // An enabled config refresh on the same foreground host keeps the running timer.
            val originalWarning = pendingDelayedRunnables[0].first
            autoScreenTracker.onConfigUpdated()
            flushMainThread()
            assertEquals(1, pendingDelayedRunnables.size)
            assertTrue(pendingDelayedRunnables[0].first === originalWarning)

            pendingDelayedRunnables.removeAt(0).first.run()
            assertEquals(1, debugLogs.count { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })
            assertTrue(debugLogs.first { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING }.contains("navigation tracking helper"))

            // Pausing and resuming in the same session does not log a second warning.
            appStateManager.onActivityPaused(hostActivity)
            appStateManager.onActivityResumed(hostActivity)
            assertTrue(pendingDelayedRunnables.isEmpty())
            assertEquals(1, debugLogs.count { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            // A new session clears the guard and rearms for the foregrounded wrapper host.
            autoScreenTracker.onScreenViewIdsCleared()
            assertEquals(1, pendingDelayedRunnables.size)
            pendingDelayedRunnables.removeAt(0).first.run()
            assertEquals(2, debugLogs.count { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })
        } finally {
            Logger.setLogHandler(previousHandler)
            Logger.setMinLogLevel(previousMinLevel, previousExplicit)
        }
    }

    @Test
    fun testFlagOnRotationWhenTrackScreenRunsBeforeTrackPreservesComposeVisit() {
        autoLogPageViewEnabled = true
        val oldActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldActivity.taskId).thenReturn(48)
        Mockito.`when`(oldActivity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldActivity)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(oldActivity)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("home")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-rot-home-1")
        val oldOwner: LifecycleOwner = oldEntry
        Mockito.`when`(oldOwner.lifecycle).thenReturn(oldLifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(oldDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(oldEntry)

        NavigationScreenBridge.track(oldController)
        val oldToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = oldActivity,
                claimToken = oldToken,
                screenName = "Home",
                owner = oldEntry,
            ),
        )
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("Home", capturedScreenMessages()[0].optString(MessageKey.NAME))
        val homeId = appStateManager.getCurrentScreenViewId()
        assertNotNull(homeId)

        autoScreenTracker.onComposeScreenReleased(oldActivity, oldToken)
        appStateManager.onActivityPaused(oldActivity)
        appStateManager.onActivityDestroyed(oldActivity)
        NavigationScreenBridge.untrack(oldController)

        val newActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newActivity.taskId).thenReturn(48)
        Mockito.`when`(newActivity.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newActivity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newActivity)

        val newEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(newEntry.id).thenReturn("entry-rot-home-2")
        val newLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(newLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val newOwner: LifecycleOwner = newEntry
        Mockito.`when`(newOwner.lifecycle).thenReturn(newLifecycle)

        // TrackScreen effect runs BEFORE NavigationScreenBridge.track(newController).
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = newActivity,
                claimToken = Any(),
                screenName = "Home",
                owner = newEntry,
            ),
        )

        val newController = Mockito.mock(NavController::class.java)
        Mockito.`when`(newController.context).thenReturn(newActivity)
        val newDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(newDest.route).thenReturn("home")
        Mockito.`when`(newController.currentDestination).thenReturn(newDest)
        Mockito.`when`(newController.currentBackStackEntry).thenReturn(newEntry)
        val listenerCaptor = ArgumentCaptor.forClass(NavController.OnDestinationChangedListener::class.java)
        NavigationScreenBridge.track(newController)
        Mockito.verify(newController).addOnDestinationChangedListener(
            captureArg(listenerCaptor, NavController.OnDestinationChangedListener { _, _, _ -> }),
        )
        try {
            listenerCaptor.value.onDestinationChanged(newController, newDest, null)
            flushFrames()
            assertEquals(1, capturedScreenMessages().size)
            assertEquals(homeId, appStateManager.getCurrentScreenViewId())
        } finally {
            NavigationScreenBridge.untrack(newController)
        }
    }

    @Test
    fun testWrapperRoutePreResumeWithNoPriorRouteAndMultipleControllersLogsNewRoute() {
        autoLogPageViewEnabled = true
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(51)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)

        // Old Activity has a bridge screen view, never reported a wrapper route.
        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeOnly").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(bridgeId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(51)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)

        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(newHost)
        Mockito.`when`(controllerB.context).thenReturn(newHost)
        val destA = Mockito.mock(NavDestination::class.java)
        val destB = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(destA.route).thenReturn("tabA")
        Mockito.`when`(destB.route).thenReturn("tabB")
        val lifecycleA = Mockito.mock(Lifecycle::class.java)
        val lifecycleB = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycleA.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(lifecycleB.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        val entryB = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-multi-a")
        Mockito.`when`(entryB.id).thenReturn("entry-multi-b")
        val ownerA: LifecycleOwner = entryA
        val ownerB: LifecycleOwner = entryB
        Mockito.`when`(ownerA.lifecycle).thenReturn(lifecycleA)
        Mockito.`when`(ownerB.lifecycle).thenReturn(lifecycleB)
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            mp.Internal().reportWrapperRoute("/new", "/new", null, newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(2, msgs.size)
            assertEquals("/new", msgs.last().optString(MessageKey.NAME))
            assertNotEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
        } finally {
            NavigationScreenBridge.untrack(controllerA)
            NavigationScreenBridge.untrack(controllerB)
        }
    }

    @Test
    fun testWrapperRoutePriorRouteChangedPreResumeWithMultipleControllersLogsNewRoute() {
        autoLogPageViewEnabled = true
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(52)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/old", "/old", null, oldHost)
        flushFrames()
        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeWithPriorWrapper").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(52)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)

        val controllerA = Mockito.mock(NavController::class.java)
        val controllerB = Mockito.mock(NavController::class.java)
        Mockito.`when`(controllerA.context).thenReturn(newHost)
        Mockito.`when`(controllerB.context).thenReturn(newHost)
        val destA = Mockito.mock(NavDestination::class.java)
        val destB = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(destA.route).thenReturn("tabA")
        Mockito.`when`(destB.route).thenReturn("tabB")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val entryA = Mockito.mock(NavBackStackEntry::class.java)
        val entryB = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entryA.id).thenReturn("entry-multi-prior-a")
        Mockito.`when`(entryB.id).thenReturn("entry-multi-prior-b")
        val ownerA: LifecycleOwner = entryA
        val ownerB: LifecycleOwner = entryB
        Mockito.`when`(ownerA.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(ownerB.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(controllerA.currentDestination).thenReturn(destA)
        Mockito.`when`(controllerB.currentDestination).thenReturn(destB)
        Mockito.`when`(controllerA.currentBackStackEntry).thenReturn(entryA)
        Mockito.`when`(controllerB.currentBackStackEntry).thenReturn(entryB)

        NavigationScreenBridge.track(controllerA)
        NavigationScreenBridge.track(controllerB)
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            mp.Internal().reportWrapperRoute("/new", "/new", null, newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("/new", msgs.last().optString(MessageKey.NAME))
            assertNotEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
        } finally {
            NavigationScreenBridge.untrack(controllerA)
            NavigationScreenBridge.untrack(controllerB)
        }
    }

    @Test
    fun testFlagOffDoubleRotationBeforeTrackScreenLogsSecondVisit() {
        autoLogPageViewEnabled = false
        val host1 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(host1.taskId).thenReturn(53)
        Mockito.`when`(host1.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(host1)
        val token1 = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = host1,
                claimToken = token1,
                screenName = "Checkout",
                owner = host1,
            ),
        )
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val firstId = appStateManager.getBoundScreenViewIdForActivity(host1)
        assertNotNull(firstId)

        autoScreenTracker.onComposeScreenReleased(host1, token1)
        appStateManager.onActivityPaused(host1)
        appStateManager.onActivityDestroyed(host1)

        // Second rotation before TrackScreen mounts again.
        val host2 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(host2.taskId).thenReturn(53)
        Mockito.`when`(host2.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityCreated(host2, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(host2)
        appStateManager.onActivityPaused(host2)
        appStateManager.onActivityDestroyed(host2)

        val host3 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(host3.taskId).thenReturn(53)
        Mockito.`when`(host3.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(host3, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(host3)
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = host3,
                claimToken = Any(),
                screenName = "Checkout",
                owner = host3,
            ),
        )
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("Checkout", msgs.last().optString(MessageKey.NAME))
        assertNotEquals(firstId, appStateManager.getBoundScreenViewIdForActivity(host3))
    }

    @Test
    fun testFlagOnRefreshAfterPopBeforeCallbackDoesNotReviveOutgoingExcludedClaim() {
        autoLogPageViewEnabled = true
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(56)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val checkoutDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(checkoutDest.route).thenReturn("checkout")
        val homeDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(homeDest.route).thenReturn("home")
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val checkoutEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(checkoutEntry.id).thenReturn("entry-checkout-pop")
        val checkoutOwner: LifecycleOwner = checkoutEntry
        Mockito.`when`(checkoutOwner.lifecycle).thenReturn(lifecycle)
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(homeEntry.id).thenReturn("entry-home-pop")
        val homeOwner: LifecycleOwner = homeEntry
        Mockito.`when`(homeOwner.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(controller.currentDestination).thenReturn(checkoutDest)
        Mockito.`when`(controller.currentBackStackEntry).thenReturn(checkoutEntry)

        NavigationScreenBridge.track(controller)
        try {
            assertTrue(
                autoScreenTracker.onComposeScreenClaimed(
                    activity = mainActivity,
                    claimToken = Any(),
                    screenName = "Checkout",
                    owner = checkoutEntry,
                ),
            )
            flushFrames()
            assertEquals(1, capturedScreenMessages().size)
            assertEquals("Checkout", capturedScreenMessages()[0].optString(MessageKey.NAME))

            AutoScreenSkipList.excludeRoutes("checkout")
            autoScreenTracker.onExclusionsUpdated()
            flushMainThread()
            assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))

            // Simulate a pop visible on the controller before onNavigationDestinationChanged(home) runs.
            Mockito.`when`(controller.currentDestination).thenReturn(homeDest)
            Mockito.`when`(controller.currentBackStackEntry).thenReturn(homeEntry)
            autoScreenTracker.onExclusionsUpdated()
            flushMainThread()

            appStateManager.onActivityPaused(mainActivity)
            appStateManager.onActivityResumed(mainActivity)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(1, msgs.count { it.optString(MessageKey.NAME) == "Checkout" })
            assertEquals("home", msgs.last().optString(MessageKey.NAME))
        } finally {
            NavigationScreenBridge.untrack(controller)
        }
    }

    @Test
    fun testWrapperRouteRotationMultipleControllersDoesNotSuppressReplay() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(57)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cached-multi", "/cached-multi", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeMulti").build())
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(57)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Multiple },
            hasMultipleControllersCallback = { true },
        )
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("/cached-multi", msgs.last().optString(MessageKey.NAME))
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    @Test
    fun testWrapperRouteRotationNonExcludedSuppressedDoesNotSuppressReplay() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(58)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/cached-unnamed", "/cached-unnamed", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeUnnamed").build())
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(58)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 77, isExcludedRoute = false) },
        )
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("/cached-unnamed", msgs.last().optString(MessageKey.NAME))
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    @Test
    fun testWrapperRouteRotationPreDestroyUnemittedRouteChangeOverridesDestinationlessBridgeVisit() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(59)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-pause", "/before-pause", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeBeforePause").build())
        flushFrames()
        val bridgeId = appStateManager.getBoundScreenViewIdForActivity(oldHost)
        assertNotNull(bridgeId)
        assertEquals(2, capturedScreenMessages().size)

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        // isWrapperActivityBlockedLocked drops reportWrapperRoute while oldHost holds the bridge claim;
        // seed pendingConfigChangeWrapperRoute directly to exercise the routeChangedDuringConfigChange == false fallback.
        val pendingWrapperField = AutoScreenTracker::class.java.getDeclaredField("pendingConfigChangeWrapperRoute").apply { isAccessible = true }
        val pendingWrapper = checkNotNull(pendingWrapperField.get(autoScreenTracker))
        val cls = pendingWrapper.javaClass
        val routeChangedField = cls.getDeclaredField("routeChangedDuringConfigChange").apply { isAccessible = true }
        assertFalse(routeChangedField.getBoolean(pendingWrapper))
        cls.getDeclaredField("screenName").apply { isAccessible = true }.set(pendingWrapper, "/after-pause")
        cls.getDeclaredField("routeKey").apply { isAccessible = true }.set(pendingWrapper, "/after-pause")

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(59)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(newHost)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("/after-pause", msgs.last().optString(MessageKey.NAME))
        assertNotEquals(bridgeId, appStateManager.getBoundScreenViewIdForActivity(newHost))
    }

    @Test
    fun testPausedWhileChangingConfigurationsWithFlagOffClearsPendingConfigChange() {
        autoLogPageViewEnabled = true
        val host1 = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(host1.taskId).thenReturn(60)
        Mockito.`when`(host1.isChangingConfigurations).thenReturn(true)

        val oldController = Mockito.mock(NavController::class.java)
        Mockito.`when`(oldController.context).thenReturn(host1)
        val oldDest = Mockito.mock(NavDestination::class.java)
        Mockito.`when`(oldDest.route).thenReturn("cart")
        val oldLifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(oldLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        val oldEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(oldEntry.id).thenReturn("entry-pause-flag-off-1")
        val oldOwner: LifecycleOwner = oldEntry
        Mockito.`when`(oldOwner.lifecycle).thenReturn(oldLifecycle)
        Mockito.`when`(oldController.currentDestination).thenReturn(oldDest)
        Mockito.`when`(oldController.currentBackStackEntry).thenReturn(oldEntry)

        appStateManager.onActivityResumed(host1)
        NavigationScreenBridge.track(oldController)
        try {
            mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgePauseFlagOff").build())
            flushFrames()
            assertEquals(1, capturedScreenMessages().size)

            appStateManager.onActivityPaused(host1)
            appStateManager.onActivityDestroyed(host1)
            NavigationScreenBridge.untrack(oldController)

            val host2 = Mockito.mock(SampleMainActivity::class.java)
            Mockito.`when`(host2.taskId).thenReturn(60)
            Mockito.`when`(host2.isChangingConfigurations).thenReturn(true)
            appStateManager.onActivityCreated(host2, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(host2)

            val pendingField = AutoScreenTracker::class.java.getDeclaredField("pendingConfigChangeVisit").apply { isAccessible = true }
            assertNotNull(pendingField.get(autoScreenTracker))

            autoLogPageViewEnabled = false
            appStateManager.onActivityPaused(host2)
            assertNull(pendingField.get(autoScreenTracker))
        } finally {
            NavigationScreenBridge.untrack(oldController)
        }
    }

    @Test
    fun testWrapperHostMissingRouteWarningSuppressedWhenRouteArrivesOrFlagOffOrExcludedOrPaused() {
        val hostActivity = Mockito.mock(crc64SampleWrapperActivity::class.java)
        Mockito.`when`(hostActivity.taskId).thenReturn(1)

        val debugLogs = ArrayList<String>()
        val previousHandler = Logger.getLogHandler()
        val previousMinLevel = Logger.getMinLogLevel()
        val explicitField = Logger::class.java.getDeclaredField("sExplicitlySet").apply { isAccessible = true }
        val previousExplicit = explicitField.getBoolean(null)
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

            // Flag off: never schedules or logs.
            autoLogPageViewEnabled = false
            appStateManager.onActivityResumed(hostActivity)
            assertTrue(pendingDelayedRunnables.isEmpty())

            // Route arrives before the delay expires: cancels warning and does not log even if run directly.
            autoLogPageViewEnabled = true
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            val staleRunnable = pendingDelayedRunnables[0].first
            mp.Internal().reportWrapperRoute("/home", "/home-1", null, hostActivity)
            assertTrue(pendingDelayedRunnables.isEmpty())
            staleRunnable.run()
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            // Fresh state: pause cancels pending warning before it fires.
            autoScreenTracker.reset()
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            val pausedRunnable = pendingDelayedRunnables[0].first
            appStateManager.onActivityPaused(hostActivity)
            assertTrue(pendingDelayedRunnables.isEmpty())
            pausedRunnable.run()
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            // Config toggle off cancels pending warning before it fires.
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            val configOffRunnable = pendingDelayedRunnables[0].first
            autoLogPageViewEnabled = false
            autoScreenTracker.onConfigUpdated()
            assertTrue(pendingDelayedRunnables.isEmpty())
            configOffRunnable.run()
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })

            // Opt-out cancels pending warning and opt-in rearms it for the foreground host.
            autoLogPageViewEnabled = true
            autoScreenTracker.reset()
            appStateManager.onActivityResumed(hostActivity)
            assertEquals(1, pendingDelayedRunnables.size)
            configOptedOut = true
            autoScreenTracker.onOptOutChanged(true)
            assertTrue(pendingDelayedRunnables.isEmpty())
            configOptedOut = false
            autoScreenTracker.onOptOutChanged(false)
            assertEquals(1, pendingDelayedRunnables.size)

            // Explicitly excluded wrapper host never schedules or logs.
            autoScreenTracker.reset()
            pendingDelayedRunnables.clear()
            autoLogPageViewEnabled = true
            AutoScreenSkipList.excludeActivities(crc64SampleWrapperActivity::class.java)
            appStateManager.onActivityResumed(hostActivity)
            assertTrue(pendingDelayedRunnables.isEmpty())
            assertTrue(debugLogs.none { it == AutoScreenTracker.WRAPPER_MISSING_ROUTE_WARNING })
        } finally {
            Logger.setLogHandler(previousHandler)
            Logger.setMinLogLevel(previousMinLevel, previousExplicit)
        }
    }

    private fun findClaimForToken(claimToken: Any): Any {
        val claimsField = AutoScreenTracker::class.java.getDeclaredField("composeScreenClaims").apply { isAccessible = true }
        val claims = claimsField.get(autoScreenTracker) as List<*>
        return checkNotNull(
            claims.firstOrNull { candidate ->
                candidate != null &&
                    candidate.javaClass.getDeclaredField("claimToken").apply { isAccessible = true }.get(candidate) === claimToken
            },
        )
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun testFlagOnDismissDialogDoesNotSkipHomeClaimWhenActiveVisitSharesControllerId() {
        autoLogPageViewEnabled = true
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(66)
        appStateManager.onActivityResumed(mainActivity)

        val controller = Mockito.mock(NavController::class.java)
        Mockito.`when`(controller.context).thenReturn(mainActivity)
        val homeEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(homeEntry.id).thenReturn("entry-home-shared")
        val dialogEntry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(dialogEntry.id).thenReturn("entry-dialog-shared")

        val homeToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = homeToken,
                screenName = "Home",
                owner = homeEntry,
            ),
        )
        flushFrames()
        val dialogToken = Any()
        assertTrue(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = dialogToken,
                screenName = "Dialog",
                owner = dialogEntry,
            ),
        )
        flushFrames()
        val dialogId = appStateManager.getCurrentScreenViewId()
        assertNotNull(dialogId)

        // Force the active dialog visit to share the home claim's controllerId.
        val homeClaim = findClaimForToken(homeToken)
        val homeControllerId = homeClaim.javaClass.getDeclaredField("controllerId").apply { isAccessible = true }.getInt(homeClaim)
        val visitsField = AutoScreenTracker::class.java.getDeclaredField("autoLoggedVisits").apply { isAccessible = true }
        val visits = visitsField.get(autoScreenTracker) as MutableList<Any>
        val activeVisit = visits.last()
        val visitClass = activeVisit.javaClass
        val replacedVisit = visitClass.getDeclaredConstructor(
            java.lang.ref.WeakReference::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
        ).newInstance(
            visitClass.getDeclaredField("activityRef").apply { isAccessible = true }.get(activeVisit),
            visitClass.getDeclaredField("screenViewId").apply { isAccessible = true }.get(activeVisit),
            visitClass.getDeclaredField("destinationIdentity").apply { isAccessible = true }.get(activeVisit),
            visitClass.getDeclaredField("screenName").apply { isAccessible = true }.get(activeVisit),
            homeControllerId,
            visitClass.getDeclaredField("fragmentSlot").apply { isAccessible = true }.get(activeVisit),
        )
        visits[visits.lastIndex] = replacedVisit

        val queued = autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "home",
            destinationIdentity = "entry-home-shared",
            controllerId = System.identityHashCode(controller),
            destinationOwner = homeEntry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-home-shared",
            destinationController = controller,
        )
        assertFalse(queued)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(mainActivity))
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("Home", msgs.last().optString(MessageKey.NAME))
        assertNotEquals(dialogId, appStateManager.getCurrentScreenViewId())
    }

    @Test
    fun testFlushPendingNavLogsFallsBackToRawRouteWhenComposeAttributesProviderThrows() {
        autoLogPageViewEnabled = true
        val mainActivity = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(mainActivity.taskId).thenReturn(70)
        appStateManager.onActivityResumed(mainActivity)

        val entry = Mockito.mock(NavBackStackEntry::class.java)
        Mockito.`when`(entry.id).thenReturn("entry-attrs-throw")
        val claimToken = Any()
        assertFalse(
            autoScreenTracker.onComposeScreenClaimed(
                activity = mainActivity,
                claimToken = claimToken,
                screenName = "ThrowingClaim",
                attributesProvider = { throw RuntimeException("boom") },
                owner = entry,
            ),
        )

        var onLoggedCalled = false
        val queued = autoScreenTracker.onNavigationDestinationChanged(
            activity = mainActivity,
            screenName = "raw_route_fallback",
            destinationIdentity = "entry-attrs-throw",
            controllerId = 91,
            destinationOwner = entry,
            requiresExactDestinationOwner = true,
            destinationEntryId = "entry-attrs-throw",
            onLogged = { onLoggedCalled = true },
        )
        assertFalse(queued)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("raw_route_fallback", msgs.last().optString(MessageKey.NAME))
        assertTrue(onLoggedCalled)
    }

    @Test
    fun testWrapperRouteRotationOnExcludedDestinationSkipsCarryOverAndDoesNotReplayAfterSecondResume() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(71)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-excluded", "/before-excluded", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNotNull(appStateManager.getBoundScreenViewIdForActivity(oldHost))

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(71)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 88, isExcludedRoute = true) },
        )
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(1, capturedScreenMessages().size)

            appStateManager.onActivityPaused(newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(1, capturedScreenMessages().size)
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    @Test
    fun testWrapperRouteFreshReplacementReportOnExcludedDestinationSuppressesWhileExcludedAndReplaysAfterUntrack() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(72)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-excluded", "/before-excluded", mapOf("step" to "1"), oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNotNull(appStateManager.getBoundScreenViewIdForActivity(oldHost))

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(72)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        var excluded = true
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                if (excluded) {
                    AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 89, isExcludedRoute = true)
                } else {
                    AutoScreenTracker.SingleControllerState.None
                }
            },
        )
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            mp.Internal().reportWrapperRoute("/before-excluded", "/before-excluded", mapOf("step" to "2"), newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(1, capturedScreenMessages().size)

            appStateManager.onActivityPaused(newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(1, capturedScreenMessages().size)

            excluded = false
            appStateManager.onActivityPaused(newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(2, msgs.size)
            assertEquals("/before-excluded", msgs.last().optString(MessageKey.NAME))
            assertEquals("2", msgs.last().optJSONObject(MessageKey.ATTRIBUTES)?.optString("step"))
            assertNotNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    @Test
    fun testWrapperRouteWithPendingBridgeVisitOnExcludedDestinationSuppressesSecondResumeAndReplaysAfterUntrack() {
        val oldHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(oldHost.taskId).thenReturn(73)
        Mockito.`when`(oldHost.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityResumed(oldHost)
        mp.Internal().reportWrapperRoute("/before-bridge-excl", "/before-bridge-excl", null, oldHost)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        mp.Internal().logScreenFromBridge(MPEvent.Builder("BridgeBeforeExcluded").build())
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertNotNull(appStateManager.getBoundScreenViewIdForActivity(oldHost))

        appStateManager.onActivityPaused(oldHost)
        appStateManager.onActivityDestroyed(oldHost)

        val newHost = Mockito.mock(SampleMainActivity::class.java)
        Mockito.`when`(newHost.taskId).thenReturn(73)
        Mockito.`when`(newHost.isChangingConfigurations).thenReturn(false)
        var excluded = true
        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = {
                if (excluded) {
                    AutoScreenTracker.SingleControllerState.Suppressed(controllerId = 90, isExcludedRoute = true)
                } else {
                    AutoScreenTracker.SingleControllerState.None
                }
            },
        )
        try {
            appStateManager.onActivityCreated(newHost, Mockito.mock(Bundle::class.java))
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(2, capturedScreenMessages().size)

            appStateManager.onActivityPaused(newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            assertNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
            assertEquals(2, capturedScreenMessages().size)

            excluded = false
            appStateManager.onActivityPaused(newHost)
            appStateManager.onActivityResumed(newHost)
            flushFrames()

            val msgs = capturedScreenMessages()
            assertEquals(3, msgs.size)
            assertEquals("/before-bridge-excl", msgs.last().optString(MessageKey.NAME))
            assertNotNull(appStateManager.getBoundScreenViewIdForActivity(newHost))
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    private class PlainFragmentHarness(
        val activity: FragmentActivity,
        val fragmentManager: FragmentManager,
        val rootFragments: MutableList<Fragment>,
        var registeredCallback: FragmentManager.FragmentLifecycleCallbacks? = null,
        var registerCount: Int = 0,
        var unregisterCount: Int = 0,
    )

    private fun createPlainFragmentHarness(taskId: Int = 101, contentWidth: Int = 1080, contentHeight: Int = 2000): PlainFragmentHarness {
        val rootFragments = ArrayList<Fragment>()
        val fragmentManager = Mockito.mock(FragmentManager::class.java)
        val activity = Mockito.mock(FragmentActivity::class.java)
        val contentView = Mockito.mock(View::class.java)
        Mockito.`when`(contentView.width).thenReturn(contentWidth)
        Mockito.`when`(contentView.height).thenReturn(contentHeight)
        Mockito.`when`(fragmentManager.isDestroyed).thenReturn(false)
        Mockito.`when`(fragmentManager.fragments).thenAnswer { rootFragments }
        Mockito.`when`(activity.taskId).thenReturn(taskId)
        Mockito.`when`(activity.supportFragmentManager).thenReturn(fragmentManager)
        Mockito.`when`(activity.findViewById<View>(android.R.id.content)).thenReturn(contentView)
        val harness = PlainFragmentHarness(activity, fragmentManager, rootFragments)
        Mockito.doAnswer { inv ->
            harness.registeredCallback = inv.getArgument(0)
            harness.registerCount++
            null
        }.`when`(fragmentManager).registerFragmentLifecycleCallbacks(
            Mockito.any(FragmentManager.FragmentLifecycleCallbacks::class.java),
            Mockito.eq(true),
        )
        Mockito.doAnswer { inv ->
            if (harness.registeredCallback === inv.getArgument(0)) {
                harness.registeredCallback = null
            }
            harness.unregisterCount++
            null
        }.`when`(fragmentManager).unregisterFragmentLifecycleCallbacks(
            Mockito.any(FragmentManager.FragmentLifecycleCallbacks::class.java),
        )
        return harness
    }

    private fun <T : Fragment> mockPlainFragment(
        clazz: Class<T>,
        width: Int = 1080,
        height: Int = 2000,
        hidden: Boolean = false,
        resumed: Boolean = true,
        visibility: Int = View.VISIBLE,
        left: Int = 0,
        top: Int = 0,
        children: List<Fragment> = emptyList(),
    ): T {
        val view = Mockito.mock(View::class.java)
        Mockito.`when`(view.width).thenReturn(width)
        Mockito.`when`(view.height).thenReturn(height)
        Mockito.`when`(view.visibility).thenReturn(visibility)
        if (left != 0 || top != 0) {
            Mockito.doAnswer { inv ->
                val out = inv.getArgument<IntArray>(0)
                out[0] = left
                out[1] = top
                null
            }.`when`(view).getLocationOnScreen(Mockito.any(IntArray::class.java))
        }
        val childManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(childManager.fragments).thenAnswer { children }
        val fragment = Mockito.mock(clazz)
        Mockito.`when`(fragment.isAdded).thenReturn(true)
        Mockito.`when`(fragment.isResumed).thenReturn(resumed)
        Mockito.`when`(fragment.isHidden).thenReturn(hidden)
        Mockito.`when`(fragment.isRemoving).thenReturn(false)
        Mockito.`when`(fragment.isDetached).thenReturn(false)
        Mockito.`when`(fragment.view).thenReturn(view)
        Mockito.`when`(fragment.childFragmentManager).thenReturn(childManager)
        return fragment
    }

    @Test
    fun testPlainFragmentLogsOnResumeWithoutActivityFallback() {
        val harness = createPlainFragmentHarness()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        assertNotNull(harness.registeredCallback)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleHomeFragment", msgs[0].optString(MessageKey.NAME))
        assertEquals("true", msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("is_auto_page_view"))
        assertNotNull(msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
    }

    @Test
    fun testPlainFragmentTransitionReplacesActiveVisitAndDeduplicatesSameInstance() {
        val harness = createPlainFragmentHarness()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val homeId = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")

        // Re-firing resume for the same Fragment instance must not double-log.
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        val detail = mockPlainFragment(SampleDetailFragment::class.java)
        harness.rootFragments.clear()
        harness.rootFragments.add(detail)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("SampleDetailFragment", msgs[1].optString(MessageKey.NAME))
        val detailId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(detailId)
        assertNotEquals(homeId, detailId)
    }

    @Test
    fun testNestedFragmentsLogOnlyInnermostFullScreenFragment() {
        val harness = createPlainFragmentHarness()
        val child = mockPlainFragment(SampleChildFragment::class.java, width = 1080, height = 1800)
        val parent = mockPlainFragment(SampleParentFragment::class.java, width = 1080, height = 2000, children = listOf(child))
        harness.rootFragments.add(parent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, parent)
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, child)
        flushFrames()

        val firstMsgs = capturedScreenMessages()
        assertEquals(1, firstMsgs.size)
        assertEquals("SampleChildFragment", firstMsgs[0].optString(MessageKey.NAME))

        // When the nested child does not fill the screen, log the full-screen parent instead.
        val banner = mockPlainFragment(SampleBannerFragment::class.java, width = 1080, height = 200)
        val parentWithBanner = mockPlainFragment(SampleParentFragment::class.java, width = 1080, height = 2000, children = listOf(banner))
        harness.rootFragments.clear()
        harness.rootFragments.add(parentWithBanner)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, parentWithBanner)
        harness.registeredCallback?.onFragmentResumed(parentWithBanner.childFragmentManager, banner)
        flushFrames()

        val secondMsgs = capturedScreenMessages()
        assertEquals(2, secondMsgs.size)
        assertEquals("SampleParentFragment", secondMsgs[1].optString(MessageKey.NAME))
    }

    @Test
    fun testPlainFragmentsSkipDialogHiddenAndNonFullScreen() {
        val harness = createPlainFragmentHarness()
        val dialog = mockPlainFragment(SampleDialogFragment::class.java, width = 1080, height = 2000)
        val hidden = mockPlainFragment(SampleHomeFragment::class.java, width = 1080, height = 2000, hidden = true)
        val banner = mockPlainFragment(SampleBannerFragment::class.java, width = 1080, height = 200)
        val split = mockPlainFragment(SampleSplitPaneFragment::class.java, width = 540, height = 2000)
        val offScreen = mockPlainFragment(SampleDetailFragment::class.java, width = 1080, height = 2000, left = 1080)
        val zeroSize = mockPlainFragment(SampleChildFragment::class.java, width = 0, height = 0)
        harness.rootFragments.addAll(listOf(dialog, hidden, banner, split, offScreen, zeroSize))

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, dialog)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, hidden)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, banner)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, split)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, offScreen)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, zeroSize)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals(harness.activity.javaClass.simpleName, msgs[0].optString(MessageKey.NAME))

        // Transitioning only a dialog, hidden, or small fragment after initial resume logs nothing new.
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, dialog)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, hidden)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, banner)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
    }

    @Test
    fun testPlainFragmentDoesNotDoubleLogWhenNavHostIsTracked() {
        val harness = createPlainFragmentHarness()
        val navController = Mockito.mock(NavController::class.java)
        val destination = mockPlainFragment(SampleHomeFragment::class.java)
        val navHost = mockPlainFragment(SampleNavHostFragment::class.java, children = listOf(destination))
        Mockito.`when`(navHost.getNavController()).thenReturn(navController)
        harness.rootFragments.add(navHost)

        AutoScreenTracker.registerNavigationCallbacks(
            resetCallback = Runnable {},
            clearEntriesCallback = Runnable {},
            queryCallback = { AutoScreenTracker.SingleControllerState.None },
            isTrackedCallback = { controller -> controller === navController },
        )
        try {
            appStateManager.onActivityResumed(harness.activity)
            harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, navHost)
            harness.registeredCallback?.onFragmentResumed(navHost.childFragmentManager, destination)
            flushFrames()

            assertEquals(0, capturedScreenMessages().size)
        } finally {
            AutoScreenTracker.resetNavigationListeners()
        }
    }

    @Test
    fun testOfferInActivityOnResumeCarriesLoggedFragmentScreenViewId() {
        val harness = createPlainFragmentHarness()
        appStateManager.onActivityResumed(harness.activity)

        // Offer requested in Activity.onResume before the Fragment replaces the view.
        val offerScreenViewId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(offerScreenViewId)

        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleHomeFragment", msgs[0].optString(MessageKey.NAME))
        assertEquals(offerScreenViewId, msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(offerScreenViewId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testPlainFragmentIgnoresNavigationRouteExclusion() {
        AutoScreenSkipList.excludeRoutes("SampleExcludedFragment")
        val harness = createPlainFragmentHarness()
        val fragment = mockPlainFragment(SampleExcludedFragment::class.java)
        harness.rootFragments.add(fragment)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, fragment)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleExcludedFragment", msgs[0].optString(MessageKey.NAME))
        assertEquals("true", msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("is_auto_page_view"))
        val screenViewId = msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(screenViewId.isNullOrEmpty())
        assertEquals(screenViewId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Excluding a matching Navigation route later must not clear an active plain Fragment visit.
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.clear()
        harness.rootFragments.add(home)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()

        val secondMsgs = capturedScreenMessages()
        assertEquals(2, secondMsgs.size)
        assertEquals("SampleHomeFragment", secondMsgs[1].optString(MessageKey.NAME))
        val homeId = secondMsgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(homeId.isNullOrEmpty())

        AutoScreenSkipList.excludeRoutes("SampleHomeFragment")
        assertEquals(homeId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testPlainFragmentDoesNothingWhenAutoLogPageViewFlagOff() {
        autoLogPageViewEnabled = false
        val harness = createPlainFragmentHarness()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertEquals(0, harness.registerCount)
        assertNull(harness.registeredCallback)
        assertEquals(0, capturedScreenMessages().size)

        // Turning the flag on registers callbacks; turning it back off unregisters them.
        autoLogPageViewEnabled = true
        appStateManager.onActivityResumed(harness.activity)
        assertEquals(1, harness.registerCount)
        assertNotNull(harness.registeredCallback)

        autoLogPageViewEnabled = false
        autoScreenTracker.onConfigUpdated()
        assertEquals(1, harness.unregisterCount)
        assertNull(harness.registeredCallback)
    }

    @Test
    fun testPlainFragmentCallbacksUnregisteredOnPauseAndDestroy() {
        val harness = createPlainFragmentHarness()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        assertEquals(1, harness.registerCount)
        assertNotNull(harness.registeredCallback)

        appStateManager.onActivityPaused(harness.activity)
        assertEquals(1, harness.unregisterCount)
        assertNull(harness.registeredCallback)

        appStateManager.onActivityResumed(harness.activity)
        assertEquals(2, harness.registerCount)
        assertNotNull(harness.registeredCallback)

        appStateManager.onActivityDestroyed(harness.activity)
        assertEquals(2, harness.unregisterCount)
        assertNull(harness.registeredCallback)
    }

    @Test
    fun testPlainFragmentRotationKeepsScreenViewIdAcrossMultipleRotations() {
        val harness1 = createPlainFragmentHarness(taskId = 201)
        val home1 = mockPlainFragment(SampleHomeFragment::class.java)
        harness1.rootFragments.add(home1)

        appStateManager.onActivityResumed(harness1.activity)
        harness1.registeredCallback?.onFragmentResumed(harness1.fragmentManager, home1)
        flushFrames()

        val initialMsgs = capturedScreenMessages()
        assertEquals(1, initialMsgs.size)
        val originalId = initialMsgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(originalId.isNullOrEmpty())

        // Rotate twice showing a new instance of the same Fragment class each time.
        Mockito.`when`(harness1.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness1.activity)
        appStateManager.onActivityDestroyed(harness1.activity)

        val harness2 = createPlainFragmentHarness(taskId = 201)
        val home2 = mockPlainFragment(SampleHomeFragment::class.java)
        harness2.rootFragments.add(home2)
        appStateManager.onActivityCreated(harness2.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness2.activity)
        harness2.registeredCallback?.onFragmentResumed(harness2.fragmentManager, home2)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(harness2.activity))

        Mockito.`when`(harness2.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness2.activity)
        appStateManager.onActivityDestroyed(harness2.activity)

        val harness3 = createPlainFragmentHarness(taskId = 201)
        val home3 = mockPlainFragment(SampleHomeFragment::class.java)
        harness3.rootFragments.add(home3)
        appStateManager.onActivityCreated(harness3.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness3.activity)
        harness3.registeredCallback?.onFragmentResumed(harness3.fragmentManager, home3)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(harness3.activity))

        // Rotating to a different Fragment class logs a fresh visit and ID.
        Mockito.`when`(harness3.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness3.activity)
        appStateManager.onActivityDestroyed(harness3.activity)

        val harness4 = createPlainFragmentHarness(taskId = 201)
        val detail = mockPlainFragment(SampleDetailFragment::class.java)
        harness4.rootFragments.add(detail)
        appStateManager.onActivityCreated(harness4.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness4.activity)
        harness4.registeredCallback?.onFragmentResumed(harness4.fragmentManager, detail)
        flushFrames()

        val afterDifferentMsgs = capturedScreenMessages()
        assertEquals(2, afterDifferentMsgs.size)
        assertEquals("SampleDetailFragment", afterDifferentMsgs[1].optString(MessageKey.NAME))
        val detailId = afterDifferentMsgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(detailId.isNullOrEmpty())
        assertNotEquals(originalId, detailId)
    }

    @Test
    fun testPlainFragmentRotationDelayedLayoutHoldsHostFallback() {
        val harness1 = createPlainFragmentHarness(taskId = 202)
        val home1 = mockPlainFragment(SampleHomeFragment::class.java)
        harness1.rootFragments.add(home1)

        appStateManager.onActivityResumed(harness1.activity)
        harness1.registeredCallback?.onFragmentResumed(harness1.fragmentManager, home1)
        flushFrames()
        val originalId = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")

        Mockito.`when`(harness1.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness1.activity)
        appStateManager.onActivityDestroyed(harness1.activity)

        var home2Width = 0
        var home2Height = 0
        val home2View = Mockito.mock(View::class.java)
        Mockito.`when`(home2View.width).thenAnswer { home2Width }
        Mockito.`when`(home2View.height).thenAnswer { home2Height }
        Mockito.`when`(home2View.visibility).thenReturn(View.VISIBLE)
        val home2ChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(home2ChildManager.fragments).thenReturn(emptyList())
        val home2 = Mockito.mock(SampleHomeFragment::class.java)
        Mockito.`when`(home2.isAdded).thenReturn(true)
        Mockito.`when`(home2.isResumed).thenReturn(true)
        Mockito.`when`(home2.isHidden).thenReturn(false)
        Mockito.`when`(home2.isRemoving).thenReturn(false)
        Mockito.`when`(home2.isDetached).thenReturn(false)
        Mockito.`when`(home2.view).thenReturn(home2View)
        Mockito.`when`(home2.childFragmentManager).thenReturn(home2ChildManager)

        val harness2 = createPlainFragmentHarness(taskId = 202)
        harness2.rootFragments.add(home2)
        appStateManager.onActivityCreated(harness2.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness2.activity)
        flushFrames()

        // Must not fall back to logging the host Activity while the rotated Fragment is still laying out.
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)

        home2Width = 1080
        home2Height = 2000
        pendingDelayedRunnables.removeAt(0).first.run()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(harness2.activity))
        assertTrue(pendingDelayedRunnables.isEmpty())
    }

    @Test
    fun testPlainFragmentViewPagerOffScreenResumeRetriesUntilVisible() {
        var trailerResumed = true
        var trailerLeft = 0
        val trailerView = Mockito.mock(View::class.java)
        Mockito.`when`(trailerView.width).thenReturn(1080)
        Mockito.`when`(trailerView.height).thenReturn(2000)
        Mockito.`when`(trailerView.visibility).thenReturn(View.VISIBLE)
        Mockito.doAnswer { inv ->
            val out = inv.getArgument<IntArray>(0)
            out[0] = trailerLeft
            out[1] = 0
            null
        }.`when`(trailerView).getLocationOnScreen(Mockito.any(IntArray::class.java))
        val trailerChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(trailerChildManager.fragments).thenReturn(emptyList())
        val trailer = Mockito.mock(SampleHomeFragment::class.java)
        Mockito.`when`(trailer.isAdded).thenReturn(true)
        Mockito.`when`(trailer.isResumed).thenAnswer { trailerResumed }
        Mockito.`when`(trailer.isHidden).thenReturn(false)
        Mockito.`when`(trailer.isRemoving).thenReturn(false)
        Mockito.`when`(trailer.isDetached).thenReturn(false)
        Mockito.`when`(trailer.view).thenReturn(trailerView)
        Mockito.`when`(trailer.childFragmentManager).thenReturn(trailerChildManager)

        var reviewsResumed = false
        var reviewsLeft = 1080
        val reviewsView = Mockito.mock(View::class.java)
        Mockito.`when`(reviewsView.width).thenReturn(1080)
        Mockito.`when`(reviewsView.height).thenReturn(2000)
        Mockito.`when`(reviewsView.visibility).thenReturn(View.VISIBLE)
        Mockito.doAnswer { inv ->
            val out = inv.getArgument<IntArray>(0)
            out[0] = reviewsLeft
            out[1] = 0
            null
        }.`when`(reviewsView).getLocationOnScreen(Mockito.any(IntArray::class.java))
        val reviewsChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(reviewsChildManager.fragments).thenReturn(emptyList())
        val reviews = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(reviews.isAdded).thenReturn(true)
        Mockito.`when`(reviews.isResumed).thenAnswer { reviewsResumed }
        Mockito.`when`(reviews.isHidden).thenReturn(false)
        Mockito.`when`(reviews.isRemoving).thenReturn(false)
        Mockito.`when`(reviews.isDetached).thenReturn(false)
        Mockito.`when`(reviews.view).thenReturn(reviewsView)
        Mockito.`when`(reviews.childFragmentManager).thenReturn(reviewsChildManager)

        val harness = createPlainFragmentHarness()
        harness.rootFragments.addAll(listOf(trailer, reviews))

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, trailer)
        flushFrames()
        val trailerId1 = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertEquals("SampleHomeFragment", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // Tap Reviews tab: Reviews resumes while still off screen during smooth scroll.
        trailerResumed = false
        reviewsResumed = true
        reviewsLeft = 1080
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, reviews)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)

        // Reviews stays off screen past the first 50 ms retry, then finishes scrolling onto screen.
        pendingDelayedRunnables.removeAt(0).first.run()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)
        assertEquals(100L, pendingDelayedRunnables[0].second)

        reviewsLeft = 100
        pendingDelayedRunnables.removeAt(0).first.run()

        val afterReviews = capturedScreenMessages()
        assertEquals(2, afterReviews.size)
        assertEquals("SampleDetailFragment", afterReviews[1].optString(MessageKey.NAME))
        val reviewsId = afterReviews[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotEquals(trailerId1, reviewsId)
        assertEquals(reviewsId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Tap Trailer tab again: same Trailer instance resumes off screen, then settles.
        reviewsResumed = false
        trailerResumed = true
        trailerLeft = -1080
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, trailer)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)

        trailerLeft = 0
        pendingDelayedRunnables.removeAt(0).first.run()

        val afterTrailer = capturedScreenMessages()
        assertEquals(3, afterTrailer.size)
        assertEquals("SampleHomeFragment", afterTrailer[2].optString(MessageKey.NAME))
        val trailerId2 = afterTrailer[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotEquals(trailerId1, trailerId2)
        assertNotEquals(reviewsId, trailerId2)
        assertEquals(trailerId2, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testNestedViewPagerDefersParentUntilChildSettlesAndCancelsOnPause() {
        var trailerResumed = true
        var reviewsResumed = false
        var reviewsLeft = 1080
        val reviewsView = Mockito.mock(View::class.java)
        Mockito.`when`(reviewsView.width).thenReturn(1080)
        Mockito.`when`(reviewsView.height).thenReturn(1800)
        Mockito.`when`(reviewsView.visibility).thenReturn(View.VISIBLE)
        Mockito.doAnswer { inv ->
            val out = inv.getArgument<IntArray>(0)
            out[0] = reviewsLeft
            out[1] = 0
            null
        }.`when`(reviewsView).getLocationOnScreen(Mockito.any(IntArray::class.java))
        val reviewsChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(reviewsChildManager.fragments).thenReturn(emptyList())
        val reviews = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(reviews.isAdded).thenReturn(true)
        Mockito.`when`(reviews.isResumed).thenAnswer { reviewsResumed }
        Mockito.`when`(reviews.isHidden).thenReturn(false)
        Mockito.`when`(reviews.isRemoving).thenReturn(false)
        Mockito.`when`(reviews.isDetached).thenReturn(false)
        Mockito.`when`(reviews.view).thenReturn(reviewsView)
        Mockito.`when`(reviews.childFragmentManager).thenReturn(reviewsChildManager)

        val trailer = mockPlainFragment(SampleHomeFragment::class.java, width = 1080, height = 1800, resumed = true)
        Mockito.`when`(trailer.isResumed).thenAnswer { trailerResumed }

        val parent = mockPlainFragment(SampleParentFragment::class.java, width = 1080, height = 2000, children = listOf(trailer, reviews))
        Mockito.`when`(trailer.parentFragment).thenReturn(parent)
        Mockito.`when`(reviews.parentFragment).thenReturn(parent)

        val harness = createPlainFragmentHarness()
        harness.rootFragments.add(parent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, parent)
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, trailer)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("SampleHomeFragment", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // Reviews resumes off screen inside the full-screen parent; must defer logging parent.
        trailerResumed = false
        reviewsResumed = true
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, reviews)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)

        reviewsLeft = 0
        pendingDelayedRunnables.removeAt(0).first.run()
        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("SampleDetailFragment", msgs[1].optString(MessageKey.NAME))

        // Verify pause cancels an in-flight settle retry.
        reviewsResumed = false
        trailerResumed = true
        val trailerView = Mockito.mock(View::class.java)
        Mockito.`when`(trailerView.width).thenReturn(1080)
        Mockito.`when`(trailerView.height).thenReturn(1800)
        Mockito.`when`(trailerView.visibility).thenReturn(View.VISIBLE)
        Mockito.doAnswer { inv ->
            val out = inv.getArgument<IntArray>(0)
            out[0] = -1080
            out[1] = 0
            null
        }.`when`(trailerView).getLocationOnScreen(Mockito.any(IntArray::class.java))
        Mockito.`when`(trailer.view).thenReturn(trailerView)
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, trailer)
        flushFrames()
        assertEquals(1, pendingDelayedRunnables.size)
        appStateManager.onActivityPaused(harness.activity)
        assertTrue(pendingDelayedRunnables.isEmpty())
    }

    @Test
    fun testClosingAddedFragmentReEvaluatesUnderlyingFragment() {
        val harness = createPlainFragmentHarness()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val homeId1 = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")

        var detailResumed = true
        val detailView = Mockito.mock(View::class.java)
        Mockito.`when`(detailView.width).thenReturn(1080)
        Mockito.`when`(detailView.height).thenReturn(2000)
        Mockito.`when`(detailView.visibility).thenReturn(View.VISIBLE)
        val detailChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(detailChildManager.fragments).thenReturn(emptyList())
        val detail = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(detail.isAdded).thenReturn(true)
        Mockito.`when`(detail.isResumed).thenAnswer { detailResumed }
        Mockito.`when`(detail.isHidden).thenReturn(false)
        Mockito.`when`(detail.isRemoving).thenReturn(false)
        Mockito.`when`(detail.isDetached).thenReturn(false)
        Mockito.`when`(detail.view).thenAnswer { if (detailResumed) detailView else null }
        Mockito.`when`(detail.childFragmentManager).thenReturn(detailChildManager)

        harness.rootFragments.add(detail)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("SampleDetailFragment", capturedScreenMessages()[1].optString(MessageKey.NAME))
        val detailId = capturedScreenMessages()[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotEquals(homeId1, detailId)

        // Pop the added Fragment: home underneath never resumes again, only detail's view is destroyed.
        detailResumed = false
        harness.rootFragments.remove(detail)
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, detail)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("SampleHomeFragment", msgs[2].optString(MessageKey.NAME))
        val homeId2 = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotEquals(detailId, homeId2)
        assertEquals(homeId2, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testPlainFragmentSkipsLibraryFragmentAndLogsEnclosingAppFragment() {
        val harness = createPlainFragmentHarness()
        val libraryChild = mockPlainFragment(Fragment::class.java, width = 1080, height = 1900)
        val parent = mockPlainFragment(SampleParentFragment::class.java, width = 1080, height = 2000, children = listOf(libraryChild))
        harness.rootFragments.add(parent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, parent)
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, libraryChild)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleParentFragment", msgs[0].optString(MessageKey.NAME))

        // Standalone or opaque full-screen library Fragment added over an app Fragment must not log the covered sibling.
        val opaqueOverlayHarness = createPlainFragmentHarness(taskId = 203)
        val coveredApp = mockPlainFragment(SampleHomeFragment::class.java, width = 1080, height = 2000)
        val libraryOverlay = mockPlainFragment(Fragment::class.java, width = 1080, height = 2000)
        opaqueOverlayHarness.rootFragments.addAll(listOf(coveredApp, libraryOverlay))

        appStateManager.onActivityResumed(opaqueOverlayHarness.activity)
        opaqueOverlayHarness.registeredCallback?.onFragmentResumed(opaqueOverlayHarness.fragmentManager, libraryOverlay)
        flushFrames()

        val standaloneMsgs = capturedScreenMessages()
        assertEquals(2, standaloneMsgs.size)
        assertEquals(opaqueOverlayHarness.activity.javaClass.simpleName, standaloneMsgs[1].optString(MessageKey.NAME))
    }

    @Test
    fun testPlainFragmentSkipListedInterstitialReturnKeepsScreenViewIdAndSlot() {
        val harness = createPlainFragmentHarness(taskId = 204)
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(home.id).thenReturn(1001)
        Mockito.`when`(home.tag).thenReturn("home_slot")
        harness.rootFragments.add(home)

        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(204)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)
        assertTrue(AutoScreenSkipList.shouldSkipActivity(billingInterstitial))

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)
        assertEquals("SampleHomeFragment", capturedScreenMessages()[0].optString(MessageKey.NAME))

        // Open skip-listed interstitial and return to the same Activity showing the same Fragment.
        appStateManager.onActivityPaused(harness.activity)
        appStateManager.onActivityResumed(billingInterstitial)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertNull(appStateManager.getCurrentScreenViewId())

        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(billingInterstitial)
        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getCurrentScreenViewId())
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // First rotate into the SAME slot to confirm the restored visit preserved fragmentSlot.
        Mockito.`when`(harness.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness.activity)
        appStateManager.onActivityDestroyed(harness.activity)

        val sameSlotHarness = createPlainFragmentHarness(taskId = 204)
        val homeSameSlot = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(homeSameSlot.id).thenReturn(1001)
        Mockito.`when`(homeSameSlot.tag).thenReturn("home_slot")
        sameSlotHarness.rootFragments.add(homeSameSlot)
        appStateManager.onActivityCreated(sameSlotHarness.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(sameSlotHarness.activity)
        sameSlotHarness.registeredCallback?.onFragmentResumed(sameSlotHarness.fragmentManager, homeSameSlot)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(sameSlotHarness.activity))

        // Subsequent rotation to the same Fragment class in a different slot must not reuse originalId.
        Mockito.`when`(sameSlotHarness.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(sameSlotHarness.activity)
        appStateManager.onActivityDestroyed(sameSlotHarness.activity)

        val rotatedHarness = createPlainFragmentHarness(taskId = 204)
        val homeOtherSlot = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(homeOtherSlot.id).thenReturn(2002)
        Mockito.`when`(homeOtherSlot.tag).thenReturn("other_slot")
        rotatedHarness.rootFragments.add(homeOtherSlot)
        appStateManager.onActivityCreated(rotatedHarness.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(rotatedHarness.activity)
        rotatedHarness.registeredCallback?.onFragmentResumed(rotatedHarness.fragmentManager, homeOtherSlot)
        flushFrames()

        val msgsAfterRotation = capturedScreenMessages()
        assertEquals(2, msgsAfterRotation.size)
        val rotatedId = msgsAfterRotation[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(rotatedId.isNullOrEmpty())
        assertNotEquals(originalId, rotatedId)
    }

    @Test
    fun testPlainFragmentRemovedBehindSkipListedInterstitialDoesNotRestoreStaleId() {
        val harness = createPlainFragmentHarness(taskId = 207)
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(207)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(harness.activity)
        appStateManager.onActivityResumed(billingInterstitial)
        flushFrames()
        // Host removes the Fragment while paused behind the interstitial.
        harness.rootFragments.remove(home)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(billingInterstitial)
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals(harness.activity.javaClass.simpleName, msgs[1].optString(MessageKey.NAME))
        val hostId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(hostId.isNullOrEmpty())
        assertNotEquals(originalId, hostId)
    }

    @Test
    fun testPlainFragmentSkipListedInterstitialRotationCarriesOverOnlyMatchingSlot() {
        val harness1 = createPlainFragmentHarness(taskId = 205)
        Mockito.`when`(harness1.activity.isChangingConfigurations).thenReturn(true)
        val home1 = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(home1.id).thenReturn(3001)
        Mockito.`when`(home1.tag).thenReturn("slot_a")
        harness1.rootFragments.add(home1)

        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(205)
        Mockito.`when`(billingInterstitial.isChangingConfigurations).thenReturn(true)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(harness1.activity)
        harness1.registeredCallback?.onFragmentResumed(harness1.fragmentManager, home1)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        // Open interstitial and rotate host while interstitial is in the foreground.
        appStateManager.onActivityPaused(harness1.activity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(harness1.activity)
        appStateManager.onActivityDestroyed(billingInterstitial)

        // Recreate with same Fragment class in the SAME slot: ID carries over without re-logging.
        val harness2 = createPlainFragmentHarness(taskId = 205)
        val home2SameSlot = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(home2SameSlot.id).thenReturn(3001)
        Mockito.`when`(home2SameSlot.tag).thenReturn("slot_a")
        harness2.rootFragments.add(home2SameSlot)
        appStateManager.onActivityCreated(harness2.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness2.activity)
        harness2.registeredCallback?.onFragmentResumed(harness2.fragmentManager, home2SameSlot)
        flushFrames()

        assertEquals(1, capturedScreenMessages().size)
        assertEquals(originalId, appStateManager.getBoundScreenViewIdForActivity(harness2.activity))

        // Repeat interstitial + rotation, but recreate in a DIFFERENT slot: must log a new ID.
        Mockito.`when`(harness2.activity.isChangingConfigurations).thenReturn(true)
        appStateManager.onActivityPaused(harness2.activity)
        appStateManager.onActivityResumed(billingInterstitial)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(harness2.activity)
        appStateManager.onActivityDestroyed(billingInterstitial)

        val harness3 = createPlainFragmentHarness(taskId = 205)
        val home3DifferentSlot = mockPlainFragment(SampleHomeFragment::class.java)
        Mockito.`when`(home3DifferentSlot.id).thenReturn(3002)
        Mockito.`when`(home3DifferentSlot.tag).thenReturn("slot_b")
        harness3.rootFragments.add(home3DifferentSlot)
        appStateManager.onActivityCreated(harness3.activity, Mockito.mock(Bundle::class.java))
        appStateManager.onActivityResumed(harness3.activity)
        harness3.registeredCallback?.onFragmentResumed(harness3.fragmentManager, home3DifferentSlot)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        val newId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(newId.isNullOrEmpty())
        assertNotEquals(originalId, newId)
    }

    @Test
    fun testClosingAddedFragmentOverActivityLogsHostActivityFallback() {
        val harness = createPlainFragmentHarness(taskId = 206)

        // Activity shows its own content first (no full-screen Fragment).
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(harness.activity.javaClass.simpleName, capturedScreenMessages()[0].optString(MessageKey.NAME))
        val activityId1 = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(activityId1)

        var detailResumed = true
        val detailView = Mockito.mock(View::class.java)
        Mockito.`when`(detailView.width).thenReturn(1080)
        Mockito.`when`(detailView.height).thenReturn(2000)
        Mockito.`when`(detailView.visibility).thenReturn(View.VISIBLE)
        val detailChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(detailChildManager.fragments).thenReturn(emptyList())
        val detail = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(detail.isAdded).thenReturn(true)
        Mockito.`when`(detail.isResumed).thenAnswer { detailResumed }
        Mockito.`when`(detail.isHidden).thenReturn(false)
        Mockito.`when`(detail.isRemoving).thenReturn(false)
        Mockito.`when`(detail.isDetached).thenReturn(false)
        Mockito.`when`(detail.view).thenAnswer { if (detailResumed) detailView else null }
        Mockito.`when`(detail.childFragmentManager).thenReturn(detailChildManager)

        harness.rootFragments.add(detail)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        assertEquals("SampleDetailFragment", capturedScreenMessages()[1].optString(MessageKey.NAME))
        val detailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(detailId)
        assertNotEquals(activityId1, detailId)

        // Close the added Fragment: retries run before clearing the visit and logging the host Activity fallback.
        detailResumed = false
        harness.rootFragments.remove(detail)
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, detail)
        flushFrames()

        assertEquals(2, capturedScreenMessages().size)
        val delaysObserved = mutableListOf<Long>()
        while (pendingDelayedRunnables.isNotEmpty()) {
            assertTrue("Exceeded settle retry bound", delaysObserved.size < 10)
            val (runnable, delayMs) = pendingDelayedRunnables.removeAt(0)
            delaysObserved.add(delayMs)
            runnable.run()
        }
        assertEquals(listOf(50L, 100L, 150L, 200L, 250L), delaysObserved)

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals(harness.activity.javaClass.simpleName, msgs[2].optString(MessageKey.NAME))
        val activityId2 = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(activityId2.isNullOrEmpty())
        assertNotEquals(activityId1, activityId2)
        assertNotEquals(detailId, activityId2)
        assertEquals(activityId2, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Another view-destroyed callback while Activity itself is active must not double-log the Activity.
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(3, capturedScreenMessages().size)
    }

    @Test
    fun testClosingAddedFragmentStaysQuietDuringReplacementGapAndWhenFinishing() {
        val harness = createPlainFragmentHarness(taskId = 208)
        val first = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(first)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, first)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val firstId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(firstId)

        // Short gap between two Fragments: first is removed and destroyed, second resumes before retries expire.
        harness.rootFragments.remove(first)
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, first)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(1, pendingDelayedRunnables.size)
        assertEquals(50L, pendingDelayedRunnables[0].second)

        val second = mockPlainFragment(SampleDetailFragment::class.java)
        harness.rootFragments.add(second)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, second)
        flushFrames()
        assertTrue(pendingDelayedRunnables.isEmpty())

        val msgsAfterReplace = capturedScreenMessages()
        assertEquals(2, msgsAfterReplace.size)
        assertEquals("SampleDetailFragment", msgsAfterReplace[1].optString(MessageKey.NAME))
        val secondId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotEquals(firstId, secondId)

        // Finishing Activity must stay quiet when its active Fragment is removed.
        Mockito.`when`(harness.activity.isFinishing).thenReturn(true)
        harness.rootFragments.remove(second)
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, second)
        flushFrames()
        assertTrue(pendingDelayedRunnables.isEmpty())
        assertEquals(2, capturedScreenMessages().size)
    }

    @Test
    fun testPlainFragmentCoveredBehindSkipListedInterstitialDoesNotRestoreStaleId() {
        val harness = createPlainFragmentHarness(taskId = 209)
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        harness.rootFragments.add(home)

        val billingInterstitial = Mockito.mock(SampleDetailActivity::class.java)
        Mockito.`when`(billingInterstitial.taskId).thenReturn(209)
        val billingComponent = Mockito.mock(ComponentName::class.java)
        Mockito.`when`(billingComponent.className).thenReturn("com.android.billingclient.api.ProxyBillingActivity")
        Mockito.`when`(billingInterstitial.componentName).thenReturn(billingComponent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val originalId = appStateManager.getCurrentScreenViewId()
        assertNotNull(originalId)
        assertEquals(1, capturedScreenMessages().size)

        appStateManager.onActivityPaused(harness.activity)
        appStateManager.onActivityResumed(billingInterstitial)
        flushFrames()
        // Host adds another full-screen app Fragment over home while billing is up.
        val overlay = mockPlainFragment(SampleDetailFragment::class.java)
        harness.rootFragments.add(overlay)
        appStateManager.onActivityPaused(billingInterstitial)
        appStateManager.onActivityDestroyed(billingInterstitial)
        appStateManager.onActivityResumed(harness.activity)
        assertNull(appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, overlay)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("SampleDetailFragment", msgs[1].optString(MessageKey.NAME))
        val overlayId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(overlayId.isNullOrEmpty())
        assertNotEquals(originalId, overlayId)
    }

    @Test
    fun testPlainFragmentSkipsWrapperAndSkipListedClassNames() {
        assertTrue(FragmentScreenBridge.isLibraryFragmentClassName("io.flutter.embedding.android.FlutterFragment"))
        assertTrue(FragmentScreenBridge.isLibraryFragmentClassName("com.facebook.react.ReactFragment"))
        assertTrue(FragmentScreenBridge.isLibraryFragmentClassName("com.stripe.android.paymentsheet.PaymentSheetFragment"))
        assertTrue(FragmentScreenBridge.isLibraryFragmentClassName("com.onetrust.otpublishers.headless.UI.fragment.OTBannerFragment"))
        assertFalse(FragmentScreenBridge.isLibraryFragmentClassName("com.example.app.HomeFragment"))

        val harness = createPlainFragmentHarness(taskId = 210)
        val wrapperChild = mockPlainFragment(crc64SampleWrapperFragment::class.java, width = 1080, height = 1900)
        val parent = mockPlainFragment(SampleParentFragment::class.java, width = 1080, height = 2000, children = listOf(wrapperChild))
        harness.rootFragments.add(parent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, parent)
        harness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, wrapperChild)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleParentFragment", msgs[0].optString(MessageKey.NAME))
    }

    @Test
    fun testClosingAddedFragmentPausedWithinSettleWindowLogsHostActivityOnResume() {
        val harness = createPlainFragmentHarness(taskId = 211)

        // Activity shows its own layout first (no full-screen Fragment).
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val activityId1 = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(activityId1)

        var detailResumed = true
        val detailView = Mockito.mock(View::class.java)
        Mockito.`when`(detailView.width).thenReturn(1080)
        Mockito.`when`(detailView.height).thenReturn(2000)
        Mockito.`when`(detailView.visibility).thenReturn(View.VISIBLE)
        val detailChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(detailChildManager.fragments).thenReturn(emptyList())
        val detail = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(detail.isAdded).thenReturn(true)
        Mockito.`when`(detail.isResumed).thenAnswer { detailResumed }
        Mockito.`when`(detail.isHidden).thenReturn(false)
        Mockito.`when`(detail.isRemoving).thenReturn(false)
        Mockito.`when`(detail.isDetached).thenReturn(false)
        Mockito.`when`(detail.view).thenAnswer { if (detailResumed) detailView else null }
        Mockito.`when`(detail.childFragmentManager).thenReturn(detailChildManager)

        harness.rootFragments.add(detail)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)
        val detailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(detailId)
        assertNotEquals(activityId1, detailId)

        // Close the added Fragment and pause while settle retries are still pending.
        detailResumed = false
        harness.rootFragments.remove(detail)
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(1, pendingDelayedRunnables.size)

        appStateManager.onActivityPaused(harness.activity)
        assertTrue(pendingDelayedRunnables.isEmpty())
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Returning to the Activity retries and falls back to the host Activity with a fresh screen_view_id.
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertEquals(2, capturedScreenMessages().size)

        val delaysObserved = mutableListOf<Long>()
        while (pendingDelayedRunnables.isNotEmpty()) {
            assertTrue("Exceeded settle retry bound", delaysObserved.size < 10)
            val (runnable, delayMs) = pendingDelayedRunnables.removeAt(0)
            delaysObserved.add(delayMs)
            runnable.run()
        }
        assertEquals(listOf(50L, 100L, 150L, 200L, 250L), delaysObserved)

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals(harness.activity.javaClass.simpleName, msgs[2].optString(MessageKey.NAME))
        val activityId2 = msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(activityId2.isNullOrEmpty())
        assertNotEquals(activityId1, activityId2)
        assertNotEquals(detailId, activityId2)
        assertEquals(activityId2, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testResumingActivityWithUnmountedActiveFragmentLogsHostFallbackAndMountedStaysQuiet() {
        val harness = createPlainFragmentHarness(taskId = 212)
        var detailViewPresent = true
        val detailView = Mockito.mock(View::class.java)
        Mockito.`when`(detailView.width).thenReturn(1080)
        Mockito.`when`(detailView.height).thenReturn(2000)
        Mockito.`when`(detailView.visibility).thenReturn(View.VISIBLE)
        val detailChildManager = Mockito.mock(FragmentManager::class.java)
        Mockito.`when`(detailChildManager.fragments).thenReturn(emptyList())
        val detail = Mockito.mock(SampleDetailFragment::class.java)
        Mockito.`when`(detail.isAdded).thenReturn(true)
        Mockito.`when`(detail.isResumed).thenReturn(true)
        Mockito.`when`(detail.isHidden).thenReturn(false)
        Mockito.`when`(detail.isRemoving).thenReturn(false)
        Mockito.`when`(detail.isDetached).thenReturn(false)
        Mockito.`when`(detail.view).thenAnswer { if (detailViewPresent) detailView else null }
        Mockito.`when`(detail.childFragmentManager).thenReturn(detailChildManager)
        harness.rootFragments.add(detail)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val detailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(detailId)

        // Normal pause/resume while the Fragment is still mounted keeps the existing visit and ID.
        appStateManager.onActivityPaused(harness.activity)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertTrue(pendingDelayedRunnables.isEmpty())
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Temporary view teardown before resume that recreates the same Fragment deduplicates without re-logging.
        appStateManager.onActivityPaused(harness.activity)
        detailViewPresent = false
        appStateManager.onActivityResumed(harness.activity)
        detailViewPresent = true
        flushFrames()
        assertTrue(pendingDelayedRunnables.isEmpty())
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Fragment removed while paused (no pending overlay-close check): resume settles to the host Activity.
        appStateManager.onActivityPaused(harness.activity)
        harness.rootFragments.remove(detail)
        appStateManager.onActivityResumed(harness.activity)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)

        val delaysObserved = mutableListOf<Long>()
        while (pendingDelayedRunnables.isNotEmpty()) {
            assertTrue("Exceeded settle retry bound", delaysObserved.size < 10)
            val (runnable, delayMs) = pendingDelayedRunnables.removeAt(0)
            delaysObserved.add(delayMs)
            runnable.run()
        }
        assertEquals(listOf(50L, 100L, 150L, 200L, 250L), delaysObserved)

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals(harness.activity.javaClass.simpleName, msgs[1].optString(MessageKey.NAME))
        val activityId = msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertFalse(activityId.isNullOrEmpty())
        assertNotEquals(detailId, activityId)
        assertEquals(activityId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    private fun stubFragmentLifecycle(
        fragment: Fragment,
        state: Lifecycle.State,
        containerId: Int = 0,
        activity: FragmentActivity? = null,
        containerView: View? = null,
        resumed: Boolean = state == Lifecycle.State.RESUMED,
        hasView: Boolean = true,
        view: View? = fragment.view,
    ): Lifecycle {
        val lifecycle = Mockito.mock(Lifecycle::class.java)
        Mockito.`when`(lifecycle.currentState).thenAnswer { state }
        Mockito.`when`(fragment.lifecycle).thenReturn(lifecycle)
        Mockito.`when`(fragment.id).thenReturn(containerId)
        Mockito.`when`(fragment.isResumed).thenReturn(resumed)
        Mockito.`when`(fragment.view).thenAnswer { if (hasView) view else null }
        if (activity != null && containerId != 0 && containerView != null) {
            Mockito.`when`(activity.findViewById<View>(containerId)).thenReturn(containerView)
        }
        return lifecycle
    }

    private fun mockContainerView(width: Int = 1080, height: Int = 2000, visibility: Int = View.VISIBLE): View = Mockito.mock(View::class.java).also {
        Mockito.`when`(it.width).thenReturn(width)
        Mockito.`when`(it.height).thenReturn(height)
        Mockito.`when`(it.visibility).thenReturn(visibility)
    }

    @Test
    fun testEarlyOfferInViewCreatedAndOnResumeReservesTaggedIdAndAdoptsOnLog() {
        val harness = createPlainFragmentHarness(taskId = 301)
        val containerId = 0x5001
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        val homeLifecycle = stubFragmentLifecycle(home, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        val homeId = capturedScreenMessages()[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id")
        assertNotNull(homeId)

        // Replace Home with Detail: Detail is CREATED (onViewCreated) while Home is paused or exiting.
        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.STARTED)
        Mockito.`when`(home.isResumed).thenReturn(false)
        val detail = mockPlainFragment(SampleDetailFragment::class.java, resumed = false)
        val detailLifecycle = stubFragmentLifecycle(detail, Lifecycle.State.CREATED, containerId, harness.activity, containerView, resumed = false)
        harness.rootFragments.add(detail)

        val viewCreatedOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(viewCreatedOfferId)
        assertNotEquals(homeId, viewCreatedOfferId)
        // Rule 5: the active bound ID stays Home's until Detail logs.
        assertEquals(homeId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Second offer in Detail.onResume before frame settle shares the same reserved ID.
        Mockito.`when`(detailLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(detail.isResumed).thenReturn(true)
        harness.rootFragments.remove(home)
        val resumeOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertEquals(viewCreatedOfferId, resumeOfferId)
        assertEquals(homeId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Detail logs and adopts the reserved ID.
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(2, msgs.size)
        assertEquals("SampleDetailFragment", msgs[1].optString(MessageKey.NAME))
        assertEquals(viewCreatedOfferId, msgs[1].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(viewCreatedOfferId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testEarlyOfferInOnCreateViewWithNoViewUsesContainerSizeAndSharesWithOnResume() {
        val harness = createPlainFragmentHarness(taskId = 302)
        val containerId = 0x5002
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(home, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val homeId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(homeId)

        val detail = mockPlainFragment(SampleDetailFragment::class.java, resumed = false)
        val detailView = detail.view
        val detailLifecycle = stubFragmentLifecycle(
            detail,
            Lifecycle.State.CREATED,
            containerId,
            harness.activity,
            containerView,
            resumed = false,
            hasView = false,
            view = detailView,
        )
        harness.rootFragments.clear()
        harness.rootFragments.add(detail)

        val onCreateViewOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(onCreateViewOfferId)
        assertNotEquals(homeId, onCreateViewOfferId)
        assertEquals(homeId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        Mockito.`when`(detail.view).thenReturn(detailView)
        Mockito.`when`(detailLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(detail.isResumed).thenReturn(true)
        assertEquals(onCreateViewOfferId, appStateManager.getOrCreateScreenViewIdForPlacement())

        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        val detailMsg = capturedScreenMessages()[1]
        assertEquals("SampleDetailFragment", detailMsg.optString(MessageKey.NAME))
        assertEquals(onCreateViewOfferId, detailMsg.optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
    }

    @Test
    fun testEarlyOfferReturningToSameFragmentInstanceReservesFreshId() {
        val harness = createPlainFragmentHarness(taskId = 303)
        val containerId = 0x5003
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        val homeLifecycle = stubFragmentLifecycle(home, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val initialHomeId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)

        val detail = mockPlainFragment(SampleDetailFragment::class.java)
        val detailLifecycle = stubFragmentLifecycle(detail, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.clear()
        harness.rootFragments.add(detail)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        val detailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotEquals(initialHomeId, detailId)

        // Pop back to the same Home instance: Home sits at index 0 with CREATED while Detail is still RESUMED.
        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.CREATED)
        Mockito.`when`(home.isResumed).thenReturn(false)
        harness.rootFragments.clear()
        harness.rootFragments.add(home)
        harness.rootFragments.add(detail)

        val backOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(backOfferId)
        assertNotEquals(detailId, backOfferId)
        assertNotEquals(initialHomeId, backOfferId)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Transition finishes; returning Home adopts the reserved ID.
        Mockito.`when`(detailLifecycle.currentState).thenReturn(Lifecycle.State.STARTED)
        Mockito.`when`(detail.isResumed).thenReturn(false)
        harness.rootFragments.remove(detail)
        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(home.isResumed).thenReturn(true)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()

        val msgs = capturedScreenMessages()
        assertEquals(3, msgs.size)
        assertEquals("SampleHomeFragment", msgs[2].optString(MessageKey.NAME))
        assertEquals(backOfferId, msgs[2].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
        assertEquals(backOfferId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testCancelledBackGestureDropsTaggedReservationAndKeepsVisibleFragmentVisit() {
        val harness = createPlainFragmentHarness(taskId = 304)
        val containerId = 0x5004
        val containerView = mockContainerView()
        val detail = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(detail, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(detail)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        val detailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(detailId)

        // Back gesture creates Prev underneath Detail.
        val prev = mockPlainFragment(SampleHomeFragment::class.java, resumed = false)
        stubFragmentLifecycle(prev, Lifecycle.State.CREATED, containerId, harness.activity, containerView, resumed = false)
        harness.rootFragments.add(0, prev)

        val gestureOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(gestureOfferId)
        assertNotEquals(detailId, gestureOfferId)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Gesture cancelled: Prev's view is destroyed and removed; Detail stays visible and keeps detailId.
        assertNotNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))
        harness.registeredCallback?.onFragmentViewDestroyed(harness.fragmentManager, prev)
        harness.rootFragments.remove(prev)
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))
        assertEquals(detailId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Even if Detail re-fires resume or settle runs, it logs no second view.
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, detail)
        flushFrames()
        assertEquals(1, capturedScreenMessages().size)
        assertEquals(detailId, appStateManager.getBoundScreenViewIdForActivity(harness.activity))
    }

    @Test
    fun testPreloadedViewPager2PageSuppressesIdAndParkedStartedPageKeepsVisibleId() {
        val harness = createPlainFragmentHarness(taskId = 305)
        val page1 = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(page1, Lifecycle.State.RESUMED, containerId = 0)
        harness.rootFragments.add(page1)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, page1)
        flushFrames()
        val page1Id = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(page1Id)

        // ViewPager2 preloads page2 off-screen: containerId = 0, lifecycle CREATED, not resumed, unmeasured.
        // With a valid visible binding, an unrelated offscreen/unmeasured CREATED page keeps page1Id and reserves nothing.
        val page2 = mockPlainFragment(SampleDetailFragment::class.java, width = 0, height = 0, resumed = false)
        val page2Lifecycle = stubFragmentLifecycle(page2, Lifecycle.State.CREATED, containerId = 0, resumed = false)
        harness.rootFragments.add(page2)
        assertEquals(page1Id, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))
        assertEquals(page1Id, appStateManager.getBoundScreenViewIdForActivity(harness.activity))

        // Once ViewPager2 parks page2 at STARTED, page1 keeps its own ID.
        Mockito.`when`(page2Lifecycle.currentState).thenReturn(Lifecycle.State.STARTED)
        assertEquals(page1Id, appStateManager.getOrCreateScreenViewIdForPlacement())

        // With no visible binding yet, an unmeasured containerless CREATED Fragment mints an untagged ID the first page adopts.
        val unboundHarness = createPlainFragmentHarness(taskId = 315)
        val unboundPage = mockPlainFragment(SampleDetailFragment::class.java, width = 0, height = 0, resumed = false)
        stubFragmentLifecycle(unboundPage, Lifecycle.State.CREATED, containerId = 0, resumed = false)
        unboundHarness.rootFragments.add(unboundPage)
        appStateManager.onActivityResumed(unboundHarness.activity)
        assertNotNull(appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testEarlyOfferGuardsDialogSmallChildFlagOffAndTaggedReservationIsolation() {
        val harness = createPlainFragmentHarness(taskId = 306)
        val fullContainerId = 0x5006
        val smallContainerId = 0x5007
        val fullContainer = mockContainerView(width = 1080, height = 2000)
        val smallContainer = mockContainerView(width = 300, height = 200)
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(home, Lifecycle.State.RESUMED, fullContainerId, harness.activity, fullContainer)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val homeId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(homeId)

        // DialogFragment opening must leave Home's ID alone.
        val dialog = mockPlainFragment(SampleDialogFragment::class.java, resumed = false)
        stubFragmentLifecycle(dialog, Lifecycle.State.CREATED, fullContainerId, harness.activity, fullContainer, resumed = false)
        harness.rootFragments.add(dialog)
        assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        harness.rootFragments.remove(dialog)

        // Small child container opening must leave Home's ID alone.
        val child = mockPlainFragment(SampleBannerFragment::class.java, width = 300, height = 200, resumed = false)
        stubFragmentLifecycle(child, Lifecycle.State.CREATED, smallContainerId, harness.activity, smallContainer, resumed = false)
        harness.rootFragments.add(child)
        assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        harness.rootFragments.remove(child)

        // Hidden Fragment opening must leave Home's ID alone.
        val hidden = mockPlainFragment(SampleDetailFragment::class.java, hidden = true, resumed = false)
        stubFragmentLifecycle(hidden, Lifecycle.State.CREATED, fullContainerId, harness.activity, fullContainer, resumed = false)
        harness.rootFragments.add(hidden)
        assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        harness.rootFragments.remove(hidden)

        // Tagged reservation for Detail must not survive suspension or be adopted by reservePendingScreenViewId.
        val detail = mockPlainFragment(SampleDetailFragment::class.java, resumed = false)
        stubFragmentLifecycle(detail, Lifecycle.State.CREATED, fullContainerId, harness.activity, fullContainer, resumed = false)
        harness.rootFragments.add(detail)
        val detailOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(detailOfferId)
        assertNotEquals(homeId, detailOfferId)
        assertNull(appStateManager.suspendPendingScreenViewIdForActivity(harness.activity))

        val detailOfferId2 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(detailOfferId2)
        assertNotEquals(homeId, detailOfferId2)
        val navReservedId = appStateManager.reservePendingScreenViewId()
        assertNotEquals(detailOfferId2, navReservedId)
        // Clear the explicit untagged reservation so detailOfferId3 creates a Detail-tagged one.
        assertNotNull(appStateManager.suspendPendingScreenViewIdForActivity(harness.activity))

        // A different Fragment must not adopt Detail's tagged reservation.
        val other = mockPlainFragment(SampleParentFragment::class.java, resumed = true)
        stubFragmentLifecycle(other, Lifecycle.State.RESUMED, fullContainerId, harness.activity, fullContainer)
        val detailOfferId3 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(detailOfferId3)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(detail),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )
        harness.rootFragments.clear()
        harness.rootFragments.add(other)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, other)
        flushFrames()
        val otherMsg = capturedScreenMessages().last()
        assertEquals("SampleParentFragment", otherMsg.optString(MessageKey.NAME))
        assertNotEquals(detailOfferId3, otherMsg.optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))

        // Untagged mintOrAdoptScreenViewId must not adopt a Fragment-tagged reservation.
        val otherId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        val detail2 = mockPlainFragment(SampleDetailFragment::class.java, resumed = false)
        stubFragmentLifecycle(detail2, Lifecycle.State.CREATED, fullContainerId, harness.activity, fullContainer, resumed = false)
        harness.rootFragments.add(detail2)
        val detailOfferId4 = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(detailOfferId4)
        assertNotEquals(otherId, detailOfferId4)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(detail2),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )
        val manualMintedId = appStateManager.mintOrAdoptScreenViewId()
        assertNotEquals(detailOfferId4, manualMintedId)
        harness.rootFragments.remove(detail2)

        // Flag off keeps existing behavior.
        autoLogPageViewEnabled = false
        val beforeFlagOffId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        val incomingFlagOff = mockPlainFragment(SampleDetailFragment::class.java, resumed = false)
        stubFragmentLifecycle(incomingFlagOff, Lifecycle.State.CREATED, fullContainerId, harness.activity, fullContainer, resumed = false)
        harness.rootFragments.add(incomingFlagOff)
        assertEquals(beforeFlagOffId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testFirstFragmentTwoEarlyOffersShareInitialReservation() {
        val harness = createPlainFragmentHarness(taskId = 307)
        val containerId = 0x5008
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java, resumed = false)
        val homeLifecycle = stubFragmentLifecycle(home, Lifecycle.State.CREATED, containerId, harness.activity, containerView, resumed = false)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        val viewCreatedOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        val secondViewCreatedOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(viewCreatedOfferId)
        assertEquals(viewCreatedOfferId, secondViewCreatedOfferId)

        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(home.isResumed).thenReturn(true)
        assertEquals(viewCreatedOfferId, appStateManager.getOrCreateScreenViewIdForPlacement())

        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val msgs = capturedScreenMessages()
        assertEquals(1, msgs.size)
        assertEquals("SampleHomeFragment", msgs[0].optString(MessageKey.NAME))
        assertEquals(viewCreatedOfferId, msgs[0].optJSONObject(MessageKey.ATTRIBUTES)?.optString("screen_view_id"))
    }

    @Test
    fun testCoveredStillResumedFragmentAndInvisibleParentChildAreIgnored() {
        val harness = createPlainFragmentHarness(taskId = 308)
        val containerId = 0x5009
        val containerView = mockContainerView()

        val underlying = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(underlying, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        val top = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(top, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(underlying)
        harness.rootFragments.add(top)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, top)
        flushFrames()
        val topId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(topId)

        // Covered still-resumed Fragment beneath the logged top Fragment must not steal placement IDs.
        assertEquals(topId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Child with VISIBLE view inside an INVISIBLE parent view must not reserve an ID.
        val invisibleParentView = mockContainerView(visibility = View.INVISIBLE)
        val visibleChild = mockPlainFragment(SampleChildFragment::class.java, resumed = false)
        stubFragmentLifecycle(visibleChild, Lifecycle.State.CREATED, containerId, harness.activity, containerView, resumed = false)
        val parent = mockPlainFragment(SampleParentFragment::class.java, visibility = View.INVISIBLE, children = listOf(visibleChild))
        stubFragmentLifecycle(parent, Lifecycle.State.RESUMED, containerId, harness.activity, containerView, view = invisibleParentView)
        harness.rootFragments.add(parent)
        assertEquals(topId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testSmallRootInFullScreenContainerDoesNotReserve() {
        val harness = createPlainFragmentHarness(taskId = 309)
        val containerId = 0x5010
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(home, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val homeId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(homeId)

        // Root view has width=0/height=0 but explicit small layoutParams inside a full-screen container.
        val smallLpView = mockContainerView(width = 0, height = 0)
        val smallLp = android.view.ViewGroup.LayoutParams(120, 80).apply {
            width = 120
            height = 80
        }
        Mockito.`when`(smallLpView.layoutParams).thenReturn(smallLp)
        val smallFrag = mockPlainFragment(SampleBannerFragment::class.java, width = 0, height = 0, resumed = false)
        stubFragmentLifecycle(
            smallFrag,
            Lifecycle.State.CREATED,
            containerId,
            harness.activity,
            containerView,
            resumed = false,
            view = smallLpView,
        )
        harness.rootFragments.add(smallFrag)
        assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))
        harness.rootFragments.remove(smallFrag)
    }

    @Test
    fun testActiveFragmentRecreatingViewKeepsVisitIdAndCoveredTaggedResumedDoesNotOverride() {
        val harness = createPlainFragmentHarness(taskId = 310)
        val containerId = 0x5011
        val containerView = mockContainerView()
        val home = mockPlainFragment(SampleHomeFragment::class.java)
        val homeLifecycle = stubFragmentLifecycle(home, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(home)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, home)
        flushFrames()
        val homeId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(homeId)

        // Active logged Home recreates its view at CREATED without a new visit: must not reserve a dead ID.
        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.CREATED)
        Mockito.`when`(home.isResumed).thenReturn(false)
        assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))

        // Restore Home as RESUMED underneath, reserve a tagged ID for Home, then cover with Detail.
        harness.registeredCallback?.onFragmentPaused(harness.fragmentManager, home)
        val other = mockPlainFragment(SampleParentFragment::class.java)
        stubFragmentLifecycle(other, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.clear()
        harness.rootFragments.add(other)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, other)
        flushFrames()
        val otherId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotEquals(homeId, otherId)

        // Home is still RESUMED and gets a reservation before Top logs first.
        Mockito.`when`(homeLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
        Mockito.`when`(home.isResumed).thenReturn(true)
        harness.rootFragments.clear()
        harness.rootFragments.add(home)
        val homePendingId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotEquals(otherId, homePendingId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(home),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )

        val top = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(top, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(top)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, top)
        flushFrames()
        val topId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(topId)
        assertNotEquals(homePendingId, topId)

        // Even though Home still holds the pending tag, covered still-resumed Home must not override Top.
        assertEquals(topId, appStateManager.getOrCreateScreenViewIdForPlacement())
    }

    @Test
    fun testNestedLoggedChildAllowsReturningCreatedSiblingAndSuppressDoesNotMaskMeasured() {
        val harness = createPlainFragmentHarness(taskId = 311)
        val containerId = 0x5012
        val containerView = mockContainerView()
        val childHome = mockPlainFragment(SampleHomeFragment::class.java, resumed = false)
        stubFragmentLifecycle(childHome, Lifecycle.State.CREATED, containerId, harness.activity, containerView, resumed = false)
        val childDetail = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(childDetail, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        val parent = mockPlainFragment(SampleParentFragment::class.java, children = listOf(childHome, childDetail))
        stubFragmentLifecycle(parent, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(parent)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, childDetail)
        flushFrames()
        val childDetailId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(childDetailId)

        // Offscreen unmeasured CREATED page sits above parent; returning CREATED child underneath must still reserve.
        val offscreen = mockPlainFragment(SampleBannerFragment::class.java, width = 0, height = 0, resumed = false)
        stubFragmentLifecycle(offscreen, Lifecycle.State.CREATED, containerId = 0, resumed = false)
        harness.rootFragments.add(offscreen)

        val returningChildId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(returningChildId)
        assertNotEquals(childDetailId, returningChildId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(childHome),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )
    }

    @Test
    fun testUnreadPreservesFirstReservationExplicitUntaggedLifecycleThrowAndFlagOffClear() {
        // Explicit untagged reservation from reservePendingScreenViewId is preserved for a CREATED Fragment.
        val explicitHarness = createPlainFragmentHarness(taskId = 312)
        val containerId = 0x5013
        val containerView = mockContainerView()
        val first = mockPlainFragment(SampleHomeFragment::class.java, resumed = false)
        stubFragmentLifecycle(first, Lifecycle.State.CREATED, containerId, explicitHarness.activity, containerView, resumed = false)
        explicitHarness.rootFragments.add(first)
        appStateManager.onActivityResumed(explicitHarness.activity)
        val explicitId = appStateManager.reservePendingScreenViewId()
        assertNotNull(explicitId)
        assertEquals(explicitId, appStateManager.getOrCreateScreenViewIdForPlacement())

        // Worker-thread Unread lookup during the first Fragment's pending visit returns the tagged ID without overwriting.
        val workerHarness = createPlainFragmentHarness(taskId = 313)
        val workerFirst = mockPlainFragment(SampleHomeFragment::class.java, resumed = false)
        val workerLifecycle = stubFragmentLifecycle(
            workerFirst,
            Lifecycle.State.CREATED,
            containerId,
            workerHarness.activity,
            containerView,
            resumed = false,
        )
        workerHarness.rootFragments.add(workerFirst)
        appStateManager.onActivityResumed(workerHarness.activity)
        val taggedFirstId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(taggedFirstId)
        // Mockito.mockStatic is thread-local, so simulate a non-main Looper on the test thread.
        val workerLooper = Mockito.mock(Looper::class.java)
        val workerResult = try {
            Mockito.`when`(Looper.myLooper()).thenReturn(workerLooper)
            appStateManager.getOrCreateScreenViewIdForPlacement()
        } finally {
            Mockito.`when`(Looper.myLooper()).thenReturn(mainLooper)
        }
        assertEquals(taggedFirstId, workerResult)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(workerFirst),
            appStateManager.peekActiveFragmentReservationIdentity(workerHarness.activity),
        )

        // Throwing lifecycle read returns Unread instead of None, keeping the live tagged reservation intact.
        Mockito.`when`(workerLifecycle.currentState).thenThrow(IllegalStateException("lifecycle busy"))
        assertEquals(taggedFirstId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(workerFirst),
            appStateManager.peekActiveFragmentReservationIdentity(workerHarness.activity),
        )

        // Disabling AutoLogPageView before onFragmentViewDestroyed still clears the tagged reservation.
        autoLogPageViewEnabled = false
        workerHarness.registeredCallback?.onFragmentViewDestroyed(workerHarness.fragmentManager, workerFirst)
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(workerHarness.activity))
    }

    @Test
    fun testHideShowAlreadyResumedTabKeepsBoundIdWithoutMintingReservation() {
        val harness = createPlainFragmentHarness(taskId = 314)
        val containerId = 0x5014
        val containerView = mockContainerView()
        val tabA = mockPlainFragment(SampleHomeFragment::class.java)
        val tabB = mockPlainFragment(SampleDetailFragment::class.java, hidden = true)
        stubFragmentLifecycle(tabA, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        stubFragmentLifecycle(tabB, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(tabA)
        harness.rootFragments.add(tabB)

        appStateManager.onActivityResumed(harness.activity)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, tabA)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, tabB)
        flushFrames()

        val tabAId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertNotNull(tabAId)
        assertEquals(1, capturedScreenMessages().size)

        // Switch tabs with hide(A).show(B): B stays RESUMED and will not receive another onFragmentResumed.
        Mockito.`when`(tabA.isHidden).thenReturn(true)
        Mockito.`when`(tabB.isHidden).thenReturn(false)
        assertEquals(tabAId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))

        // Repeat past the 2s reservation TTL: offers keep returning tabA's bound ID.
        nowMs += 3_000L
        assertEquals(tabAId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))
        assertEquals(1, capturedScreenMessages().size)

        // During the pending frame after onFragmentResumed, the incoming Fragment still reserves a tagged ID.
        val tabC = mockPlainFragment(SampleParentFragment::class.java)
        stubFragmentLifecycle(tabC, Lifecycle.State.RESUMED, containerId, harness.activity, containerView)
        harness.rootFragments.add(tabC)
        harness.registeredCallback?.onFragmentResumed(harness.fragmentManager, tabC)
        val pendingTabCId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(pendingTabCId)
        assertNotEquals(tabAId, pendingTabCId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(tabC),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )
        flushFrames()
        val tabCId = appStateManager.getBoundScreenViewIdForActivity(harness.activity)
        assertEquals(pendingTabCId, tabCId)
        assertEquals(2, capturedScreenMessages().size)

        // Switching back via hide(C).show(A) keeps tabC's bound ID because A's resume was already handled.
        Mockito.`when`(tabC.isHidden).thenReturn(true)
        Mockito.`when`(tabB.isHidden).thenReturn(true)
        Mockito.`when`(tabA.isHidden).thenReturn(false)
        assertEquals(tabCId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(harness.activity))

        // Once paused, a Fragment returning to RESUMED reserves a fresh tagged ID before onFragmentResumed fires.
        harness.registeredCallback?.onFragmentPaused(harness.fragmentManager, tabB)
        Mockito.`when`(tabA.isHidden).thenReturn(true)
        Mockito.`when`(tabB.isHidden).thenReturn(false)
        val resumedAgainId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(resumedAgainId)
        assertNotEquals(tabCId, resumedAgainId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(tabB),
            appStateManager.peekActiveFragmentReservationIdentity(harness.activity),
        )
    }

    @Test
    fun testPendingResumeEdgeCasesDestroyRevealNestedParentAndInvisibleAtResume() {
        val containerId = 0x5015
        val containerView = mockContainerView()

        // Removing a logged overlay Fragment reveals an already-resumed underlying Fragment during the destroy transition.
        val destroyHarness = createPlainFragmentHarness(taskId = 315)
        val underlying = mockPlainFragment(SampleHomeFragment::class.java)
        val overlay = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(underlying, Lifecycle.State.RESUMED, containerId, destroyHarness.activity, containerView)
        stubFragmentLifecycle(overlay, Lifecycle.State.RESUMED, containerId, destroyHarness.activity, containerView)
        destroyHarness.rootFragments.add(underlying)
        destroyHarness.rootFragments.add(overlay)
        appStateManager.onActivityResumed(destroyHarness.activity)
        destroyHarness.registeredCallback?.onFragmentResumed(destroyHarness.fragmentManager, underlying)
        destroyHarness.registeredCallback?.onFragmentResumed(destroyHarness.fragmentManager, overlay)
        flushFrames()
        val overlayId = appStateManager.getBoundScreenViewIdForActivity(destroyHarness.activity)
        assertNotNull(overlayId)

        destroyHarness.rootFragments.remove(overlay)
        destroyHarness.registeredCallback?.onFragmentViewDestroyed(destroyHarness.fragmentManager, overlay)
        val revealOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(revealOfferId)
        assertNotEquals(overlayId, revealOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(underlying),
            appStateManager.peekActiveFragmentReservationIdentity(destroyHarness.activity),
        )
        flushFrames()
        assertEquals(revealOfferId, appStateManager.getBoundScreenViewIdForActivity(destroyHarness.activity))

        // Full-screen child resuming before its full-screen parent in the same frame keeps the child pending.
        val nestedHarness = createPlainFragmentHarness(taskId = 316)
        val existing = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(existing, Lifecycle.State.RESUMED, containerId, nestedHarness.activity, containerView)
        nestedHarness.rootFragments.add(existing)
        appStateManager.onActivityResumed(nestedHarness.activity)
        nestedHarness.registeredCallback?.onFragmentResumed(nestedHarness.fragmentManager, existing)
        flushFrames()
        val existingId = appStateManager.getBoundScreenViewIdForActivity(nestedHarness.activity)

        val child = mockPlainFragment(SampleChildFragment::class.java)
        val parent = mockPlainFragment(SampleParentFragment::class.java, children = listOf(child))
        stubFragmentLifecycle(child, Lifecycle.State.RESUMED, containerId, nestedHarness.activity, containerView)
        stubFragmentLifecycle(parent, Lifecycle.State.RESUMED, containerId, nestedHarness.activity, containerView)
        nestedHarness.rootFragments.add(parent)
        nestedHarness.registeredCallback?.onFragmentResumed(parent.childFragmentManager, child)
        nestedHarness.registeredCallback?.onFragmentResumed(nestedHarness.fragmentManager, parent)
        val nestedOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(nestedOfferId)
        assertNotEquals(existingId, nestedOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(child),
            appStateManager.peekActiveFragmentReservationIdentity(nestedHarness.activity),
        )
        flushFrames()
        assertEquals(nestedOfferId, appStateManager.getBoundScreenViewIdForActivity(nestedHarness.activity))

        // A Fragment whose root is INVISIBLE at onFragmentResumed still reserves if it becomes VISIBLE before the frame runs.
        val invisibleHarness = createPlainFragmentHarness(taskId = 317)
        val base = mockPlainFragment(SampleHomeFragment::class.java)
        stubFragmentLifecycle(base, Lifecycle.State.RESUMED, containerId, invisibleHarness.activity, containerView)
        invisibleHarness.rootFragments.add(base)
        appStateManager.onActivityResumed(invisibleHarness.activity)
        invisibleHarness.registeredCallback?.onFragmentResumed(invisibleHarness.fragmentManager, base)
        flushFrames()
        val baseId = appStateManager.getBoundScreenViewIdForActivity(invisibleHarness.activity)

        val fadingView = mockContainerView(visibility = View.INVISIBLE)
        val fading = mockPlainFragment(SampleDetailFragment::class.java, visibility = View.INVISIBLE)
        stubFragmentLifecycle(fading, Lifecycle.State.RESUMED, containerId, invisibleHarness.activity, containerView, view = fadingView)
        invisibleHarness.rootFragments.add(fading)
        invisibleHarness.registeredCallback?.onFragmentResumed(invisibleHarness.fragmentManager, fading)
        Mockito.`when`(fadingView.visibility).thenReturn(View.VISIBLE)
        val fadingOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(fadingOfferId)
        assertNotEquals(baseId, fadingOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(fading),
            appStateManager.peekActiveFragmentReservationIdentity(invisibleHarness.activity),
        )
        flushFrames()
        assertEquals(fadingOfferId, appStateManager.getBoundScreenViewIdForActivity(invisibleHarness.activity))
    }

    @Test
    fun testRemovingOverlayDuringExitAnimationAllowsRevealedFragmentToReserve() {
        val containerId = 0x5016
        val containerView = mockContainerView()

        // Popped full-screen overlay leaves fragmentManager.fragments immediately while its exit animation keeps its view alive.
        val exitHarness = createPlainFragmentHarness(taskId = 318)
        val underlying = mockPlainFragment(SampleHomeFragment::class.java)
        val overlay = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(underlying, Lifecycle.State.RESUMED, containerId, exitHarness.activity, containerView)
        stubFragmentLifecycle(overlay, Lifecycle.State.RESUMED, containerId, exitHarness.activity, containerView)
        exitHarness.rootFragments.add(underlying)
        exitHarness.rootFragments.add(overlay)
        appStateManager.onActivityResumed(exitHarness.activity)
        exitHarness.registeredCallback?.onFragmentResumed(exitHarness.fragmentManager, underlying)
        exitHarness.registeredCallback?.onFragmentResumed(exitHarness.fragmentManager, overlay)
        flushFrames()
        val overlayId = appStateManager.getBoundScreenViewIdForActivity(exitHarness.activity)
        assertNotNull(overlayId)

        Mockito.`when`(overlay.isRemoving).thenReturn(true)
        exitHarness.rootFragments.remove(overlay)
        exitHarness.registeredCallback?.onFragmentPaused(exitHarness.fragmentManager, overlay)
        val exitOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(exitOfferId)
        assertNotEquals(overlayId, exitOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(underlying),
            appStateManager.peekActiveFragmentReservationIdentity(exitHarness.activity),
        )

        // Cancelled pop (predictive back rolled back) prunes the leaving entry and returns the overlay's bound ID.
        Mockito.`when`(overlay.isRemoving).thenReturn(false)
        exitHarness.rootFragments.add(overlay)
        assertEquals(overlayId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(exitHarness.activity))
        exitHarness.registeredCallback?.onFragmentResumed(exitHarness.fragmentManager, overlay)

        // Completing the removal after a second exit-animation offer adopts the reserved ID.
        Mockito.`when`(overlay.isRemoving).thenReturn(true)
        exitHarness.rootFragments.remove(overlay)
        exitHarness.registeredCallback?.onFragmentPaused(exitHarness.fragmentManager, overlay)
        val secondExitOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(secondExitOfferId)
        assertNotEquals(overlayId, secondExitOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(underlying),
            appStateManager.peekActiveFragmentReservationIdentity(exitHarness.activity),
        )
        exitHarness.registeredCallback?.onFragmentViewDestroyed(exitHarness.fragmentManager, overlay)
        flushFrames()
        assertEquals(secondExitOfferId, appStateManager.getBoundScreenViewIdForActivity(exitHarness.activity))

        // Popped overlay inside a parent's childFragmentManager reveals the already-resumed parent Fragment.
        val childExitHarness = createPlainFragmentHarness(taskId = 319)
        val parentChildren = mutableListOf<Fragment>()
        val parentHost = mockPlainFragment(SampleParentFragment::class.java, children = parentChildren)
        val overlayChild = mockPlainFragment(SampleChildFragment::class.java)
        stubFragmentLifecycle(parentHost, Lifecycle.State.RESUMED, containerId, childExitHarness.activity, containerView)
        stubFragmentLifecycle(overlayChild, Lifecycle.State.RESUMED, containerId, childExitHarness.activity, containerView)
        childExitHarness.rootFragments.add(parentHost)
        appStateManager.onActivityResumed(childExitHarness.activity)
        childExitHarness.registeredCallback?.onFragmentResumed(childExitHarness.fragmentManager, parentHost)
        flushFrames()
        parentChildren.add(overlayChild)
        childExitHarness.registeredCallback?.onFragmentResumed(parentHost.childFragmentManager, overlayChild)
        flushFrames()
        val overlayChildId = appStateManager.getBoundScreenViewIdForActivity(childExitHarness.activity)
        assertNotNull(overlayChildId)

        Mockito.`when`(overlayChild.isRemoving).thenReturn(true)
        parentChildren.remove(overlayChild)
        childExitHarness.registeredCallback?.onFragmentPaused(parentHost.childFragmentManager, overlayChild)
        val revealedParentOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(revealedParentOfferId)
        assertNotEquals(overlayChildId, revealedParentOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(parentHost),
            appStateManager.peekActiveFragmentReservationIdentity(childExitHarness.activity),
        )

        // Top-level removing overlay reveals a nested already-resumed child Fragment underneath.
        val revealChildHarness = createPlainFragmentHarness(taskId = 320)
        val baseChild = mockPlainFragment(SampleChildFragment::class.java)
        val baseParent = mockPlainFragment(SampleParentFragment::class.java, children = listOf(baseChild))
        val topOverlay = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(baseChild, Lifecycle.State.RESUMED, containerId, revealChildHarness.activity, containerView)
        stubFragmentLifecycle(baseParent, Lifecycle.State.RESUMED, containerId, revealChildHarness.activity, containerView)
        stubFragmentLifecycle(topOverlay, Lifecycle.State.RESUMED, containerId, revealChildHarness.activity, containerView)
        revealChildHarness.rootFragments.add(baseParent)
        appStateManager.onActivityResumed(revealChildHarness.activity)
        revealChildHarness.registeredCallback?.onFragmentResumed(revealChildHarness.fragmentManager, baseParent)
        revealChildHarness.registeredCallback?.onFragmentResumed(baseParent.childFragmentManager, baseChild)
        flushFrames()
        revealChildHarness.rootFragments.add(topOverlay)
        revealChildHarness.registeredCallback?.onFragmentResumed(revealChildHarness.fragmentManager, topOverlay)
        flushFrames()
        val topOverlayId = appStateManager.getBoundScreenViewIdForActivity(revealChildHarness.activity)
        assertNotNull(topOverlayId)

        Mockito.`when`(topOverlay.isRemoving).thenReturn(true)
        revealChildHarness.rootFragments.remove(topOverlay)
        revealChildHarness.registeredCallback?.onFragmentPaused(revealChildHarness.fragmentManager, topOverlay)
        val revealedChildOfferId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(revealedChildOfferId)
        assertNotEquals(topOverlayId, revealedChildOfferId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(baseChild),
            appStateManager.peekActiveFragmentReservationIdentity(revealChildHarness.activity),
        )

        // Removing parent overlay whose child is the active visit reveals underlying even if the parent view faded to INVISIBLE.
        val fadingParentHarness = createPlainFragmentHarness(taskId = 321)
        val baseHome = mockPlainFragment(SampleHomeFragment::class.java)
        val nestedActiveChild = mockPlainFragment(SampleChildFragment::class.java)
        val overlayParentView = mockContainerView(visibility = View.VISIBLE)
        val overlayParent = mockPlainFragment(SampleParentFragment::class.java, children = listOf(nestedActiveChild))
        stubFragmentLifecycle(baseHome, Lifecycle.State.RESUMED, containerId, fadingParentHarness.activity, containerView)
        stubFragmentLifecycle(nestedActiveChild, Lifecycle.State.RESUMED, containerId, fadingParentHarness.activity, containerView)
        stubFragmentLifecycle(
            overlayParent,
            Lifecycle.State.RESUMED,
            containerId,
            fadingParentHarness.activity,
            containerView,
            view = overlayParentView,
        )
        fadingParentHarness.rootFragments.add(baseHome)
        appStateManager.onActivityResumed(fadingParentHarness.activity)
        fadingParentHarness.registeredCallback?.onFragmentResumed(fadingParentHarness.fragmentManager, baseHome)
        flushFrames()
        fadingParentHarness.rootFragments.add(overlayParent)
        fadingParentHarness.registeredCallback?.onFragmentResumed(fadingParentHarness.fragmentManager, overlayParent)
        fadingParentHarness.registeredCallback?.onFragmentResumed(overlayParent.childFragmentManager, nestedActiveChild)
        flushFrames()
        val nestedActiveChildId = appStateManager.getBoundScreenViewIdForActivity(fadingParentHarness.activity)
        assertNotNull(nestedActiveChildId)

        Mockito.`when`(overlayParentView.visibility).thenReturn(View.INVISIBLE)
        Mockito.`when`(overlayParent.isRemoving).thenReturn(true)
        fadingParentHarness.rootFragments.remove(overlayParent)
        fadingParentHarness.registeredCallback?.onFragmentPaused(fadingParentHarness.fragmentManager, overlayParent)
        val afterFadingParentId = appStateManager.getOrCreateScreenViewIdForPlacement()
        assertNotNull(afterFadingParentId)
        assertNotEquals(nestedActiveChildId, afterFadingParentId)
        assertEquals(
            AutoScreenTracker.buildFragmentIdentity(baseHome),
            appStateManager.peekActiveFragmentReservationIdentity(fadingParentHarness.activity),
        )

        // Small, hidden, or non-active full-screen removing Fragments do not weaken hide()/show() suppression.
        val tabHarness = createPlainFragmentHarness(taskId = 322)
        val tabA = mockPlainFragment(SampleHomeFragment::class.java)
        val tabB = mockPlainFragment(SampleDetailFragment::class.java, hidden = true)
        stubFragmentLifecycle(tabA, Lifecycle.State.RESUMED, containerId, tabHarness.activity, containerView)
        stubFragmentLifecycle(tabB, Lifecycle.State.RESUMED, containerId, tabHarness.activity, containerView)
        tabHarness.rootFragments.add(tabA)
        tabHarness.rootFragments.add(tabB)
        appStateManager.onActivityResumed(tabHarness.activity)
        tabHarness.registeredCallback?.onFragmentResumed(tabHarness.fragmentManager, tabA)
        tabHarness.registeredCallback?.onFragmentResumed(tabHarness.fragmentManager, tabB)
        flushFrames()
        val tabAId = appStateManager.getBoundScreenViewIdForActivity(tabHarness.activity)
        assertNotNull(tabAId)

        Mockito.`when`(tabA.isHidden).thenReturn(true)
        Mockito.`when`(tabB.isHidden).thenReturn(false)
        val removingBadge = mockPlainFragment(SampleBannerFragment::class.java, width = 120, height = 120)
        stubFragmentLifecycle(removingBadge, Lifecycle.State.RESUMED, containerId, tabHarness.activity, containerView)
        Mockito.`when`(removingBadge.isRemoving).thenReturn(true)
        tabHarness.registeredCallback?.onFragmentPaused(tabHarness.fragmentManager, removingBadge)
        assertEquals(tabAId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(tabHarness.activity))

        val hiddenRemovingOverlay = mockPlainFragment(SampleParentFragment::class.java, hidden = true)
        stubFragmentLifecycle(hiddenRemovingOverlay, Lifecycle.State.RESUMED, containerId, tabHarness.activity, containerView)
        Mockito.`when`(hiddenRemovingOverlay.isRemoving).thenReturn(true)
        tabHarness.registeredCallback?.onFragmentPaused(tabHarness.fragmentManager, hiddenRemovingOverlay)
        assertEquals(tabAId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(tabHarness.activity))

        val fullScreenBehindTab = mockPlainFragment(SampleDetailFragment::class.java)
        stubFragmentLifecycle(fullScreenBehindTab, Lifecycle.State.RESUMED, containerId, tabHarness.activity, containerView)
        Mockito.`when`(fullScreenBehindTab.isRemoving).thenReturn(true)
        tabHarness.registeredCallback?.onFragmentPaused(tabHarness.fragmentManager, fullScreenBehindTab)
        assertEquals(tabAId, appStateManager.getOrCreateScreenViewIdForPlacement())
        assertNull(appStateManager.peekActiveFragmentReservationIdentity(tabHarness.activity))

        // onFragmentDestroyed and onFragmentDetached clear a leaving active overlay even if onFragmentViewDestroyed did not run.
        val cleanupCases = listOf(
            323 to { fm: FragmentManager, f: Fragment, cb: FragmentManager.FragmentLifecycleCallbacks ->
                cb.onFragmentDestroyed(fm, f)
            },
            324 to { fm: FragmentManager, f: Fragment, cb: FragmentManager.FragmentLifecycleCallbacks ->
                cb.onFragmentDetached(fm, f)
            },
        )
        for ((taskId, clearCallback) in cleanupCases) {
            val cleanupHarness = createPlainFragmentHarness(taskId = taskId)
            val cleanupBase = mockPlainFragment(SampleHomeFragment::class.java)
            val cleanupOverlay = mockPlainFragment(SampleDetailFragment::class.java)
            stubFragmentLifecycle(cleanupBase, Lifecycle.State.RESUMED, containerId, cleanupHarness.activity, containerView)
            stubFragmentLifecycle(cleanupOverlay, Lifecycle.State.RESUMED, containerId, cleanupHarness.activity, containerView)
            cleanupHarness.rootFragments.add(cleanupBase)
            cleanupHarness.rootFragments.add(cleanupOverlay)
            appStateManager.onActivityResumed(cleanupHarness.activity)
            cleanupHarness.registeredCallback?.onFragmentResumed(cleanupHarness.fragmentManager, cleanupBase)
            cleanupHarness.registeredCallback?.onFragmentResumed(cleanupHarness.fragmentManager, cleanupOverlay)
            flushFrames()
            val cleanupOverlayId = appStateManager.getBoundScreenViewIdForActivity(cleanupHarness.activity)
            assertNotNull(cleanupOverlayId)

            Mockito.`when`(cleanupOverlay.isRemoving).thenReturn(true)
            cleanupHarness.rootFragments.remove(cleanupOverlay)
            cleanupHarness.registeredCallback?.onFragmentPaused(cleanupHarness.fragmentManager, cleanupOverlay)
            assertNotEquals(cleanupOverlayId, appStateManager.getOrCreateScreenViewIdForPlacement())
            assertEquals(
                AutoScreenTracker.buildFragmentIdentity(cleanupBase),
                appStateManager.peekActiveFragmentReservationIdentity(cleanupHarness.activity),
            )
            clearCallback(cleanupHarness.fragmentManager, cleanupOverlay, cleanupHarness.registeredCallback!!)
            assertEquals(cleanupOverlayId, appStateManager.getOrCreateScreenViewIdForPlacement())
            assertNull(appStateManager.peekActiveFragmentReservationIdentity(cleanupHarness.activity))
        }
    }
}

@Suppress("ClassName", "ktlint:standard:class-naming")
internal open class crc64SampleWrapperActivity : Activity()

@Suppress("ClassName", "ktlint:standard:class-naming")
internal open class crc64SampleWrapperFragment : Fragment()

internal open class FakeMultiHostFragmentActivity : Activity() {
    open fun getSupportFragmentManager(): Any? = null
}

internal class FakeFragmentManager(private val fragments: List<Any>, private val primary: Any?) {
    fun getFragments(): List<Any> = fragments

    fun getPrimaryNavigationFragment(): Any? = primary
}

internal class FakeNavHostFragment(private val controller: Any, private val childManager: FakeFragmentManager) {
    fun getNavController(): Any = controller

    fun getChildFragmentManager(): Any = childManager
}

internal class FakeDestinationFragment(
    private val tag: String?,
    private val viewOwner: Any,
    private val childMgr: FakeFragmentManager? = null,
    private val navController: Any? = null,
) {
    fun getTag(): String? = tag

    fun getViewLifecycleOwner(): Any = viewOwner

    fun getChildFragmentManager(): Any? = childMgr

    fun getNavController(): Any? = navController
}

private class FakeBackStackEntry

private class FakeFragmentViewOwner

internal open class SampleHomeFragment : Fragment()

internal open class SampleDetailFragment : Fragment()

internal open class SampleParentFragment : Fragment()

internal open class SampleChildFragment : Fragment()

internal open class SampleBannerFragment : Fragment()

internal open class SampleSplitPaneFragment : Fragment()

internal open class SampleDialogFragment : DialogFragment()

internal open class SampleExcludedFragment : Fragment()

internal open class SampleNavHostFragment : Fragment() {
    open fun getNavController(): Any? = null
}
