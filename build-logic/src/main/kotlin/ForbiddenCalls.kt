import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Task
import org.gradle.api.file.DirectoryProperty
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.io.Serializable

private const val API = Opcodes.ASM9

private val TRANSACTIONS =
    setOf("transaction", "transactionResult", "transactionAsync", "transactionResultAsync", "transactionPublisher", "startTransaction")

private val WRITES = setOf("org/jooq/InsertResultStep", "org/jooq/UpdateResultStep", "org/jooq/DeleteResultStep")

/** The only places that may call them. */
private val ALLOWED = listOf("anystream/db/TransactionsKt", "anystream/db/util/JooqUtilsKt")

/**
 * Fails the compilation of a server module when it uses what blocks a thread while it waits for SQLite, although it looks
 * like it suspends, or writes without waiting for its turn. It looks at the compiled classes, so there is no way around
 * it with imports, aliases or references.
 */
class ForbiddenCalls(
    private val classes: DirectoryProperty,
) : Action<Task>,
    Serializable {
    override fun execute(task: Task) {
        val calls = classes
            .get()
            .asFile
            .walk()
            .filter { it.extension == "class" }
            .flatMap(::findForbiddenCalls)
            .distinct()
            .sorted()
            .toList()
        if (calls.isEmpty()) return
        throw GradleException(
            calls.joinToString("\n", prefix = "Calls that block a thread or skip the queue of the database:\n") { "e: $it" } +
                "\nUse transactionCoroutine of anystream.db and the await functions of anystream.db.util instead.",
        )
    }
}

private fun findForbidden(
    owner: String,
    name: String,
): String? =
    when {
        owner.startsWith("org/jooq/kotlin/coroutines/") -> "org.jooq.kotlin.coroutines.$name"
        owner.startsWith("org/jooq/") && name in TRANSACTIONS -> "${owner.substringAfterLast('/')}.$name"
        owner.startsWith("org/jooq/") && name == "executeAsync" -> "${owner.substringAfterLast('/')}.$name"
        owner in WRITES && name == "fetchAsync" -> "${owner.substringAfterLast('/')}.$name"
        owner == "kotlinx/coroutines/reactive/AwaitKt" -> "kotlinx.coroutines.reactive.${name.substringBefore('$')}"
        else -> null
    }

internal fun findForbiddenCalls(file: File): List<String> {
    val calls = mutableListOf<String>()
    val reader = ClassReader(file.readBytes())
    if (ALLOWED.any { reader.className == it || reader.className.startsWith("$it$") }) return calls
    var source = reader.className
    val visitor = object : ClassVisitor(API) {
        override fun visitSource(
            name: String?,
            debug: String?,
        ) {
            if (name != null) source = "${reader.className.substringBeforeLast('/', "")}/$name"
        }

        override fun visitMethod(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            exceptions: Array<out String>?,
        ) = object : MethodVisitor(API) {
            private var line = 0

            override fun visitLineNumber(
                number: Int,
                start: Label,
            ) {
                line = number
            }

            override fun visitMethodInsn(
                opcode: Int,
                owner: String,
                name: String,
                descriptor: String,
                isInterface: Boolean,
            ) = check(owner, name)

            override fun visitInvokeDynamicInsn(
                name: String,
                descriptor: String,
                bootstrap: Handle,
                vararg arguments: Any,
            ) = arguments.filterIsInstance<Handle>().forEach { check(it.owner, it.name) }

            private fun check(
                owner: String,
                name: String,
            ) {
                findForbidden(owner, name)?.let { calls += "$source:$line $it" }
            }
        }
    }
    reader.accept(visitor, ClassReader.SKIP_FRAMES)
    return calls
}
