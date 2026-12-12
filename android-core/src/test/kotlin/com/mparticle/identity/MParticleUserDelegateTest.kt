package com.mparticle.identity

import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticle.LogLevel
import com.mparticle.internal.AppStateManager
import com.mparticle.internal.ConfigManager
import com.mparticle.internal.Constants
import com.mparticle.internal.KitManager
import com.mparticle.internal.Logger
import com.mparticle.internal.MessageManager
import org.json.JSONArray
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito

class MParticleUserDelegateTest {
    @Test
    fun incrementUserAttributeForwardsTheRequestAndLogsOnlyAGenericMessage() {
        val messageManager = Mockito.mock(MessageManager::class.java)
        val delegate = MParticleUserDelegate(null, null, messageManager, null)
        val mpId = 1L
        val key = "synthetic_counter"
        val user = MParticleUserImpl.getInstance(null, mpId, delegate)

        Mockito.mockStatic(Logger::class.java).use { logger ->
            MParticle.withoutRoktApiUsage {
                Assert.assertTrue(user.incrementUserAttribute(key, 5))
            }
            logger.verify {
                Logger.debug(Mockito.matches("(?i)incrementing user attribute[.!?]?"))
            }
            logger.verifyNoMoreInteractions()
        }

        Mockito.verify(messageManager).incrementUserAttribute(key, 5, mpId)
    }

    @Test
    fun setUserIdentitiesNull() {
        val mockDelegate =
            Mockito.mock(
                MParticleUserDelegate::class.java,
            )
        MParticleUserDelegate.setUserIdentities(mockDelegate, null, 123L)
        Mockito
            .verify(
                mockDelegate,
                Mockito.never(),
            ).setUserIdentity(
                Mockito.anyString(),
                Mockito.any(
                    IdentityType::class.java,
                ),
                Mockito.anyLong(),
            )
    }

    @Test
    fun setUserIdentityDoesNotInterpolateIdentityValueIntoLogs() {
        val capturedLogs = ArrayList<Triple<LogLevel, Throwable?, String>>()
        val logHandler =
            object : Logger.AbstractLogHandler() {
                override fun isADBLoggable(
                    tag: String,
                    logLevel: Int,
                ): Boolean = true

                override fun verbose(
                    error: Throwable?,
                    message: String,
                ) {
                    capturedLogs.add(Triple(LogLevel.VERBOSE, error, message))
                }

                override fun info(
                    error: Throwable?,
                    message: String,
                ) {
                    capturedLogs.add(Triple(LogLevel.INFO, error, message))
                }

                override fun debug(
                    error: Throwable?,
                    message: String,
                ) {
                    capturedLogs.add(Triple(LogLevel.DEBUG, error, message))
                }

                override fun warning(
                    error: Throwable?,
                    message: String,
                ) {
                    capturedLogs.add(Triple(LogLevel.WARNING, error, message))
                }

                override fun error(
                    error: Throwable?,
                    message: String,
                ) {
                    capturedLogs.add(Triple(LogLevel.ERROR, error, message))
                }
            }

        fun captureLogs(action: () -> Unit): List<Triple<LogLevel, Throwable?, String>> {
            capturedLogs.clear()
            action()
            return capturedLogs.toList()
        }

        fun assertIdentityIndependentLogs(
            firstLogs: List<Triple<LogLevel, Throwable?, String>>,
            secondLogs: List<Triple<LogLevel, Throwable?, String>>,
            expectedLevels: List<LogLevel>,
            expectedIdentityType: IdentityType,
            firstValue: String,
            secondValue: String,
        ) {
            Assert.assertEquals(expectedLevels, firstLogs.map { it.first })
            Assert.assertEquals(expectedLevels, secondLogs.map { it.first })
            Assert.assertTrue(firstLogs.all { it.second == null })
            Assert.assertTrue(secondLogs.all { it.second == null })
            Assert.assertEquals(firstLogs, secondLogs)
            for ((_, _, message) in firstLogs) {
                Assert.assertTrue(message.contains(expectedIdentityType.name))
                Assert.assertFalse(message.contains(firstValue))
                Assert.assertFalse(message.contains(secondValue))
            }
        }

        val previousLogHandler = Logger.getLogHandler()
        Logger.setLogHandler(logHandler)
        try {
            val appStateManager = Mockito.mock(AppStateManager::class.java)
            val configManager = Mockito.mock(ConfigManager::class.java)
            val messageManager = Mockito.mock(MessageManager::class.java)
            val kitManager = Mockito.mock(KitManager::class.java)
            val delegate = MParticleUserDelegate(appStateManager, configManager, messageManager, kitManager)

            val identityCases =
                listOf(
                    Triple(
                        IdentityType.Email,
                        "qzxv${"x".repeat(Constants.LIMIT_ATTR_VALUE)}@alpha.invalid" to
                            "7894${"9".repeat(Constants.LIMIT_ATTR_VALUE + 17)}@0235.test",
                        Pair(
                            "qzxv-alpha@alpha.invalid" to "9876543210@0235.test",
                            "qzxv-valid@alpha.invalid" to "5432109876@0235.test",
                        ),
                    ),
                    Triple(
                        IdentityType.CustomerId,
                        "qzxv${"x".repeat(Constants.LIMIT_ATTR_VALUE)}" to
                            "7894${"9".repeat(Constants.LIMIT_ATTR_VALUE + 17)}",
                        Pair(
                            "qzxv-alpha-token" to "98765432101234567890",
                            "qzxv-valid-token" to "543210987654321",
                        ),
                    ),
                )

            for ((identityType, overLengthPair, otherPairs) in identityCases) {
                val (firstOverLengthIdentity, secondOverLengthIdentity) = overLengthPair
                val (errorPair, validPair) = otherPairs
                val (firstErrorIdentity, secondErrorIdentity) = errorPair
                val (firstValidIdentity, secondValidIdentity) = validPair
                val firstOverLengthLogs =
                    captureLogs {
                        Assert.assertFalse(
                            delegate.setUserIdentity(firstOverLengthIdentity, identityType, 123L),
                        )
                    }
                val secondOverLengthLogs =
                    captureLogs {
                        Assert.assertFalse(
                            delegate.setUserIdentity(secondOverLengthIdentity, identityType, 123L),
                        )
                    }
                assertIdentityIndependentLogs(
                    firstOverLengthLogs,
                    secondOverLengthLogs,
                    listOf(LogLevel.DEBUG, LogLevel.WARNING),
                    identityType,
                    firstOverLengthIdentity,
                    secondOverLengthIdentity,
                )

                val malformedArray = JSONArray().put("not-a-json-object")
                Mockito.`when`(messageManager.getUserIdentityJson(123L)).thenReturn(malformedArray)
                val firstErrorLogs =
                    captureLogs {
                        Assert.assertFalse(
                            delegate.setUserIdentity(firstErrorIdentity, identityType, 123L),
                        )
                    }
                val secondErrorLogs =
                    captureLogs {
                        Assert.assertFalse(
                            delegate.setUserIdentity(secondErrorIdentity, identityType, 123L),
                        )
                    }
                assertIdentityIndependentLogs(
                    firstErrorLogs,
                    secondErrorLogs,
                    listOf(LogLevel.DEBUG, LogLevel.ERROR),
                    identityType,
                    firstErrorIdentity,
                    secondErrorIdentity,
                )

                Mockito.`when`(messageManager.getUserIdentityJson(123L)).thenReturn(JSONArray(), JSONArray())
                val firstValidLogs =
                    captureLogs {
                        Assert.assertTrue(
                            delegate.setUserIdentity(firstValidIdentity, identityType, 123L),
                        )
                    }
                val secondValidLogs =
                    captureLogs {
                        Assert.assertTrue(
                            delegate.setUserIdentity(secondValidIdentity, identityType, 123L),
                        )
                    }
                assertIdentityIndependentLogs(
                    firstValidLogs,
                    secondValidLogs,
                    listOf(LogLevel.DEBUG),
                    identityType,
                    firstValidIdentity,
                    secondValidIdentity,
                )
                Mockito.verify(kitManager).setUserIdentity(firstValidIdentity, identityType)
                Mockito.verify(kitManager).setUserIdentity(secondValidIdentity, identityType)
            }
        } finally {
            Logger.setLogHandler(previousLogHandler)
        }
    }

    @Test
    fun setUserIdentitiesCustomerIdEmailInOrder() {
        val mockDelegate =
            Mockito.mock(
                MParticleUserDelegate::class.java,
            )
        val identities = HashMap<IdentityType, String>()
        for (type in IdentityType.values()) {
            identities[type] = "foo-" + type.name
        }
        MParticleUserDelegate.setUserIdentities(mockDelegate, identities, 123L)
        val orderVerifier = Mockito.inOrder(mockDelegate)

        // first customer id
        orderVerifier
            .verify(mockDelegate)
            .setUserIdentity(
                Mockito.eq("foo-" + IdentityType.CustomerId),
                Mockito.eq(IdentityType.CustomerId),
                Mockito.eq(123L),
            )
        // then email
        orderVerifier
            .verify(mockDelegate)
            .setUserIdentity(
                Mockito.eq("foo-" + IdentityType.Email),
                Mockito.eq(IdentityType.Email),
                Mockito.eq(123L),
            )

        // then verify everything
        for (type in IdentityType.values()) {
            Mockito
                .verify(mockDelegate)
                .setUserIdentity(
                    Mockito.eq("foo-$type"),
                    Mockito.eq(type),
                    Mockito.eq(123L),
                )
        }
    }

    @Test
    fun setUserIdentitiesNoCustomerIdEmail() {
        val mockDelegate =
            Mockito.mock(
                MParticleUserDelegate::class.java,
            )
        val identities = HashMap<IdentityType, String>()
        for (type in IdentityType.values()) {
            if (type != IdentityType.CustomerId && type != IdentityType.Email) {
                identities[type] = "foo-" + type.name
            }
        }
        MParticleUserDelegate.setUserIdentities(mockDelegate, identities, 123L)
        for (type in IdentityType.values()) {
            if (type != IdentityType.CustomerId && type != IdentityType.Email) {
                Mockito
                    .verify(mockDelegate)
                    .setUserIdentity(
                        Mockito.eq("foo-$type"),
                        Mockito.eq(type),
                        Mockito.eq(123L),
                    )
            }
        }
    }
}
