package moe.radar.mihon_gateway.evasion

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode

private val NEVER_GOES_ON = (Opcodes.IRETURN..Opcodes.RETURN).toSet() + Opcodes.ATHROW + Opcodes.GOTO

class InstructionOrder(private val method: MethodNode) {
    private val handlers: Map<AbstractInsnNode, List<AbstractInsnNode>> = buildMap<_, MutableList<AbstractInsnNode>> {
        for (block in method.tryCatchBlocks) {
            generateSequence<AbstractInsnNode>(block.start) { it.next }
                .takeWhile { it != block.end }
                .forEach { getOrPut(it) { mutableListOf() } += block.handler }
        }
    }

    fun after(start: AbstractInsnNode): Set<AbstractInsnNode> {
        val reached = mutableSetOf<AbstractInsnNode>()
        val waiting = ArrayDeque(next(start))
        while (waiting.isNotEmpty()) {
            val instruction = waiting.removeFirst()
            if (reached.add(instruction)) waiting += next(instruction)
        }
        return reached
    }

    private fun next(instruction: AbstractInsnNode): List<AbstractInsnNode> = buildList {
        if (instruction.opcode !in NEVER_GOES_ON) instruction.next?.let(::add)
        addAll(jumpsOf(instruction))
        addAll(handlers[instruction].orEmpty())
    }

    private fun jumpsOf(instruction: AbstractInsnNode): List<AbstractInsnNode> = when (instruction) {
        is JumpInsnNode -> listOf(instruction.label)
        is TableSwitchInsnNode -> instruction.labels + instruction.dflt
        is LookupSwitchInsnNode -> instruction.labels + instruction.dflt
        else -> emptyList()
    }
}
