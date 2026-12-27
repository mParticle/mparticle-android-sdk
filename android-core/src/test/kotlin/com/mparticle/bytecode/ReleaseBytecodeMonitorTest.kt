package com.mparticle.bytecode

import com.mparticle.BuildConfig
import org.jacoco.core.instr.Instrumenter
import org.jacoco.core.runtime.OfflineInstrumentationAccessGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * ART rejects a class when an instruction that can throw while a monitor is held sits in a try range with no catch-all
 * handler. The R8-minified classes in the release AAR must pass as shipped and after JaCoCo instruments them: an app that
 * enables androidTest coverage instruments its dependencies too.
 */
class ReleaseBytecodeMonitorTest {
    private val jacoco = Instrumenter(OfflineInstrumentationAccessGenerator())

    @Test
    fun releaseClassesHoldMonitorsOnlyInsideCatchAll() {
        val violations = releaseClasses().flatMap { (_, bytes) -> MonitorCatchAllCheck.violations(bytes) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test
    fun releaseClassesHoldMonitorsOnlyInsideCatchAllAfterJacocoInstrumentation() {
        val violations = releaseClasses().flatMap { (name, bytes) -> MonitorCatchAllCheck.violations(jacoco.instrument(bytes, name)) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test
    fun releaseKitManagerGetterKeepsKitFrameworkWrapperDescriptor() {
        val classes = releaseClasses().toMap()
        val internalBytes = checkNotNull(classes["com/mparticle/MParticle\$Internal"]) {
            "Missing com/mparticle/MParticle\$Internal in release AAR"
        }
        val classNode = ClassNode()
        ClassReader(internalBytes).accept(classNode, ClassReader.SKIP_CODE)
        val descriptors = classNode.methods.filter { it.name == "getKitManager" }.map { it.desc }
        assertEquals(listOf("()Lcom/mparticle/internal/KitFrameworkWrapper;"), descriptors)
        assertTrue("Missing com/mparticle/internal/KitFrameworkWrapper in release AAR", classes.containsKey("com/mparticle/internal/KitFrameworkWrapper"))
    }

    @Test
    fun releaseKitFrameworkWrapperKeepsKitsLoadedMembersForRoktKit() {
        val classes = releaseClasses().toMap()
        val wrapperBytes = checkNotNull(classes["com/mparticle/internal/KitFrameworkWrapper"]) {
            "Missing com/mparticle/internal/KitFrameworkWrapper in release AAR"
        }
        val wrapperNode = ClassNode()
        ClassReader(wrapperBytes).accept(wrapperNode, ClassReader.SKIP_CODE)
        assertTrue("KitFrameworkWrapper must remain public in release AAR", (wrapperNode.access and Opcodes.ACC_PUBLIC) != 0)
        val wrapperMethods = wrapperNode.methods
            .filter { (it.access and Opcodes.ACC_PUBLIC) != 0 && (it.access and Opcodes.ACC_STATIC) == 0 }
            .map { it.name + it.desc }
            .toSet()
        assertTrue("Missing public instance getKitsLoaded()Z in release AAR", wrapperMethods.contains("getKitsLoaded()Z"))
        assertTrue(
            "Missing public instance addKitsLoadedListener(Lcom/mparticle/internal/KitsLoadedListener;)V in release AAR",
            wrapperMethods.contains("addKitsLoadedListener(Lcom/mparticle/internal/KitsLoadedListener;)V"),
        )
        val listenerBytes = checkNotNull(classes["com/mparticle/internal/KitsLoadedListener"]) {
            "Missing com/mparticle/internal/KitsLoadedListener in release AAR"
        }
        val listenerNode = ClassNode()
        ClassReader(listenerBytes).accept(listenerNode, ClassReader.SKIP_CODE)
        assertTrue(
            "KitsLoadedListener must remain a public interface in release AAR",
            (listenerNode.access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE)) == (Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE),
        )
        val listenerMethods = listenerNode.methods
            .filter { (it.access and Opcodes.ACC_PUBLIC) != 0 && (it.access and Opcodes.ACC_STATIC) == 0 }
            .map { it.name + it.desc }
            .toSet()
        assertTrue("Missing public onKitsLoaded()V in release AAR", listenerMethods.contains("onKitsLoaded()V"))
    }

    @Test
    fun jacocoProbeBreaksCatchAllThatEndsBeforeMonitorExit() {
        val bytes = catchAllEndingBeforeMonitorExit()
        assertEquals(emptyList<String>(), MonitorCatchAllCheck.violations(bytes))
        assertNotEquals(emptyList<String>(), MonitorCatchAllCheck.violations(jacoco.instrument(bytes, "Sample")))
    }

    @Test
    fun checksDeepestMonitorDepthWhereBranchesJoin() {
        assertNotEquals(emptyList<String>(), MonitorCatchAllCheck.violations(lockedAndUnlockedBranchesJoin()))
    }

    @Test
    fun handlersAfterCatchAllDoNotSeeTheLock() {
        assertEquals(emptyList<String>(), MonitorCatchAllCheck.violations(cleanupReleasesLockBeforeOuterCatch()))
    }

    private fun releaseClasses(): List<Pair<String, ByteArray>> {
        assumeFalse("Only testReleaseUnitTest builds the release AAR", BuildConfig.MP_DEBUG)
        val aar = File(checkNotNull(System.getProperty("mparticle.releaseAar")) { "android-core/build.gradle sets mparticle.releaseAar" })
        val classes = ZipFile(aar).use { zip ->
            ZipInputStream(zip.getInputStream(zip.getEntry("classes.jar"))).use { jar ->
                generateSequence { jar.nextEntry }
                    .filter { it.name.endsWith(".class") }
                    .map { it.name.removeSuffix(".class") to jar.readBytes() }
                    .toList()
            }
        }
        check(classes.isNotEmpty()) { "No classes in $aar" }
        return classes
    }

    // The shape R8 gives a synchronized block inside try/catch(Exception): the catch-all range ends before the
    // monitor-exit and the Exception range starts on it. JaCoCo puts a probe at the start of every try range.
    private fun catchAllEndingBeforeMonitorExit(): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Sample", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(Ljava/lang/Object;)V", null, null)
        val locked = Label()
        val unlocking = Label()
        val tryEnd = Label()
        val releaseAndRethrow = Label()
        val onException = Label()
        method.visitTryCatchBlock(locked, unlocking, releaseAndRethrow, null)
        method.visitTryCatchBlock(unlocking, tryEnd, onException, "java/lang/Exception")
        method.visitCode()
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITORENTER)
        method.visitLabel(locked)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false)
        method.visitInsn(Opcodes.POP)
        method.visitLabel(unlocking)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITOREXIT)
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "yield", "()V", false)
        method.visitLabel(tryEnd)
        method.visitInsn(Opcodes.RETURN)
        method.visitLabel(releaseAndRethrow)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITOREXIT)
        method.visitInsn(Opcodes.ATHROW)
        method.visitLabel(onException)
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(0, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    // try { synchronized(lock) { lock.hashCode() } } catch (e: Exception) { try { Thread.yield() } catch (e: Exception) {} }
    // An exception inside the lock goes only to the catch-all cleanup, which releases it before the outer catch runs.
    private fun cleanupReleasesLockBeforeOuterCatch(): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Sample", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(Ljava/lang/Object;)V", null, null)
        val outerStart = Label()
        val locked = Label()
        val unlocking = Label()
        val outerEnd = Label()
        val releaseAndRethrow = Label()
        val outerCatch = Label()
        val retryStart = Label()
        val retryEnd = Label()
        val retryCatch = Label()
        method.visitTryCatchBlock(locked, unlocking, releaseAndRethrow, null)
        method.visitTryCatchBlock(outerStart, outerEnd, outerCatch, "java/lang/Exception")
        method.visitTryCatchBlock(retryStart, retryEnd, retryCatch, "java/lang/Exception")
        method.visitCode()
        method.visitLabel(outerStart)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITORENTER)
        method.visitLabel(locked)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false)
        method.visitInsn(Opcodes.POP)
        method.visitLabel(unlocking)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITOREXIT)
        method.visitInsn(Opcodes.RETURN)
        method.visitLabel(releaseAndRethrow)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITOREXIT)
        method.visitInsn(Opcodes.ATHROW)
        method.visitLabel(outerEnd)
        method.visitLabel(outerCatch)
        method.visitInsn(Opcodes.POP)
        method.visitLabel(retryStart)
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "yield", "()V", false)
        method.visitLabel(retryEnd)
        method.visitInsn(Opcodes.RETURN)
        method.visitLabel(retryCatch)
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(0, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    // The branch that skips the lock reaches the shared call first; the branch that holds it must still be checked.
    private fun lockedAndUnlockedBranchesJoin(): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Sample", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "(Ljava/lang/Object;Z)V", null, null)
        val join = Label()
        val tryEnd = Label()
        val onException = Label()
        method.visitTryCatchBlock(join, tryEnd, onException, "java/lang/Exception")
        method.visitCode()
        method.visitVarInsn(Opcodes.ILOAD, 1)
        method.visitJumpInsn(Opcodes.IFEQ, join)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitInsn(Opcodes.MONITORENTER)
        method.visitJumpInsn(Opcodes.GOTO, join)
        method.visitLabel(join)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false)
        method.visitInsn(Opcodes.POP)
        method.visitLabel(tryEnd)
        method.visitInsn(Opcodes.RETURN)
        method.visitLabel(onException)
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(0, 0)
        method.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }
}
