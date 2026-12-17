package com.mparticle.kits

import android.content.Context
import com.mparticle.MParticleOptions
import io.branch.referral.util.BranchEvent
import org.junit.Assert
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

class BranchKitTests {
    private val kit: KitIntegration
        get() = BranchMetricsKit()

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
    fun testKitDoesNotToggleBranchLogging() {
        val kitClass = BranchMetricsKit::class.java
        val classes = File(kitClass.protectionDomain.codeSource.location.toURI())
        // Check all compiled kit classes so moving a vendor call into a helper does not hide it.
        val classPaths =
            if (classes.isDirectory) {
                classes.walkTopDown().filter { it.isFile }.map { it.relativeTo(classes).invariantSeparatorsPath }.toList()
            } else {
                JarFile(classes).use { jar -> jar.entries().asSequence().map { it.name }.toList() }
            }
        val classNames = classPaths
            .filter { it.endsWith(".class") && !it.startsWith("META-INF/") }
            .map { it.removeSuffix(".class").replace('/', '.') }
            .sorted()
        Assert.assertTrue("Missing ${kitClass.name} in compiled kit", kitClass.name in classNames)

        val invocation = """\s*\d+:\s+invoke(?:static|virtual|special|interface)\s+.*// (?:InterfaceMethod|Method) """
        val methodHandle = """\s*#\d+\s+=\s+MethodHandle\s+\d+:#\d+\s+// REF_invoke\w+ """
        val target = """io/branch/referral/(Branch(?:\${'$'}Companion)?|BranchLogger)\.(\w+):"""
        val vendorReference = Regex("^(?:$invocation|$methodHandle)$target")
        val loggingMethods = setOf("enableLogging", "disableLogging", "setLoggingEnabled")
        val toggles = disassemble(classes, classNames).lineSequence()
            .mapNotNull { line -> vendorReference.find(line)?.groupValues?.let { it[1] to it[2] } }
            .filter { (_, method) -> method in loggingMethods }
            .toSet()
        Assert.assertTrue("Kit must not change Branch logging: $toggles", toggles.isEmpty())
    }

    private fun disassemble(classes: File, classNames: List<String>): String {
        val bin = File(System.getProperty("java.home"), "bin")
        val javap = File(bin, "javap").takeIf { it.isFile } ?: File(bin, "javap.exe")
        Assert.assertTrue("javap not found in $bin; run this test with a JDK", javap.isFile)
        val process =
            ProcessBuilder(listOf(javap.path, "-v", "-p", "-classpath", classes.path) + classNames)
                .redirectErrorStream(true)
                .start()
        // Drain the pipe while the process runs; verbose output can fill it before javap exits.
        val output = FutureTask { process.inputStream.bufferedReader().use { it.readText() } }
        try {
            Thread(output, "branch-kit-javap-output").apply {
                isDaemon = true
                start()
            }
            Assert.assertTrue("javap did not finish", process.waitFor(30, TimeUnit.SECONDS))
            val disassembly = output.get(5, TimeUnit.SECONDS)
            Assert.assertEquals(disassembly, 0, process.exitValue())
            return disassembly
        } finally {
            if (process.isAlive) process.destroyForcibly()
            output.cancel(true)
        }
    }

    /**
     * Verifies the session ID is added to the Branch event's custom data.
     */
    @Test
    fun testWithSessionIdAddsSessionId() {
        val branchEvent = Mockito.mock(BranchEvent::class.java)

        with(BranchMetricsKit()) { branchEvent.withSessionId(-7046029254386353131L, mapOf("color" to "blue")) }

        Mockito
            .verify(branchEvent)
            .addCustomDataProperty(BranchMetricsKit.SESSION_ID_KEY, "-7046029254386353131")
    }

    /**
     * Verifies a customer attribute with the session ID key is not overwritten.
     */
    @Test
    fun testWithSessionIdKeepsCustomerValue() {
        val branchEvent = Mockito.mock(BranchEvent::class.java)

        with(BranchMetricsKit()) {
            branchEvent.withSessionId(
                -7046029254386353131L,
                mapOf(BranchMetricsKit.SESSION_ID_KEY to "customer-value"),
            )
        }

        Mockito.verifyZeroInteractions(branchEvent)
    }

    /**
     * Verifies nothing is added when there is no current session.
     */
    @Test
    fun testWithSessionIdSkipsWithoutSession() {
        val branchEvent = Mockito.mock(BranchEvent::class.java)

        with(BranchMetricsKit()) { branchEvent.withSessionId(null, null) }

        Mockito.verifyZeroInteractions(branchEvent)
    }

    /**
     * Verifies nothing is added when the session has no UUID, which the SDK reports as an ID of 0.
     */
    @Test
    fun testWithSessionIdSkipsZeroId() {
        val branchEvent = Mockito.mock(BranchEvent::class.java)

        with(BranchMetricsKit()) { branchEvent.withSessionId(0L, null) }

        Mockito.verifyZeroInteractions(branchEvent)
    }

    @Test
    fun testLogoutPreservesBranch5xBehaviorAsNoOp() {
        Assert.assertTrue(BranchMetricsKit().logout().isEmpty())
    }

    @Test
    fun testOnSettingsUpdatedRefreshesSendSessionId() {
        val branchKit = BranchMetricsKit()
        Assert.assertFalse(branchKit.sendSessionId)

        branchKit.onSettingsUpdated(mapOf("sendSessionId" to "true"))
        Assert.assertTrue(branchKit.sendSessionId)

        branchKit.onSettingsUpdated(mapOf("sendSessionId" to "false"))
        Assert.assertFalse(branchKit.sendSessionId)

        branchKit.onSettingsUpdated(mapOf("sendSessionId" to "TRUE"))
        Assert.assertTrue(branchKit.sendSessionId)

        branchKit.onSettingsUpdated(emptyMap())
        Assert.assertFalse(branchKit.sendSessionId)
    }
}
