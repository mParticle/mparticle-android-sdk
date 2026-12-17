package com.mparticle.kits

import android.content.Context
import android.content.SharedPreferences
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticleOptions
import com.mparticle.identity.MParticleUser
import org.junit.After
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito

class IterableKitTests {
    private val kit: KitIntegration
        get() = IterableKit()

    @Test
    @Throws(Exception::class)
    fun testGetName() {
        val name = kit.name
        Assert.assertTrue(!name.isNullOrEmpty())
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

    @After
    fun resetPrefersUserId() {
        IterableKit.prefersUserId = false
    }

    private fun kitWith(
        honorOptOut: Boolean,
        session: IterableSession,
        context: Context? = null,
    ): IterableKit {
        val testKit = IterableKit()
        val kitManager = Mockito.mock(KitManagerImpl::class.java)
        Mockito.`when`(kitManager.context).thenReturn(context)
        testKit.kitManager = kitManager
        val configuration = Mockito.mock(KitConfiguration::class.java)
        Mockito.`when`(configuration.shouldHonorOptOut()).thenReturn(honorOptOut)
        testKit.setConfiguration(configuration)
        testKit.iterableSession = session
        return testKit
    }

    @Test
    fun testSetOptOutDisablesPushAndLogsOutOfIterable() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)

        val messages = testKit.setOptOut(true)

        Mockito.verify(session).disablePush()
        Mockito.verify(session).setEmail(null)
        Assert.assertEquals(1, messages.size)
    }

    @Test
    fun testSetOptOutLogsOutByUserIdWhenUserIdIsPreferred() {
        IterableKit.prefersUserId = true
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)

        testKit.setOptOut(true)

        Mockito.verify(session).disablePush()
        Mockito.verify(session).setUserId(null)
        Mockito.verify(session, Mockito.never()).setEmail(Mockito.anyString())
    }

    @Test
    fun testSetOptOutLeavesIterableAloneWhenKitDoesNotHonorOptOut() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(false, session)

        val messages = testKit.setOptOut(true)

        Mockito.verifyZeroInteractions(session)
        Assert.assertTrue(messages.isEmpty())
    }

    @Test
    fun testSetOptOutFalseLeavesIterableAlone() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)

        val messages = testKit.setOptOut(false)

        Mockito.verifyZeroInteractions(session)
        Assert.assertTrue(messages.isEmpty())
    }

    @Test
    fun testIdentityResultAfterOptOutDoesNotIdentifyIterable() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)
        val user = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(user.userIdentities).thenReturn(mapOf(IdentityType.Email to "test-user@example.com"))
        testKit.setOptOut(true)

        testKit.handleOnSuccess("test-user-id", user)

        Mockito.verify(session, Mockito.never()).setEmail("test-user@example.com")
        Mockito.verify(session, Mockito.never()).setUserId("test-user-id")
    }

    @Test
    fun testIdentityResultBeforeOptOutIdentifiesIterable() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)
        val user = Mockito.mock(MParticleUser::class.java)
        testKit.currentUserProvider = { user }
        Mockito.`when`(user.userIdentities).thenReturn(mapOf(IdentityType.Email to "test-user@example.com"))

        testKit.handleOnSuccess("test-user-id", user)

        Mockito.verify(session).setEmail("test-user@example.com")
    }

    @Test
    fun testOptInRetriesUntilIdentityIsRestored() {
        val preferences = Mockito.mock(SharedPreferences::class.java)
        val editor = Mockito.mock(SharedPreferences.Editor::class.java)
        Mockito.`when`(preferences.edit()).thenReturn(editor)
        Mockito.`when`(editor.putBoolean(IterableKit.LOGGED_OUT_BY_KIT, true)).thenReturn(editor)
        Mockito.`when`(editor.remove(IterableKit.LOGGED_OUT_BY_KIT)).thenReturn(editor)
        val context = Mockito.mock(Context::class.java)
        Mockito.`when`(context.getSharedPreferences(IterableKit.OPT_OUT_PREFERENCES, Context.MODE_PRIVATE)).thenReturn(preferences)
        val session = Mockito.mock(IterableSession::class.java)
        kitWith(true, session, context).setOptOut(true)

        Mockito.verify(editor).putBoolean(IterableKit.LOGGED_OUT_BY_KIT, true)
        Mockito.`when`(preferences.getBoolean(IterableKit.LOGGED_OUT_BY_KIT, false)).thenReturn(true)

        val restartedKit = kitWith(true, session, context)
        restartedKit.setOptOut(false)
        Mockito.verify(editor, Mockito.never()).remove(IterableKit.LOGGED_OUT_BY_KIT)

        val user = Mockito.mock(MParticleUser::class.java)
        val email = "test-user@example.com"
        Mockito.`when`(user.userIdentities).thenReturn(mapOf(IdentityType.Email to email))
        restartedKit.currentUserProvider = { user }
        restartedKit.updateIdentityAction = { restartedKit.handleOnSuccess(null, it) }
        Mockito.doThrow(IllegalStateException("session unavailable")).doNothing().`when`(session).setEmail(email)

        restartedKit.setOptOut(false)
        Mockito.verify(editor, Mockito.never()).remove(IterableKit.LOGGED_OUT_BY_KIT)

        restartedKit.setOptOut(false)
        Mockito.verify(session, Mockito.times(2)).setEmail(email)
        Mockito.verify(editor).remove(IterableKit.LOGGED_OUT_BY_KIT)
    }

    @Test
    fun testSetOptOutFalseAfterOptOutClearsOptOutAndLogsUserBackIn() {
        val preferences = Mockito.mock(SharedPreferences::class.java)
        val editor = Mockito.mock(SharedPreferences.Editor::class.java)
        Mockito.`when`(preferences.edit()).thenReturn(editor)
        Mockito.`when`(editor.putBoolean(IterableKit.LOGGED_OUT_BY_KIT, true)).thenReturn(editor)
        Mockito.`when`(editor.remove(IterableKit.LOGGED_OUT_BY_KIT)).thenReturn(editor)
        val context = Mockito.mock(Context::class.java)
        Mockito.`when`(context.getSharedPreferences(IterableKit.OPT_OUT_PREFERENCES, Context.MODE_PRIVATE)).thenReturn(preferences)

        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session, context)
        val user = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(user.id).thenReturn(101L)
        Mockito.`when`(user.userIdentities).thenReturn(mapOf(IdentityType.Email to "test-user@example.com"))
        testKit.currentUserProvider = { user }
        val updatedUsers = mutableListOf<MParticleUser>()
        testKit.updateIdentityAction = { updatedUser ->
            updatedUsers.add(updatedUser)
            testKit.handleOnSuccess("test-user-id", updatedUser)
        }

        testKit.setOptOut(true)
        Mockito.`when`(preferences.getBoolean(IterableKit.LOGGED_OUT_BY_KIT, false)).thenReturn(true)

        val messages = testKit.setOptOut(false)

        Assert.assertEquals(1, messages.size)
        Assert.assertEquals(listOf(user), updatedUsers)
        Mockito.verify(editor).remove(IterableKit.LOGGED_OUT_BY_KIT)
        Mockito.verify(session).setEmail("test-user@example.com")
    }

    @Test
    fun testStaleIdentityCallbackForPreviousUserIsIgnoredAfterOptIn() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(true, session)
        val previousUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(previousUser.id).thenReturn(101L)
        Mockito.`when`(previousUser.userIdentities).thenReturn(mapOf(IdentityType.Email to "previous@example.com"))
        val currentUser = Mockito.mock(MParticleUser::class.java)
        Mockito.`when`(currentUser.id).thenReturn(202L)
        Mockito.`when`(currentUser.userIdentities).thenReturn(mapOf(IdentityType.Email to "current@example.com"))
        testKit.currentUserProvider = { currentUser }
        testKit.updateIdentityAction = { }

        testKit.setOptOut(true)
        testKit.setOptOut(false)
        testKit.handleOnSuccess("stale-id", previousUser)

        Mockito.verify(session, Mockito.never()).setEmail("previous@example.com")
    }

    @Test
    fun testSetOptOutFalseLeavesIterableAloneWhenKitDoesNotHonorOptOut() {
        val session = Mockito.mock(IterableSession::class.java)
        val testKit = kitWith(false, session)
        val user = Mockito.mock(MParticleUser::class.java)
        testKit.currentUserProvider = { user }
        var identityUpdated = false
        testKit.updateIdentityAction = { identityUpdated = true }

        val messages = testKit.setOptOut(false)

        Assert.assertFalse(identityUpdated)
        Mockito.verifyZeroInteractions(session)
        Assert.assertTrue(messages.isEmpty())
    }
}
