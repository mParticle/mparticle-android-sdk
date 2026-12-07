package com.mparticle.networking

import com.mparticle.internal.ConfigManager
import com.mparticle.internal.Constants
import com.mparticle.mock.MockSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.KeyStoreException
import javax.net.ssl.SSLSocketFactory

class NetworkConnectionPinningTest {
    private val defaultAliases = NetworkOptionsManager.getDefaultCertificates().map { it.alias }.toSet()

    private fun configManager(networkOptions: NetworkOptions): ConfigManager {
        val configManager = Mockito.mock(ConfigManager::class.java)
        Mockito.`when`(configManager.networkOptions).thenReturn(networkOptions)
        return configManager
    }

    private fun httpsConnection(): MPConnection {
        val connection = Mockito.mock(MPConnection::class.java)
        Mockito.`when`(connection.isHttps).thenReturn(true)
        return connection
    }

    private open inner class TestConnection(
        configManager: ConfigManager,
    ) : NetworkConnection(configManager, MockSharedPreferences()) {
        val written = ByteArrayOutputStream()

        override fun isPostGingerBread(): Boolean = true

        override fun getOutputStream(connection: MPConnection?): OutputStream = written
    }

    private fun optionsWithCustomCertificates(): NetworkOptions = NetworkOptions
        .builder()
        .addDomainMapping(
            DomainMapping
                .eventsMapping("events.example.com")
                .addCertificate("partner_malformed", "not a certificate")
                .addCertificate("partner_valid", Constants.GODADDY_ROOT_G2_CRT)
                .build(),
        ).build()

    @Test
    fun `malformed custom certificate is skipped and the rest stay pinned`() {
        val client = TestConnection(configManager(optionsWithCustomCertificates()))

        val aliases = client.pinnedKeyStore().aliases().toList().toSet()

        assertEquals(defaultAliases + "partner_valid", aliases)
        assertFalse(aliases.contains("partner_malformed"))

        val connection = httpsConnection()
        client.makeUrlRequest(null, connection, "message", true)

        val factory = ArgumentCaptor.forClass(SSLSocketFactory::class.java)
        Mockito.verify(connection).setSSLSocketFactory(factory.capture())
        assertNotNull(factory.value)
        assertTrue(client.written.size() > 0)
    }

    @Test
    fun `request is not sent when the pinned socket factory cannot be built`() {
        val client =
            object : TestConnection(configManager(NetworkOptions.builder().build())) {
                override fun getSocketFactory(): SSLSocketFactory = throw IllegalStateException("no trust manager")
            }
        val connection = httpsConnection()

        try {
            client.makeUrlRequest(null, connection, "message", false)
            fail("Expected an IOException when pinning cannot be set up")
        } catch (expected: IOException) {
        }

        assertEquals(0, client.written.size())
        Mockito.verify(connection, Mockito.never()).setSSLSocketFactory(Mockito.any())
        Mockito.verify(connection, Mockito.never()).responseCode
    }

    @Test
    fun `key store fails when no pinned certificate can be loaded`() {
        val options =
            NetworkOptions
                .builder()
                .addDomainMapping(
                    DomainMapping
                        .eventsMapping("events.example.com")
                        .addCertificate("partner_malformed", "not a certificate")
                        .build(),
                ).build()
        val client = TestConnection(configManager(options))

        Mockito.mockStatic(NetworkOptionsManager::class.java, Mockito.CALLS_REAL_METHODS).use { manager ->
            manager
                .`when`<List<Certificate>> { NetworkOptionsManager.getDefaultCertificates() }
                .thenReturn(listOfNotNull(Certificate.with("default_malformed", "not a certificate")))

            try {
                client.pinnedKeyStore()
                fail("Expected a KeyStoreException when no certificate loads")
            } catch (expected: KeyStoreException) {
            }
        }
    }

    @Test
    fun `pinning disabled leaves the connection untouched`() {
        var factoryRequested = false
        val client =
            object : TestConnection(configManager(NetworkOptions.builder().setPinningDisabled(true).build())) {
                override fun getSocketFactory(): SSLSocketFactory {
                    factoryRequested = true
                    throw IllegalStateException("must not be called")
                }
            }
        val connection = httpsConnection()

        client.makeUrlRequest(null, connection, "message", true)

        assertFalse(factoryRequested)
        Mockito.verify(connection, Mockito.never()).setSSLSocketFactory(Mockito.any())
        assertTrue(client.written.size() > 0)
    }
}
