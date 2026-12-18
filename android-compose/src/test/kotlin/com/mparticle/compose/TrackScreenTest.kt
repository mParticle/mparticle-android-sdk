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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.LifecycleOwner
import com.mparticle.MParticle
import com.mparticle.internal.AutoScreenTracker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito

class TrackScreenTest {
    private lateinit var mockMParticle: MParticle
    private lateinit var mockInternal: MParticle.Internal
    private lateinit var mockTracker: AutoScreenTracker
    private lateinit var mockActivity: Activity
    private lateinit var mockLifecycleOwner: LifecycleOwner

    @Before
    fun setUp() {
        AutoScreenTracker.resetComposeScreenRegistry()
        mockMParticle = Mockito.mock(MParticle::class.java)
        mockInternal = Mockito.mock(MParticle.Internal::class.java)
        mockTracker = Mockito.mock(AutoScreenTracker::class.java)
        mockActivity = Mockito.mock(Activity::class.java)
        mockLifecycleOwner = Mockito.mock(LifecycleOwner::class.java)
        Mockito.`when`(mockMParticle.Internal()).thenReturn(mockInternal)
        Mockito.`when`(mockInternal.autoScreenTracker).thenReturn(mockTracker)
        MParticle.setInstance(mockMParticle)
    }

    @After
    fun tearDown() {
        AutoScreenTracker.resetComposeScreenRegistry()
        MParticle.setInstance(null)
    }

    @Test
    fun trackScreenLogsOncePerClaimAndReadsLatestAttributesWithoutReloggingOnRecomposition() = runBlocking(ImmediateFrameClock) {
        var counter by mutableStateOf(0)
        var attrs by mutableStateOf<Map<String, String>>(mapOf("step" to "1"))
        val claimedTokenCaptor = ArgumentCaptor.forClass(Any::class.java)
        val releasedTokenCaptor = ArgumentCaptor.forClass(Any::class.java)

        @Suppress("UNCHECKED_CAST")
        val providerCaptor = ArgumentCaptor.forClass(Function0::class.java) as ArgumentCaptor<() -> Map<String, String>?>

        val recomposer = Recomposer(coroutineContext)
        val recomposeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        val composition = Composition(UnitApplier(), recomposer)
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides mockActivity,
                    LocalLifecycleOwner provides mockLifecycleOwner,
                ) {
                    if (counter >= 0) {
                        TrackScreen(name = "Catalog", attributes = attrs)
                    }
                }
            }

            Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenClaimed(
                Mockito.eq(mockActivity),
                captureNonNull(claimedTokenCaptor),
                Mockito.eq("Catalog"),
                Mockito.isNull(),
                Mockito.isNull(),
                captureProvider(providerCaptor),
                Mockito.eq(mockLifecycleOwner),
            )
            assertEquals(mapOf("step" to "1"), providerCaptor.value.invoke())
            Mockito.verify(mockMParticle, Mockito.never()).logScreen(Mockito.anyString())
            Mockito.verify(mockMParticle, Mockito.never()).logScreen(Mockito.anyString(), Mockito.any())

            // Recompose with same name and id (with updated attributes): no re-claim, but provider reads latest map.
            counter = 1
            attrs = mapOf("step" to "2")
            Snapshot.sendApplyNotifications()
            recomposer.awaitIdle()

            assertEquals(mapOf("step" to "2"), providerCaptor.value.invoke())
            Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenClaimed(
                Mockito.any(),
                anyNonNull(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
            )
            Mockito.verify(mockTracker, Mockito.never()).onComposeScreenReleased(Mockito.any(), anyNonNull())
        } finally {
            composition.dispose()
            recomposer.close()
            recomposeJob.join()
        }

        // Disposal releases the exact token that was claimed.
        Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenReleased(
            Mockito.eq(mockActivity),
            captureNonNull(releasedTokenCaptor),
        )
        assertEquals(claimedTokenCaptor.value, releasedTokenCaptor.value)
    }

    @Test
    fun trackScreenChangedIdDisposesOldClaimAndLogsNewVisit() = runBlocking(ImmediateFrameClock) {
        var visitId by mutableStateOf("item-1")
        val tokenCaptor = ArgumentCaptor.forClass(Any::class.java)
        val idCaptor = ArgumentCaptor.forClass(Any::class.java)
        val releasedTokenCaptor = ArgumentCaptor.forClass(Any::class.java)

        val recomposer = Recomposer(coroutineContext)
        val recomposeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        val composition = Composition(UnitApplier(), recomposer)
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides mockActivity,
                    LocalLifecycleOwner provides mockLifecycleOwner,
                ) {
                    TrackScreen(name = "ProductDetail", attributes = mapOf("id" to visitId), id = visitId)
                }
            }

            visitId = "item-2"
            Snapshot.sendApplyNotifications()
            recomposer.awaitIdle()

            Mockito.verify(mockTracker, Mockito.times(2)).onComposeScreenClaimed(
                Mockito.eq(mockActivity),
                captureNonNull(tokenCaptor),
                Mockito.eq("ProductDetail"),
                Mockito.isNull(),
                idCaptor.capture(),
                Mockito.any(),
                Mockito.eq(mockLifecycleOwner),
            )
            assertEquals(listOf("item-1", "item-2"), idCaptor.allValues)
            Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenReleased(
                Mockito.eq(mockActivity),
                captureNonNull(releasedTokenCaptor),
            )
            assertEquals(tokenCaptor.allValues[0], releasedTokenCaptor.value)
        } finally {
            composition.dispose()
            recomposer.close()
            recomposeJob.join()
        }

        val finalReleasedCaptor = ArgumentCaptor.forClass(Any::class.java)
        Mockito.verify(mockTracker, Mockito.times(2)).onComposeScreenReleased(
            Mockito.eq(mockActivity),
            captureNonNull(finalReleasedCaptor),
        )
        assertEquals(tokenCaptor.allValues[1], finalReleasedCaptor.allValues[1])
    }

    @Test
    fun excludeFromScreenTrackingSuppressesHostAndNestedClaimsWithoutBlockingManualLogScreen() = runBlocking(ImmediateFrameClock) {
        val excludedTokenCaptor = ArgumentCaptor.forClass(Any::class.java)
        val releasedTokenCaptor = ArgumentCaptor.forClass(Any::class.java)
        val recomposer = Recomposer(coroutineContext)
        val recomposeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            recomposer.runRecomposeAndApplyChanges()
        }
        val composition = Composition(UnitApplier(), recomposer)
        try {
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides mockActivity,
                    LocalLifecycleOwner provides mockLifecycleOwner,
                ) {
                    ExcludeFromScreenTracking {
                        TrackScreen(name = "HiddenScreen", attributes = mapOf("k" to "v"))
                        MParticle.getInstance()?.logScreen("ManualScreen")
                    }
                }
            }

            Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenExcluded(
                Mockito.eq(mockActivity),
                captureNonNull(excludedTokenCaptor),
                Mockito.eq(mockLifecycleOwner),
            )
            Mockito.verify(mockTracker, Mockito.never()).onComposeScreenClaimed(
                Mockito.any(),
                anyNonNull(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
            )
            Mockito.verify(mockMParticle, Mockito.times(1)).logScreen("ManualScreen")
        } finally {
            composition.dispose()
            recomposer.close()
            recomposeJob.join()
        }

        Mockito.verify(mockTracker, Mockito.times(1)).onComposeScreenExclusionReleased(
            Mockito.eq(mockActivity),
            captureNonNull(releasedTokenCaptor),
        )
        assertEquals(excludedTokenCaptor.value, releasedTokenCaptor.value)
    }

    @Test
    fun trackScreenBeforeMParticleStartDoesNotThrowAndCleansUpOnDispose() {
        runBlocking(ImmediateFrameClock) {
            MParticle.setInstance(null)
            val recomposer = Recomposer(coroutineContext)
            val recomposeJob = launch(start = CoroutineStart.UNDISPATCHED) {
                recomposer.runRecomposeAndApplyChanges()
            }
            val composition = Composition(UnitApplier(), recomposer)
            try {
                composition.setContent {
                    CompositionLocalProvider(
                        LocalContext provides mockActivity,
                        LocalLifecycleOwner provides mockLifecycleOwner,
                    ) {
                        TrackScreen(name = "PreStartScreen", attributes = mapOf("stage" to "init"), id = "p1")
                    }
                }
            } finally {
                composition.dispose()
                recomposer.close()
                recomposeJob.join()
            }

            // Once disposed before start, restoring MParticle must not see a live claim.
            MParticle.setInstance(mockMParticle)
            Mockito.verify(mockTracker, Mockito.never()).onComposeScreenClaimed(
                Mockito.any(),
                anyNonNull(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
            )
        }
    }

    @Test
    fun trackScreenBytecodeHasZeroReferencesToAndroidxNavigation() {
        val stream = Class.forName("com.mparticle.compose.TrackScreenKt")
            .getResourceAsStream("TrackScreenKt.class")
        assertNotNull("Expected TrackScreenKt.class on test classpath", stream)
        val bytecodeText = stream!!.use { String(it.readBytes(), Charsets.ISO_8859_1) }
        assertFalse(
            "TrackScreenKt must never reference androidx.navigation classes",
            bytecodeText.contains("androidx/navigation") || bytecodeText.contains("androidx.navigation"),
        )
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

    private fun anyNonNull(): Any = Mockito.any() ?: Any()

    private fun captureNonNull(captor: ArgumentCaptor<Any>): Any = captor.capture() ?: Any()

    private fun captureProvider(captor: ArgumentCaptor<() -> Map<String, String>?>): () -> Map<String, String>? = captor.capture() ?: { null }
}
