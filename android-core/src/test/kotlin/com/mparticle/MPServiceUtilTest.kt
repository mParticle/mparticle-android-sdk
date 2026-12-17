package com.mparticle

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.mparticle.internal.KitFrameworkWrapper
import com.mparticle.messaging.MPMessagingAPI
import com.mparticle.messaging.MPMessagingRouter
import com.mparticle.messaging.ProviderCloudMessage
import com.mparticle.mock.MockContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import java.nio.file.Files

class MPServiceUtilTest {
    private fun stubStringExtras(intent: Intent) {
        val extras = mutableMapOf<String, String?>()
        Mockito
            .`when`(intent.putExtra(Mockito.anyString(), Mockito.anyString()))
            .thenAnswer { invocation ->
                extras[invocation.getArgument(0)] = invocation.getArgument(1)
                intent
            }
        Mockito
            .`when`(intent.getStringExtra(Mockito.anyString()))
            .thenAnswer { invocation ->
                extras[invocation.getArgument(0)]
            }
    }

    private fun stubCategories(intent: Intent) {
        val categories = mutableSetOf<String>()
        Mockito
            .`when`(intent.addCategory(Mockito.anyString()))
            .thenAnswer { invocation ->
                categories.add(invocation.getArgument(0))
                intent
            }
        Mockito
            .`when`(intent.hasCategory(Mockito.anyString()))
            .thenAnswer { invocation ->
                categories.contains(invocation.getArgument(0))
            }
        Mockito
            .doAnswer { invocation ->
                categories.remove(invocation.getArgument<String>(0))
                null
            }.`when`(intent)
            .removeCategory(Mockito.anyString())
        Mockito
            .`when`(intent.categories)
            .thenAnswer { HashSet(categories) }
    }

    @Test
    fun testOnHandleIntentIgnoresIntentsWithoutActionOrCloudMessage() {
        Mockito.mockStatic(Looper::class.java).use {
            Mockito.`when`(Looper.getMainLooper()).thenReturn(Mockito.mock(Looper::class.java))
            Mockito.mockConstruction(Handler::class.java).use {
                val serviceUtil = MPServiceUtil(MockContext())
                serviceUtil.onHandleIntent(null)
                val actions =
                    listOf(
                        null,
                        MPServiceUtil.INTERNAL_NOTIFICATION_TAP,
                        MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED,
                        MPMessagingAPI.BROADCAST_NOTIFICATION_RECEIVED,
                    )
                for (action in actions) {
                    val intent = Mockito.mock(Intent::class.java)
                    Mockito.`when`(intent.action).thenReturn(action)
                    stubStringExtras(intent)
                    MPMessagingRouter.markInternalBroadcast(intent)
                    serviceUtil.onHandleIntent(intent)
                }
            }
        }
    }

    @Test
    fun testOnHandleIntentValidatesBroadcastAuthenticity() {
        Mockito.mockStatic(Looper::class.java).use {
            Mockito.`when`(Looper.getMainLooper()).thenReturn(Mockito.mock(Looper::class.java))
            Mockito.mockConstruction(Handler::class.java).use {
                Mockito.mockStatic(PendingIntent::class.java).use { pendingIntentStatic ->
                    Mockito.mockStatic(MParticle::class.java).use { mparticleStatic ->
                        val context = MockContext()
                        val serviceUtil = MPServiceUtil(context)
                        val mparticle = Mockito.mock(MParticle::class.java)
                        mparticleStatic.`when`<String> { MParticle.getAppState() }.thenReturn("not_running")
                        mparticleStatic.`when`<MParticle> { MParticle.getInstance() }.thenReturn(mparticle)

                        val receiveMessage = Mockito.mock(ProviderCloudMessage::class.java)
                        Mockito.`when`(receiveMessage.displayed).thenReturn(true)

                        val unauthReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(unauthReceiveIntent.action).thenReturn(MPMessagingAPI.BROADCAST_NOTIFICATION_RECEIVED)
                        Mockito
                            .`when`(unauthReceiveIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                            .thenReturn(receiveMessage)
                        serviceUtil.onHandleIntent(unauthReceiveIntent)
                        Mockito.verifyNoInteractions(receiveMessage)
                        Mockito.verifyNoInteractions(mparticle)

                        val authReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(authReceiveIntent.action).thenReturn(MPMessagingAPI.BROADCAST_NOTIFICATION_RECEIVED)
                        Mockito
                            .`when`(authReceiveIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                            .thenReturn(receiveMessage)
                        stubStringExtras(authReceiveIntent)
                        MPMessagingRouter.markInternalBroadcast(authReceiveIntent)
                        serviceUtil.onHandleIntent(authReceiveIntent)
                        Mockito.verify(receiveMessage).displayed
                        Mockito.verify(mparticle).logNotification(receiveMessage, false, "not_running")

                        val tapMessage = Mockito.mock(ProviderCloudMessage::class.java)
                        val openIntent = Mockito.mock(Intent::class.java)
                        val pendingIntent = Mockito.mock(PendingIntent::class.java)
                        Mockito.`when`(tapMessage.getDefaultOpenIntent(context, tapMessage)).thenReturn(openIntent)
                        pendingIntentStatic
                            .`when`<PendingIntent> {
                                PendingIntent.getActivity(
                                    Mockito.eq(context),
                                    Mockito.eq(0),
                                    Mockito.eq(openIntent),
                                    Mockito.anyInt(),
                                )
                            }.thenReturn(pendingIntent)

                        val unauthTapIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(unauthTapIntent.action).thenReturn(MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED)
                        Mockito
                            .`when`(unauthTapIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                            .thenReturn(tapMessage)
                        serviceUtil.onHandleIntent(unauthTapIntent)
                        Mockito.verifyNoInteractions(tapMessage)
                        Mockito.verify(pendingIntent, Mockito.never()).send()

                        val authTapIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(authTapIntent.action).thenReturn(MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED)
                        Mockito
                            .`when`(authTapIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                            .thenReturn(tapMessage)
                        stubStringExtras(authTapIntent)
                        MPMessagingRouter.markInternalBroadcast(authTapIntent)
                        serviceUtil.onHandleIntent(authTapIntent)
                        Mockito.verify(tapMessage).getDefaultOpenIntent(context, tapMessage)
                        Mockito.verify(pendingIntent).send()
                    }
                }
            }
        }
    }

    @Test
    fun testOnHandleIntentValidatesPushReceiveAuthenticity() {
        val tempDir = Files.createTempDirectory("mp-push-receive-auth-test").toFile()
        try {
            Mockito.mockStatic(Looper::class.java).use {
                Mockito.`when`(Looper.getMainLooper()).thenReturn(Mockito.mock(Looper::class.java))
                Mockito.mockConstruction(Handler::class.java).use {
                    Mockito.mockStatic(MParticle::class.java).use { mparticleStatic ->
                        val context =
                            object : MockContext() {
                                override fun getApplicationContext(): Context = this

                                override fun getFilesDir(): File = tempDir

                                override fun getNoBackupFilesDir(): File = tempDir
                            }
                        val serviceUtil = MPServiceUtil(context)
                        val mparticle = Mockito.mock(MParticle::class.java)
                        val internal = Mockito.mock(MParticle.Internal::class.java)
                        val kitManager = Mockito.mock(KitFrameworkWrapper::class.java)
                        val stubbing = Mockito.doReturn(internal).`when`(mparticle)
                        MParticle::class.java.getMethod("Internal").invoke(stubbing)
                        Mockito.`when`(internal.kitManager).thenReturn(kitManager)
                        mparticleStatic.`when`<MParticle> { MParticle.getInstance() }.thenReturn(mparticle)

                        val unauthReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(unauthReceiveIntent.action).thenReturn("com.google.android.c2dm.intent.RECEIVE")
                        stubCategories(unauthReceiveIntent)
                        serviceUtil.onHandleServiceIntent(unauthReceiveIntent)
                        Mockito.verifyNoInteractions(kitManager)

                        val forgedReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(forgedReceiveIntent.action).thenReturn("com.google.android.c2dm.intent.RECEIVE")
                        stubCategories(forgedReceiveIntent)
                        forgedReceiveIntent.addCategory("com.mparticle.push.internal_auth:forged-token")
                        serviceUtil.onHandleServiceIntent(forgedReceiveIntent)
                        Mockito.verifyNoInteractions(kitManager)

                        val authReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(authReceiveIntent.action).thenReturn("com.google.android.c2dm.intent.RECEIVE")
                        stubStringExtras(authReceiveIntent)
                        stubCategories(authReceiveIntent)
                        authReceiveIntent.putExtra("com.mparticle.push.internal_auth_token", "partner-custom-value")
                        MPMessagingRouter.markInternalPushReceive(context, authReceiveIntent)
                        // Simulate a separate process reading the persistent token from disk.
                        MPMessagingRouter.clearPersistentAuthTokenCache()
                        var authClearedBeforeListener = false
                        Mockito
                            .doAnswer {
                                authClearedBeforeListener =
                                    !MPMessagingRouter.isInternalPushReceive(context, authReceiveIntent)
                                null
                            }.`when`(kitManager)
                            .addKitsLoadedListener(Mockito.any())
                        serviceUtil.onHandleServiceIntent(authReceiveIntent)
                        assertTrue(authClearedBeforeListener)
                        assertEquals(
                            "partner-custom-value",
                            authReceiveIntent.getStringExtra("com.mparticle.push.internal_auth_token"),
                        )
                        Mockito.verify(kitManager).addKitsLoadedListener(Mockito.any())

                        val directReceiveIntent = Mockito.mock(Intent::class.java)
                        Mockito.`when`(directReceiveIntent.action).thenReturn("com.google.android.c2dm.intent.RECEIVE")
                        stubCategories(directReceiveIntent)
                        serviceUtil.onHandleIntent(directReceiveIntent)
                        Mockito.verify(kitManager, Mockito.times(2)).addKitsLoadedListener(Mockito.any())
                    }
                }
            }
        } finally {
            MPMessagingRouter.clearPersistentAuthTokenCache()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testOnHandleIntentValidatesInternalNotificationTapAuthenticity() {
        val tempDir = Files.createTempDirectory("mp-push-auth-test").toFile()
        try {
            Mockito.mockStatic(Looper::class.java).use {
                Mockito.`when`(Looper.getMainLooper()).thenReturn(Mockito.mock(Looper::class.java))
                Mockito.mockConstruction(Handler::class.java).use {
                    Mockito.mockConstruction(Intent::class.java).use {
                        Mockito.mockStatic(LocalBroadcastManager::class.java).use { localBroadcastStatic ->
                            Mockito.mockStatic(MParticle::class.java).use { mparticleStatic ->
                                val notificationManager = Mockito.mock(NotificationManager::class.java)
                                val localBroadcastManager = Mockito.mock(LocalBroadcastManager::class.java)
                                val context =
                                    object : MockContext() {
                                        override fun getApplicationContext(): Context = this

                                        override fun getSystemService(name: String): Any? = if (name == Context.NOTIFICATION_SERVICE) {
                                            notificationManager
                                        } else {
                                            super.getSystemService(name)
                                        }

                                        override fun getFilesDir(): File = tempDir

                                        override fun getNoBackupFilesDir(): File = tempDir
                                    }
                                localBroadcastStatic
                                    .`when`<LocalBroadcastManager> { LocalBroadcastManager.getInstance(Mockito.any()) }
                                    .thenReturn(localBroadcastManager)

                                val serviceUtil = MPServiceUtil(context)
                                val message = Mockito.mock(ProviderCloudMessage::class.java)
                                Mockito.`when`(message.id).thenReturn(42)

                                val unauthTapIntent = Mockito.mock(Intent::class.java)
                                Mockito.`when`(unauthTapIntent.action).thenReturn(MPServiceUtil.INTERNAL_NOTIFICATION_TAP)
                                Mockito
                                    .`when`(unauthTapIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                                    .thenReturn(message)
                                assertFalse(MPMessagingRouter.isInternalNotificationTap(context, unauthTapIntent))
                                serviceUtil.onHandleIntent(unauthTapIntent)
                                Mockito.verifyNoInteractions(notificationManager)
                                Mockito.verifyNoInteractions(message)

                                val forgedTapIntent = Mockito.mock(Intent::class.java)
                                Mockito.`when`(forgedTapIntent.action).thenReturn(MPServiceUtil.INTERNAL_NOTIFICATION_TAP)
                                Mockito
                                    .`when`(forgedTapIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                                    .thenReturn(message)
                                stubStringExtras(forgedTapIntent)
                                forgedTapIntent.putExtra("com.mparticle.push.internal_auth_token", "forged-token")
                                assertFalse(MPMessagingRouter.isInternalNotificationTap(context, forgedTapIntent))
                                serviceUtil.onHandleIntent(forgedTapIntent)
                                Mockito.verifyNoInteractions(notificationManager)
                                Mockito.verifyNoInteractions(message)

                                val authTapIntent = Mockito.mock(Intent::class.java)
                                Mockito.`when`(authTapIntent.action).thenReturn(MPServiceUtil.INTERNAL_NOTIFICATION_TAP)
                                Mockito
                                    .`when`(authTapIntent.getParcelableExtra<ProviderCloudMessage>(MPMessagingAPI.CLOUD_MESSAGE_EXTRA))
                                    .thenReturn(message)
                                stubStringExtras(authTapIntent)
                                MPMessagingRouter.markInternalNotificationTap(context, authTapIntent)
                                // Simulate a cold process restart reading the persistent token from disk.
                                MPMessagingRouter.clearPersistentAuthTokenCache()
                                assertFalse(MPMessagingRouter.isInternalBroadcast(authTapIntent))
                                assertTrue(MPMessagingRouter.isInternalNotificationTap(context, authTapIntent))
                                serviceUtil.onHandleIntent(authTapIntent)
                                Mockito.verify(notificationManager).cancel(42)
                                mparticleStatic.verify { MParticle.start(Mockito.any()) }
                            }
                        }
                    }
                }
            }
        } finally {
            MPMessagingRouter.clearPersistentAuthTokenCache()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testRunIntentInServiceMarksOnlyPushReceive() {
        val tempDir = Files.createTempDirectory("mp-push-dispatch-auth-test").toFile()
        val wakeLockField = MPServiceUtil::class.java.getDeclaredField("sWakeLock")
        wakeLockField.isAccessible = true
        val previousWakeLock = wakeLockField.get(null)
        wakeLockField.set(null, null)
        try {
            val powerManager = Mockito.mock(PowerManager::class.java)
            val wakeLock = Mockito.mock(PowerManager.WakeLock::class.java)
            Mockito
                .`when`(powerManager.newWakeLock(Mockito.anyInt(), Mockito.anyString()))
                .thenReturn(wakeLock)
            var receiveMarkedAtDispatch = false
            var broadcastMarkedAtDispatch = true
            val context =
                object : MockContext() {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = tempDir

                    override fun getNoBackupFilesDir(): File = tempDir

                    override fun getSystemService(name: String): Any? = if (name == Context.POWER_SERVICE) {
                        powerManager
                    } else {
                        super.getSystemService(name)
                    }

                    override fun startService(service: Intent): ComponentName? {
                        if (service.action == "com.google.android.c2dm.intent.RECEIVE") {
                            receiveMarkedAtDispatch = MPMessagingRouter.isInternalPushReceive(this, service)
                        } else if (service.action == MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED) {
                            broadcastMarkedAtDispatch =
                                MPMessagingRouter.isInternalBroadcast(service) ||
                                MPMessagingRouter.isInternalPushReceive(this, service)
                        }
                        return null
                    }
                }

            val receiveIntent = Mockito.mock(Intent::class.java)
            Mockito.`when`(receiveIntent.action).thenReturn("com.google.android.c2dm.intent.RECEIVE")
            stubCategories(receiveIntent)
            MPServiceUtil.runIntentInService(context, receiveIntent)
            assertTrue(receiveMarkedAtDispatch)

            val broadcastTapIntent = Mockito.mock(Intent::class.java)
            Mockito.`when`(broadcastTapIntent.action).thenReturn(MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED)
            stubStringExtras(broadcastTapIntent)
            stubCategories(broadcastTapIntent)
            MPServiceUtil.runIntentInService(context, broadcastTapIntent)
            assertFalse(broadcastMarkedAtDispatch)
        } finally {
            wakeLockField.set(null, previousWakeLock)
            MPMessagingRouter.clearPersistentAuthTokenCache()
            tempDir.deleteRecursively()
        }
    }
}
