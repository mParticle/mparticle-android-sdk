package com.mparticle.internal

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mparticle.InstallReferrerHelper
import com.mparticle.MPEvent
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.networking.Matcher
import com.mparticle.testutils.BaseCleanStartedEachTest
import com.mparticle.testutils.MPLatch
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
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
        val secondSessionId = internal.appStateManager.fetchSession().mSessionID
        assertNotEquals(firstSessionId, secondSessionId)

        var messageCount = 0
        MParticle.getInstance()?.upload()
        mServer.waitForVerify(
            Matcher(mServer.Endpoints().getEventsUrl()).bodyMatch {
                val version =
                    it.getJSONObject("ai").getString(Constants.MessageKey.INSTALL_REFERRER)
                if (it.has("msgs")) {
                    var messages = it.getJSONArray("msgs")
                    for (i in 0 until messages.length()) {
                        if (messages.getJSONObject(i).getString("dt") == "e") {
                            messageCount++
                        }
                    }
                }
                assertEquals("111", version)
                MParticle.getInstance()?.upload()
                messageCount >= 150
            },
        )

        val secondSessionEventName = "second_session_event"
        val secondSessionLatch = MPLatch(1)
        mServer.waitForVerify(
            Matcher(mServer.Endpoints().getEventsUrl()).bodyMatch {
                val version =
                    it.getJSONObject("ai").getString(Constants.MessageKey.INSTALL_REFERRER)
                val messages = it.optJSONArray("msgs")
                var hasSecondSessionEvent = false
                var hasFirstSessionMessage = false
                if (messages != null) {
                    for (i in 0 until messages.length()) {
                        val message = messages.getJSONObject(i)
                        val type = message.optString(Constants.MessageKey.TYPE)
                        val msgSessionId =
                            if (type == Constants.MessageType.SESSION_START) {
                                message.optString(Constants.MessageKey.ID)
                            } else {
                                message.optString(Constants.MessageKey.SESSION_ID)
                            }
                        if (msgSessionId == firstSessionId) {
                            hasFirstSessionMessage = true
                        }
                        if (type == Constants.MessageType.EVENT &&
                            message.optString(Constants.MessageKey.NAME) == secondSessionEventName &&
                            msgSessionId == secondSessionId
                        ) {
                            hasSecondSessionEvent = true
                        }
                    }
                }
                if (hasSecondSessionEvent) {
                    assertEquals("222", version)
                    true
                } else {
                    if (hasFirstSessionMessage) {
                        assertEquals("111", version)
                    }
                    MParticle.getInstance()?.upload()
                    false
                }
            },
            secondSessionLatch,
        )
        MParticle.getInstance()?.apply {
            logEvent(MPEvent.Builder(secondSessionEventName).build())
            upload()
        }
        secondSessionLatch.await()
    }
}
