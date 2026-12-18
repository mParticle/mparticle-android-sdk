package com.mparticle.internal

import android.os.Bundle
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
import com.mparticle.MParticle
import com.mparticle.internal.database.services.AccessUtils
import com.mparticle.internal.database.services.MParticleDBManager
import com.mparticle.testutils.BaseCleanStartedEachTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val loggedScreens = CopyOnWriteArrayList<String>()
    private val screenLatchLock = Any()
    private var awaitedScreen: String? = null
    private var awaitedLatch: CountDownLatch? = null

    @Before
    fun setUpNavigationTest() {
        loggedScreens.clear()
        AutoScreenSkipList.reset()
        NavigationScreenBridge.clearAll()
        AccessUtils.setMessageStoredListener(
            MParticleDBManager.MessageListener { message ->
                if (message?.messageType == Constants.MessageType.SCREEN_VIEW) {
                    val name = message.optString(Constants.MessageKey.NAME)
                    if (name.isNotEmpty()) {
                        loggedScreens.add(name)
                        synchronized(screenLatchLock) {
                            if (name == awaitedScreen) {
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
        NavigationScreenBridge.clearAll()
        AutoScreenSkipList.reset()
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

    private fun awaitScreen(screenName: String, timeoutMs: Long = 5_000L): Boolean {
        val latch = CountDownLatch(1)
        synchronized(screenLatchLock) {
            if (loggedScreens.contains(screenName)) {
                return true
            }
            awaitedScreen = screenName
            awaitedLatch = latch
        }
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS) || loggedScreens.contains(screenName)
        } finally {
            synchronized(screenLatchLock) {
                if (awaitedLatch === latch) {
                    awaitedScreen = null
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
