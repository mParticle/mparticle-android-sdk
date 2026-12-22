package com.mparticle.bytecode

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode

/**
 * Applies the ART verifier rule that an instruction which can throw while a monitor is held, and sits in a try range,
 * must have a catch-all or Throwable handler. ART rejects the whole class otherwise, with a VerifyError reading
 * "expected to be within a catch-all for an instruction where a monitor is held".
 *
 * D8 keeps each throwing instruction's handlers when it dexes a class, so checking the class file predicts the dex.
 */
internal object MonitorCatchAllCheck {
    fun violations(classBytes: ByteArray): List<String> {
        val classNode = ClassNode()
        ClassReader(classBytes).accept(classNode, 0)
        return classNode.methods.flatMap { violations(classNode.name, it) }
    }

    private fun violations(owner: String, method: MethodNode): List<String> {
        val insns = method.instructions
        val monitorEnters = insns.count { it.opcode == Opcodes.MONITORENTER }
        if (monitorEnters == 0) return emptyList()

        // Deepest monitor depth before each instruction, found by walking normal and exception edges from the entry.
        val depthBefore = IntArray(insns.size()) { -1 }
        val pending = ArrayDeque<Int>()
        fun reach(index: Int, depth: Int) {
            if (index < insns.size() && depth > depthBefore[index] && depth <= monitorEnters) {
                depthBefore[index] = depth
                pending.add(index)
            }
        }
        reach(0, 0)

        val found = linkedSetOf<String>()
        while (pending.isNotEmpty()) {
            val index = pending.removeFirst()
            val insn = insns[index]
            val before = depthBefore[index]
            val after = when (insn.opcode) {
                Opcodes.MONITORENTER -> before + 1
                Opcodes.MONITOREXIT -> maxOf(before - 1, 0)
                else -> before
            }

            if (canThrow(insn)) {
                val covering = method.tryCatchBlocks.filter { insns.indexOf(it.start) <= index && index < insns.indexOf(it.end) }
                // Handlers run in exception-table order, so none after the first catch-all can be reached.
                val catchAll = covering.indexOfFirst { it.type == null || it.type == "java/lang/Throwable" }
                val handlers = if (catchAll < 0) covering else covering.subList(0, catchAll + 1)
                // A throw happens before the instruction takes effect, so the handler sees the depth before it.
                handlers.forEach { reach(insns.indexOf(it.handler), before) }
                // A monitor-enter that takes the first monitor throws before holding it, as ART allows.
                val holdsMonitor = after > 0 && !(insn.opcode == Opcodes.MONITORENTER && after == 1)
                if (holdsMonitor && handlers.isNotEmpty() && catchAll < 0) {
                    found += "$owner.${method.name}${method.desc}: instruction $index (opcode ${insn.opcode}) " +
                        "can throw while a monitor is held, in a try range with no catch-all handler"
                }
            }

            when (insn) {
                is JumpInsnNode -> {
                    reach(insns.indexOf(insn.label), after)
                    if (insn.opcode != Opcodes.GOTO) reach(index + 1, after)
                }
                is TableSwitchInsnNode -> (insn.labels + insn.dflt).forEach { reach(insns.indexOf(it), after) }
                is LookupSwitchInsnNode -> (insn.labels + insn.dflt).forEach { reach(insns.indexOf(it), after) }
                else -> if (insn.opcode !in Opcodes.IRETURN..Opcodes.RETURN && insn.opcode != Opcodes.ATHROW) reach(index + 1, after)
            }
        }
        return found.toList()
    }

    // Opcodes whose dex form ART flags as able to throw. Its verifier treats monitor-exit as unable to throw.
    private fun canThrow(insn: AbstractInsnNode): Boolean = when (insn.opcode) {
        in Opcodes.IALOAD..Opcodes.SALOAD,
        in Opcodes.IASTORE..Opcodes.SASTORE,
        Opcodes.IDIV, Opcodes.LDIV, Opcodes.IREM, Opcodes.LREM,
        in Opcodes.GETSTATIC..Opcodes.MONITORENTER,
        Opcodes.MULTIANEWARRAY,
        -> true
        // const-string, const-class and the other non-numeric constants resolve, so they can throw.
        Opcodes.LDC -> (insn as LdcInsnNode).cst !is Number
        else -> false
    }
}
