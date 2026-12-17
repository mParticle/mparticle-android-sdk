package com.mparticle.kits

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import apptentive.com.android.feedback.Apptentive
import apptentive.com.android.feedback.ApptentiveActivityInfo
import apptentive.com.android.feedback.ApptentiveConfiguration
import apptentive.com.android.util.InternalUseOnly
import apptentive.com.android.util.LogLevel
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.identity.IdentityApi
import com.mparticle.identity.MParticleUser
import com.mparticle.internal.Logger
import com.mparticle.internal.MPUtility
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito

class ApptentiveKitTest {
    private val kit: ApptentiveKit
        get() = ApptentiveKit()

    @After
    fun tearDown() {
        Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        MParticle.setInstance(null)
        unmockkAll()
    }

    @Test
    @Throws(Exception::class)
    fun testGetName() {
        val name = kit.name
        Assert.assertTrue(!name.isNullOrEmpty())
    }

    /**
     * Kit *should* throw an exception when they're initialized with the wrong settings.
     *
     */
    @Test
    @Throws(Exception::class)
    fun testOnKitCreate() {
        var e: Exception? = null
        try {
            val kit = kit
            val settings = HashMap<String, String>()
            settings["fake setting"] = "fake"
            (kit as KitIntegration).onKitCreate(settings, Mockito.mock(Context::class.java))
        } catch (ex: Exception) {
            e = ex
        }
        Assert.assertNotNull(e)
    }

    @Test
    @Throws(Exception::class)
    fun testClassName() {
        val options = Mockito.mock(MParticleOptions::class.java)
        val factory = KitIntegrationFactory(options)
        val integrations = factory.supportedKits.values
        val className = kit.javaClass.name
        for (integration in integrations) {
            if (integration.name == className) {
                return
            }
        }
        Assert.fail("$className not found as a known integration.")
    }

    @Test
    fun testRegisterApptentiveActivityContextUsesReceiverNotExportedOnTiramisu() {
        mockkObject(ApptentiveKitUtils)
        val filter = mockk<IntentFilter>(relaxed = true)
        every { ApptentiveKitUtils.currentSdkInt() } returns Build.VERSION_CODES.TIRAMISU
        every { ApptentiveKitUtils.createIntentFilter(any()) } returns filter
        MParticle.setInstance(null)
        val activity = mockk<Activity>(relaxed = true)
        val callback =
            object : ApptentiveActivityInfo {
                override fun getApptentiveActivityInfo(): Activity = activity
            }

        ApptentiveKitUtils.registerApptentiveActivityContext(callback)

        verify(exactly = 1) {
            ApptentiveKitUtils.createIntentFilter(
                "${MParticle.ServiceProviders.BROADCAST_ACTIVE}${MParticle.ServiceProviders.APPTENTIVE}",
            )
            activity.registerReceiver(any(), filter, Context.RECEIVER_NOT_EXPORTED)
        }
        verify(exactly = 1) {
            activity.registerReceiver(any(), any(), any<Int>())
        }
        verify(exactly = 0) {
            activity.registerReceiver(any(), any())
        }
    }

    @Test
    fun testRegisterApptentiveActivityContextUsesReceiverNotExportedAboveTiramisu() {
        mockkObject(ApptentiveKitUtils)
        val filter = mockk<IntentFilter>(relaxed = true)
        every { ApptentiveKitUtils.currentSdkInt() } returns Build.VERSION_CODES.TIRAMISU + 1
        every { ApptentiveKitUtils.createIntentFilter(any()) } returns filter
        MParticle.setInstance(null)
        val activity = mockk<Activity>(relaxed = true)
        val callback =
            object : ApptentiveActivityInfo {
                override fun getApptentiveActivityInfo(): Activity = activity
            }

        ApptentiveKitUtils.registerApptentiveActivityContext(callback)

        verify(exactly = 1) {
            ApptentiveKitUtils.createIntentFilter(
                "${MParticle.ServiceProviders.BROADCAST_ACTIVE}${MParticle.ServiceProviders.APPTENTIVE}",
            )
            activity.registerReceiver(any(), filter, Context.RECEIVER_NOT_EXPORTED)
        }
        verify(exactly = 1) {
            activity.registerReceiver(any(), any(), any<Int>())
        }
        verify(exactly = 0) {
            activity.registerReceiver(any(), any())
        }
    }

    @Test
    fun testRegisterApptentiveActivityContextUsesLegacyRegisterReceiverBelowTiramisu() {
        mockkObject(ApptentiveKitUtils)
        val filter = mockk<IntentFilter>(relaxed = true)
        every { ApptentiveKitUtils.currentSdkInt() } returns Build.VERSION_CODES.S_V2
        every { ApptentiveKitUtils.createIntentFilter(any()) } returns filter
        MParticle.setInstance(null)
        val activity = mockk<Activity>(relaxed = true)
        val callback =
            object : ApptentiveActivityInfo {
                override fun getApptentiveActivityInfo(): Activity = activity
            }

        ApptentiveKitUtils.registerApptentiveActivityContext(callback)

        verify(exactly = 1) {
            ApptentiveKitUtils.createIntentFilter(
                "${MParticle.ServiceProviders.BROADCAST_ACTIVE}${MParticle.ServiceProviders.APPTENTIVE}",
            )
            activity.registerReceiver(any(), filter)
        }
        verify(exactly = 0) {
            activity.registerReceiver(any(), any(), any())
        }
    }

    @Test
    fun testLastNameValueOnSetUserAttribute() {
        mockkStatic(Apptentive::class)
        every { Apptentive.setPersonName(any()) } returns Unit
        val key = MParticle.UserAttributes.LASTNAME
        val value = "Doe"

        // when
        kit.onSetUserAttribute(key, value)

        // then
        verify { Apptentive.setPersonName("Doe") }
    }

    @OptIn(InternalUseOnly::class)
    @Test
    fun testFirstNameValueOnSetUserAttribute() {
        mockkStatic(Apptentive::class)
        every { Apptentive.setPersonName(any()) } returns Unit

        val key = MParticle.UserAttributes.FIRSTNAME
        val value = "John"

        // when
        kit.onSetUserAttribute(key, value)

        // then
        verify { Apptentive.setPersonName("John") }
    }

    @Test
    fun testPersonCustomData() {
        mockkStatic(Apptentive::class)
        every { Apptentive.addCustomPersonData(any<String>(), any<String>()) } returns Unit
        every { Apptentive.addCustomPersonData(any<String>(), 30) } returns Unit
        val key = "age"
        val value = "30"

        // when
        kit.onSetUserAttribute(key, value)

        // then
        // enableTypeDetection is false & 30 will be passed as string
        verify { Apptentive.addCustomPersonData("age", "30") }
    }

    @Test
    fun testOnSetUserAttributeWithNullKey() {
        mockkStatic(Apptentive::class)

        val key = null
        val value = "30"

        // when
        kit.onSetUserAttribute(key, value)

        // then
        verify(exactly = 0) { Apptentive.setPersonName(any()) }
        verify(exactly = 0) { Apptentive.addCustomPersonData(any(), any<String>()) }
        verify(exactly = 0) { Apptentive.addCustomPersonData(any(), any<Number>()) }
        verify(exactly = 0) { Apptentive.addCustomPersonData(any(), any<Boolean>()) }
    }

    // onSetAllUserAttributes test

    @Test
    fun testFullNameInTheUserAttributes() {
        val userAttributes =
            mutableMapOf(
                MParticle.UserAttributes.FIRSTNAME to "John",
                MParticle.UserAttributes.LASTNAME to "Doe",
            )

        mockkStatic(Apptentive::class)
        every { Apptentive.setPersonName(any()) } returns Unit

        // when
        kit.onSetAllUserAttributes(userAttributes, null)

        verify {
            Apptentive.setPersonName("John Doe")
        }
    }

    @Test
    fun testListOfCustomPersonData() {
        val userAttributes =
            mutableMapOf(
                "key1" to "value1",
                "key2" to "20",
            )
        mockkStatic(Apptentive::class)
        every { Apptentive.addCustomPersonData(any<String>(), any<String>()) } returns Unit
        every { Apptentive.addCustomPersonData(any<String>(), 20) } returns Unit
        kit.onSetAllUserAttributes(userAttributes, null)

        verify {
            Apptentive.addCustomPersonData("key1", "value1")
            Apptentive.addCustomPersonData("key2", "20")
        }
    }

    // user change tests

    private var currentMParticleUser: MParticleUser? = null

    private fun fakeUser(mpid: Long): MParticleUser {
        val user = mockk<MParticleUser>()
        every { user.id } returns mpid
        every { user.userIdentities } returns emptyMap()
        return user
    }

    // The core makes a user current before it sends that user's identity callbacks.
    private fun makeCurrent(user: MParticleUser?): MParticleUser? {
        currentMParticleUser = user
        return user
    }

    private fun stubApptentivePersonCalls() {
        mockkStatic(Apptentive::class)
        every { Apptentive.setMParticleId(any()) } returns Unit
        every { Apptentive.removeCustomPersonData(any()) } returns Unit
        every { Apptentive.addCustomPersonData(any<String>(), any<String>()) } returns Unit
        every { Apptentive.addCustomPersonData(any<String>(), any<Number>()) } returns Unit
        every { Apptentive.addCustomPersonData(any<String>(), any<Boolean>()) } returns Unit
        every { Apptentive.setPersonName(any()) } returns Unit
        every { Apptentive.setPersonEmail(any()) } returns Unit

        val identityApi = mockk<IdentityApi>()
        every { identityApi.currentUser } answers { currentMParticleUser }
        val mParticle = mockk<MParticle>()
        every { mParticle.Identity() } returns identityApi
        MParticle.setInstance(mParticle)
    }

    @Test
    fun testLogoutSetsTheNewUsersMParticleId() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        apptentiveKit.onLogoutCompleted(makeCurrent(fakeUser(2002L)), null)

        verify(exactly = 1) { Apptentive.setMParticleId("1001") }
        verify(exactly = 1) { Apptentive.setMParticleId("2002") }
    }

    @Test
    fun testUserChangeRemovesThePreviousUsersCustomPersonData() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        apptentiveKit.onSetUserAttribute("plan", "basic")
        apptentiveKit.onSetUserAttribute("visits", "30")
        apptentiveKit.onLogoutCompleted(makeCurrent(fakeUser(2002L)), null)

        verify(exactly = 1) { Apptentive.removeCustomPersonData("plan") }
        verify(exactly = 1) { Apptentive.removeCustomPersonData("visits") }
        verify(exactly = 1) { Apptentive.removeCustomPersonData("visits_number") }
    }

    @Test
    fun testSameUserKeepsCustomPersonData() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        val user = makeCurrent(fakeUser(1001L))
        apptentiveKit.onLoginCompleted(user, null)
        apptentiveKit.onSetUserAttribute("plan", "basic")
        apptentiveKit.onIdentifyCompleted(user, null)
        apptentiveKit.onModifyCompleted(user, null)
        apptentiveKit.onUserIdentified(user)

        verify(exactly = 0) { Apptentive.removeCustomPersonData(any()) }
        verify(exactly = 1) { Apptentive.setMParticleId("1001") }
    }

    @Test
    fun testRemovedCustomPersonDataIsNotRemovedAgainOnUserChange() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        apptentiveKit.onSetUserAttribute("plan", "basic")
        apptentiveKit.onRemoveUserAttribute("plan")
        apptentiveKit.onUserIdentified(makeCurrent(fakeUser(2002L)))

        verify(exactly = 1) { Apptentive.removeCustomPersonData("plan") }
    }

    @Test
    fun testUserChangeDoesNotCombineNameParts() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        apptentiveKit.onSetUserAttribute(MParticle.UserAttributes.FIRSTNAME, "Firstone")
        apptentiveKit.onUserIdentified(makeCurrent(fakeUser(2002L)))
        apptentiveKit.onSetUserAttribute(MParticle.UserAttributes.LASTNAME, "Lasttwo")

        verify(exactly = 1) { Apptentive.setPersonName("Lasttwo") }
        verify(exactly = 0) { Apptentive.setPersonName("Firstone Lasttwo") }
    }

    @Test
    fun testUnknownUserDoesNotChangeTheBinding() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        apptentiveKit.onSetUserAttribute("plan", "basic")
        apptentiveKit.onUserIdentified(null)
        apptentiveKit.onUserIdentified(fakeUser(0L))

        verify(exactly = 0) { Apptentive.removeCustomPersonData(any()) }
        verify(exactly = 0) { Apptentive.setMParticleId("0") }
    }

    @Test
    fun testLateModifyForThePreviousUserIsIgnored() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()
        val previousUser = fakeUser(1001L)
        every { previousUser.userIdentities } returns mapOf(MParticle.IdentityType.Email to "previous@example.com")

        apptentiveKit.onLoginCompleted(makeCurrent(previousUser), null)
        apptentiveKit.onLogoutCompleted(makeCurrent(fakeUser(2002L)), null)
        apptentiveKit.onSetUserAttribute("plan", "premium")
        // A modify for the previous user completes after the logout.
        apptentiveKit.onModifyCompleted(previousUser, null)

        verify(exactly = 1) { Apptentive.setMParticleId("1001") }
        verify(exactly = 0) { Apptentive.removeCustomPersonData("plan") }
        verify(exactly = 1) { Apptentive.setPersonEmail("previous@example.com") }
        verify(exactly = 1) { Apptentive.setMParticleId("2002") }
    }

    @Test
    fun testCallbackForAUserWhoIsNotCurrentIsIgnored() {
        stubApptentivePersonCalls()
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(2002L)), null)
        apptentiveKit.onSetUserAttribute("plan", "premium")
        apptentiveKit.onIdentifyCompleted(fakeUser(1001L), null)
        apptentiveKit.onLoginCompleted(fakeUser(1001L), null)
        apptentiveKit.onLogoutCompleted(fakeUser(1001L), null)
        apptentiveKit.onUserIdentified(fakeUser(1001L))

        verify(exactly = 0) { Apptentive.setMParticleId("1001") }
        verify(exactly = 0) { Apptentive.removeCustomPersonData(any()) }
    }

    @OptIn(InternalUseOnly::class)
    @Test
    fun testGetApptentiveLogLevelClampsVerboseAndDebugToInfoInProduction() {
        mockkStatic(MPUtility::class)
        every { MPUtility.isDevEnv() } returns false
        val apptentiveKit = kit

        Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.VERBOSE, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.INFO, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.WARNING, true)
        Assert.assertEquals(LogLevel.Warning, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.ERROR, true)
        Assert.assertEquals(LogLevel.Error, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.NONE, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(null, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())
    }

    @OptIn(InternalUseOnly::class)
    @Test
    fun testGetApptentiveLogLevelForwardsVerboseAndDebugInDevelopment() {
        mockkStatic(MPUtility::class)
        every { MPUtility.isDevEnv() } returns true
        val apptentiveKit = kit

        Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)
        Assert.assertEquals(LogLevel.Debug, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.VERBOSE, true)
        Assert.assertEquals(LogLevel.Verbose, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.DEBUG, true)
        Assert.assertEquals(LogLevel.Debug, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.INFO, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.WARNING, true)
        Assert.assertEquals(LogLevel.Warning, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.ERROR, true)
        Assert.assertEquals(LogLevel.Error, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(MParticle.LogLevel.NONE, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())

        Logger.setMinLogLevel(null, true)
        Assert.assertEquals(LogLevel.Info, apptentiveKit.getApptentiveLogLevel())
    }

    @OptIn(InternalUseOnly::class)
    @Test
    fun testOnKitCreateClampsDefaultDebugLogLevelToInfoInProduction() {
        mockkStatic(MPUtility::class)
        mockkObject(Apptentive)
        every { MPUtility.isDevEnv() } returns false
        val configSlot = slot<ApptentiveConfiguration>()
        every { Apptentive.register(any(), capture(configSlot), any()) } returns Unit

        val application = mockk<Application>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns application
        Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)

        val settings =
            mapOf(
                "apptentiveAppKey" to "example-key",
                "apptentiveAppSignature" to "example-signature",
            )
        (kit as KitIntegration).onKitCreate(settings, context)

        verify(exactly = 1) { Apptentive.register(application, any(), any()) }
        Assert.assertEquals(LogLevel.Info, configSlot.captured.logLevel)
    }

    @OptIn(InternalUseOnly::class)
    @Test
    fun testOnKitCreateForwardsDebugLogLevelInDevelopment() {
        mockkStatic(MPUtility::class)
        mockkObject(Apptentive)
        every { MPUtility.isDevEnv() } returns true
        val configSlot = slot<ApptentiveConfiguration>()
        every { Apptentive.register(any(), capture(configSlot), any()) } returns Unit

        val application = mockk<Application>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns application
        Logger.setMinLogLevel(Logger.DEFAULT_MIN_LOG_LEVEL, false)

        val settings =
            mapOf(
                "apptentiveAppKey" to "example-key",
                "apptentiveAppSignature" to "example-signature",
            )
        (kit as KitIntegration).onKitCreate(settings, context)

        verify(exactly = 1) { Apptentive.register(application, any(), any()) }
        Assert.assertEquals(LogLevel.Debug, configSlot.captured.logLevel)
    }

    @Test
    fun testUserChangeAfterRestartRemovesPersistedCustomPersonData() {
        stubApptentivePersonCalls()
        val storedLongs = mutableMapOf<String, Long>()
        val storedStringSets = mutableMapOf<String, Set<String>>()
        val pendingLongs = mutableMapOf<String, Long>()
        val pendingStringSets = mutableMapOf<String, Set<String>>()
        val pendingRemovals = mutableSetOf<String>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putLong(any(), any()) } answers {
            val key = firstArg<String>()
            pendingRemovals.remove(key)
            pendingLongs[key] = secondArg()
            editor
        }
        every { editor.putStringSet(any(), any()) } answers {
            val key = firstArg<String>()
            pendingRemovals.remove(key)
            pendingStringSets[key] = HashSet(secondArg<Set<String>>())
            editor
        }
        every { editor.remove(any()) } answers {
            val key = firstArg<String>()
            pendingLongs.remove(key)
            pendingStringSets.remove(key)
            pendingRemovals.add(key)
            editor
        }
        every { editor.apply() } answers {
            pendingRemovals.forEach { key ->
                storedLongs.remove(key)
                storedStringSets.remove(key)
            }
            storedLongs.putAll(pendingLongs)
            storedStringSets.putAll(pendingStringSets)
            pendingLongs.clear()
            pendingStringSets.clear()
            pendingRemovals.clear()
        }
        val prefs = mockk<SharedPreferences>()
        every { prefs.edit() } returns editor
        every { prefs.contains(any()) } answers {
            storedLongs.containsKey(firstArg()) || storedStringSets.containsKey(firstArg())
        }
        every { prefs.getLong(any(), any()) } answers {
            storedLongs[firstArg()] ?: secondArg()
        }
        every { prefs.getStringSet(any(), any()) } answers {
            storedStringSets[firstArg()]?.let { HashSet(it) } ?: secondArg()
        }
        val context = mockk<Context>()
        every {
            context.getSharedPreferences(ApptentiveKit.PERSON_STATE_PREFERENCES, Context.MODE_PRIVATE)
        } returns prefs
        val kitManager = mockk<KitManagerImpl>()
        every { kitManager.context } returns context

        val firstSessionKit = ApptentiveKit()
        firstSessionKit.kitManager = kitManager
        firstSessionKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        firstSessionKit.onSetUserAttribute("plan", "basic")
        firstSessionKit.onSetUserAttribute("visits", "30")

        // Simulate a cold restart with a new kit instance backed by the same SharedPreferences.
        val restartedKit = ApptentiveKit()
        restartedKit.kitManager = kitManager
        restartedKit.onLogoutCompleted(makeCurrent(fakeUser(2002L)), null)

        verify(atLeast = 1) { editor.apply() }
        verify(exactly = 1) { Apptentive.removeCustomPersonData("plan") }
        verify(exactly = 1) { Apptentive.removeCustomPersonData("visits") }
        verify(exactly = 1) { Apptentive.removeCustomPersonData("visits_number") }
        verify(exactly = 1) { Apptentive.setMParticleId("2002") }
        Assert.assertEquals(2002L, storedLongs[ApptentiveKit.KEY_BOUND_MPID])
        Assert.assertFalse(storedStringSets.containsKey(ApptentiveKit.KEY_ADDED_PERSON_DATA_KEYS))
    }

    @Test
    fun testUserChangeOverwritesPreviousPersonNameWithNextUsersCustomerId() {
        stubApptentivePersonCalls()
        every { Apptentive.getPersonName() } returns "Previous Name"
        val apptentiveKit = ApptentiveKit()

        apptentiveKit.onLoginCompleted(makeCurrent(fakeUser(1001L)), null)
        val nextUser = fakeUser(2002L)
        every { nextUser.userIdentities } returns
            mapOf(
                MParticle.IdentityType.CustomerId to "cust-2002",
                MParticle.IdentityType.Email to "next@example.com",
            )
        // Even if onUserIdentified binds the replacement user first, onLoginCompleted still refreshes person name.
        apptentiveKit.onUserIdentified(makeCurrent(nextUser))
        apptentiveKit.onLoginCompleted(nextUser, null)

        verify(exactly = 1) { Apptentive.setPersonName("cust-2002") }
        verify(exactly = 1) { Apptentive.setPersonEmail("next@example.com") }
    }
}
