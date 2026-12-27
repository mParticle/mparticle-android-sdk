package com.mparticle.internal

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class FragmentEarlyOfferTestActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(this).apply {
            id = CONTAINER_ID
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        setContentView(container)
    }

    companion object {
        const val CONTAINER_ID = 0x2001
    }
}

class EarlyOfferHomeFragment : Fragment() {
    var captureOfferOnViewCreated: Boolean = false
    val viewCreatedOfferId = AtomicReference<String?>(null)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View = FrameLayout(inflater.context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (captureOfferOnViewCreated) {
            viewCreatedOfferId.set(
                MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
            )
        }
    }
}

class EarlyOfferDetailFragment : Fragment() {
    val createViewOfferId = AtomicReference<String?>(null)
    val viewCreatedOfferId = AtomicReference<String?>(null)
    val resumedOfferId = AtomicReference<String?>(null)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        createViewOfferId.set(
            MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
        )
        return FrameLayout(inflater.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewCreatedOfferId.set(
            MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
        )
    }

    override fun onResume() {
        super.onResume()
        resumedOfferId.set(
            MParticle.getInstance()?.Internal()?.appStateManager?.getOrCreateScreenViewIdForPlacement(),
        )
    }
}

class EarlyOfferTabAFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View = FrameLayout(inflater.context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
}

class EarlyOfferTabBFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View = FrameLayout(inflater.context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
}

@RunWith(AndroidJUnit4::class)
class PlainFragmentEarlyOfferTest : BaseCleanStartedEachTest() {
    private data class LoggedScreen(val name: String, val screenViewId: String?)

    private val loggedScreens = CopyOnWriteArrayList<LoggedScreen>()
    private val latchLock = Any()
    private var awaitedName: String? = null
    private var awaitedCount = 0
    private var awaitedLatch: CountDownLatch? = null
    private var priorAttachScreenViewId = false

    @Before
    fun setUpEarlyOfferTest() {
        loggedScreens.clear()
        AutoScreenSkipList.reset()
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
                        loggedScreens.add(LoggedScreen(name, screenViewId))
                        synchronized(latchLock) {
                            val target = awaitedName
                            if (target != null && loggedScreens.count { it.name == target } >= awaitedCount) {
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
    fun tearDownEarlyOfferTest() {
        AccessUtils.setMessageStoredListener(null)
        setAttachScreenViewId(priorAttachScreenViewId)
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
    fun testEarlyOffersOnForwardReplaceAndBackPopMatchIncomingFragmentView() {
        val homeRef = AtomicReference<EarlyOfferHomeFragment>()
        val detailRef = AtomicReference<EarlyOfferDetailFragment>()

        ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val home = EarlyOfferHomeFragment()
                homeRef.set(home)
                activity.supportFragmentManager
                    .beginTransaction()
                    .replace(FragmentEarlyOfferTestActivity.CONTAINER_ID, home, "home")
                    .commitNow()
                forceContentLayout(activity)
            }

            if (!awaitFragmentCount("EarlyOfferHomeFragment", 1)) {
                assertTrue("Expected EarlyOfferHomeFragment to log; ${describeState(scenario, homeRef.get(), null)}", false)
            }
            val firstHome = loggedScreens.first { it.name == "EarlyOfferHomeFragment" }
            assertNotNull(firstHome.screenViewId)

            scenario.onActivity { activity ->
                val detail = EarlyOfferDetailFragment()
                detailRef.set(detail)
                activity.supportFragmentManager
                    .beginTransaction()
                    .replace(FragmentEarlyOfferTestActivity.CONTAINER_ID, detail, "detail")
                    .addToBackStack("detail")
                    .commit()
                activity.supportFragmentManager.executePendingTransactions()
                forceContentLayout(activity)
            }

            if (!awaitFragmentCount("EarlyOfferDetailFragment", 1)) {
                assertTrue("Expected EarlyOfferDetailFragment to log; ${describeState(scenario, homeRef.get(), detailRef.get())}", false)
            }
            val detailLog = loggedScreens.first { it.name == "EarlyOfferDetailFragment" }
            assertNotNull(detailLog.screenViewId)
            assertNotEquals(firstHome.screenViewId, detailLog.screenViewId)

            val detail = detailRef.get()!!
            assertFalse("onCreateView offer ID must not be null", detail.createViewOfferId.get().isNullOrEmpty())
            assertEquals(detail.createViewOfferId.get(), detail.viewCreatedOfferId.get())
            assertEquals(detail.createViewOfferId.get(), detail.resumedOfferId.get())
            assertEquals(detail.createViewOfferId.get(), detailLog.screenViewId)

            scenario.onActivity { activity ->
                homeRef.get()!!.captureOfferOnViewCreated = true
                activity.supportFragmentManager.popBackStackImmediate()
                forceContentLayout(activity)
            }

            if (!awaitFragmentCount("EarlyOfferHomeFragment", 2)) {
                assertTrue("Expected returning EarlyOfferHomeFragment to log; ${describeState(scenario, homeRef.get(), detailRef.get())}", false)
            }
            val returnedHomeLog = loggedScreens.filter { it.name == "EarlyOfferHomeFragment" }[1]
            val backOfferId = homeRef.get()!!.viewCreatedOfferId.get()
            assertFalse("Returning Fragment onViewCreated offer ID must not be null", backOfferId.isNullOrEmpty())
            assertNotEquals(detailLog.screenViewId, backOfferId)
            assertNotEquals(firstHome.screenViewId, backOfferId)
            assertEquals(backOfferId, returnedHomeLog.screenViewId)
        }
    }

    @Test
    fun testLaidOutZeroRootInFullScreenContainerDoesNotReserve() {
        val homeRef = AtomicReference<EarlyOfferHomeFragment>()

        ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val home = EarlyOfferHomeFragment()
                homeRef.set(home)
                activity.supportFragmentManager
                    .beginTransaction()
                    .replace(FragmentEarlyOfferTestActivity.CONTAINER_ID, home, "home")
                    .commitNow()
                forceContentLayout(activity)
            }

            if (!awaitFragmentCount("EarlyOfferHomeFragment", 1)) {
                assertTrue("Expected EarlyOfferHomeFragment to log; ${describeState(scenario, homeRef.get(), null)}", false)
            }

            scenario.onActivity { activity ->
                val appStateManager = MParticle.getInstance()!!.Internal().appStateManager
                val homeId = appStateManager.getBoundScreenViewIdForActivity(activity)
                assertNotNull(homeId)

                val zeroFrag = EarlyOfferHomeFragment()
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(FragmentEarlyOfferTestActivity.CONTAINER_ID, zeroFrag, "zero")
                    .commitNow()
                val zeroView = zeroFrag.view
                assertNotNull(zeroView)
                zeroView!!.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.EXACTLY),
                )
                zeroView.layout(0, 0, 0, 0)
                assertEquals(0, zeroView.width)
                assertEquals(0, zeroView.height)
                assertTrue("Expected laid-out zero-sized root view to report isLaidOut=true", zeroView.isLaidOut)
                assertFalse("Expected laid-out zero-sized root view to have no pending layout request", zeroView.isLayoutRequested)
                assertEquals(homeId, appStateManager.getOrCreateScreenViewIdForPlacement())
                assertNull(appStateManager.peekActiveFragmentReservationIdentity(activity))
            }
        }
    }

    @Test
    fun testFirstFragmentOfferInUnmeasuredContainerMatchesItsScreenView() {
        ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
            val detail = EarlyOfferDetailFragment()
            scenario.onActivity { activity ->
                forceContentLayout(activity)
                activity.setContentView(FrameLayout(activity).apply { id = FragmentEarlyOfferTestActivity.CONTAINER_ID })
                activity.supportFragmentManager
                    .beginTransaction()
                    .replace(FragmentEarlyOfferTestActivity.CONTAINER_ID, detail, "detail")
                    .commitNow()
                forceContentLayout(activity)
            }
            assertTrue(awaitFragmentCount("EarlyOfferDetailFragment", 1))
            val logged = loggedScreens.first { it.name == "EarlyOfferDetailFragment" }.screenViewId
            assertNotNull(logged)
            assertEquals(logged, detail.createViewOfferId.get())
            assertEquals(logged, detail.viewCreatedOfferId.get())
            assertEquals(logged, detail.resumedOfferId.get())
        }
    }

    @Test
    fun testPlainFragmentKeepsItsEarlyIdWhileTrackedNavHostIsInBackground() {
        var trackedController: androidx.navigation.NavController? = null
        try {
            ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
                val container = FragmentEarlyOfferTestActivity.CONTAINER_ID
                val navHost = androidx.navigation.fragment.NavHostFragment()
                val home = EarlyOfferHomeFragment()
                val detail = EarlyOfferDetailFragment()
                scenario.onActivity { activity ->
                    activity.supportFragmentManager.beginTransaction().add(container, navHost)
                        .setMaxLifecycle(navHost, androidx.lifecycle.Lifecycle.State.CREATED).commitNow()
                    val controller = navHost.navController
                    trackedController = controller
                    val provider = controller.navigatorProvider
                    val graph = androidx.navigation.NavGraph(provider.getNavigator(androidx.navigation.NavGraphNavigator::class.java))
                    graph.id = View.generateViewId()
                    val start = androidx.navigation.fragment.FragmentNavigator.Destination(
                        provider.getNavigator(androidx.navigation.fragment.FragmentNavigator::class.java),
                    )
                    start.route = "nav_home"
                    start.setClassName(LeafScreenFragment::class.java.name)
                    graph.addDestination(start)
                    graph.setStartDestination("nav_home")
                    controller.graph = graph
                    MParticle.Navigation.track(controller)
                    activity.supportFragmentManager.beginTransaction().add(container, home).commit()
                    activity.supportFragmentManager.executePendingTransactions()
                    forceContentLayout(activity)
                }
                assertTrue("Expected EarlyOfferHomeFragment to log", awaitFragmentCount("EarlyOfferHomeFragment", 1, 3000L))
                scenario.onActivity { activity ->
                    activity.supportFragmentManager.beginTransaction().remove(home).add(container, detail).addToBackStack(null).commit()
                    activity.supportFragmentManager.executePendingTransactions()
                    forceContentLayout(activity)
                }
                assertTrue("Expected EarlyOfferDetailFragment to log", awaitFragmentCount("EarlyOfferDetailFragment", 1, 3000L))
                val detailId = loggedScreens.last { it.name == "EarlyOfferDetailFragment" }.screenViewId
                assertNotNull(detailId)
                assertEquals(detailId, detail.createViewOfferId.get())
                assertEquals(detailId, detail.viewCreatedOfferId.get())
            }
        } finally {
            trackedController?.let { NavigationScreenBridge.untrack(it) }
        }
    }

    @Test
    fun testHideShowTabSwitchDoesNotMintUnusedScreenViewIds() {
        val tabARef = AtomicReference<EarlyOfferTabAFragment>()
        val tabBRef = AtomicReference<EarlyOfferTabBFragment>()

        ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val tabA = EarlyOfferTabAFragment()
                val tabB = EarlyOfferTabBFragment()
                tabARef.set(tabA)
                tabBRef.set(tabB)
                activity.supportFragmentManager
                    .beginTransaction()
                    .add(FragmentEarlyOfferTestActivity.CONTAINER_ID, tabA, "tabA")
                    .add(FragmentEarlyOfferTestActivity.CONTAINER_ID, tabB, "tabB")
                    .hide(tabB)
                    .commitNow()
                forceContentLayout(activity)
            }

            if (!awaitFragmentCount("EarlyOfferTabAFragment", 1)) {
                assertTrue("Expected EarlyOfferTabAFragment to log; ${describeState(scenario, null, null)}", false)
            }
            val tabAId = loggedScreens.first { it.name == "EarlyOfferTabAFragment" }.screenViewId
            assertNotNull(tabAId)

            val immediateOfferId = AtomicReference<String?>(null)
            scenario.onActivity { activity ->
                val appStateManager = MParticle.getInstance()!!.Internal().appStateManager
                activity.supportFragmentManager
                    .beginTransaction()
                    .hide(tabARef.get()!!)
                    .show(tabBRef.get()!!)
                    .commitNow()
                forceContentLayout(activity)
                immediateOfferId.set(appStateManager.getOrCreateScreenViewIdForPlacement())
                assertNull(appStateManager.peekActiveFragmentReservationIdentity(activity))
            }
            assertEquals(tabAId, immediateOfferId.get())

            InstrumentationRegistry.getInstrumentation().runOnMainSync { SystemClock.sleep(3_000L) }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            val laterOfferId = AtomicReference<String?>(null)
            scenario.onActivity { activity ->
                val appStateManager = MParticle.getInstance()!!.Internal().appStateManager
                laterOfferId.set(appStateManager.getOrCreateScreenViewIdForPlacement())
                assertNull(appStateManager.peekActiveFragmentReservationIdentity(activity))
            }
            assertEquals(tabAId, laterOfferId.get())
            assertEquals(
                1,
                loggedScreens.count { it.name == "EarlyOfferTabAFragment" || it.name == "EarlyOfferTabBFragment" },
            )
        }
    }

    @Test
    fun testOfferDuringExitAnimationUsesRevealedFragment() {
        val detail = EarlyOfferDetailFragment()
        ActivityScenario.launch(FragmentEarlyOfferTestActivity::class.java).use { scenario ->
            val container = FragmentEarlyOfferTestActivity.CONTAINER_ID
            scenario.onActivity { activity ->
                activity.supportFragmentManager.beginTransaction().add(container, EarlyOfferHomeFragment()).commitNow()
                forceContentLayout(activity)
            }
            assertTrue("Expected EarlyOfferHomeFragment to log", awaitFragmentCount("EarlyOfferHomeFragment", 1, 3_000L))
            val firstHomeId = loggedScreens.first { it.name == "EarlyOfferHomeFragment" }.screenViewId
            assertNotNull(firstHomeId)
            scenario.onActivity { activity ->
                activity.supportFragmentManager.beginTransaction()
                    .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out, android.R.anim.fade_in, android.R.anim.fade_out)
                    .add(container, detail).addToBackStack(null).commit()
                activity.supportFragmentManager.executePendingTransactions()
                forceContentLayout(activity)
            }
            assertTrue("Expected EarlyOfferDetailFragment to log", awaitFragmentCount("EarlyOfferDetailFragment", 1, 3_000L))
            val detailId = loggedScreens.first { it.name == "EarlyOfferDetailFragment" }.screenViewId
            assertNotNull(detailId)
            var offerId: String? = null
            scenario.onActivity { activity ->
                activity.supportFragmentManager.popBackStackImmediate()
                assertFalse("Expected popped Fragment to leave fragments list", activity.supportFragmentManager.fragments.contains(detail))
                assertNotNull("Expected exit animation to keep popped Fragment view alive", detail.view)
                offerId = MParticle.getInstance()!!.Internal().appStateManager.getOrCreateScreenViewIdForPlacement()
            }
            assertNotNull(offerId)
            assertNotEquals(firstHomeId, offerId)
            assertNotEquals(detailId, offerId)
            assertTrue("Expected returning EarlyOfferHomeFragment to log", awaitFragmentCount("EarlyOfferHomeFragment", 2, 4_000L))
            assertEquals(loggedScreens.last { it.name == "EarlyOfferHomeFragment" }.screenViewId, offerId)
        }
    }

    private fun forceContentLayout(activity: FragmentActivity) {
        val content = activity.findViewById<View>(android.R.id.content) ?: return
        val container = activity.findViewById<View>(FragmentEarlyOfferTestActivity.CONTAINER_ID)
        val width = if (content.width > 0) content.width else 1080
        val height = if (content.height > 0) content.height else 1920
        container?.forceLayout()
        content.forceLayout()
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        content.layout(content.left, content.top, content.left + width, content.top + height)
    }

    private fun describeState(
        scenario: ActivityScenario<FragmentEarlyOfferTestActivity>,
        home: EarlyOfferHomeFragment?,
        detail: EarlyOfferDetailFragment?,
    ): String {
        val snapshot = AtomicReference("unavailable")
        scenario.onActivity { activity ->
            val content = activity.findViewById<View>(android.R.id.content)
            val container = activity.findViewById<ViewGroup>(FragmentEarlyOfferTestActivity.CONTAINER_ID)
            val appStateManager = MParticle.getInstance()?.Internal()?.appStateManager
            val top = FragmentScreenBridge.findTopFullScreenResumedFragment(activity)
            val frags = activity.supportFragmentManager.fragments.joinToString { f ->
                "${f.javaClass.simpleName}(res=${f.isResumed},st=${f.lifecycle.currentState}," +
                    "v=${f.view != null},vis=${f.view?.visibility},sz=${f.view?.width}x${f.view?.height})"
            }
            val topDesc = when (top) {
                is AutoScreenTracker.FragmentScreenState.Found -> "Found(${top.screenName})"
                else -> top.javaClass.simpleName
            }
            snapshot.set(
                "logged=$loggedScreens, top=$topDesc, " +
                    "content=${content?.width}x${content?.height}, " +
                    "container=${container?.width}x${container?.height}(children=${container?.childCount}), " +
                    "bound=${appStateManager?.getBoundScreenViewIdForActivity(activity)}, " +
                    "pendingFrag=${appStateManager?.peekActiveFragmentReservationIdentity(activity)}, " +
                    "homeOffer=${home?.viewCreatedOfferId?.get()}, " +
                    "detailOffers=${detail?.createViewOfferId?.get()}/${detail?.viewCreatedOfferId?.get()}/${detail?.resumedOfferId?.get()}, " +
                    "frags=[$frags]",
            )
        }
        return snapshot.get()
    }

    private fun awaitFragmentCount(fragmentName: String, expected: Int, timeoutMs: Long = 5_000L): Boolean {
        val latch = CountDownLatch(1)
        synchronized(latchLock) {
            if (loggedScreens.count { it.name == fragmentName } >= expected) {
                return true
            }
            awaitedName = fragmentName
            awaitedCount = expected
            awaitedLatch = latch
        }
        return try {
            val stepMs = 50L
            val maxAttempts = ((timeoutMs + stepMs - 1L) / stepMs).coerceAtLeast(1L)
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var attempts = 0L
            while (attempts < maxAttempts) {
                if (loggedScreens.count { it.name == fragmentName } >= expected) {
                    return true
                }
                // Under Robolectric only SystemClock.sleep on the main thread advances the clock used by
                // the delayed Fragment screen-view log, matching AppStateManagerInstrumentedTest.
                instrumentation.runOnMainSync { SystemClock.sleep(stepMs) }
                instrumentation.waitForIdleSync()
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) {
                    return loggedScreens.count { it.name == fragmentName } >= expected
                }
                if (latch.await(minOf(stepMs, remainingMs), TimeUnit.MILLISECONDS)) {
                    return loggedScreens.count { it.name == fragmentName } >= expected
                }
                attempts++
            }
            loggedScreens.count { it.name == fragmentName } >= expected
        } finally {
            synchronized(latchLock) {
                if (awaitedLatch === latch) {
                    awaitedName = null
                    awaitedLatch = null
                }
            }
        }
    }
}
