package com.mparticle.internal

import android.content.Context
import android.content.SharedPreferences
import com.mparticle.MParticle
import com.mparticle.MParticleOptions
import com.mparticle.MockMParticle
import com.mparticle.consent.ConsentState
import com.mparticle.consent.GDPRConsent
import com.mparticle.internal.KitManager.KitStatus
import com.mparticle.internal.PushRegistrationHelper.PushRegistration
import com.mparticle.internal.messages.BaseMPMessage
import com.mparticle.mock.MockContext
import com.mparticle.testutils.AndroidUtils
import com.mparticle.testutils.RandomUtils
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class ConfigManagerTest {
    lateinit var context: MockContext
    lateinit var manager: ConfigManager
    lateinit var mockMp: MParticle
    private val ran = Random()
    private val randomUtils = RandomUtils()

    @Before
    @Throws(Exception::class)
    fun setUp() {
        context = MockContext()
        manager =
            ConfigManager(
                context,
                MParticle.Environment.Production,
                "some api key",
                "some api secret",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        mockMp = MockMParticle()
        MParticle.setInstance(mockMp)
        manager.updateConfig(JSONObject(SAMPLE_CONFIG))
    }

    @Test
    fun testInitialization() {
        manager =
            ConfigManager(
                context,
                MParticle.Environment.Production,
                "key1",
                "secret1",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        Assert.assertEquals("key1", manager.apiKey)
        Assert.assertEquals("secret1", manager.apiSecret)
        Assert.assertEquals(MParticle.Environment.Production, ConfigManager.getEnvironment())

        // should persist when we start configmanager without any arguments
        manager = ConfigManager(context)
        Assert.assertEquals("key1", manager.apiKey)
        Assert.assertEquals("secret1", manager.apiSecret)
        Assert.assertEquals(MParticle.Environment.Production, ConfigManager.getEnvironment())

        // updates key/secret if one is non-null
        manager =
            ConfigManager(
                context,
                MParticle.Environment.Development,
                "key2",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
            )
        Assert.assertEquals("key2", manager.apiKey)
        Assert.assertNull(manager.apiSecret)
        Assert.assertEquals(MParticle.Environment.Development, ConfigManager.getEnvironment())
    }

    @Test
    @Throws(Exception::class)
    fun testSaveConfigJson() {
        manager.saveConfigJson(null)
        val json = JSONObject()
        json.put("test", "value")
        manager.saveConfigJson(json)
        val `object` =
            ConfigManager.sPreferences
                .getString(ConfigManager.CONFIG_JSON, null)
                ?.let { JSONObject(it) }
        Assert.assertNotNull(`object`)
    }

    @Test
    @Throws(Exception::class)
    fun testGetLatestKitConfiguration() {
        val array = manager.latestKitConfiguration
        val ekConfig = array?.getJSONObject(0)
        Assert.assertEquals(64, ekConfig?.getInt("id"))
    }

    @Test
    @Throws(Exception::class)
    fun testUpdateConfig() {
        Assert.assertEquals(5, ConfigManager.getPushKeys(context).length().toLong())
        manager.updateConfig(JSONObject())
        val `object` =
            ConfigManager.sPreferences
                .getString(ConfigManager.CONFIG_JSON, null)
                ?.let { JSONObject(it) }
        if (`object` != null) {
            Assert.assertTrue(!`object`.keys().hasNext())
        }
    }

    @Test
    @Throws(Exception::class)
    fun testUpdateConfigWithReload() {
        manager.updateConfig(JSONObject(SAMPLE_CONFIG))
        manager.reloadCoreConfig(JSONObject())
        val `object` =
            ConfigManager.sPreferences
                .getString(ConfigManager.CONFIG_JSON, null)
                ?.let { JSONObject(it) }
        `object`?.keys()?.hasNext()?.let { Assert.assertTrue(it) }
    }

    @Test
    @Throws(Exception::class)
    fun testGetActiveModuleIds() {
        val kitStatusMap: MutableMap<Int, KitStatus> = HashMap()
        kitStatusMap[1] = KitStatus.STOPPED
        kitStatusMap[2] = KitStatus.ACTIVE
        kitStatusMap[3] = KitStatus.NOT_CONFIGURED
        kitStatusMap[5] = KitStatus.STOPPED
        kitStatusMap[4] = KitStatus.ACTIVE
        kitStatusMap[6] = KitStatus.NOT_CONFIGURED
        Mockito
            .`when`(
                MParticle
                    .getInstance()
                    ?.Internal()
                    ?.kitManager
                    ?.kitStatus,
            ).thenReturn(kitStatusMap)
        Assert.assertEquals("1,2,4,5", manager.activeModuleIds)
        Mockito
            .`when`(
                MParticle
                    .getInstance()
                    ?.Internal()
                    ?.kitManager
                    ?.kitStatus,
            ).thenReturn(HashMap())
        Assert.assertEquals("", manager.activeModuleIds)
    }

    @Test
    @Throws(Exception::class)
    fun testDelayedStart() {
        /* val called = arrayOfNulls<Boolean>(3)
            MParticle.setInstance(new MockMParticle() {
             @Override
             public void setNetworkTrackingEnabled(boolean enabled) {
                 called[1] = true;
             }

             @Override
             public MPMessagingAPI Messaging() {
                 return new MPMessagingAPI(null, null) {
                     @Override
                     public void enablePushNotifications(String senderId) {
                         called[0] = true;
                     }
                 };
             }
         });
         manager.delayedStart();
         if (manager.isPushEnabled()){
             assertTrue(called[0]);
         }
         if (manager.isNetworkPerformanceEnabled()){
             assertTrue(called[1]);
         }*/
    }

    @Test
    @Throws(Exception::class)
    fun testGetTriggerMessageMatches() {
        val triggerMessageMatches = manager.triggerMessageMatches
        Assert.assertEquals(1, triggerMessageMatches.length().toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testGetInfluenceOpenTimeoutMillis() {
        Assert.assertEquals((30 * 60 * 1000).toLong(), manager.influenceOpenTimeoutMillis)
    }

    @Test
    @Throws(Exception::class)
    fun testSetAndGetLogUnhandledExceptions() {
        Assert.assertFalse(manager.logUnhandledExceptions)
        manager.logUnhandledExceptions = true
        Assert.assertTrue(manager.logUnhandledExceptions)
        val `object` = JSONObject(SAMPLE_CONFIG)
        `object`.put(ConfigManager.KEY_UNHANDLED_EXCEPTIONS, "forcecatch")
        manager.updateConfig(`object`)
        manager.logUnhandledExceptions = false
        Assert.assertTrue(manager.logUnhandledExceptions)
    }

    @Test
    @Throws(Exception::class)
    fun testGetApiKey() {
        manager.setCredentials("some key", "some key")
        Assert.assertEquals("some key", manager.apiKey)
    }

    @Test
    @Throws(Exception::class)
    fun testGetApiSecret() {
        manager.setCredentials("some key", "some secret")
        Assert.assertEquals("some secret", manager.apiSecret)
    }

    @Test
    @Throws(Exception::class)
    fun testUploadInterval() {
        val `object` = JSONObject(SAMPLE_CONFIG)
        manager.setUploadInterval(987)
        Assert.assertEquals((1000 * 987).toLong(), manager.uploadInterval)
        `object`.put(ConfigManager.KEY_UPLOAD_INTERVAL, 110)
        manager.updateConfig(`object`)
        Assert.assertEquals((1000 * 110).toLong(), manager.uploadInterval)
    }

    @Test
    @Throws(Exception::class)
    fun testGetEnvironment() {
        Assert.assertEquals(MParticle.Environment.Production, ConfigManager.getEnvironment())
    }

    @Test
    @Throws(Exception::class)
    fun testSessionTimeout() {
        manager.sessionTimeout = 123
        Assert.assertEquals((123 * 1000).toLong(), manager.sessionTimeout.toLong())
        val `object` = JSONObject(SAMPLE_CONFIG)
        `object`.put(ConfigManager.KEY_SESSION_TIMEOUT, 123)
        manager.updateConfig(`object`)
        Assert.assertEquals((123 * 1000).toLong(), manager.sessionTimeout.toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testPushSenderId() {
        Assert.assertNull(manager.pushSenderId)
        manager.pushSenderId = "sender_id_test"
        Assert.assertEquals("sender_id_test", manager.pushSenderId)
    }

    @Test
    @Throws(Exception::class)
    fun testIsEnabled() {
        Assert.assertTrue(manager.isEnabled)
        manager.setOptOut(true)
        Assert.assertFalse(manager.isEnabled)
        val `object` = JSONObject(SAMPLE_CONFIG)
        `object`.put(ConfigManager.KEY_OPT_OUT, true)
        manager.updateConfig(`object`)
        Assert.assertTrue(manager.isEnabled)
    }

    @Test
    @Throws(Exception::class)
    fun testPushNotificationIcon() {
        Assert.assertEquals(0, ConfigManager.getPushIcon(context).toLong())
        manager.setPushNotificationIcon(5)
        Assert.assertEquals(5, ConfigManager.getPushIcon(context).toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testSetPushNotificationTitle() {
        Assert.assertEquals(0, ConfigManager.getPushTitle(context).toLong())
        manager.setPushNotificationTitle(4)
        Assert.assertEquals(4, ConfigManager.getPushTitle(context).toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testGetPushKeys() {
        val pushKeys = ConfigManager.getPushKeys(context)
        val keys = arrayOf("mp_message", "com.urbanairship.push.ALERT", "alert", "a", "message")
        val list = listOf(*keys)
        for (i in 0 until pushKeys.length()) {
            Assert.assertTrue(list.contains(pushKeys.getString(i)))
        }
    }

    @Test
    @Throws(Exception::class)
    fun testGetBreadcrumbLimit() {
        Assert.assertEquals(
            UserStorage.DEFAULT_BREADCRUMB_LIMIT.toLong(),
            ConfigManager.getBreadcrumbLimit(context).toLong(),
        )
    }

    @Test
    @Throws(Exception::class)
    fun testSetBreadcrumbLimit() {
        manager.setBreadcrumbLimit(4343)
        Assert.assertEquals(4343, ConfigManager.getBreadcrumbLimit(context).toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testSetMpid() {
        val mpid = System.currentTimeMillis()
        manager.setMpid(mpid, ran.nextBoolean())
        Assert.assertEquals(mpid, manager.mpid)
    }

    @Test
    @Throws(Exception::class)
    fun testGetCurrentRampValue() {
        Assert.assertEquals(-1, manager.currentRampValue.toLong())
        val `object` = JSONObject(SAMPLE_CONFIG)
        `object`.put(ConfigManager.KEY_RAMP, 43)
        manager.updateConfig(`object`)
        Assert.assertEquals(43, manager.currentRampValue.toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testGetTriggerMessageHashes() {
        val hashes = manager.triggerMessageHashes
        for (i in 0 until hashes.length()) {
            val hash = hashes.getInt(i)
            Assert.assertTrue(hash == 1217787541 || hash == 2 || hash == 3)
        }
    }

    @Test
    @Throws(Exception::class)
    fun testShouldTrigger() {
        var message =
            BaseMPMessage
                .Builder(Constants.MessageType.COMMERCE_EVENT)
                .build(InternalSession(), null, 1)
        Assert.assertTrue(manager.shouldTrigger(message))
        message =
            BaseMPMessage
                .Builder(Constants.MessageType.PUSH_RECEIVED)
                .build(InternalSession(), null, 1)
        Assert.assertTrue(manager.shouldTrigger(message))
    }

    @Test
    @Throws(Exception::class)
    fun testGetMpid() {
        val prefs = context.getSharedPreferences(null, 0)
        // Since getMpId() is called in the ConfigManager constructor, reset it here.
        prefs.edit().remove(Constants.PrefKeys.MPID).apply()
        var mpid = prefs.getLong(Constants.PrefKeys.MPID, 0)
        Assert.assertTrue(mpid == 0L)
        mpid = manager.mpid
        val storedMpid = prefs.getLong(Constants.PrefKeys.MPID, 0)
        // Changed this from != 0, since as of IdentityAPI changes, we do not want to generate MPIDs
        // client side.
        Assert.assertTrue(mpid == 0L)
        Assert.assertTrue(storedMpid == mpid)
    }

    @Test
    @Throws(Exception::class)
    fun testGetUserBucket() {
        val bucket = manager.userBucket
        Assert.assertTrue(bucket >= 0 && bucket <= 100)
    }

    @Test
    @Throws(Exception::class)
    fun testSetNullIntegrationAttributes() {
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        manager.setIntegrationAttributes(1, null)
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        ConfigManager.sPreferences
            .edit()
            .putString(attributes, "{\"1\":{\"test-key\":\"test-value\"}}")
            .apply()
        Assert.assertTrue(ConfigManager.sPreferences.contains(attributes))
        manager.setIntegrationAttributes(1, null)
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
    }

    @Test
    @Throws(Exception::class)
    fun testSetEmptyIntegrationAttributes() {
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        val testAttributes: Map<String, String> = HashMap()
        manager.setIntegrationAttributes(1, testAttributes)
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        ConfigManager.sPreferences
            .edit()
            .putString(attributes, "{\"1\":{\"test-key\":\"test-value\"}}")
            .apply()
        Assert.assertTrue(ConfigManager.sPreferences.contains(attributes))
        manager.setIntegrationAttributes(1, testAttributes)
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
    }

    @Test
    @Throws(Exception::class)
    fun testSetNonEmptyIntegrationAttributes() {
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        val testAttributes: MutableMap<String, String> = HashMap()
        testAttributes["test-key"] = "value 2"
        manager.setIntegrationAttributes(1, testAttributes)
        testAttributes["test-key"] = "value 3"
        manager.setIntegrationAttributes(12, testAttributes)
        Assert.assertEquals(
            "{\"1\":{\"test-key\":\"value 2\"},\"12\":{\"test-key\":\"value 3\"}}",
            ConfigManager.sPreferences.getString(
                attributes,
                null,
            ),
        )
    }

    @Test
    @Throws(Exception::class)
    fun testGetKitIntegrationAttributes() {
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        Assert.assertEquals(0, manager.getIntegrationAttributes(1).size.toLong())
        ConfigManager.sPreferences
            .edit()
            .putString(
                attributes,
                "{\"1\":{\"test-key\":\"value 2\"},\"12\":{\"test-key\":\"value 3\"}}",
            ).apply()
        var testAttributes = manager.getIntegrationAttributes(1)
        Assert.assertEquals(1, testAttributes.size.toLong())
        Assert.assertEquals("value 2", testAttributes["test-key"])
        testAttributes = manager.getIntegrationAttributes(12)
        Assert.assertEquals(1, testAttributes.size.toLong())
        Assert.assertEquals("value 3", testAttributes["test-key"])
        ConfigManager.sPreferences
            .edit()
            .remove(attributes)
            .apply()
        Assert.assertEquals(0, manager.getIntegrationAttributes(1).size.toLong())
        Assert.assertEquals(0, manager.getIntegrationAttributes(12).size.toLong())
    }

    @Test
    @Throws(Exception::class)
    fun testGetAllIntegrationAttributes() {
        Assert.assertFalse(ConfigManager.sPreferences.contains(attributes))
        Assert.assertNull(manager.integrationAttributes)
        ConfigManager.sPreferences
            .edit()
            .putString(
                attributes,
                "{\"1\":{\"test-key\":\"value 2\"},\"12\":{\"test-key\":\"value 3\"}}",
            ).apply()
        val testAttributes = manager.integrationAttributes
        Assert.assertEquals(2, testAttributes.length().toLong())
        Assert.assertEquals("value 2", testAttributes.getJSONObject("1")["test-key"])
        Assert.assertEquals("value 3", testAttributes.getJSONObject("12")["test-key"])
        ConfigManager.sPreferences
            .edit()
            .remove(attributes)
            .apply()
        Assert.assertNull(manager.integrationAttributes)
    }

    @Test
    @Throws(Exception::class)
    fun testSaveUserIdentityJson() {
        manager.saveUserIdentityJson(JSONArray())
        Assert.assertEquals(0, manager.userIdentityJson.length().toLong())
        val identity =
            JSONObject("{ \"n\": 7, \"i\": \"email value 1\", \"dfs\": 1473869816521, \"f\": true }")
        val identities = JSONArray()
        identities.put(identity)
        manager.saveUserIdentityJson(identities)
        Assert.assertEquals(1, manager.userIdentityJson.length().toLong())
        Assert.assertEquals(
            1473869816521L,
            manager.userIdentityJson.getJSONObject(0).getLong("dfs"),
        )
    }

    @Test
    @Throws(Exception::class)
    fun testGetUserIdentityJsonFixup() {
        manager.saveUserIdentityJson(JSONArray())
        val identity = JSONObject("{ \"n\": 7, \"i\": \"email value 1\" }")
        val identities = JSONArray()
        identities.put(identity)
        manager.saveUserIdentityJson(identities)
        Assert.assertEquals(1, manager.userIdentityJson.length().toLong())
        Assert.assertEquals(0, manager.userIdentityJson.getJSONObject(0).getLong("dfs"))
    }

    @Test
    @Throws(Exception::class)
    fun testMarkIdentitiesAsSeen() {
        var identities = JSONArray()
        identities.put(JSONObject("{ \"n\": 1, \"i\": \" value 1\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 2, \"i\": \" value 2\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 3, \"i\": \" value 3\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 4, \"i\": \" value 4\", \"dfs\": 1473869816521, \"f\": true }"))
        manager.saveUserIdentityJson(identities)
        Assert.assertNull(manager.markIdentitiesAsSeen(JSONArray()))
        val seenIdentities = manager.markIdentitiesAsSeen(identities)
        Assert.assertNotEquals(seenIdentities, identities)
        for (i in 0 until seenIdentities.length()) {
            Assert.assertFalse(seenIdentities.getJSONObject(i).getBoolean("f"))
        }
        identities = JSONArray()
        identities.put(JSONObject("{ \"n\": 1, \"i\": \" value 1\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 2, \"i\": \" value 2\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 3, \"i\": \" value 3\", \"dfs\": 1473869816521, \"f\": true }"))
        identities.put(JSONObject("{ \"n\": 4, \"i\": \" value 4\", \"dfs\": 1473869816521, \"f\": false }"))
        manager.saveUserIdentityJson(identities)
        Assert.assertNotNull(manager.userIdentityJson)
        Assert.assertEquals(4, manager.userIdentityJson.length().toLong())
        val newIdentities = JSONArray()
        newIdentities.put(JSONObject("{ \"n\": 1, \"i\": \" value 1\", \"dfs\": 1473869816521, \"f\": true }"))
        val updatedIdentities = manager.markIdentitiesAsSeen(newIdentities)
        Assert.assertEquals(4, updatedIdentities.length().toLong())
        for (i in 0 until updatedIdentities.length()) {
            when (updatedIdentities.getJSONObject(i).getInt("n")) {
                1, 4 -> Assert.assertFalse(updatedIdentities.getJSONObject(i).getBoolean("f"))
                else -> Assert.assertTrue(updatedIdentities.getJSONObject(i).getBoolean("f"))
            }
        }
    }

    @Test
    fun testSetMpidCallback() {
        ConfigManager.addMpIdChangeListener { mpid, previousMpid -> callbackResult.value = mpid }
        val ran = Random()
        val mpid1 = ran.nextLong()
        val mpid2 = ran.nextLong()
        manager.setMpid(mpid1, false)
        Assert.assertEquals(mpid1, getCallbackResult())
        manager.setMpid(mpid1, false)
        Assert.assertNull(getCallbackResult())
        manager.setMpid(mpid1, true)
        Assert.assertEquals(mpid1, getCallbackResult())
        manager.setMpid(mpid1, true)
        Assert.assertNull(getCallbackResult())
        manager.setMpid(mpid1, false)
        Assert.assertEquals(mpid1, getCallbackResult())
        manager.setMpid(mpid1, false)
        Assert.assertNull(getCallbackResult())
        manager.setMpid(mpid2, true)
        Assert.assertEquals(mpid2, getCallbackResult())
        manager.setMpid(mpid1, true)
        Assert.assertEquals(mpid1, getCallbackResult())
    }

    @Test
    fun testPushInstanceIdBackground() {
        Assert.assertNull(manager.pushInstanceIdBackground)
        Assert.assertNull(manager.pushInstanceId)
        manager.setPushRegistrationInBackground(PushRegistration("instanceId", "senderId"))
        Assert.assertNotNull(manager.pushInstanceIdBackground)
        Assert.assertEquals("", manager.pushInstanceIdBackground)
        Assert.assertEquals(manager.pushInstanceId, "instanceId")
        manager.setPushRegistrationInBackground(PushRegistration("instanceId2", "senderId2"))
        Assert.assertEquals("instanceId", manager.pushInstanceIdBackground)
        Assert.assertEquals("instanceId2", manager.pushInstanceId)
        manager.clearPushRegistrationBackground()
        Assert.assertNull(manager.pushInstanceIdBackground)
        Assert.assertEquals("instanceId2", manager.pushInstanceId)
    }

    @Test
    @Throws(JSONException::class)
    fun testMaxAliasWindow() {
        // test default value
        Assert.assertEquals(90, manager.aliasMaxWindow.toLong())

        // test set via config
        val maxWindow = ran.nextInt()
        val jsonObject =
            JSONObject()
                .put(ConfigManager.ALIAS_MAX_WINDOW, maxWindow)
        manager.updateConfig(jsonObject)
        Assert.assertEquals(maxWindow.toLong(), manager.aliasMaxWindow.toLong())
    }

    private val callbackResult = AndroidUtils.Mutable<Long?>(null)

    private fun getCallbackResult(): Long? {
        val result = callbackResult.value
        callbackResult.value = null
        return result
    }

    @Test
    @Throws(JSONException::class)
    fun testETag() {
        manager =
            ConfigManager(
                context,
                MParticle.Environment.Production,
                "some api key",
                "some api secret",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        val newEtag = RandomUtils().getAlphaString(24)
        // test default value
        Assert.assertNull(manager.etag)

        // test set via config
        manager.updateConfig(JSONObject(), newEtag, null)
        Assert.assertEquals(newEtag, manager.etag)
    }

    @Test
    @Throws(JSONException::class)
    fun testLastModified() {
        manager =
            ConfigManager(
                context,
                MParticle.Environment.Production,
                "some api key",
                "some api secret",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        val lastModified = abs(ran.nextLong()).toString()

        // test default value
        Assert.assertNull(manager.ifModified)

        // test set via config
        manager.updateConfig(JSONObject(), null, lastModified)
        Assert.assertEquals(lastModified, manager.ifModified)
    }

    @Test
    @Throws(InterruptedException::class, JSONException::class)
    fun testConfigTimestamp() {
        ConfigManager.clear()

        // test default value
        Assert.assertNull(manager.configTimestamp)

        // test set via config, make sure it is after previous timestamp
        val startTime = System.currentTimeMillis()
        manager.updateConfig(JSONObject(), null, null)
        val endTime = System.currentTimeMillis()
        val setTimestamp = manager.configTimestamp
        Assert.assertNotNull(setTimestamp)
        if (setTimestamp != null) {
            Assert.assertTrue(setTimestamp >= startTime)
        }
        if (setTimestamp != null) {
            Assert.assertTrue(setTimestamp <= endTime)
        }

        // test that it stays consistent
        Thread.sleep(10)
        Assert.assertEquals(setTimestamp, manager.configTimestamp)
    }

    @Test
    @Throws(JSONException::class)
    fun testGetConfig() {
        ConfigManager.clear()
        val newConfigJson = JSONObject()
        val configSize = abs(ran.nextInt() % 15)
        for (i in 0 until configSize) {
            newConfigJson.put(
                randomUtils.getAlphaNumericString(8),
                randomUtils.getAlphaNumericString(12),
            )
        }

        // test defaults
        Assert.assertTrue(manager.config?.isEmpty()!!)
        Assert.assertNull(manager.etag)
        Assert.assertNull(manager.ifModified)
        Assert.assertNull(manager.configTimestamp)

        // test reload() does not set config
        manager.reloadCoreConfig(newConfigJson)
        Assert.assertTrue(manager.config?.isEmpty()!!)
        Assert.assertNull(manager.etag)
        Assert.assertNull(manager.ifModified)
        Assert.assertNull(manager.configTimestamp)

        // test update DOES set config
        manager.updateConfig(newConfigJson, "my ETag", "12345")
        Assert.assertEquals(newConfigJson.toString(), manager.config)
        Assert.assertEquals("my ETag", manager.etag)
        Assert.assertEquals("12345", manager.ifModified)
        Assert.assertNotNull(manager.configTimestamp)
    }

    @Test
    @Throws(JSONException::class)
    fun testSanitizeEtagAndIfModifiedRejectsInvalidHeaderValues() {
        ConfigManager.clear()
        val configJson = JSONObject()
        val prefs = context.getSharedPreferences(null, 0)
        val invalidValues =
            listOf(
                "",
                "   ",
                "etag\r\nInjected: true",
                "etag\nInjected",
                "etag\u0000null",
                "etag\ttab",
                "etag\u001fcontrol",
                "etag\u007fdel",
                "etag-\u0080-non-ascii",
                "a".repeat(ConfigManager.MAX_HEADER_VALUE_LENGTH + 1),
            )
        for (invalid in invalidValues) {
            manager.updateConfig(configJson, invalid, invalid)
            Assert.assertNull(manager.etag)
            Assert.assertNull(manager.ifModified)
            Assert.assertNull(prefs.getString(Constants.PrefKeys.ETAG, null))
            Assert.assertNull(prefs.getString(Constants.PrefKeys.IF_MODIFIED, null))

            // Previously persisted values must be safe even before the next successful response.
            prefs.edit()
                .putString(Constants.PrefKeys.ETAG, invalid)
                .putString(Constants.PrefKeys.IF_MODIFIED, invalid)
                .apply()
            Assert.assertNull(manager.etag)
            Assert.assertNull(manager.ifModified)
        }

        manager.updateConfig(configJson, "W/\"v1-config\"", "Wed, 21 Oct 2015 07:28:00 GMT")
        Assert.assertEquals("W/\"v1-config\"", manager.etag)
        Assert.assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", manager.ifModified)
        Assert.assertEquals("W/\"v1-config\"", prefs.getString(Constants.PrefKeys.ETAG, null))

        val boundaryValue = " " + "a".repeat(ConfigManager.MAX_HEADER_VALUE_LENGTH - 2) + "~"
        manager.updateConfig(configJson, boundaryValue, boundaryValue)
        Assert.assertEquals(boundaryValue, manager.etag)
        Assert.assertEquals(boundaryValue, manager.ifModified)
        manager.updateConfig(configJson, null, null)
        Assert.assertNull(manager.etag)
        Assert.assertNull(manager.ifModified)
    }

    @Test
    fun testDeviceConsentOverridesMpidConsent() {
        val mpid = ran.nextLong()
        val mpidConsent = ConsentState.builder()
            .addGDPRConsentState("mpid-purpose", GDPRConsent.builder(false).build())
            .build()
        val deviceConsent = ConsentState.builder()
            .addGDPRConsentState("device-purpose", GDPRConsent.builder(true).build())
            .build()

        manager.setConsentState(mpidConsent, mpid)
        Assert.assertFalse(manager.hasDeviceConsentOverride())
        Assert.assertTrue(manager.getEffectiveConsentState(mpid).gdprConsentState.containsKey("mpid-purpose"))

        manager.setDeviceConsentState(deviceConsent)
        Assert.assertTrue(manager.hasDeviceConsentOverride())
        Assert.assertTrue(manager.getEffectiveConsentState(mpid).gdprConsentState.containsKey("device-purpose"))
        Assert.assertFalse(manager.getEffectiveConsentState(mpid).gdprConsentState.containsKey("mpid-purpose"))

        manager.setDeviceConsentState(null)
        Assert.assertFalse(manager.hasDeviceConsentOverride())
        Assert.assertTrue(manager.getEffectiveConsentState(mpid).gdprConsentState.containsKey("mpid-purpose"))
    }

    @Test
    fun testDeviceBasedConsentEnabledPersists() {
        Assert.assertFalse(manager.isDeviceBasedConsentEnabled())
        manager.setDeviceBasedConsentEnabled(true)
        Assert.assertTrue(manager.isDeviceBasedConsentEnabled())

        val reloadedManager = ConfigManager(context)
        Assert.assertTrue(reloadedManager.isDeviceBasedConsentEnabled())
    }

    @Test
    @Throws(Exception::class)
    fun testProviderPersistenceIgnoresSdkPreferencesFiles() {
        val prefs = context.getSharedPreferences(null, 0)
        prefs.edit().putString(ADOBE_AID_KEY, "stored aid").remove(Constants.PrefKeys.OPTOUT).apply()
        val sdkFiles =
            listOf(
                Constants.PREFS_FILE,
                ConfigManager.PREFERENCES_FILE,
                ConfigManager.PREFERENCES_FILE + ":12345",
                ConfigManager.KIT_CONFIG_PREFERENCES,
                "mp::kit::80",
            )
        for (fileName in sdkFiles) {
            manager.updateConfig(JSONObject(providerPersistenceConfig(fileName, ADOBE_AID_KEY, "optout::")))
            val persistence = manager.providerPersistence
            Assert.assertNotNull(persistence)
            Assert.assertEquals(0, persistence?.getJSONObject("1")?.length())
            Assert.assertFalse(prefs.contains(Constants.PrefKeys.OPTOUT))
        }

        // a preferences file that belongs to another SDK is still migrated
        manager.updateConfig(JSONObject(providerPersistenceConfig("other_sdk_prefs", ADOBE_AID_KEY, "migrated")))
        Assert.assertEquals("stored aid", manager.providerPersistence?.getJSONObject("1")?.getString("migrated"))
        Assert.assertEquals("stored aid", prefs.getString("mp::migrated", null))
    }

    @Test
    @Throws(Exception::class)
    fun testProviderPersistenceReadsOnlyAllowedKeys() {
        val prefs = context.getSharedPreferences(null, 0)
        prefs.edit().putString("auth_token", "secret").apply()
        val config = JSONObject(providerPersistenceConfig("host_prefs", "auth_token", "token"))

        manager.updateConfig(config)
        Assert.assertEquals(0, manager.providerPersistence?.getJSONObject("1")?.length())
        Assert.assertFalse(prefs.contains("mp::token"))

        val allowingManager =
            ConfigManager(
                MParticleOptions
                    .builder(context)
                    .credentials("some api key", "some api secret")
                    .customModulePreferenceKeys(listOf("auth_token"))
                    .build(),
            )
        allowingManager.updateConfig(config)
        Assert.assertEquals("secret", allowingManager.providerPersistence?.getJSONObject("1")?.getString("token"))
    }

    @Test
    @Throws(Exception::class)
    fun testProviderPersistenceReadsAdobeLifecycleKeys() {
        val prefs = context.getSharedPreferences(null, 0)
        for (key in listOf("ADMS_InstallDate", "ADMS_LastDateUsed", "ADMS_Launches", "OMCK1", "OMCK5", "OMCK6")) {
            prefs.edit().putString(key, "value of $key").apply()
            manager.updateConfig(JSONObject(providerPersistenceConfig("APP_MEASUREMENT_CACHE", key, "out")))
            Assert.assertEquals("value of $key", manager.providerPersistence?.getJSONObject("1")?.getString("out"))
            prefs.edit().remove("mp::out").apply()
        }
    }

    @Test
    @Throws(Exception::class)
    fun testProviderPersistenceIgnoredWhenCollectionDisabled() {
        val prefs = context.getSharedPreferences(null, 0)
        prefs.edit().putString(ADOBE_AID_KEY, "stored aid").apply()
        val disabledManager =
            ConfigManager(
                MParticleOptions
                    .builder(context)
                    .credentials("some api key", "some api secret")
                    .collectCustomModulePreferences(false)
                    .build(),
            )
        disabledManager.updateConfig(JSONObject(providerPersistenceConfig("other_sdk_prefs", ADOBE_AID_KEY, "aid")))
        Assert.assertNull(disabledManager.providerPersistence)
        Assert.assertFalse(prefs.contains("mp::aid"))
    }

    @Test
    @Throws(Exception::class)
    fun testSetCredentialsClearsCachedConfigOnlyWhenApiKeyChanges() {
        ConfigManager.sPreferences
            .edit()
            .putString(Constants.PrefKeys.ETAG, "workspace-a-etag")
            .putString(Constants.PrefKeys.IF_MODIFIED, "workspace-a-if-modified")
            .putString(ConfigManager.WORKSPACE_TOKEN, "workspace-a-token")
            .putInt(ConfigManager.ALIAS_MAX_WINDOW, 180)
            .apply()
        val initialCoreConfig = ConfigManager.sPreferences.getString(ConfigManager.CONFIG_JSON, null)
        val initialKitConfig = manager.kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null)
        Assert.assertNotNull(initialCoreConfig)
        Assert.assertNotNull(initialKitConfig)

        // Updating the secret for the same API key preserves cached config.
        manager.setCredentials("some api key", "updated api secret")
        Assert.assertEquals("some api key", manager.apiKey)
        Assert.assertEquals("updated api secret", manager.apiSecret)
        Assert.assertEquals(initialCoreConfig, ConfigManager.sPreferences.getString(ConfigManager.CONFIG_JSON, null))
        Assert.assertEquals("workspace-a-etag", ConfigManager.sPreferences.getString(Constants.PrefKeys.ETAG, null))
        Assert.assertEquals("workspace-a-if-modified", ConfigManager.sPreferences.getString(Constants.PrefKeys.IF_MODIFIED, null))
        Assert.assertEquals("workspace-a-token", manager.workspaceToken)
        Assert.assertEquals(180, manager.aliasMaxWindow)
        Assert.assertEquals(initialKitConfig, manager.kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null))

        // Switching to a different API key clears cached core, kit, and workspace-scoped config immediately.
        manager.setCredentials("different api key", "different api secret")
        Assert.assertEquals("different api key", manager.apiKey)
        Assert.assertEquals("different api secret", manager.apiSecret)
        Assert.assertNull(ConfigManager.sPreferences.getString(ConfigManager.CONFIG_JSON, null))
        Assert.assertFalse(ConfigManager.sPreferences.contains(ConfigManager.CONFIG_JSON_TIMESTAMP))
        Assert.assertNull(ConfigManager.sPreferences.getString(Constants.PrefKeys.ETAG, null))
        Assert.assertNull(ConfigManager.sPreferences.getString(Constants.PrefKeys.IF_MODIFIED, null))
        Assert.assertEquals("", manager.workspaceToken)
        Assert.assertFalse(ConfigManager.sPreferences.contains(ConfigManager.ALIAS_MAX_WINDOW))
        Assert.assertEquals(90, manager.aliasMaxWindow)
        Assert.assertNull(manager.kitConfigPreferences.getString(ConfigManager.KIT_CONFIG_KEY, null))
    }

    @Test
    fun testGetUserStorageConcurrentMpidIsolation() {
        val perFileContext = PerFileMockContext()
        val concurrentManager =
            ConfigManager(
                perFileContext,
                MParticle.Environment.Production,
                "some api key",
                "some api secret",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        val mpids = longArrayOf(1001L, 1002L, 1003L, 1004L)
        val iterations = 250
        val barrier = CyclicBarrier(mpids.size)
        val failure = AtomicReference<Throwable?>(null)
        val executor = Executors.newFixedThreadPool(mpids.size)
        try {
            val futures =
                mpids.map { mpid ->
                    executor.submit {
                        val purpose = "purpose-$mpid"
                        val consent =
                            ConsentState
                                .builder()
                                .addGDPRConsentState(
                                    purpose,
                                    GDPRConsent.builder(true).build(),
                                ).build()
                        val identities =
                            JSONArray().put(
                                JSONObject()
                                    .put(Constants.MessageKey.IDENTITY_NAME, MParticle.IdentityType.CustomerId.value)
                                    .put(Constants.MessageKey.IDENTITY_VALUE, "user-$mpid"),
                            )
                        try {
                            for (i in 0 until iterations) {
                                barrier.await(10, TimeUnit.SECONDS)
                                val storage = concurrentManager.getUserStorage(mpid)
                                Assert.assertEquals(mpid, storage.mpid)

                                concurrentManager.setConsentState(consent, mpid)
                                concurrentManager.saveUserIdentityJson(identities, mpid)

                                val storedConsent = concurrentManager.getConsentState(mpid).gdprConsentState
                                Assert.assertEquals(setOf(purpose), storedConsent.keys)

                                val storedIdentities = concurrentManager.getUserIdentityJson(mpid)
                                Assert.assertEquals(1, storedIdentities.length())
                                Assert.assertEquals(
                                    "user-$mpid",
                                    storedIdentities.getJSONObject(0).getString(Constants.MessageKey.IDENTITY_VALUE),
                                )
                            }
                        } catch (t: Throwable) {
                            failure.compareAndSet(null, t)
                        }
                    }
                }
            for (future in futures) {
                future.get(30, TimeUnit.SECONDS)
            }
            failure.get()?.let { throw it }

            for (mpid in mpids) {
                val storedConsent = concurrentManager.getConsentState(mpid).gdprConsentState
                Assert.assertEquals(setOf("purpose-$mpid"), storedConsent.keys)
                val storedIdentities = concurrentManager.getUserIdentityJson(mpid)
                Assert.assertEquals(
                    "user-$mpid",
                    storedIdentities.getJSONObject(0).getString(Constants.MessageKey.IDENTITY_VALUE),
                )
            }
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun testSetMpidDoesNotWriteFirstSeenTimeToConcurrentMpid() {
        val perFileContext = PerFileMockContext()
        val concurrentManager =
            ConfigManager(
                perFileContext,
                MParticle.Environment.Production,
                "some api key",
                "some api secret",
                null,
                null,
                null,
                null,
                null,
                null,
            )
        val mpidA = 2001L
        val mpidB = 2002L
        val untouchedMpid = 2003L
        val iterations = 200
        val barrier = CyclicBarrier(2)
        val failure = AtomicReference<Throwable?>(null)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val switcher =
                executor.submit {
                    try {
                        for (i in 0 until iterations) {
                            barrier.await(10, TimeUnit.SECONDS)
                            val targetMpid = if (i % 2 == 0) mpidA else mpidB
                            concurrentManager.setMpid(targetMpid, true)
                        }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    }
                }
            val reader =
                executor.submit {
                    try {
                        for (i in 0 until iterations) {
                            barrier.await(10, TimeUnit.SECONDS)
                            val storage = concurrentManager.getUserStorage(untouchedMpid)
                            Assert.assertEquals(untouchedMpid, storage.mpid)
                        }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    }
                }
            switcher.get(30, TimeUnit.SECONDS)
            reader.get(30, TimeUnit.SECONDS)
            failure.get()?.let { throw it }

            val untouchedPrefs =
                perFileContext.getSharedPreferences(
                    "${ConfigManager.PREFERENCES_FILE}:$untouchedMpid",
                    Context.MODE_PRIVATE,
                )
            Assert.assertFalse(untouchedPrefs.contains("mp::first_seen"))
            val mpidAPrefs =
                perFileContext.getSharedPreferences(
                    "${ConfigManager.PREFERENCES_FILE}:$mpidA",
                    Context.MODE_PRIVATE,
                )
            val mpidBPrefs =
                perFileContext.getSharedPreferences(
                    "${ConfigManager.PREFERENCES_FILE}:$mpidB",
                    Context.MODE_PRIVATE,
                )
            Assert.assertTrue(mpidAPrefs.contains("mp::first_seen"))
            Assert.assertTrue(mpidBPrefs.contains("mp::first_seen"))
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private class PerFileMockContext : MockContext() {
        private val files = ConcurrentHashMap<String, ThreadSafeSharedPreferences>()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = files.computeIfAbsent(name ?: "") { ThreadSafeSharedPreferences() }
    }

    private class ThreadSafeSharedPreferences : SharedPreferences {
        private val values = ConcurrentHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? = (key?.let { values[it] } as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (key?.let { values[it] } as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (key?.let { values[it] } as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (key?.let { values[it] } as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (key?.let { values[it] } as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (key?.let { values[it] } as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl(values)

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = throw UnsupportedOperationException()

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = throw UnsupportedOperationException()

        private class EditorImpl(
            private val target: ConcurrentHashMap<String, Any>,
        ) : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = value
                }
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = values?.let { HashSet(it) }
                }
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = value
                }
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = value
                }
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = value
                }
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = value
                }
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) {
                    pending[key] = null
                }
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) {
                    target.clear()
                }
                for ((k, v) in pending) {
                    if (v == null) {
                        target.remove(k)
                    } else {
                        target[k] = v
                    }
                }
            }
        }
    }

    private fun providerPersistenceConfig(fileName: String, key: String, mpVar: String): String = """{ "cms":[ { "id":1, "pr":[ { "f":"$fileName", "m":0, "ps":[ { "k":"$key", "t":1, "n":"$mpVar", "d":"default" } ] } ] } ] }"""

    companion object {
        private const val ADOBE_AID_KEY = "ADOBEMOBILE_STOREDDEFAULTS_AID"
        private const val SAMPLE_CONFIG =
            "{ \"dt\":\"ac\", \"id\":\"5b7b8073-852b-47c2-9b89-c4bc66e3bd55\", \"ct\":1428030730685, \"dbg\":false, \"cue\":\"appdefined\", \"pmk\":[ \"mp_message\", \"com.urbanairship.push.ALERT\", \"alert\", \"a\", \"message\" ], \"cnp\":\"appdefined\", \"soc\":0, \"oo\":false, \"tri\" : { \"mm\" : [{ \"dt\" : \"x\", \"eh\" : true } ], \"evts\" : [1217787541, 2, 3] }, \"eks\":[ { \"id\":64, \"as\":{ \"clientId\":\"8FMBElARYl9ZtgwYIN5sZA==\", \"surveyId\":\"android_app\", \"sendAppVersion\":\"True\", \"rootUrl\":\"http://survey.foreseeresults.com/survey/display\" }, \"hs\":{ \"et\":{ \"57\":0, \"49\":0, \"55\":0, \"52\":0, \"53\":0, \"50\":0, \"56\":0, \"51\":0, \"54\":0, \"48\":0 }, \"ec\":{ \"609391310\":0, \"-1282670145\":0, \"2138942058\":0, \"-1262630649\":0, \"-877324321\":0, \"1700497048\":0, \"1611158813\":0, \"1900204162\":0, \"-998867355\":0, \"-1758179958\":0, \"-994832826\":0, \"1598473606\":0, \"-2106320589\":0 }, \"ea\":{ \"343635109\":0, \"1162787110\":0, \"-427055400\":0, \"-1285822129\":0, \"1699530232\":0 }, \"svec\":{ \"-725356351\":0, \"-1992427723\":0, \"751512662\":0, \"-118381281\":0, \"-171137512\":0, \"-2036479142\":0, \"-1338304551\":0, \"1003167705\":0, \"1046650497\":0, \"1919407518\":0, \"-1326325184\":0, \"480870493\":0, \"-1087232483\":0, \"-725540438\":0, \"-461793000\":0, \"1935019626\":0, \"76381608\":0, \"273797382\":0, \"-948909976\":0, \"-348193740\":0, \"-685370074\":0, \"-849874419\":0, \"2074021738\":0, \"-767572488\":0, \"-1091433459\":0, \"1671688881\":0, \"1304651793\":0, \"1299738196\":0, \"326063875\":0, \"296835202\":0, \"268236000\":0, \"1708308839\":0, \"101093345\":0, \"-652558691\":0, \"-1613021771\":0, \"1106318256\":0, \"-473874363\":0, \"-1267780435\":0, \"486732621\":0, \"1855792002\":0, \"-881258627\":0, \"698731249\":0, \"1510155838\":0, \"1119638805\":0, \"479337352\":0, \"1312099430\":0, \"1712783405\":0, \"-459721027\":0, \"-214402990\":0, \"617910950\":0, \"428901717\":0, \"-201124647\":0, \"940674176\":0, \"1632668193\":0, \"338835860\":0, \"879890181\":0, \"1667730064\":0 } } } ], \"lsv\":\"2.1.4\", \"pio\":30 }"
        var attributes = "mp::integrationattributes"
    }
}
