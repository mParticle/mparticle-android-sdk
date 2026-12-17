package com.mparticle.kits

import android.content.Context
import android.net.Uri
import com.kochava.measurement.base.MeasurementApi
import com.kochava.measurement.base.deeplinks.DeeplinkApi
import com.kochava.measurement.base.deeplinks.ProcessedDeeplinkListener
import com.mparticle.AttributionResult
import com.mparticle.MParticleOptions
import org.json.JSONObject
import org.junit.Assert
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito

class KochavaKitTest {
    private val kit: KitIntegration
        get() = KochavaKit()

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
            kit.onKitCreate(settings, Mockito.mock(Context::class.java))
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
    fun testKitStartupDisablesAutomaticDeeplinkEvent() {
        val kochavaKit = KochavaKit()
        val kitManager = Mockito.mock(KitManagerImpl::class.java)
        val configuration = Mockito.mock(KitConfiguration::class.java)
        val context = Mockito.mock(Context::class.java)
        val launchUri = Mockito.mock(Uri::class.java)
        val settings = mapOf("appId" to "test-app-id", "retrieveAttributionData" to "true")
        Mockito.`when`(configuration.kitId).thenReturn(37)
        Mockito.`when`(configuration.settings).thenReturn(settings)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        Mockito.`when`(kitManager.launchUri).thenReturn(launchUri)
        Mockito.`when`(launchUri.toString()).thenReturn("https://example.com/launch")
        kochavaKit.kitManager = kitManager
        kochavaKit.setConfiguration(configuration)

        var capturedUri: String? = null
        var capturedSendEvent: Boolean? = null
        val measurement = object : MeasurementApi by Mockito.mock(MeasurementApi::class.java) {
            override fun processDeeplink(
                uri: String?,
                sendEvent: Boolean,
                listener: ProcessedDeeplinkListener,
            ) {
                capturedUri = uri
                capturedSendEvent = sendEvent
                val deeplink = Mockito.mock(DeeplinkApi::class.java)
                Mockito.`when`(deeplink.toJson()).thenReturn(JSONObject().put("destination", "https://example.com/dest"))
                listener.onProcessedDeeplink(deeplink)
            }
        }
        kochavaKit.measurementProvider = { measurement }

        val kit: KitIntegration = kochavaKit
        kit.onKitCreate(settings, context)

        Assert.assertEquals("https://example.com/launch", capturedUri)
        Assert.assertEquals(false, capturedSendEvent)
        val resultCaptor = ArgumentCaptor.forClass(AttributionResult::class.java)
        Mockito.verify(kitManager).onResult(resultCaptor.capture())
        Assert.assertEquals(
            "https://example.com/dest",
            resultCaptor.value.parameters!!
                .getJSONObject(KochavaKit.ENHANCED_DEEPLINK_PARAMETERS)
                .getString("destination"),
        )
    }
}
