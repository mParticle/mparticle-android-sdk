package com.mparticle.compose

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.internal.AutoScreenTracker
import com.mparticle.internal.MessageManager
import com.mparticle.internal.messages.BaseMPMessage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class NavHostTrackScreenTestActivity : ComponentActivity()

@RunWith(AndroidJUnit4::class)
@SuppressLint("RestrictedApi")
class NavHostTrackScreenTest {
    private data class LoggedScreen(
        val name: String,
        val attributes: Map<String, String>?,
        val screenViewId: String?,
    )

    private lateinit var scenario: ActivityScenario<NavHostTrackScreenTestActivity>
    private lateinit var recordedScreens: CopyOnWriteArrayList<LoggedScreen>

    @Before
    fun setUp() {
        recordedScreens = CopyOnWriteArrayList()
        AutoScreenTracker.resetNavigationListeners()
        AutoScreenTracker.resetComposeScreenRegistry()
        MParticle.setInstance(null)

        scenario = ActivityScenario.launch(NavHostTrackScreenTestActivity::class.java)
        scenario.onActivity { activity ->
            val options = MParticleOptions.builder(activity)
                .credentials("test-key", "test-secret")
                .environment(MParticle.Environment.Development)
                .build()
            MParticle.start(options)
            val instance = MParticle.getInstance()!!
            val recorder = object : MessageManager() {
                override fun logScreen(event: MPEvent?, started: Boolean, screenViewId: String?): BaseMPMessage? {
                    if (started && event != null) {
                        recordedScreens.add(
                            LoggedScreen(
                                name = event.eventName,
                                attributes = event.customAttributeStrings?.let { HashMap(it) },
                                screenViewId = screenViewId,
                            ),
                        )
                    }
                    return null
                }
            }
            val messageManagerField = MParticle::class.java.getDeclaredField("mMessageManager")
            messageManagerField.isAccessible = true
            messageManagerField.set(instance, recorder)
            instance.Internal().appStateManager.setMessageManager(recorder)
            instance.Internal().appStateManager.onActivityResumed(activity)
        }
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) {
            scenario.close()
        }
        AutoScreenTracker.resetNavigationListeners()
        AutoScreenTracker.resetComposeScreenRegistry()
        MParticle.setInstance(null)
    }

    private fun awaitChoreographerFrames(frameCount: Int = 4) {
        val latch = CountDownLatch(1)
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            val choreographer = Choreographer.getInstance()
            fun scheduleRemaining(remaining: Int) {
                if (remaining <= 0) {
                    mainHandler.post { latch.countDown() }
                } else {
                    choreographer.postFrameCallback {
                        mainHandler.post { scheduleRemaining(remaining - 1) }
                    }
                }
            }
            scheduleRemaining(frameCount)
        }
        assertTrue("Timed out waiting for Choreographer frames", latch.await(10, TimeUnit.SECONDS))
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate()) {
            assertTrue(message, System.nanoTime() < deadlineNs)
            awaitChoreographerFrames(1)
        }
    }

    @Test
    fun trackScreenInsideNavHostRouteLogsOnlyClaimNotRoute() {
        val navControllerRef = AtomicReference<NavHostController>()
        var page by mutableIntStateOf(0)

        scenario.onActivity { activity ->
            activity.setContent {
                val controller = rememberTrackedNavController()
                navControllerRef.set(controller)
                NavHost(navController = controller, startDestination = "home") {
                    composable("home") {}
                    composable("promo") {
                        TrackScreen(name = "PromoBanner")
                    }
                    composable("pager") {
                        TrackScreen(name = "Pager", id = page)
                    }
                }
            }
        }
        awaitCondition("NavHost controller did not initialize") { navControllerRef.get() != null }
        awaitChoreographerFrames(4)

        scenario.onActivity {
            MParticle.getInstance()!!.Internal().configManager.updateConfig(
                JSONObject().put("flags", JSONObject().put("AutoLogPageView", "True")),
            )
        }

        awaitCondition("Expected start destination 'home' to log") { recordedScreens.isNotEmpty() }
        awaitChoreographerFrames(3)
        assertEquals(listOf("home"), recordedScreens.map { it.name })
        assertEquals("true", recordedScreens.last().attributes?.get("is_auto_page_view"))

        recordedScreens.clear()
        scenario.onActivity {
            navControllerRef.get().navigate("promo")
        }
        awaitCondition("Expected 'PromoBanner' claim to log") { recordedScreens.isNotEmpty() }
        awaitChoreographerFrames(4)

        assertEquals(listOf("PromoBanner"), recordedScreens.map { it.name })
        val promoView = recordedScreens.single()
        assertFalse(promoView.attributes?.containsKey("is_auto_page_view") == true)
        assertNotNull(promoView.screenViewId)
        assertTrue(promoView.screenViewId!!.isNotBlank())
        assertEquals(
            promoView.screenViewId,
            MParticle.getInstance()!!.Internal().appStateManager.getOrCreateScreenViewIdForPlacement(),
        )

        recordedScreens.clear()
        scenario.onActivity {
            navControllerRef.get().navigate("pager")
        }
        awaitCondition("Expected 'Pager' claim to log") { recordedScreens.isNotEmpty() }
        awaitChoreographerFrames(4)

        assertEquals(listOf("Pager"), recordedScreens.map { it.name })
        val firstPageId = recordedScreens.single().screenViewId
        assertNotNull(firstPageId)

        scenario.onActivity {
            page = 1
        }
        awaitCondition("Expected second 'Pager' claim to log") { recordedScreens.size >= 2 }
        awaitChoreographerFrames(4)

        assertEquals(listOf("Pager", "Pager"), recordedScreens.map { it.name })
        val secondPageId = recordedScreens.last().screenViewId
        assertNotNull(secondPageId)
        assertNotEquals(firstPageId, secondPageId)
    }
}
