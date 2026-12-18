package com.mparticle.compose

import android.app.Activity
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import com.mparticle.MParticle
import com.mparticle.internal.AutoScreenTracker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

class TrackedNavControllerTest {
    private lateinit var mockActivity: Activity

    @Before
    fun setUp() {
        AutoScreenTracker.resetNavigationListeners()
        mockActivity = Mockito.mock(Activity::class.java)
    }

    @After
    fun tearDown() {
        AutoScreenTracker.resetNavigationListeners()
        MParticle.setInstance(null)
    }

    @Test
    fun rememberTrackedNavControllerTracksOnceAndUntracksOnDispose() = runBlocking(ImmediateFrameClock) {
        var recompositionTrigger by mutableStateOf(0)
        var capturedController: NavHostController? = null

        Mockito.mockStatic(MParticle.Navigation::class.java).use { navStatic ->
            val recomposer = Recomposer(coroutineContext)
            val recomposeJob = launch(start = CoroutineStart.UNDISPATCHED) {
                recomposer.runRecomposeAndApplyChanges()
            }
            val composition = Composition(UnitApplier(), recomposer)
            try {
                composition.setContent {
                    CompositionLocalProvider(LocalContext provides mockActivity) {
                        if (recompositionTrigger >= 0) {
                            val controller = rememberTrackedNavController()
                            if (capturedController == null) {
                                capturedController = controller
                            } else {
                                assertSame(capturedController, controller)
                            }
                        }
                    }
                }

                val controller = capturedController
                assertNotNull(controller)
                navStatic.verify({ MParticle.Navigation.track(controller!!) }, Mockito.times(1))
                navStatic.verify({ MParticle.Navigation.untrack(controller!!) }, Mockito.never())

                // Recomposition must not re-attach a duplicate listener.
                recompositionTrigger = 1
                Snapshot.sendApplyNotifications()
                recomposer.awaitIdle()

                navStatic.verify({ MParticle.Navigation.track(controller!!) }, Mockito.times(1))
                navStatic.verify({ MParticle.Navigation.untrack(controller!!) }, Mockito.never())
            } finally {
                composition.dispose()
                recomposer.close()
                recomposeJob.join()
            }

            // Disposal must untrack the controller exactly once.
            navStatic.verify({ MParticle.Navigation.untrack(capturedController!!) }, Mockito.times(1))
        }
    }

    private class UnitApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) {}

        override fun insertBottomUp(index: Int, instance: Unit) {}

        override fun remove(index: Int, count: Int) {}

        override fun move(from: Int, to: Int, count: Int) {}

        override fun onClear() {}
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R = onFrame(System.nanoTime())
    }
}
