package moe.radar.mihon_gateway.evasion

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue

private const val CHAIN = "okhttp3/Interceptor\$Chain"
private val HEADER_BUILDERS = setOf("okhttp3/Request\$Builder", "okhttp3/Headers\$Builder")
private val SETS_A_HEADER = setOf("header", "addHeader", "set", "add")

class SecondRequest(val isUnchanged: Boolean, val hasOtherUserAgent: Boolean)

fun secondRequestsIn(method: CodeMethod): List<SecondRequest> {
    val requests = method.calls.filter { it.owner == CHAIN && it.name == "proceed" }
    if (requests.isEmpty()) return emptyList()

    val order = InstructionOrder(method.node)
    val origins = ValueOrigins(method)

    return requests.flatMap { first ->
        val afterFirst = order.after(first)
        val changesOfUserAgent = method.calls.filter { it in afterFirst && setsUserAgent(it, origins) }

        requests.filter { it in afterFirst }.map { second ->
            val shared = origins.ofLastArgument(first) intersect origins.ofLastArgument(second)
            SecondRequest(
                isUnchanged = bothAreTheOriginal(first, second, origins) || shared.any { it !in afterFirst },
                hasOtherUserAgent = changesOfUserAgent.any { second in order.after(it) },
            )
        }
    }
}

private fun bothAreTheOriginal(first: MethodInsnNode, second: MethodInsnNode, origins: ValueOrigins): Boolean =
    listOf(first, second).all { origins.ofLastArgument(it).any(::isRequestOfChain) }

private fun isRequestOfChain(origin: AbstractInsnNode): Boolean =
    origin is MethodInsnNode && origin.owner == CHAIN && origin.name == "request"

private fun setsUserAgent(call: MethodInsnNode, origins: ValueOrigins): Boolean {
    if (call.owner !in HEADER_BUILDERS || call.name !in SETS_A_HEADER) return false
    val names = origins.ofArgumentBeforeLast(call).filterIsInstance<LdcInsnNode>().map { it.cst.toString() }
    return names.any { it.equals("User-Agent", ignoreCase = true) }
}

private class ValueOrigins(method: CodeMethod) {
    private val positions = method.instructions.withIndex().associate { (position, instruction) -> instruction to position }
    private val frames = Analyzer(OriginInterpreter()).analyze(method.className, method.node)

    fun ofLastArgument(call: MethodInsnNode): Set<AbstractInsnNode> = fromTopOfStack(call, 1)

    fun ofArgumentBeforeLast(call: MethodInsnNode): Set<AbstractInsnNode> = fromTopOfStack(call, 2)

    private fun fromTopOfStack(call: MethodInsnNode, place: Int): Set<AbstractInsnNode> {
        val frame = frames[positions.getValue(call)] ?: return emptySet()
        return frame.getStack(frame.stackSize - place).insns
    }
}

private class OriginInterpreter : SourceInterpreter(Opcodes.ASM9) {
    private val parameters = mutableMapOf<Int, AbstractInsnNode>()

    override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type): SourceValue =
        SourceValue(type.size, parameters.getOrPut(local) { VarInsnNode(Opcodes.ALOAD, local) })

    override fun copyOperation(instruction: AbstractInsnNode, value: SourceValue): SourceValue = value

    override fun unaryOperation(instruction: AbstractInsnNode, value: SourceValue): SourceValue? {
        if (instruction.opcode == Opcodes.CHECKCAST) return value
        return super.unaryOperation(instruction, value)
    }
}
