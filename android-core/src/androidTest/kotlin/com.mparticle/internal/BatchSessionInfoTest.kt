package com.mparticle.internal

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mparticle.InstallReferrerHelper
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.networking.Matcher
import com.mparticle.testutils.BaseCleanStartedEachTest
import com.mparticle.testutils.MPLatch
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

@RunWith(AndroidJUnit4::class)
class BatchSessionInfoTest : BaseCleanStartedEachTest() {
    override fun useInMemoryDatabase() = true

    override fun transformMParticleOptions(builder: MParticleOptions.Builder): MParticleOptions.Builder = builder.logLevel(MParticle.LogLevel.INFO)

    /**
     * This test is in response to a bug where, when many messages (> 1 batch worth)
     * are uploaded with for a Session other than the current Session, batches after the first
     * one were being sent with the current Session's Application/Device Info rather
     * that the Application/Device Info of the Session they where logged under
     *
     * This makes sure that all messages logged under a Session are uploaded with that Session's
     * Application/Device Info
     */
    @Test
    fun testProperSessionAttachedToBatch() {
        val uploadHandler = AccessUtils.getUploadHandler()
        uploadHandler.disable(true)
        try {
            InstallReferrerHelper.setInstallReferrer(mContext, "111")
            (0..150).forEach {
                MParticle.getInstance()?.logEvent(MPEvent.Builder(it.toString()).build())
            }

            AccessUtils.awaitMessageHandler()
            val internal = requireNotNull(MParticle.getInstance()?.Internal())
            val firstSessionId = internal.appStateManager.fetchSession().mSessionID

            internal.appStateManager.endSession()
            internal.appStateManager.ensureActiveSession()
            InstallReferrerHelper.setInstallReferrer(mContext, "222")
            AccessUtils.awaitMessageHandler()
            val secondSessionId = internal.appStateManager.fetchSession().mSessionID
            assertNotEquals(firstSessionId, secondSessionId)

            var messageCount = 0
            val firstSessionLatch = MPLatch(1)
            val firstSessionFailure = AtomicReference<Throwable?>()
            mServer.waitForVerify(
                Matcher(mServer.Endpoints().getEventsUrl()).bodyMatch {
                    try {
                        val version =
                            it.getJSONObject("ai").getString(Constants.MessageKey.INSTALL_REFERRER)
                        var hasFirstSessionMessage = false
                        var hasSecondSessionMessage = false
                        var hasOtherSessionMessage = false
                        if (it.has("msgs")) {
                            val messages = it.getJSONArray("msgs")
                            for (i in 0 until messages.length()) {
                                val message = messages.getJSONObject(i)
                                val type = message.getString(Constants.MessageKey.TYPE)
                                val msgSessionId = messageSessionId(message, type)
                                if (msgSessionId == firstSessionId) {
                                    hasFirstSessionMessage = true
                                    if (type == Constants.MessageType.EVENT) {
                                        messageCount++
                                    }
                                } else if (msgSessionId == secondSessionId) {
                                    hasSecondSessionMessage = true
                                    assertNotEquals(Constants.MessageType.EVENT, type)
                                } else {
                                    hasOtherSessionMessage = true
                                    assertNotEquals(Constants.MessageType.EVENT, type)
                                }
                            }
                        }
                        if (hasSecondSessionMessage) {
                            assertFalse(hasFirstSessionMessage)
                            assertFalse(hasOtherSessionMessage)
                            assertEquals("222", version)
                        } else if (hasOtherSessionMessage) {
                            assertFalse(hasFirstSessionMessage)
                            assertEquals("222", version)
                        } else {
                            assertEquals("111", version)
                        }
                        MParticle.getInstance()?.upload()
                        messageCount >= 151
                    } catch (t: Throwable) {
                        firstSessionFailure.compareAndSet(null, t)
                        true
                    }
                },
                firstSessionLatch,
            )

            uploadHandler.disable(false)
            MParticle.getInstance()?.upload()
            firstSessionLatch.await()
            firstSessionFailure.get()?.let { throw it }

            val secondSessionEventName = "second_session_event"
            val secondSessionLatch = MPLatch(1)
            val secondSessionFailure = AtomicReference<Throwable?>()
            mServer.waitForVerify(
                Matcher(mServer.Endpoints().getEventsUrl()).bodyMatch {
                    try {
                        val version =
                            it.getJSONObject("ai").getString(Constants.MessageKey.INSTALL_REFERRER)
                        var hasSecondSessionEvent = false
                        var hasFirstSessionMessage = false
                        var hasSecondSessionMessage = false
                        if (it.has("msgs")) {
                            val messages = it.getJSONArray("msgs")
                            for (i in 0 until messages.length()) {
                                val message = messages.getJSONObject(i)
                                val type = message.getString(Constants.MessageKey.TYPE)
                                val msgSessionId = messageSessionId(message, type)
                                if (msgSessionId == firstSessionId) {
                                    hasFirstSessionMessage = true
                                } else if (msgSessionId == secondSessionId) {
                                    hasSecondSessionMessage = true
                                    if (type == Constants.MessageType.EVENT) {
                                        assertEquals(
                                            secondSessionEventName,
                                            message.optString(Constants.MessageKey.NAME),
                                        )
                                        hasSecondSessionEvent = true
                                    }
                                }
                            }
                        }
                        if (hasSecondSessionEvent) {
                            assertFalse(hasFirstSessionMessage)
                            assertEquals("222", version)
                            true
                        } else {
                            if (hasFirstSessionMessage) {
                                assertFalse(hasSecondSessionMessage)
                                assertEquals("111", version)
                            } else if (hasSecondSessionMessage) {
                                assertEquals("222", version)
                            }
                            MParticle.getInstance()?.upload()
                            false
                        }
                    } catch (t: Throwable) {
                        secondSessionFailure.compareAndSet(null, t)
                        true
                    }
                },
                secondSessionLatch,
            )
            MParticle.getInstance()?.apply {
                logEvent(MPEvent.Builder(secondSessionEventName).build())
                upload()
            }
            secondSessionLatch.await()
            secondSessionFailure.get()?.let { throw it }
        } finally {
            if (uploadHandler.isDisabled) {
                uploadHandler.disable(false)
            }
        }
    }

    private fun messageSessionId(message: JSONObject, type: String): String = if (type == Constants.MessageType.SESSION_START) {
        message.optString(Constants.MessageKey.ID)
    } else {
        message.optString(Constants.MessageKey.SESSION_ID)
    }
}
