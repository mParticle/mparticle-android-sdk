package com.mparticle.internal

import android.content.SharedPreferences
import androidx.test.filters.LargeTest
import com.mparticle.MParticle
import com.mparticle.internal.MParticleApiClientImpl.MPConfigException
import com.mparticle.internal.MParticleApiClientImpl.MPThrottleException
import com.mparticle.mock.MockContext
import com.mparticle.mock.MockSharedPreferences
import com.mparticle.networking.MPConnection
import com.mparticle.networking.MPUrl
import com.mparticle.networking.MParticleBaseClientImpl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import java.io.ByteArrayInputStream
import java.math.BigInteger

class MParticleApiClientImplTest {
    lateinit var client: MParticleApiClientImpl
    private lateinit var mockConnection: MPConnection
    private lateinit var configManager: ConfigManager
    private lateinit var sharedPrefs: MockSharedPreferences

    @Throws(Exception::class)
    fun setup() {
        configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(configManager.apiKey).thenReturn("some api key")
        Mockito.`when`(configManager.apiSecret).thenReturn("some api secret")
        sharedPrefs = MockSharedPreferences()
        client =
            MParticleApiClientImpl(
                configManager,
                sharedPrefs,
                MockContext(),
            )
        client.mDeviceRampNumber = 50
        val mockUrl = Mockito.mock(MPUrl::class.java)
        mockConnection = Mockito.mock(MPConnection::class.java)
        Mockito.`when`(mockUrl.openConnection()).thenReturn(mockConnection)
        Mockito.`when`(mockConnection.url).thenReturn(mockUrl)
        Mockito.`when`(mockUrl.defaultUrl).thenReturn(mockUrl)
        Mockito.`when`(mockUrl.file).thenReturn("/config")
        client.setConfigUrl(mockUrl)
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testAddMessageSignature() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            val headerCapture =
                ArgumentCaptor.forClass(
                    String::class.java,
                )
            val headerValueCapture =
                ArgumentCaptor.forClass(
                    String::class.java,
                )
            client.addMessageSignature(mockConnection, "this is a sample batch")
            Mockito
                .verify(mockConnection, Mockito.times(2))
                .setRequestProperty(headerCapture.capture(), headerValueCapture.capture())
            val headerKeys = headerCapture.allValues
            val headerValues = headerValueCapture.allValues
            val dateIndex = headerKeys.indexOf("Date")
            Assert.assertTrue(headerKeys.toString(), dateIndex >= 0)
            val dateValue = headerValues[dateIndex]
            Assert.assertNotNull(dateValue)
            Assert.assertTrue(dateValue.isNotEmpty())
            val signatureIndex = headerKeys.indexOf("x-mp-signature")
            Assert.assertTrue(headerValues.toString(), signatureIndex >= 0)
            val signatureValue = headerValues[signatureIndex]
            Assert.assertNotNull(signatureValue)
            Assert.assertTrue(signatureValue.isNotEmpty())
        }
    }

    @Test
    @Throws(Exception::class)
    fun testRampNumber() {
        val context = MockContext()
        val sharedPreferences: SharedPreferences = MockSharedPreferences()
        context.setSharedPreferences(sharedPreferences)
        val test =
            MPUtility
                .hashFnv1A(MPUtility.getRampUdid(context).toByteArray())
                .mod(BigInteger.valueOf(100))
                .toInt()
        Assert.assertTrue("Ramp should be between 0 and 100: $test", test in 0..99)
        val test2 =
            MPUtility
                .hashFnv1A(MPUtility.getRampUdid(context).toByteArray())
                .mod(BigInteger.valueOf(100))
                .toInt()
        Assert.assertTrue(test == test2)
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testFetchConfigSuccess() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            Mockito.`when`(mockConnection.responseCode).thenReturn(200)
            val response = JSONObject()
            response.put("test", "value")
            Mockito
                .`when`(MPUtility.getJsonResponse(mockConnection, MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH))
                .thenReturn(response)
            val captor =
                ArgumentCaptor.forClass(
                    JSONObject::class.java,
                )
            client.fetchConfig()
            Mockito.verify(configManager)?.updateConfig(
                captor.capture(),
                Mockito.nullable(
                    String::class.java,
                ),
                Mockito.nullable(String::class.java),
            )
            Assert.assertEquals(response, captor.value)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testFetchConfigSkipsUpdateWithEmptyBodyAndResolvesFreshInstallKits() {
        setup()
        val previousInstance = MParticle.getInstance()
        val mockMp = Mockito.mock(MParticle::class.java)
        val mockInternal = Mockito.mock(MParticle.Internal::class.java)
        val mockKitManager = Mockito.mock(KitFrameworkWrapper::class.java)
        Mockito.`when`(mockMp.Internal()).thenReturn(mockInternal)
        Mockito.`when`(mockInternal.kitManager).thenReturn(mockKitManager)
        MParticle.setInstance(mockMp)
        try {
            Mockito.mockStatic(MPUtility::class.java).use {
                Mockito
                    .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                    .thenReturn("encoded")
                Mockito.`when`(mockConnection.responseCode).thenReturn(200)
                Mockito
                    .`when`(MPUtility.getJsonResponse(mockConnection, MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH))
                    .thenReturn(null)

                Mockito.`when`(configManager.latestKitConfiguration).thenReturn(null)
                client.fetchConfig(true)
                Mockito.verify(mockKitManager, Mockito.times(1)).updateKits(null)

                Mockito.`when`(configManager.latestKitConfiguration).thenReturn(JSONArray().put(JSONObject().put("id", 42)))
                client.fetchConfig(true)
                Mockito.verify(mockKitManager, Mockito.times(1)).updateKits(null)

                Mockito.verify(configManager, Mockito.never())?.updateConfig(
                    Mockito.nullable(JSONObject::class.java),
                    Mockito.nullable(String::class.java),
                    Mockito.nullable(String::class.java),
                )
            }
        } finally {
            MParticle.setInstance(previousInstance)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testFetchConfigAcceptsLargeValidConfigAndRejectsOversizedOrDeeplyNestedResponses() {
        setup()
        Mockito.`when`(mockConnection.responseCode).thenReturn(200)

        val largeValidConfig =
            StringBuilder(MPUtility.MAX_JSON_RESPONSE_LENGTH + 128)
                .append("{\"pad\":\"")
                .apply {
                    for (i in 0 until MPUtility.MAX_JSON_RESPONSE_LENGTH + 32) {
                        append('a')
                    }
                }.append("\"}")
                .toString()
        Mockito
            .`when`(mockConnection.inputStream)
            .thenReturn(ByteArrayInputStream(largeValidConfig.toByteArray()))
        client.fetchConfig(true)
        Mockito.verify(configManager, Mockito.times(1))?.updateConfig(
            Mockito.any(JSONObject::class.java),
            Mockito.nullable(String::class.java),
            Mockito.nullable(String::class.java),
        )

        val oversizedPayload =
            StringBuilder(MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH + 32)
                .append("{\"pad\":\"")
                .apply {
                    for (i in 0 until MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH) {
                        append('a')
                    }
                }.append("\"}")
                .toString()
        Mockito
            .`when`(mockConnection.inputStream)
            .thenReturn(ByteArrayInputStream(oversizedPayload.toByteArray()))
        client.fetchConfig(true)

        val depth = MPUtility.MAX_JSON_NESTING_DEPTH + 10
        val deeplyNestedBuilder = StringBuilder()
        for (i in 0 until depth) {
            deeplyNestedBuilder.append("{\"a\":")
        }
        deeplyNestedBuilder.append("1")
        for (i in 0 until depth) {
            deeplyNestedBuilder.append("}")
        }
        Mockito
            .`when`(mockConnection.inputStream)
            .thenReturn(ByteArrayInputStream(deeplyNestedBuilder.toString().toByteArray()))
        client.fetchConfig(true)

        Mockito.verify(configManager, Mockito.times(1))?.updateConfig(
            Mockito.nullable(JSONObject::class.java),
            Mockito.nullable(String::class.java),
            Mockito.nullable(String::class.java),
        )
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testFetchConfigSanitizesOutgoingAndIncomingCacheHeaders() {
        val invalidValues = listOf("bad\r\netag", "bad\u0000value", "bad\u007fvalue", "bad\u0080value", "   ", "a".repeat(257))
        for (invalid in invalidValues) {
            setup()
            Mockito.mockStatic(MPUtility::class.java).use {
                Mockito.`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString())).thenReturn("encoded")
                Mockito.`when`(configManager.etag).thenReturn(invalid)
                Mockito.`when`(configManager.ifModified).thenReturn(invalid)
                Mockito.`when`(mockConnection.responseCode).thenReturn(200)
                val response = JSONObject().put("test", "value")
                Mockito.`when`(MPUtility.getJsonResponse(mockConnection, MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH)).thenReturn(response)
                Mockito.`when`(mockConnection.getHeaderField("ETag")).thenReturn(invalid)
                Mockito.`when`(mockConnection.getHeaderField("Last-Modified")).thenReturn(invalid)

                client.fetchConfig(true)

                Mockito.verify(mockConnection, Mockito.never()).setRequestProperty(Mockito.eq("If-None-Match"), Mockito.anyString())
                Mockito.verify(mockConnection, Mockito.never()).setRequestProperty(Mockito.eq("If-Modified-Since"), Mockito.anyString())
                Mockito.verify(configManager).updateConfig(Mockito.eq(response), Mockito.isNull(), Mockito.isNull())
            }
        }
    }

    @Test
    @Throws(Exception::class)
    fun testFetchConfigPreservesValidCacheHeadersAndNotModified() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito.`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString())).thenReturn("encoded")
            val etag = "W/\"v1-config\""
            val modified = "Wed, 21 Oct 2015 07:28:00 GMT"
            Mockito.`when`(configManager.etag).thenReturn(etag)
            Mockito.`when`(configManager.ifModified).thenReturn(modified)
            Mockito.`when`(mockConnection.responseCode).thenReturn(200)
            val response = JSONObject()
            Mockito.`when`(MPUtility.getJsonResponse(mockConnection, MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH)).thenReturn(response)
            Mockito.`when`(mockConnection.getHeaderField("ETag")).thenReturn(etag)
            Mockito.`when`(mockConnection.getHeaderField("Last-Modified")).thenReturn(modified)

            client.fetchConfig(true)

            Mockito.verify(mockConnection).setRequestProperty("If-None-Match", etag)
            Mockito.verify(mockConnection).setRequestProperty("If-Modified-Since", modified)
            Mockito.verify(configManager).updateConfig(response, etag, modified)

            Mockito.clearInvocations(configManager)
            Mockito.`when`(mockConnection.responseCode).thenReturn(304)
            client.fetchConfig(true)
            Mockito.verify(configManager).configUpToDate()
            Mockito.verify(configManager, Mockito.never()).updateConfig(Mockito.any(), Mockito.any(), Mockito.any())
        }
    }

    @Test
    @Throws(Exception::class)
    fun testFetchConfigFailure() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            Mockito.`when`(mockConnection.responseCode).thenReturn(400)
            var e: Exception? = null
            try {
                client.fetchConfig()
            } catch (cfe: MPConfigException) {
                e = cfe
            }
            Assert.assertNotNull(e)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testConfigDelay() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            Mockito.`when`(mockConnection.responseCode).thenReturn(400)
            var e: Exception? = null
            try {
                client.fetchConfig()
            } catch (cfe: MPConfigException) {
                e = cfe
            }
            Assert.assertNotNull(e)
            e = null
            try {
                client.fetchConfig()
            } catch (cfe: MPConfigException) {
                e = cfe
            }
            Assert.assertNull(e)
            e = null
            try {
                client.fetchConfig(true)
            } catch (cfe: MPConfigException) {
                e = cfe
            }
            Assert.assertNotNull(e)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testCheckThrottleTime() {
        setup()
        for (endpoint in MParticleBaseClientImpl.Endpoint.values()) {
            client.checkThrottleTime(endpoint)
            client.requestHandler.setNextRequestTime(endpoint, System.currentTimeMillis() + 1000)
            var e: Exception? = null
            try {
                client.checkThrottleTime(endpoint)
            } catch (cfe: MPThrottleException) {
                e = cfe
            }
            Assert.assertNotNull(e)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testMessageBatchWhileThrottled() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            try {
                client.sendMessageBatch("", configManager.uploadSettings)
            } catch (e: Exception) {
                if (e is MPThrottleException) {
                    throw e
                }
            }
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.EVENTS,
                System.currentTimeMillis() + 1000,
            )
            var e: Exception? = null
            try {
                client.sendMessageBatch("", configManager.uploadSettings)
            } catch (cfe: MPThrottleException) {
                e = cfe
            }
            Assert.assertNotNull(e)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testConfigRequestWhileThrottled() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            // set all endpoints throttled, Config should not be listening to any throttle
            for (endpoint in MParticleBaseClientImpl.Endpoint.values()) {
                client.requestHandler.setNextRequestTime(endpoint, System.currentTimeMillis() + 1000)
            }
            Mockito.`when`(mockConnection.responseCode).thenReturn(200)
            val response = JSONObject()
            response.put("test", "value")
            Mockito
                .`when`(MPUtility.getJsonResponse(mockConnection, MPUtility.MAX_CONFIG_JSON_RESPONSE_LENGTH))
                .thenReturn(response)
            val captor =
                ArgumentCaptor.forClass(
                    JSONObject::class.java,
                )
            client.fetchConfig()
            Mockito.verify(configManager)?.updateConfig(
                captor.capture(),
                Mockito.nullable(
                    String::class.java,
                ),
                Mockito.nullable(String::class.java),
            )
            Assert.assertEquals(response, captor.value)
        }
    }

    @Test
    @Throws(
        Exception::class,
    )
    fun testAliasRequestWhileThrottled() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            try {
                client.sendAliasRequest("", configManager.uploadSettings)
            } catch (e: Exception) {
                if (e is MPThrottleException) {
                    throw e
                }
            }
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.ALIAS,
                System.currentTimeMillis() + 1000,
            )
            var e: Exception? = null
            try {
                client.sendAliasRequest("", configManager.uploadSettings)
            } catch (cfe: MPThrottleException) {
                e = cfe
            }
            Assert.assertNotNull(e)
        }
    }

    /**
     * make sure that both Events and Alias requests go through when the Other's requests
     * are throttled
     * @throws Exception
     */
    @Test
    @Throws(
        Exception::class,
    )
    fun testAliasEventsOnSeparateThrottles() {
        setup()
        Mockito.mockStatic(MPUtility::class.java).use {
            Mockito
                .`when`(MPUtility.hmacSha256Encode(Mockito.anyString(), Mockito.anyString()))
                .thenReturn("encoded")
            try {
                client.sendMessageBatch("", configManager.uploadSettings)
                client.sendAliasRequest("", configManager.uploadSettings)
            } catch (e: Exception) {
                if (e is MPThrottleException) {
                    throw e
                }
            }

            // make sure Events still works when Alias is throttled
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.ALIAS,
                System.currentTimeMillis() + 1000,
            )
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.EVENTS,
                System.currentTimeMillis() - 1000,
            )
            var ex: MPThrottleException? = null
            try {
                client.sendMessageBatch("", configManager.uploadSettings)
            } catch (e: Exception) {
                if (e is MPThrottleException) {
                    throw e
                }
            }
            try {
                client.sendAliasRequest("", configManager.uploadSettings)
            } catch (e: MPThrottleException) {
                ex = e
            }
            Assert.assertNotNull(ex)

            // make sure Alias still works when Events is throttled
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.ALIAS,
                System.currentTimeMillis() - 1000,
            )
            client.requestHandler.setNextRequestTime(
                MParticleBaseClientImpl.Endpoint.EVENTS,
                System.currentTimeMillis() + 1000,
            )
            ex = null
            try {
                client.sendAliasRequest("", configManager.uploadSettings)
            } catch (e: Exception) {
                if (e is MPThrottleException) {
                    throw e
                }
            }
            try {
                client.sendMessageBatch("", configManager.uploadSettings)
            } catch (e: MPThrottleException) {
                ex = e
            }
            Assert.assertNotNull(ex)
        }
    }

    @LargeTest
    @Throws(
        Exception::class,
    )
    fun testSetNextAllowedRequestTime() {
        setup()
        for (endpoint in MParticleBaseClientImpl.Endpoint.values()) {
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            // need a delta to account for test timing variation
            val delta: Long = 50
            client.requestHandler.setNextAllowedRequestTime(null, endpoint)
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) <= MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis(),
            )
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) > System.currentTimeMillis() + MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS - delta,
            )
            Mockito.`when`(mockConnection.getHeaderField(Mockito.anyString())).thenReturn(null)
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) <= MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis(),
            )
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) > MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis() - delta,
            )
            Mockito.`when`(mockConnection.getHeaderField("Retry-After")).thenReturn("")
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) <= MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis(),
            )
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) > MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis() - delta,
            )
            Mockito.`when`(mockConnection.getHeaderField("Retry-After")).thenReturn("-1000")
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) <= MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis(),
            )
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) > MParticleApiClientImpl.DEFAULT_THROTTLE_MILLIS + System.currentTimeMillis() - delta,
            )
            Mockito.`when`(mockConnection.getHeaderField("Retry-After")).thenReturn("60")
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(client.getNextRequestTime(endpoint) <= 60 * 1000 + System.currentTimeMillis())
            Assert.assertTrue(client.getNextRequestTime(endpoint) > 60 * 1000 + System.currentTimeMillis() - delta)
            Mockito.`when`(mockConnection.getHeaderField("Retry-After")).thenReturn("")
            Mockito.`when`(mockConnection.getHeaderField("retry-after")).thenReturn("100")
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(client.getNextRequestTime(endpoint) <= 100 * 1000 + System.currentTimeMillis())
            Assert.assertTrue(client.getNextRequestTime(endpoint) > 100 * 1000 + System.currentTimeMillis() - 10)
            Mockito.`when`(mockConnection.getHeaderField("Retry-After")).thenReturn(
                (60 * 60 * 25).toString(),
            )
            client.requestHandler.setNextRequestTime(endpoint, 0)
            Assert.assertEquals(0, client.getNextRequestTime(endpoint))
            client.requestHandler.setNextAllowedRequestTime(mockConnection, endpoint)
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) <= MParticleApiClientImpl.MAX_THROTTLE_MILLIS + System.currentTimeMillis(),
            )
            Assert.assertTrue(
                client.getNextRequestTime(endpoint) > MParticleApiClientImpl.MAX_THROTTLE_MILLIS + System.currentTimeMillis() - delta,
            )
        }
    }
}
