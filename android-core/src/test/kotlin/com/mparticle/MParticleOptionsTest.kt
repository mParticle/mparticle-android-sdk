package com.mparticle

import android.content.Context
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.Constants
import com.mparticle.mock.MockContext
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito

class MParticleOptionsTest {
    @Test
    fun testInternalRestartDoesNotCollectCustomModulePreferences() {
        val standardOptions = MParticleOptions.builder(MockContext()).build()
        val restartOptions = MParticleOptions.builder(MockContext()).buildForInternalRestart()
        Assert.assertTrue(standardOptions.collectCustomModulePreferences)
        Assert.assertFalse(standardOptions.isInternalRestart)
        Assert.assertFalse(restartOptions.collectCustomModulePreferences)
        Assert.assertTrue(restartOptions.isInternalRestart)
    }

    @Test
    fun testCredentialLessInternalRestartDoesNotLeaveHalfInitializedSingleton() {
        val context = MockContext()
        context
            .getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        MParticle.setInstance(null)

        val restartOptions = MParticleOptions.builder(context).buildForInternalRestart()
        Assert.assertFalse(restartOptions.hasResolvedCredentials(context))

        MParticle.start(restartOptions)
        Assert.assertNull(MParticle.getInstance())
    }

    @Test
    fun testInternalRestartResolvesStoredCredentialsLiveWithoutRewritingAfterReset() {
        val context = MockContext()
        val prefs = context.getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE)
        prefs
            .edit()
            .putString(Constants.PrefKeys.API_KEY, "stored-api-key")
            .putString(Constants.PrefKeys.API_SECRET, "stored-api-secret")
            .commit()

        val restartOptions = MParticleOptions.builder(context).buildForInternalRestart()
        Assert.assertTrue(restartOptions.hasResolvedCredentials(context))
        Assert.assertFalse(restartOptions.hasExplicitCredentials())
        Assert.assertFalse(restartOptions.collectCustomModulePreferences)

        // Clearing stored preferences after building restart options must prevent startup and must not rewrite credentials.
        prefs.edit().clear().commit()
        MParticle.setInstance(null)
        Assert.assertFalse(restartOptions.hasResolvedCredentials(context))

        MParticle.start(restartOptions)
        Assert.assertNull(MParticle.getInstance())
        Assert.assertNull(prefs.getString(Constants.PrefKeys.API_KEY, null))
        Assert.assertNull(prefs.getString(Constants.PrefKeys.API_SECRET, null))
    }

    @Test
    fun testPartialStoredCredentialsAreRejectedOnInternalRestart() {
        val context = MockContext()
        context
            .getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString(Constants.PrefKeys.API_KEY, "stored-api-key")
            .commit()
        MParticle.setInstance(null)

        val restartOptions = MParticleOptions.builder(context).buildForInternalRestart()
        Assert.assertFalse(restartOptions.hasResolvedCredentials(context))

        MParticle.start(restartOptions)
        Assert.assertNull(MParticle.getInstance())
    }

    @Test
    fun testPartialExplicitCredentialsDoNotFallBackToStoredPreferences() {
        val context = MockContext()
        val prefs = context.getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE)
        prefs
            .edit()
            .putString(Constants.PrefKeys.API_KEY, "stored-api-key")
            .putString(Constants.PrefKeys.API_SECRET, "stored-api-secret")
            .commit()
        MParticle.setInstance(null)

        val options =
            MParticleOptions
                .builder(context)
                .environment(MParticle.Environment.Production)
                .credentials("new-api-key", "")
                .build()
        Assert.assertFalse(options.hasExplicitCredentials())
        Assert.assertFalse(options.hasResolvedCredentials(context))

        MParticle.start(options)
        Assert.assertNull(MParticle.getInstance())
        Assert.assertEquals("stored-api-key", prefs.getString(Constants.PrefKeys.API_KEY, null))
        Assert.assertEquals("stored-api-secret", prefs.getString(Constants.PrefKeys.API_SECRET, null))
    }

    @Test
    fun testSwitchWorkspaceRejectsMissingCredentialsBeforeClearingInstance() {
        val context = MockContext()
        val existing = Mockito.mock(MParticle::class.java)
        Mockito.`when`(existing.isSessionActive()).thenReturn(true)
        MParticle.setInstance(existing)
        try {
            val invalidSwitchOptions =
                MParticleOptions
                    .builder(context)
                    .environment(MParticle.Environment.Production)
                    .credentials("new-api-key", "")
                    .build()

            MParticle.switchWorkspace(invalidSwitchOptions)

            Assert.assertSame(existing, MParticle.getInstance())
            Mockito.verify(existing, Mockito.never()).isSessionActive()
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun testSwitchWorkspaceRejectsNullApplicationContextBeforeClearingInstance() {
        val context =
            object : MockContext() {
                override fun getApplicationContext(): Context? = null
            }
        val existing = Mockito.mock(MParticle::class.java)
        Mockito.`when`(existing.isSessionActive()).thenReturn(true)
        MParticle.setInstance(existing)
        try {
            val switchOptions =
                MParticleOptions
                    .builder(context)
                    .environment(MParticle.Environment.Production)
                    .credentials("new-api-key", "new-api-secret")
                    .build()

            MParticle.switchWorkspace(switchOptions)

            Assert.assertSame(existing, MParticle.getInstance())
            Mockito.verify(existing, Mockito.never()).isSessionActive()
        } finally {
            MParticle.setInstance(null)
        }
    }

    @Test
    fun testNullApplicationContextIsRejectedOnStart() {
        val context =
            object : MockContext() {
                override fun getApplicationContext(): Context? = null
            }
        context
            .getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(Constants.PrefKeys.API_KEY, "stored-api-key")
            .putString(Constants.PrefKeys.API_SECRET, "stored-api-secret")
            .commit()
        MParticle.setInstance(null)

        val restartOptions = MParticleOptions.builder(context).buildForInternalRestart()
        Assert.assertFalse(restartOptions.hasResolvedCredentials(context))

        MParticle.start(restartOptions)
        Assert.assertNull(MParticle.getInstance())

        val explicitOptions =
            MParticleOptions
                .builder(context)
                .environment(MParticle.Environment.Production)
                .credentials("api-key", "api-secret")
                .build()
        Assert.assertTrue(explicitOptions.hasResolvedCredentials(context))

        MParticle.start(explicitOptions)
        Assert.assertNull(MParticle.getInstance())
    }
}
