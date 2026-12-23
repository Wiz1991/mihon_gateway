package moe.radar.mihon_gateway.evasion

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import java.io.File
import java.util.jar.JarFile

private const val MOST_CALLS_DEEP = 6
private val SCRIPT_OR_PAGE = Regex(".+\\.(js|mjs|html?)", RegexOption.IGNORE_CASE)

data class CodeMethod(val className: String, val node: MethodNode) {
    val instructions: List<AbstractInsnNode> = node.instructions.toList()
    val calls: List<MethodInsnNode> = instructions.filterIsInstance<MethodInsnNode>()
    val texts: List<String> = instructions.flatMap(::textsIn)
}

class ExtensionCode(private val classes: Map<String, ClassNode>, val scripts: List<String>) {
    private val methodsByClass = classes.mapValues { (name, node) -> node.methods.map { CodeMethod(name, it) } }

    val methods: List<CodeMethod> = methodsByClass.values.flatten()

    fun reachedFrom(start: CodeMethod): Set<CodeMethod> {
        val reached = mutableSetOf(start)
        var latest = setOf(start)
        repeat(MOST_CALLS_DEEP) {
            latest = latest.flatMap(::directlyReachedFrom).toSet() - reached
            reached += latest
        }
        return reached
    }

    private fun directlyReachedFrom(method: CodeMethod): List<CodeMethod> = method.instructions.flatMap { instruction ->
        when (instruction) {
            is MethodInsnNode -> listOfNotNull(find(instruction.owner, instruction.name, instruction.desc))
            is TypeInsnNode -> methodsOfCreatedObject(instruction)
            is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<Handle>()
                .mapNotNull { find(it.owner, it.name, it.desc) }
            else -> emptyList()
        }
    }

    private fun methodsOfCreatedObject(instruction: TypeInsnNode): List<CodeMethod> {
        if (instruction.opcode != Opcodes.NEW) return emptyList()
        return methodsByClass[instruction.desc].orEmpty().filter { !it.node.name.startsWith("<") }
    }

    private fun find(className: String, name: String, descriptor: String): CodeMethod? =
        generateSequence(classes[className]) { classes[it.superName] }
            .flatMap { methodsByClass.getValue(it.name) }
            .find { it.node.name == name && it.node.desc == descriptor }
}

fun readExtensionCode(jar: File): ExtensionCode = JarFile(jar).use { archive ->
    val files = archive.entries().toList()
    fun read(name: String) = archive.getInputStream(archive.getEntry(name)).use { it.readBytes() }

    ExtensionCode(
        classes = files.filter { it.name.endsWith(".class") }.map { parseClass(read(it.name)) }.associateBy { it.name },
        scripts = files.filter { SCRIPT_OR_PAGE.matches(it.name) }.map { read(it.name).decodeToString() },
    )
}

private fun parseClass(bytes: ByteArray): ClassNode = ClassNode().also { ClassReader(bytes).accept(it, 0) }

private fun textsIn(instruction: AbstractInsnNode): List<String> = when (instruction) {
    is LdcInsnNode -> listOfNotNull(instruction.cst as? String)
    is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<String>()
    else -> emptyList()
}
