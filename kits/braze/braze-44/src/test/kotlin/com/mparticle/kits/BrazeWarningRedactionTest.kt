package com.mparticle.kits

import com.braze.Braze
import com.mparticle.MParticle
import com.mparticle.MParticle.IdentityType
import com.mparticle.MParticle.LogLevel
import com.mparticle.MParticle.UserAttributes
import com.mparticle.internal.Logger
import com.mparticle.kits.mocks.MockKitManagerImpl
import com.mparticle.kits.mocks.MockUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrazeWarningRedactionTest {
    @Test
    fun invalidUserAttributesWarnWithoutInput() {
        val kit = newKit()
        kit.subscriptionGroupIds = mutableMapOf("fixture-group-key" to "fixture-group-id")
        val warnings =
            captureWarnings {
                kit.onSetUserAttribute(UserAttributes.AGE, "fixture-invalid-age")
                kit.onSetUserAttribute("dob", "fixture-invalid-date")
                kit.onSetUserAttribute("email_subscribe", "fixture-invalid-email-subscription")
                kit.onSetUserAttribute("push_subscribe", "fixture-invalid-push-subscription")
                kit.onSetUserAttribute("fixture-group-key", "fixture-invalid-boolean")
            }

        assertEquals(
            listOf(
                "Braze: unable to set date of birth from age (invalid value)",
                "Braze: unable to set date of birth from dob",
                "Braze: unable to set email_subscribe (invalid value)",
                "Braze: unable to set push_subscribe (invalid value)",
                "Braze: unable to set subscription group (expected a boolean)",
            ),
            warnings,
        )
    }

    @Test
    fun failedUserLookupWarnsWithoutAttributeDataOrIdentity() {
        val kit = newKit()
        kit.identityType = IdentityType.CustomerId
        val user =
            MockUser(
                mapOf(
                    IdentityType.CustomerId to "fixture-customer-id",
                    IdentityType.Email to "fixture-mailbox",
                ),
            )
        val previousFailure = Braze.failCurrentUserLookup
        val previousInstance = MParticle.getInstance()
        val warnings =
            try {
                MParticle.setInstance(null)
                Braze.failCurrentUserLookup = true
                captureWarnings {
                    kit.onSetUserAttribute("fixture-scalar-key", "fixture-scalar-value")
                    kit.onRemoveUserAttribute("fixture-remove-key")
                    kit.onSetUserAttributeList("fixture-list-key", listOf("fixture-list-value"))
                    kit.onSetAllUserAttributes(null, mutableMapOf("fixture-sync-key" to mutableListOf("fixture-sync-value")))
                    kit.onModifyCompleted(user, null)
                }
            } finally {
                Braze.failCurrentUserLookup = previousFailure
                MParticle.setInstance(previousInstance)
            }

        assertEquals(
            listOf(
                "Braze: unable to set a user attribute (no current user)",
                "Braze: unable to remove a user attribute (no current user)",
                "Braze: unable to set a user attribute list (no current user)",
                "Braze: unable to sync user attributes (no current user); retaining for retry",
                "Braze: unable to change user (no current user)",
                "Braze: unable to set email (no current user)",
            ),
            warnings,
        )
    }

    private fun newKit(): BrazeKit =
        BrazeKit().apply {
            setKitManager(MockKitManagerImpl())
            setConfiguration(KitConfiguration())
        }

    private fun captureWarnings(action: () -> Unit): List<String> {
        val previousHandler = Logger.getLogHandler()
        val warnings = mutableListOf<String>()
        Logger.setLogHandler(
            object : Logger.DefaultLogHandler() {
                override fun log(
                    priority: LogLevel,
                    error: Throwable?,
                    messages: String,
                ) {
                    if (priority == LogLevel.WARNING) {
                        assertNull("Warning must not include an input-bearing exception", error)
                        warnings.add(messages)
                    }
                }
            },
        )
        try {
            action()
        } finally {
            Logger.setLogHandler(previousHandler)
        }
        return warnings
    }
}
