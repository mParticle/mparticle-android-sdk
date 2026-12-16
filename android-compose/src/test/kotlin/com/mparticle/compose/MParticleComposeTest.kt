package com.mparticle.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.remember
import org.junit.Assert.assertTrue
import org.junit.Test

class MParticleComposeTest {
    @Composable
    internal fun composeWiringFixture(): MParticleCompose = remember { MParticleCompose }

    @Test
    fun composeCompilerPluginTransformsComposableFixture() {
        val transformed =
            MParticleComposeTest::class.java.declaredMethods.any { method ->
                (method.name == "composeWiringFixture" || method.name.startsWith("composeWiringFixture$")) &&
                    method.parameterTypes.any { it == Composer::class.java }
            }
        assertTrue(
            "Expected Kotlin Compose compiler plugin to inject Composer parameter into @Composable fixture",
            transformed,
        )
    }
}
