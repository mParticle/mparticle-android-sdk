package com.mparticle.internal

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.NavController
import androidx.navigation.NavGraph
import androidx.navigation.NavGraphNavigator
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mparticle.MParticle
import com.mparticle.internal.database.services.AccessUtils
import com.mparticle.internal.database.services.MParticleDBManager
import com.mparticle.testutils.BaseCleanStartedEachTest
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class NavHostTestActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(FrameLayout(this@NavHostTestActivity).apply { id = OUTER_CONTAINER_ID })
            addView(FrameLayout(this@NavHostTestActivity).apply { id = SECONDARY_CONTAINER_ID })
        }
        setContentView(root)
    }

    companion object {
        const val OUTER_CONTAINER_ID = 0x1001
        const val SECONDARY_CONTAINER_ID = 0x1002
        const val INNER_CONTAINER_ID = 0x1003
    }
}

class LeafScreenFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View = FrameLayout(inflater.context)
}

class OuterHostScreenFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View = FrameLayout(inflater.context).apply {
        id = NavHostTestActivity.INNER_CONTAINER_ID
    }
}

@RunWith(AndroidJUnit4::class)
class NavigationScreenBridgeNavHostTest : BaseCleanStartedEachTest() {
    private data class LoggedScreen(val name: String, val screenViewId: String?)

    private val loggedScreens = CopyOnWriteArrayList<String>()
    private val loggedScreenDetails = CopyOnWriteArrayList<LoggedScreen>()
    private val screenLatchLock = Any()
    private var awaitedScreen: String? = null
    private var awaitedScreenCount = 1
    private var awaitedLatch: CountDownLatch? = null
    private var priorAttachScreenViewId = false

    @Before
    fun setUpNavigationTest() {
        loggedScreens.clear()
        loggedScreenDetails.clear()
        AutoScreenSkipList.reset()
        NavigationScreenBridge.clearAll()
        priorAttachScreenViewId = setAttachScreenViewId(true)
        AccessUtils.setMessageStoredListener(
            MParticleDBManager.MessageListener { message ->
                if (message?.messageType == Constants.MessageType.SCREEN_VIEW) {
                    val name = message.optString(Constants.MessageKey.NAME)
                    val screenViewId = message
                        .optJSONObject(Constants.MessageKey.ATTRIBUTES)
                        ?.optString("screen_view_id")
                        ?.takeIf { it.isNotEmpty() }
                    if (name.isNotEmpty()) {
                        loggedScreens.add(name)
                        loggedScreenDetails.add(LoggedScreen(name, screenViewId))
                        synchronized(screenLatchLock) {
                            if (name == awaitedScreen && loggedScreens.count { it == name } >= awaitedScreenCount) {
                                awaitedLatch?.countDown()
                            }
                        }
                    }
                }
            },
        )
        MParticle.getInstance()!!
            .Internal()
            .configManager
            .updateConfig(JSONObject().put("flags", JSONObject().put("AutoLogPageView", "True")))
    }

    @After
    fun tearDownNavigationTest() {
        AccessUtils.setMessageStoredListener(null)
        setAttachScreenViewId(priorAttachScreenViewId)
        NavigationScreenBridge.clearAll()
        AutoScreenSkipList.reset()
    }

    private fun setAttachScreenViewId(enabled: Boolean): Boolean {
        val mmField = MParticle::class.java.getDeclaredField("mMessageManager")
        mmField.isAccessible = true
        val messageManager = mmField.get(MParticle.getInstance()!!) as MessageManager
        val flagField = MessageManager::class.java.getDeclaredField("attachScreenViewId")
        flagField.isAccessible = true
        val previous = flagField.getBoolean(messageManager)
        flagField.setBoolean(messageManager, enabled)
        return previous
    }

    @Test
    fun testNavHostAddedAfterActivityResumedLogsStartScreenWhenEntryResumes() {
        val observedCreatedAtTrack = AtomicBoolean(false)
        val navHostRef = AtomicReference<NavHostFragment>()
        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val navHost = NavHostFragment()
                navHostRef.set(navHost)
                val fm = activity.supportFragmentManager
                val callbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentCreated(
                        fm: FragmentManager,
                        f: Fragment,
                        savedInstanceState: Bundle?,
                    ) {
                        if (f === navHost) {
                            val navController = navHost.navController
                            navController.graph = buildFragmentGraph(
                                navController,
                                "late_start",
                                "late_start" to LeafScreenFragment::class.java,
                            )
                            val entryOwner: LifecycleOwner? = navController.currentBackStackEntry
                            val entryState = entryOwner?.lifecycle?.currentState
                            observedCreatedAtTrack.set(entryState == Lifecycle.State.CREATED)
                            MParticle.Navigation.track(navController)
                        }
                    }
                }
                fm.registerFragmentLifecycleCallbacks(callbacks, false)
                try {
                    fm.beginTransaction()
                        .add(NavHostTestActivity.OUTER_CONTAINER_ID, navHost, "late-host")
                        .setMaxLifecycle(navHost, Lifecycle.State.CREATED)
                        .commitNow()
                } finally {
                    fm.unregisterFragmentLifecycleCallbacks(callbacks)
                }
            }

            assertTrue(
                "Expected start entry to be CREATED when tracked in onFragmentCreated after Activity resumed",
                observedCreatedAtTrack.get(),
            )
            assertFalse(
                "Expected CREATED start screen 'late_start' to stay deferred before RESUMED; logged=$loggedScreens",
                loggedScreens.contains("late_start"),
            )

            scenario.onActivity { activity ->
                activity.supportFragmentManager
                    .beginTransaction()
                    .setMaxLifecycle(navHostRef.get()!!, Lifecycle.State.RESUMED)
                    .commitNow()
            }

            assertTrue(
                "Expected deferred start screen 'late_start' to be logged once NavHostFragment reached RESUMED; logged=$loggedScreens",
                awaitScreen("late_start"),
            )
        }
    }

    @Test
    fun testNestedNavHostNavigatingWhileOuterResumedLogsWhenInnerResumes() {
        val innerHostRef = AtomicReference<NavHostFragment>()
        val outerFragmentRef = AtomicReference<OuterHostScreenFragment>()
        val innerStateWhileStarted = AtomicReference<Lifecycle.State?>()

        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val outerHost = NavHostFragment()
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.OUTER_CONTAINER_ID, outerHost, "outer-host")
                    .commitNow()
                outerHost.navController.graph = buildFragmentGraph(
                    outerHost.navController,
                    "outer_shell",
                    "outer_shell" to OuterHostScreenFragment::class.java,
                )
                outerHost.childFragmentManager.executePendingTransactions()
                MParticle.Navigation.track(outerHost.navController)
                val outerOwner: LifecycleOwner? = outerHost.navController.currentBackStackEntry
                assertEquals(
                    Lifecycle.State.RESUMED,
                    outerOwner?.lifecycle?.currentState,
                )

                val outerFragment = outerHost.childFragmentManager.primaryNavigationFragment as? OuterHostScreenFragment
                assertNotNull("Expected OuterHostScreenFragment as active outer destination", outerFragment)
                outerFragmentRef.set(outerFragment)

                val innerHost = NavHostFragment()
                innerHostRef.set(innerHost)
                outerFragment!!
                    .childFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.INNER_CONTAINER_ID, innerHost, "inner-host")
                    .setMaxLifecycle(innerHost, Lifecycle.State.STARTED)
                    .commitNow()
                innerHost.navController.graph = buildFragmentGraph(
                    innerHost.navController,
                    "inner_home",
                    "inner_home" to LeafScreenFragment::class.java,
                    "inner_detail" to LeafScreenFragment::class.java,
                )
                MParticle.Navigation.track(innerHost.navController)
                innerHost.navController.navigate("inner_detail")
                innerHost.childFragmentManager.executePendingTransactions()
                val innerOwner: LifecycleOwner? = innerHost.navController.currentBackStackEntry
                innerStateWhileStarted.set(innerOwner?.lifecycle?.currentState)
            }

            assertTrue("Expected outer_shell to be logged", awaitScreen("outer_shell"))
            assertEquals(
                "Expected inner destination entry to be STARTED while outer entry is RESUMED",
                Lifecycle.State.STARTED,
                innerStateWhileStarted.get(),
            )
            assertFalse(
                "Expected STARTED nested destination 'inner_detail' to stay suppressed before RESUMED",
                loggedScreens.contains("inner_detail"),
            )

            scenario.onActivity {
                val outerFragment = outerFragmentRef.get()!!
                val innerHost = innerHostRef.get()!!
                outerFragment.childFragmentManager
                    .beginTransaction()
                    .setMaxLifecycle(innerHost, Lifecycle.State.RESUMED)
                    .commitNow()
            }

            assertTrue(
                "Expected deferred nested destination 'inner_detail' to be logged once RESUMED; logged=$loggedScreens",
                awaitScreen("inner_detail"),
            )
        }
    }

    @Test
    fun testHiddenTabCappedAtStartedThenDestroyedIsNeverLogged() {
        val visibleHostRef = AtomicReference<NavHostFragment>()
        val hiddenStateAtNavigate = AtomicReference<Lifecycle.State?>()

        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val visibleHost = NavHostFragment()
                visibleHostRef.set(visibleHost)
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.OUTER_CONTAINER_ID, visibleHost, "visible-host")
                    .commitNow()
                visibleHost.navController.graph = buildFragmentGraph(
                    visibleHost.navController,
                    "visible_tab",
                    "visible_tab" to LeafScreenFragment::class.java,
                    "visible_after_destroy" to LeafScreenFragment::class.java,
                )
                MParticle.Navigation.track(visibleHost.navController)

                val hiddenHost = NavHostFragment()
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.SECONDARY_CONTAINER_ID, hiddenHost, "hidden-host")
                    .setMaxLifecycle(hiddenHost, Lifecycle.State.STARTED)
                    .commitNow()
                hiddenHost.navController.graph = buildFragmentGraph(
                    hiddenHost.navController,
                    "hidden_home",
                    "hidden_home" to LeafScreenFragment::class.java,
                    "hidden_detail" to LeafScreenFragment::class.java,
                )
                MParticle.Navigation.track(hiddenHost.navController)
                hiddenHost.navController.navigate("hidden_detail")
                hiddenHost.childFragmentManager.executePendingTransactions()
                val hiddenOwner: LifecycleOwner? = hiddenHost.navController.currentBackStackEntry
                hiddenStateAtNavigate.set(hiddenOwner?.lifecycle?.currentState)

                activity.supportFragmentManager
                    .beginTransaction()
                    .remove(hiddenHost)
                    .commitNow()

                visibleHost.navController.navigate("visible_after_destroy")
            }

            assertEquals(Lifecycle.State.STARTED, hiddenStateAtNavigate.get())
            assertTrue("Expected visible_after_destroy sentinel to be logged", awaitScreen("visible_after_destroy"))
            assertFalse("Hidden tab start screen must not be logged", loggedScreens.contains("hidden_home"))
            assertFalse("Hidden tab destination destroyed before RESUMED must not be logged", loggedScreens.contains("hidden_detail"))
        }
    }

    @Test
    fun testBackNavigationEarlyOfferMatchesReturningFragmentViewId() {
        val navHostRef = AtomicReference<NavHostFragment>()
        val homeRef = AtomicReference<Fragment>()
        val viewCreatedOfferId = AtomicReference<String?>(null)
        val resumedOfferId = AtomicReference<String?>(null)
        val captureOffers = AtomicBoolean(false)

        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val navHost = NavHostFragment()
                navHostRef.set(navHost)
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.OUTER_CONTAINER_ID, navHost, "back-offer-host")
                    .commitNow()
                navHost.navController.graph = buildFragmentGraph(
                    navHost.navController,
                    "home",
                    "home" to LeafScreenFragment::class.java,
                    "detail" to LeafScreenFragment::class.java,
                )
                navHost.childFragmentManager.executePendingTransactions()
                homeRef.set(navHost.childFragmentManager.primaryNavigationFragment)
                navHost.childFragmentManager.registerFragmentLifecycleCallbacks(
                    object : FragmentManager.FragmentLifecycleCallbacks() {
                        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
                            if (captureOffers.get() && f === homeRef.get()) {
                                viewCreatedOfferId.set(
                                    MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
                                )
                            }
                        }

                        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                            if (captureOffers.get() && f === homeRef.get()) {
                                resumedOfferId.set(
                                    MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
                                )
                            }
                        }
                    },
                    false,
                )
                MParticle.Navigation.track(navHost.navController)
            }

            assertTrue("Expected initial home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 1))
            val firstHomeId = loggedScreenDetails.first { it.name == "home" }.screenViewId
            assertNotNull(firstHomeId)

            scenario.onActivity {
                val navHost = navHostRef.get()!!
                navHost.navController.navigate("detail")
                navHost.childFragmentManager.executePendingTransactions()
            }

            assertTrue("Expected detail screen to log; logged=$loggedScreenDetails", awaitScreenCount("detail", 1))
            val detailId = loggedScreenDetails.first { it.name == "detail" }.screenViewId
            assertNotNull(detailId)
            assertNotEquals(firstHomeId, detailId)

            scenario.onActivity {
                captureOffers.set(true)
                val navHost = navHostRef.get()!!
                navHost.navController.popBackStack()
                navHost.childFragmentManager.executePendingTransactions()
            }

            assertTrue("Expected returning home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 2))
            val returnedHomeId = loggedScreenDetails.filter { it.name == "home" }[1].screenViewId
            assertNotNull(returnedHomeId)
            assertNotEquals(detailId, returnedHomeId)

            val offerOnViewCreated = viewCreatedOfferId.get()
            val offerOnResume = resumedOfferId.get()
            assertFalse("Returning home onViewCreated offer ID must not be empty", offerOnViewCreated.isNullOrEmpty())
            assertFalse("Returning home onResume offer ID must not be empty", offerOnResume.isNullOrEmpty())
            assertNotEquals("Returning home onViewCreated offer carried detail's ID", detailId, offerOnViewCreated)
            assertEquals("Returning home onViewCreated offer must match logged screen_view_id", returnedHomeId, offerOnViewCreated)
            assertNotEquals("Returning home onResume offer carried detail's ID", detailId, offerOnResume)
            assertEquals("Returning home onResume offer must match logged screen_view_id", returnedHomeId, offerOnResume)
        }
    }

    @Test
    fun testSystemBackEarlyOfferMatchesReturningFragmentViewId() {
        val navHostRef = AtomicReference<NavHostFragment>()
        val homeRef = AtomicReference<Fragment>()
        val viewCreatedOfferId = AtomicReference<String?>(null)
        val resumedOfferId = AtomicReference<String?>(null)
        val captureOffers = AtomicBoolean(false)

        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val navHost = NavHostFragment()
                navHostRef.set(navHost)
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.OUTER_CONTAINER_ID, navHost, "sys-back-offer-host")
                    .setPrimaryNavigationFragment(navHost)
                    .commitNow()
                navHost.navController.graph = buildFragmentGraph(
                    navHost.navController,
                    "home",
                    "home" to LeafScreenFragment::class.java,
                    "detail" to LeafScreenFragment::class.java,
                )
                navHost.childFragmentManager.executePendingTransactions()
                homeRef.set(navHost.childFragmentManager.primaryNavigationFragment)
                navHost.childFragmentManager.registerFragmentLifecycleCallbacks(
                    object : FragmentManager.FragmentLifecycleCallbacks() {
                        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
                            if (captureOffers.get() && f === homeRef.get()) {
                                viewCreatedOfferId.set(
                                    MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
                                )
                            }
                        }

                        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                            if (captureOffers.get() && f === homeRef.get()) {
                                resumedOfferId.set(
                                    MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
                                )
                            }
                        }
                    },
                    false,
                )
                MParticle.Navigation.track(navHost.navController)
            }

            assertTrue("Expected initial home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 1))
            val firstHomeId = loggedScreenDetails.first { it.name == "home" }.screenViewId
            assertNotNull(firstHomeId)

            scenario.onActivity {
                val navHost = navHostRef.get()!!
                navHost.navController.navigate("detail")
                navHost.childFragmentManager.executePendingTransactions()
            }

            assertTrue("Expected detail screen to log; logged=$loggedScreenDetails", awaitScreenCount("detail", 1))
            val detailId = loggedScreenDetails.first { it.name == "detail" }.screenViewId
            assertNotNull(detailId)
            assertNotEquals(firstHomeId, detailId)

            scenario.onActivity { activity ->
                captureOffers.set(true)
                activity.onBackPressedDispatcher.onBackPressed()
                navHostRef.get()!!.childFragmentManager.executePendingTransactions()
            }

            assertTrue("Expected returning home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 2))
            val returnedHomeId = loggedScreenDetails.filter { it.name == "home" }[1].screenViewId
            assertNotNull(returnedHomeId)
            assertNotEquals(detailId, returnedHomeId)
            assertNotEquals(firstHomeId, returnedHomeId)

            val offerOnViewCreated = viewCreatedOfferId.get()
            val offerOnResume = resumedOfferId.get()
            assertFalse("Returning home onViewCreated offer ID must not be empty", offerOnViewCreated.isNullOrEmpty())
            assertFalse("Returning home onResume offer ID must not be empty", offerOnResume.isNullOrEmpty())
            assertEquals("Returning home onViewCreated offer must match logged screen_view_id", returnedHomeId, offerOnViewCreated)
            assertEquals("Returning home onResume offer must match logged screen_view_id", returnedHomeId, offerOnResume)
        }
    }

    @Test
    fun testFragmentManagerFirstBackOfferMatchesPreviousBackStackEntry() {
        val navHostRef = AtomicReference<NavHostFragment>()
        val returningOfferId = AtomicReference<String?>(null)
        val boundDuringOfferId = AtomicReference<String?>(null)
        val detailOfferId = AtomicReference<String?>(null)

        ActivityScenario.launch(NavHostTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val navHost = NavHostFragment()
                navHostRef.set(navHost)
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(NavHostTestActivity.OUTER_CONTAINER_ID, navHost, "fm-first-back-host")
                    .setPrimaryNavigationFragment(navHost)
                    .commitNow()
                navHost.navController.graph = buildFragmentGraph(
                    navHost.navController,
                    "home",
                    "home" to LeafScreenFragment::class.java,
                    "detail" to LeafScreenFragment::class.java,
                )
                navHost.childFragmentManager.executePendingTransactions()
                MParticle.Navigation.track(navHost.navController)
            }

            assertTrue("Expected initial home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 1))
            val firstHomeId = loggedScreenDetails.first { it.name == "home" }.screenViewId
            assertNotNull(firstHomeId)

            scenario.onActivity {
                val navHost = navHostRef.get()!!
                navHost.navController.navigate("detail")
                navHost.childFragmentManager.executePendingTransactions()
            }

            assertTrue("Expected detail screen to log; logged=$loggedScreenDetails", awaitScreenCount("detail", 1))
            val detailId = loggedScreenDetails.first { it.name == "detail" }.screenViewId
            assertNotNull(detailId)
            assertNotEquals(firstHomeId, detailId)

            scenario.onActivity { activity ->
                val appStateManager = MParticle.getInstance()!!.Internal().appStateManager
                detailOfferId.set(appStateManager.getOrCreateScreenViewIdForPlacement())

                val navHost = navHostRef.get()!!
                val homeEntry = navHost.navController.previousBackStackEntry!!
                val returningHome = LeafScreenFragment()
                val callback = object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
                        if (f === returningHome) {
                            returningOfferId.set(appStateManager.getOrCreateScreenViewIdForPlacement())
                            boundDuringOfferId.set(appStateManager.getBoundScreenViewIdForActivity(activity))
                        }
                    }
                }
                navHost.childFragmentManager.registerFragmentLifecycleCallbacks(callback, false)
                try {
                    // Simulate Navigation 2.7+ system Back where FragmentManager restores the previous entry's
                    // tagged Fragment as primaryNavigationFragment before NavController updates currentBackStackEntry.
                    navHost.childFragmentManager
                        .beginTransaction()
                        .add(navHost.view!!.id, returningHome, homeEntry.id)
                        .setPrimaryNavigationFragment(returningHome)
                        .commitNow()
                } finally {
                    navHost.childFragmentManager.unregisterFragmentLifecycleCallbacks(callback)
                    navHost.childFragmentManager.beginTransaction().remove(returningHome).commitNow()
                }
                navHost.navController.popBackStack()
                navHost.childFragmentManager.executePendingTransactions()
            }

            assertEquals("Offer while detail is primary must stay on detail", detailId, detailOfferId.get())
            assertTrue("Expected returning home screen to log; logged=$loggedScreenDetails", awaitScreenCount("home", 2))
            val returnedHomeId = loggedScreenDetails.filter { it.name == "home" }[1].screenViewId
            assertNotNull(returnedHomeId)
            assertNotEquals(detailId, returnedHomeId)
            assertNotEquals(firstHomeId, returnedHomeId)

            val offerId = returningOfferId.get()
            assertFalse("Returning home offer ID must not be empty", offerId.isNullOrEmpty())
            assertNotEquals("Returning home offer must not carry detail's ID", detailId, offerId)
            assertEquals("Detail must remain bound while returning home offer is tentative", detailId, boundDuringOfferId.get())
            assertEquals("Returning home must adopt its reserved offer ID", offerId, returnedHomeId)
        }
    }

    private fun awaitScreenCount(screenName: String, expected: Int, timeoutMs: Long = 5_000L): Boolean {
        val latch = CountDownLatch(1)
        synchronized(screenLatchLock) {
            if (loggedScreens.count { it == screenName } >= expected) {
                return true
            }
            awaitedScreen = screenName
            awaitedScreenCount = expected
            awaitedLatch = latch
        }
        return try {
            val stepMs = 50L
            val maxAttempts = ((timeoutMs + stepMs - 1L) / stepMs).coerceAtLeast(1L)
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var attempts = 0L
            while (attempts < maxAttempts) {
                if (loggedScreens.count { it == screenName } >= expected) {
                    return true
                }
                instrumentation.runOnMainSync { SystemClock.sleep(stepMs) }
                instrumentation.waitForIdleSync()
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) {
                    return loggedScreens.count { it == screenName } >= expected
                }
                if (latch.await(minOf(stepMs, remainingMs), TimeUnit.MILLISECONDS)) {
                    return loggedScreens.count { it == screenName } >= expected
                }
                attempts++
            }
            loggedScreens.count { it == screenName } >= expected
        } finally {
            synchronized(screenLatchLock) {
                if (awaitedLatch === latch) {
                    awaitedScreen = null
                    awaitedScreenCount = 1
                    awaitedLatch = null
                }
            }
        }
    }

    private fun awaitScreen(screenName: String, timeoutMs: Long = 5_000L): Boolean {
        val latch = CountDownLatch(1)
        synchronized(screenLatchLock) {
            if (loggedScreens.contains(screenName)) {
                return true
            }
            awaitedScreen = screenName
            awaitedScreenCount = 1
            awaitedLatch = latch
        }
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS) || loggedScreens.contains(screenName)
        } finally {
            synchronized(screenLatchLock) {
                if (awaitedLatch === latch) {
                    awaitedScreen = null
                    awaitedScreenCount = 1
                    awaitedLatch = null
                }
            }
        }
    }

    private fun buildFragmentGraph(
        navController: NavController,
        startRoute: String,
        vararg destinations: Pair<String, Class<out Fragment>>,
    ): NavGraph {
        val provider = navController.navigatorProvider
        val graphNavigator = provider.getNavigator(NavGraphNavigator::class.java)
        val fragmentNavigator = provider.getNavigator(FragmentNavigator::class.java)
        val graph = NavGraph(graphNavigator).apply {
            id = View.generateViewId()
        }
        for ((route, fragmentClass) in destinations) {
            val destination = FragmentNavigator.Destination(fragmentNavigator).apply {
                this.route = route
                setClassName(fragmentClass.name)
            }
            graph.addDestination(destination)
        }
        graph.setStartDestination(startRoute)
        return graph
    }
}
