package com.mparticle

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mparticle.MParticleOptions.BatchCreationListener
import com.mparticle.identity.BaseIdentityTask
import com.mparticle.identity.IdentityHttpResponse
import com.mparticle.internal.AccessUtils
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.Constants
import com.mparticle.internal.Logger
import com.mparticle.internal.Logger.DefaultLogHandler
import com.mparticle.internal.MPUtility
import com.mparticle.internal.MessageManager
import com.mparticle.internal.database.services.UploadService
import com.mparticle.networking.DomainMapping
import com.mparticle.networking.MParticleBaseClientImpl
import com.mparticle.networking.Matcher
import com.mparticle.networking.NetworkOptions
import com.mparticle.networking.getUrl
import com.mparticle.testutils.AndroidUtils
import com.mparticle.testutils.BaseAbstractTest
import com.mparticle.testutils.MPLatch
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MParticleOptionsITest : BaseAbstractTest() {
    lateinit var mContext: Context
    private lateinit var mProductionContext: Context

    @Before
    fun before() {
        if (Looper.myLooper() == null) {
            Looper.prepare()
        }
        mContext = InstrumentationRegistry.getInstrumentation().context
        mProductionContext = AndroidUtils.getProductionContext(mContext)
        MParticle.setInstance(null)
        Assert.assertNull(MParticle.getInstance())
    }

    @Test
    @Throws(Exception::class)
    fun testCrashOnNoCredentials() {
        var thrown = false
        clearStoredPreferences()
        try {
            MParticleOptions.builder(mContext).build()
        } catch (ex: IllegalArgumentException) {
            thrown = true
        }
        Assert.assertTrue(thrown)
        clearStoredPreferences()
        thrown = false
        try {
            MParticleOptions
                .builder(mContext)
                .credentials("", "")
                .build()
        } catch (ex: IllegalArgumentException) {
            thrown = true
        }
        Assert.assertTrue(thrown)
        clearStoredPreferences()
        thrown = false
        try {
            MParticleOptions
                .builder(mContext)
                .credentials("key", "")
                .build()
        } catch (ex: IllegalArgumentException) {
            thrown = true
        }
        Assert.assertTrue(thrown)
        clearStoredPreferences()
        thrown = false
        try {
            MParticleOptions
                .builder(mContext)
                .credentials("", "key")
                .build()
        } catch (ex: IllegalArgumentException) {
            thrown = true
        }
        Assert.assertTrue(thrown)
        setStoredPreference("key", "secret")
        try {
            MParticleOptions.builder(mContext).buildForInternalRestart()
        } catch (ex: IllegalArgumentException) {
            Assert.fail("MParticleOptions should build without credentials if the internal build function is used")
        }
        try {
            MParticleOptions.builder(mProductionContext).build()
        } catch (ex: IllegalArgumentException) {
            Assert.fail("MParticleOptions should build without credentials in a Production environment")
        }
        try {
            MParticleOptions
                .builder(mProductionContext)
                .credentials("", "")
                .build()
        } catch (ex: IllegalArgumentException) {
            Assert.fail("MParticleOptions should build without credentials in a Production environment")
        }
    }

    private fun clearStoredPreferences() {
        credentialsPreferences
            .edit()
            .remove(Constants.PrefKeys.API_KEY)
            .remove(Constants.PrefKeys.API_SECRET)
            .commit()
    }

    private fun setStoredPreference(
        apiKey: String,
        apiSecret: String,
    ) {
        credentialsPreferences
            .edit()
            .putString(Constants.PrefKeys.API_KEY, apiKey)
            .putString(Constants.PrefKeys.API_SECRET, apiSecret)
            .commit()
    }

    private val credentialsPreferences: SharedPreferences
        get() = mContext.getSharedPreferences("mp_preferences", Context.MODE_PRIVATE)

    @Test
    @Throws(Exception::class)
    fun testSetCredentials() {
        val key = UUID.randomUUID().toString()
        val secret = UUID.randomUUID().toString()
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .credentials(key, secret),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.apiKey,
            key,
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.apiSecret,
            secret,
        )
    }

    @Test
    @Throws(Exception::class)
    fun testAndroidIdEnabled() {
        // test defaults
        Assert.assertFalse(MParticle.isAndroidIdEnabled())
        MParticle.setInstance(null)
        startMParticle(MParticleOptions.builder(mContext))
        Assert.assertFalse(MParticle.isAndroidIdEnabled())

        // test androidIdEnabled == false
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .androidIdEnabled(false),
        )
        Assert.assertFalse(MParticle.isAndroidIdEnabled())
        MParticle.setInstance(null)

        // test androidIdEnabled == true
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .androidIdEnabled(true),
        )
        Assert.assertTrue(MParticle.isAndroidIdEnabled())
    }

    @Test
    @Throws(Exception::class)
    fun testDevicePerformanceMetricsDisabled() {
        startMParticle()
        MParticle.getInstance()?.let { Assert.assertFalse(it.isDevicePerformanceMetricsDisabled) }
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .devicePerformanceMetricsDisabled(false),
        )
        MParticle.getInstance()?.let { Assert.assertFalse(it.isDevicePerformanceMetricsDisabled) }
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .devicePerformanceMetricsDisabled(true),
        )
        MParticle.getInstance()?.let { Assert.assertTrue(it.isDevicePerformanceMetricsDisabled) }
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testLogLevel() {
        startMParticle()
        Assert.assertEquals(Logger.getMinLogLevel(), Logger.DEFAULT_MIN_LOG_LEVEL)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .logLevel(MParticle.LogLevel.VERBOSE),
        )
        Assert.assertEquals(Logger.getMinLogLevel(), MParticle.LogLevel.VERBOSE)
        startMParticle(
            MParticleOptions.builder(mProductionContext).logLevel(MParticle.LogLevel.ERROR),
        )
        Assert.assertEquals(Logger.getMinLogLevel(), MParticle.LogLevel.ERROR)
    }

    @Test
    @Throws(Exception::class)
    fun testEnvironment() {
        startMParticle()
        Assert.assertEquals(
            MParticle.getInstance()?.environment,
            MParticle.Environment.Development,
        )
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .environment(MParticle.Environment.Production),
        )
        Assert.assertEquals(MParticle.getInstance()?.environment, MParticle.Environment.Production)
        MParticle.setInstance(null)
        val productionContext = mProductionContext
        val debuggable = MPUtility.isAppDebuggable(productionContext)
        Assert.assertFalse(debuggable)
        startMParticle(
            MParticleOptions
                .builder(productionContext)
                .environment(MParticle.Environment.AutoDetect),
        )
        Assert.assertEquals(MParticle.getInstance()?.environment, MParticle.Environment.Production)
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testEnableUncaughtExceptionLogging() {
        val options =
            MParticleOptions
                .builder(mProductionContext)
                .credentials("key", "secret")
                .build()
        MParticle.start(options)
        MParticle.getInstance()?.mInternal?.configManager?.let {
            Assert.assertFalse(
                it.logUnhandledExceptions,
            )
        }
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .enableUncaughtExceptionLogging(true),
        )
        MParticle.getInstance()?.mInternal?.configManager?.logUnhandledExceptions?.let {
            Assert.assertTrue(
                it,
            )
        }
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .enableUncaughtExceptionLogging(false),
        )
        MParticle.getInstance()?.mInternal?.configManager?.let {
            Assert.assertFalse(
                it.logUnhandledExceptions,
            )
        }
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testSessionTimeout() {
        startMParticle()
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.sessionTimeout,
            60000,
        )
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .sessionTimeout(-123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.sessionTimeout,
            60000,
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .sessionTimeout(123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.sessionTimeout,
            123000,
        )

        // make sure it resets if the session timeout is not specified
        startMParticle()
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.sessionTimeout,
            60000,
        )
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testInstallType() {
        startMParticle()
        Assert.assertEquals(
            AccessUtils.getInstallType(MParticle.getInstance()?.mMessageManager),
            MParticle.InstallType.AutoDetect,
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .installType(MParticle.InstallType.KnownInstall),
        )
        Assert.assertEquals(
            AccessUtils.getInstallType(MParticle.getInstance()?.mMessageManager),
            MParticle.InstallType.KnownInstall,
        )
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .installType(MParticle.InstallType.KnownUpgrade),
        )
        Assert.assertEquals(
            AccessUtils.getInstallType(MParticle.getInstance()?.mMessageManager),
            MParticle.InstallType.KnownUpgrade,
        )
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .installType(MParticle.InstallType.AutoDetect),
        )
        Assert.assertEquals(
            AccessUtils.getInstallType(MParticle.getInstance()?.mMessageManager),
            MParticle.InstallType.AutoDetect,
        )
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testUploadInterval() {
        // default upload interval for production
        startMParticle()
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.uploadInterval,
            10000L,
        )
        MParticle.setInstance(null)

        // default upload interval for production
        startMParticle(MParticleOptions.builder(mProductionContext))
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.uploadInterval,
            600000L,
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .uploadInterval(123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.uploadInterval,
            123000L,
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .uploadInterval(-123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.uploadInterval,
            600000L,
        )
        MParticle.setInstance(null)
    }

    @Test
    @Throws(Exception::class)
    fun testAttributionListener() {
        startMParticle()
        Assert.assertNull(MParticle.getInstance()?.attributionListener)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .attributionListener(
                    object : AttributionListener {
                        override fun onResult(result: AttributionResult) {}

                        override fun onError(error: AttributionError) {}
                    },
                ),
        )
        Assert.assertNotNull(MParticle.getInstance()?.attributionListener)
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .attributionListener(null),
        )
        Assert.assertNull(MParticle.getInstance()?.attributionListener)
    }

    @Test
    @Throws(InterruptedException::class)
    fun setOperatingSystemTest() {
        val called = AndroidUtils.Mutable(false)
        val latch: CountDownLatch = MPLatch(1)
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .operatingSystem(MParticle.OperatingSystem.FIRE_OS),
        )
        mServer.waitForVerify(Matcher(mServer.Endpoints().eventsUrl)) { request ->
            Assert.assertEquals("FireTV", request.bodyJson.optJSONObject("di")?.optString("dp"))
            called.value = true
            latch.countDown()
        }
        MParticle
            .getInstance()
            ?.logEvent(MPEvent.Builder("event name", MParticle.EventType.Location).build())
        MParticle.getInstance()?.upload()
        latch.await()
        Assert.assertTrue(called.value)
    }

    @Test
    @Throws(InterruptedException::class)
    fun setOperatingSystemDefault() {
        val called = AndroidUtils.Mutable(false)
        val latch1: CountDownLatch = MPLatch(1)
        startMParticle(MParticleOptions.builder(mContext))
        mServer.waitForVerify(Matcher(mServer.Endpoints().eventsUrl)) { request ->
            Assert.assertEquals("Android", request.bodyJson.optJSONObject("di")?.optString("dp"))
            called.value = true
            latch1.countDown()
        }
        MParticle
            .getInstance()
            ?.logEvent(MPEvent.Builder("event name", MParticle.EventType.Location).build())
        MParticle.getInstance()?.upload()
        latch1.await()
        Assert.assertTrue(called.value)
    }

    @get:Rule
    var mRuntimePermissionRule = GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION)

    @Test
    @Throws(InterruptedException::class)
    fun testLocationTracking() {
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .locationTrackingDisabled(),
        )
        MParticle.getInstance()?.let { Assert.assertFalse(it.isLocationTrackingEnabled) }
        MParticle.setInstance(null)
        Assert.assertNull(MParticle.getInstance())
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .locationTrackingEnabled("passive", 100, 20),
        )
        MParticle.getInstance()?.let { Assert.assertTrue(it.isLocationTrackingEnabled) }
        MParticle.setInstance(null)
        Assert.assertNull(MParticle.getInstance())
        startMParticle()
        MParticle.getInstance()?.let { Assert.assertFalse(it.isLocationTrackingEnabled) }
    }

    @Test
    @Throws(InterruptedException::class)
    fun testTimeout() {
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .identityConnectionTimeout(-123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.identityConnectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.connectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .identityConnectionTimeout(0),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.identityConnectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.connectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        MParticle.setInstance(null)
        startMParticle(
            MParticleOptions
                .builder(mProductionContext)
                .identityConnectionTimeout(123),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.identityConnectionTimeout,
            123000,
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.connectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        MParticle.setInstance(null)
        startMParticle(MParticleOptions.builder(mProductionContext))
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.identityConnectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
        Assert.assertEquals(
            MParticle
                .getInstance()
                ?.mInternal
                ?.configManager
                ?.connectionTimeout,
            (ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS * 1000),
        )
    }

    @Test
    fun testNetworkOptions() {
        val options =
            MParticleOptions
                .builder(mProductionContext)
                .credentials("key", "secret")
                .build()
        Assert.assertTrue(
            com.mparticle.networking.AccessUtils.equals(
                options.networkOptions,
                com.mparticle.networking.AccessUtils.defaultNetworkOptions,
            ),
        )
    }

    @Test
    fun testConfigStaleness() {
        // nothing set, should return null
        var options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .build()
        Assert.assertNull(options.configMaxAge)

        // 0 should return 0
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .configMaxAgeSeconds(0)
                .build()
        Assert.assertEquals(0, options.configMaxAge)

        // positive number should return positive number
        val testValue = Math.abs(ran.nextInt())
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .configMaxAgeSeconds(testValue)
                .build()
        Assert.assertEquals(testValue, options.configMaxAge)

        // negative number should get thrown out and return null
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .configMaxAgeSeconds(-5)
                .build()
        Assert.assertNull(options.configMaxAge)
    }

    @Test
    fun testPersistenceMaxAgeSeconds() {
        // nothing set, should return null (SDK will fall back to the 90-day default)
        var options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .build()
        Assert.assertNull(options.persistenceMaxAgeSeconds)

        // positive number should be preserved
        val testValue = Math.abs(ran.nextInt()) + 1
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .persistenceMaxAgeSeconds(testValue)
                .build()
        Assert.assertEquals(testValue, options.persistenceMaxAgeSeconds)

        // zero is non-positive and should be rejected (differs from configMaxAgeSeconds which
        // accepts zero as "always stale") - mirrors iOS SDK behaviour
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .persistenceMaxAgeSeconds(0)
                .build()
        Assert.assertNull(options.persistenceMaxAgeSeconds)

        // negative numbers should be rejected
        options =
            MParticleOptions
                .builder(mContext)
                .credentials("key", "secret")
                .persistenceMaxAgeSeconds(-5)
                .build()
        Assert.assertNull(options.persistenceMaxAgeSeconds)
    }

    @Test
    fun testAndroidIdLogMessage() {
        val infoLogs = ArrayList<String?>()
        Logger.setLogHandler(
            object : DefaultLogHandler() {
                override fun log(
                    priority: MParticle.LogLevel,
                    error: Throwable?,
                    messages: String,
                ) {
                    super.log(priority, error, messages)
                    if (priority == MParticle.LogLevel.INFO) {
                        infoLogs.add(messages)
                    }
                }
            },
        )
        MParticleOptions
            .builder(mContext)
            .credentials("this", "that")
            .androidIdEnabled(false)
            .build()
        Assert.assertTrue(infoLogs.contains("ANDROID_ID will not be collected based on MParticleOptions settings"))
        infoLogs.clear()
        MParticleOptions
            .builder(mContext)
            .credentials("this", "that")
            .androidIdEnabled(true)
            .build()
        Assert.assertTrue(infoLogs.contains("ANDROID_ID will be collected based on MParticleOptions settings"))
        infoLogs.clear()

        // test default
        MParticleOptions
            .builder(mContext)
            .credentials("this", "that")
            .build()
        Assert.assertTrue(infoLogs.contains("ANDROID_ID will not be collected based on default settings"))
        infoLogs.clear()
    }

    @Test
    @Throws(InterruptedException::class)
    fun testBatchCreationCallback() {
        val listener = BatchCreationListener { batch -> batch }
        var options =
            MParticleOptions
                .builder(mProductionContext)
                .batchCreationListener(listener)
                .credentials("this", "that")
                .build()
        Assert.assertEquals(listener, options.batchCreationListener)
        options =
            MParticleOptions
                .builder(mProductionContext)
                .credentials("this", "that")
                .batchCreationListener(listener)
                .batchCreationListener(null)
                .build()
        Assert.assertNull(options.batchCreationListener)
        options =
            MParticleOptions
                .builder(mProductionContext)
                .credentials("this", "that")
                .build()
        Assert.assertNull(options.batchCreationListener)
    }

    @Test
    @Throws(Exception::class)
    fun testCredentialLessInternalRestartAllowsSubsequentStart() {
        clearStoredPreferences()
        MParticle.setInstance(null)

        val restartOptions = MParticleOptions.builder(mContext).buildForInternalRestart()
        MParticle.start(restartOptions)
        Assert.assertNull(MParticle.getInstance())

        startMParticle(
            MParticleOptions
                .builder(mContext)
                .credentials("host-api-key", "host-api-secret"),
        )
        Assert.assertNotNull(MParticle.getInstance())
        Assert.assertEquals("host-api-key", MParticle.getInstance()?.mInternal?.configManager?.apiKey)
        Assert.assertEquals("host-api-secret", MParticle.getInstance()?.mInternal?.configManager?.apiSecret)
    }

    @Test
    @Throws(Exception::class)
    fun testInternalRestartWithStoredCredentialsPreservesCachedConfig() {
        mServer.setupConfigDeferred()
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .credentials("saved-api-key", "saved-api-secret"),
        )
        val initialInstance = MParticle.getInstance()
        Assert.assertNotNull(initialInstance)
        val initialConfigManager = initialInstance!!.mInternal.configManager
        val currentUploadSettings = initialConfigManager.uploadSettings
        Assert.assertNotNull(currentUploadSettings)
        // lastUploadSettings is scoped per MPID, and startMParticle switches from TEMPORARY_MPID during identify.
        initialConfigManager.setLastUploadSettings(currentUploadSettings)
        Assert.assertEquals("saved-api-key", initialConfigManager.lastUploadSettings?.apiKey)

        val cachedCoreConfig = "{\"wst\":1234}"
        val cachedKitConfig = "[{\"id\":42}]"
        val kitConfigPreferences =
            mContext.getSharedPreferences(ConfigManager.KIT_CONFIG_PREFERENCES, Context.MODE_PRIVATE)
        credentialsPreferences
            .edit()
            .putString(ConfigManager.CONFIG_JSON, cachedCoreConfig)
            .putLong(ConfigManager.CONFIG_JSON_TIMESTAMP, System.currentTimeMillis())
            .putString(Constants.PrefKeys.ETAG, "cached-etag")
            .putString(Constants.PrefKeys.IF_MODIFIED, "cached-if-modified")
            .commit()
        kitConfigPreferences
            .edit()
            .putString(ConfigManager.KIT_CONFIG_KEY, cachedKitConfig)
            .commit()

        initialInstance.mKitManager.reset()
        initialInstance.mAppStateManager.shutdown()
        initialInstance.mMessageManager.disable()
        MParticle.setInstance(null)
        MessageManager.destroy()

        MParticle.start(MParticleOptions.builder(mContext).buildForInternalRestart())

        val restarted = MParticle.getInstance()
        Assert.assertNotNull(restarted)
        Assert.assertEquals("saved-api-key", restarted?.mInternal?.configManager?.apiKey)
        Assert.assertEquals("saved-api-secret", restarted?.mInternal?.configManager?.apiSecret)
        Assert.assertEquals(
            cachedCoreConfig,
            credentialsPreferences.getString(ConfigManager.CONFIG_JSON, null),
        )
        Assert.assertEquals(
            "cached-etag",
            credentialsPreferences.getString(Constants.PrefKeys.ETAG, null),
        )
        Assert.assertEquals(
            "cached-if-modified",
            credentialsPreferences.getString(Constants.PrefKeys.IF_MODIFIED, null),
        )
        Assert.assertEquals(
            cachedKitConfig,
            kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null),
        )
        val restoredKits = restarted?.mInternal?.configManager?.latestKitConfiguration
        Assert.assertNotNull(restoredKits)
        Assert.assertEquals(1, restoredKits?.length())
        Assert.assertEquals(42, restoredKits?.getJSONObject(0)?.getInt("id"))
    }

    @Test
    @Throws(Exception::class)
    fun testNewKeyLaunchWithoutLastUploadSettingsClearsCachedConfigBeforeInternalRestart() {
        mServer.setupConfigDeferred()
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .credentials("workspace-a-key", "workspace-a-secret"),
        )
        val initialInstance = MParticle.getInstance()
        Assert.assertNotNull(initialInstance)
        val initialConfigManager = initialInstance!!.mInternal.configManager
        // After identify switches MPID, the active UserStorage has no lastUploadSettings snapshot.
        Assert.assertNull(initialConfigManager.lastUploadSettings)

        val kitConfigPreferences =
            mContext.getSharedPreferences(ConfigManager.KIT_CONFIG_PREFERENCES, Context.MODE_PRIVATE)
        credentialsPreferences
            .edit()
            .putString(ConfigManager.CONFIG_JSON, "{\"wst\":1234}")
            .putLong(ConfigManager.CONFIG_JSON_TIMESTAMP, System.currentTimeMillis())
            .putString(Constants.PrefKeys.ETAG, "workspace-a-etag")
            .putString(Constants.PrefKeys.IF_MODIFIED, "workspace-a-if-modified")
            .commit()
        kitConfigPreferences
            .edit()
            .putString(ConfigManager.KIT_CONFIG_KEY, "[{\"id\":42}]")
            .commit()

        initialInstance.mKitManager.reset()
        initialInstance.mAppStateManager.shutdown()
        initialInstance.mMessageManager.disable()
        MParticle.setInstance(null)
        MessageManager.destroy()

        MParticle.start(
            MParticleOptions
                .builder(mContext)
                .credentials("workspace-b-key", "workspace-b-secret")
                .build(),
        )
        val workspaceBInstance = MParticle.getInstance()
        Assert.assertNotNull(workspaceBInstance)
        workspaceBInstance!!.mKitManager.reset()
        workspaceBInstance.mAppStateManager.shutdown()
        workspaceBInstance.mMessageManager.disable()
        MParticle.setInstance(null)
        MessageManager.destroy()

        Assert.assertNull(credentialsPreferences.getString(ConfigManager.CONFIG_JSON, null))
        Assert.assertNull(credentialsPreferences.getString(Constants.PrefKeys.ETAG, null))
        Assert.assertNull(credentialsPreferences.getString(Constants.PrefKeys.IF_MODIFIED, null))
        Assert.assertNull(kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null))

        MParticle.start(MParticleOptions.builder(mContext).buildForInternalRestart())

        val restarted = MParticle.getInstance()
        Assert.assertNotNull(restarted)
        Assert.assertEquals("workspace-b-key", restarted?.mInternal?.configManager?.apiKey)
        Assert.assertEquals("workspace-b-secret", restarted?.mInternal?.configManager?.apiSecret)
        Assert.assertNull(credentialsPreferences.getString(ConfigManager.CONFIG_JSON, null))
        Assert.assertNull(kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null))
        Assert.assertNull(restarted?.mInternal?.configManager?.latestKitConfiguration)
    }

    @Test
    @Throws(Exception::class)
    fun testInternalRestartPreservesSavedUploadDestinationForPendingEvents() {
        val customEventsHost = "custom-events.example.test"
        val customNetworkOptions =
            NetworkOptions
                .builder()
                .addDomainMapping(DomainMapping.eventsMapping(customEventsHost).build())
                .build()

        mServer.setupConfigDeferred()
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .credentials("saved-api-key", "saved-api-secret")
                .networkOptions(customNetworkOptions)
                .uploadInterval(600),
        )
        val initialInstance = MParticle.getInstance()
        Assert.assertNotNull(initialInstance)
        val initialConfigManager = initialInstance!!.mInternal.configManager
        val initialUploadSettings = initialConfigManager.uploadSettings
        Assert.assertNotNull(initialUploadSettings)
        initialConfigManager.setLastUploadSettings(initialUploadSettings)
        Assert.assertEquals(
            customEventsHost,
            initialConfigManager.lastUploadSettings
                ?.networkOptions
                ?.eventsDomain
                ?.url,
        )

        val cachedCoreConfig = "{\"wst\":1234}"
        val cachedKitConfig = "[{\"id\":42}]"
        val kitConfigPreferences =
            mContext.getSharedPreferences(ConfigManager.KIT_CONFIG_PREFERENCES, Context.MODE_PRIVATE)
        credentialsPreferences
            .edit()
            .putString(ConfigManager.CONFIG_JSON, cachedCoreConfig)
            .putLong(ConfigManager.CONFIG_JSON_TIMESTAMP, System.currentTimeMillis())
            .commit()
        kitConfigPreferences
            .edit()
            .putString(ConfigManager.KIT_CONFIG_KEY, cachedKitConfig)
            .commit()

        initialInstance.logEvent(MPEvent.Builder("pending-restart-event").build())
        val persistedLatch = MPLatch(1)
        initialInstance.mMessageManager.messageHandler!!.post { persistedLatch.countDown() }
        Assert.assertTrue(persistedLatch.await(10, TimeUnit.SECONDS))
        Assert.assertTrue(initialInstance.mDatabaseManager.hasMessagesForUpload())

        initialInstance.mKitManager.reset()
        initialInstance.mAppStateManager.shutdown()
        initialInstance.mMessageManager.disable()
        MParticle.setInstance(null)
        MessageManager.destroy()

        MParticle.start(MParticleOptions.builder(mContext).buildForInternalRestart())

        val restarted = MParticle.getInstance()
        Assert.assertNotNull(restarted)
        Assert.assertEquals(
            cachedCoreConfig,
            credentialsPreferences.getString(ConfigManager.CONFIG_JSON, null),
        )
        Assert.assertEquals(
            cachedKitConfig,
            kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null),
        )
        Assert.assertEquals(
            customEventsHost,
            restarted!!
                .mInternal
                .configManager
                .lastUploadSettings
                ?.networkOptions
                ?.eventsDomain
                ?.url,
        )
        Assert.assertFalse(restarted.mDatabaseManager.hasMessagesForUpload())

        val readyUploads = UploadService.getReadyUploads(restarted.mDatabaseManager.getDatabase())
        val matchingUpload = readyUploads.firstOrNull { it.message?.contains("pending-restart-event") == true }
        Assert.assertNotNull(matchingUpload)
        val packagedSettings = matchingUpload!!.uploadSettings
        Assert.assertNotNull(packagedSettings)
        Assert.assertEquals("saved-api-key", packagedSettings!!.apiKey)

        val apiClient = AccessUtils.getApiClient() as MParticleBaseClientImpl
        val packagedUrl = apiClient.getUrl(MParticleBaseClientImpl.Endpoint.EVENTS, null, null, packagedSettings)
        Assert.assertEquals(customEventsHost, packagedUrl.authority)

        val restartDefaultUrl =
            apiClient.getUrl(
                MParticleBaseClientImpl.Endpoint.EVENTS,
                null,
                null,
                restarted.mInternal.configManager.uploadSettings,
            )
        Assert.assertNotEquals(customEventsHost, restartDefaultUrl.authority)
    }

    @Test
    @Throws(Exception::class)
    fun testRejectedSwitchWorkspacePreservesInstanceAndNotifiesIdentityTaskFailure() {
        mServer.setupConfigDeferred()
        startMParticle(
            MParticleOptions
                .builder(mContext)
                .credentials("workspace-a-key", "workspace-a-secret"),
        )
        val runningInstance = MParticle.getInstance()
        Assert.assertNotNull(runningInstance)

        val failureLatch = MPLatch(1)
        val failureResponse = AtomicReference<IdentityHttpResponse?>()
        val switchTask =
            BaseIdentityTask().addFailureListener { response ->
                failureResponse.set(response)
                failureLatch.countDown()
            }
        val invalidSwitchOptions =
            MParticleOptions
                .builder(mProductionContext)
                .environment(MParticle.Environment.Production)
                .credentials("workspace-b-key", "")
                .identifyTask(switchTask)
                .build()

        MParticle.switchWorkspace(invalidSwitchOptions)

        Assert.assertTrue(failureLatch.await(10, TimeUnit.SECONDS))
        Assert.assertSame(runningInstance, MParticle.getInstance())
        Assert.assertTrue(switchTask.isComplete)
        Assert.assertFalse(switchTask.isSuccessful)
        Assert.assertNotNull(failureResponse.get())
        Assert.assertTrue(
            failureResponse
                .get()!!
                .errors
                .any { it.message.contains("API key and secret are required") },
        )
    }

    @Test
    @Throws(Exception::class)
    fun testRejectedStartNotifiesIdentityTaskFailure() {
        clearStoredPreferences()
        MParticle.setInstance(null)

        val failureLatch = MPLatch(1)
        val failureResponse = AtomicReference<IdentityHttpResponse?>()
        val startTask =
            BaseIdentityTask().addFailureListener { response ->
                failureResponse.set(response)
                failureLatch.countDown()
            }
        val invalidStartOptions =
            MParticleOptions
                .builder(mProductionContext)
                .environment(MParticle.Environment.Production)
                .credentials("workspace-a-key", "")
                .identifyTask(startTask)
                .build()

        MParticle.start(invalidStartOptions)

        Assert.assertTrue(failureLatch.await(10, TimeUnit.SECONDS))
        Assert.assertNull(MParticle.getInstance())
        Assert.assertTrue(startTask.isComplete)
        Assert.assertFalse(startTask.isSuccessful)
        Assert.assertNotNull(failureResponse.get())
        Assert.assertTrue(
            failureResponse
                .get()!!
                .errors
                .any { it.message.contains("API key and secret are required") },
        )
    }
}
