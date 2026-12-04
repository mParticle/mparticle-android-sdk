package com.mparticle.identity

import android.content.Context
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.MPUtility
import org.json.JSONObject
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito
import java.io.ByteArrayInputStream

class MParticleIdentityClientImplTest {
    @Test
    @Throws(Exception::class)
    fun testConvertIdentityTypeToString() {
        for (type in IdentityType.values()) {
            Assert.assertEquals(
                type,
                MParticleIdentityClientImpl.getIdentityType(
                    MParticleIdentityClientImpl.getStringValue(type),
                ),
            )
        }
    }

    @Test
    fun testOperatingSystemToString() {
        // make sure that all the cases are covered, default is not getting returned
        // if this test fails, it might be because you added a new OperatingSystem enum, but forgot
        // to update this method
        val osStringValues = HashSet<String>()
        for (operatingSystem in MParticle.OperatingSystem.values()) {
            val osString =
                MParticleIdentityClientImpl(
                    Mockito.mock(
                        Context::class.java,
                    ),
                    Mockito.mock(
                        ConfigManager::class.java,
                    ),
                    operatingSystem,
                ).operatingSystemString
            Assert.assertFalse(osStringValues.contains(osString))
            osStringValues.add(osString)
        }
    }

    @Test
    @Throws(Exception::class)
    fun testParseIdentityResponseRejectsNullAndOutOfBounds200Responses() {
        val configManager = Mockito.mock(ConfigManager::class.java)
        val client =
            MParticleIdentityClientImpl(
                Mockito.mock(Context::class.java),
                configManager,
                MParticle.OperatingSystem.ANDROID,
            )

        val nullResponse = client.parseIdentityResponse(200, null)
        Assert.assertFalse(nullResponse.isSuccessful)
        Assert.assertEquals(IdentityApi.UNKNOWN_ERROR, nullResponse.httpCode)
        Assert.assertEquals(0L, nullResponse.mpId)
        Assert.assertFalse(nullResponse.errors.isEmpty())

        val modifyEmptyResponse = client.parseIdentityResponse(200, null, false)
        Assert.assertTrue(modifyEmptyResponse.isSuccessful)
        Assert.assertEquals(200, modifyEmptyResponse.httpCode)

        val malformedMpidJson = JSONObject().put("mpid", "not-a-long")
        val malformedMpidResponse = client.parseIdentityResponse(200, malformedMpidJson)
        Assert.assertFalse(malformedMpidResponse.isSuccessful)
        Assert.assertEquals(IdentityApi.UNKNOWN_ERROR, malformedMpidResponse.httpCode)

        val nonStringMpidJson = JSONObject().put("mpid", JSONObject.NULL)
        val nonStringMpidResponse = client.parseIdentityResponse(200, nonStringMpidJson)
        Assert.assertFalse(nonStringMpidResponse.isSuccessful)
        Assert.assertEquals(IdentityApi.UNKNOWN_ERROR, nonStringMpidResponse.httpCode)

        val maxLength = 1024 * 1024
        val oversizedPayload =
            StringBuilder(maxLength + 32)
                .append("{\"mpid\":\"123\",\"pad\":\"")
                .apply {
                    for (i in 0 until maxLength) {
                        append('x')
                    }
                }.append("\"}")
                .toString()
        val oversizedJson = MPUtility.getJsonResponse(ByteArrayInputStream(oversizedPayload.toByteArray()))
        Assert.assertNull(oversizedJson)
        val oversizedResponse = client.parseIdentityResponse(200, oversizedJson)
        Assert.assertFalse(oversizedResponse.isSuccessful)
        Assert.assertEquals(IdentityApi.UNKNOWN_ERROR, oversizedResponse.httpCode)

        val depth = 128 + 10
        val deeplyNestedBuilder = StringBuilder()
        for (i in 0 until depth) {
            deeplyNestedBuilder.append("{\"a\":")
        }
        deeplyNestedBuilder.append("1")
        for (i in 0 until depth) {
            deeplyNestedBuilder.append("}")
        }
        val deeplyNestedJson = MPUtility.getJsonResponse(ByteArrayInputStream(deeplyNestedBuilder.toString().toByteArray()))
        Assert.assertNull(deeplyNestedJson)
        val deeplyNestedResponse = client.parseIdentityResponse(200, deeplyNestedJson)
        Assert.assertFalse(deeplyNestedResponse.isSuccessful)
        Assert.assertEquals(IdentityApi.UNKNOWN_ERROR, deeplyNestedResponse.httpCode)

        val validJson =
            JSONObject()
                .put("mpid", "98765")
                .put("context", "ctx")
                .put("is_logged_in", true)
        val validResponse = client.parseIdentityResponse(200, validJson)
        Assert.assertTrue(validResponse.isSuccessful)
        Assert.assertEquals(98765L, validResponse.mpId)
        Assert.assertTrue(validResponse.isLoggedIn)
    }
}
