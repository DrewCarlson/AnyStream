/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.disc

import com.github.kokorin.jaffree.JaffreeException
import com.github.kokorin.jaffree.process.JaffreeAbnormalExitException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.DurationUnit.SECONDS

private const val SCRIPT_EXTENSION = "ffconcat"

/** Why a disc can't be played, in words for the user. */
class DiscException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** What an encrypted disc is refused with. */
internal const val ENCRYPTED = "The disc is encrypted, only decrypted copies can be played"

/**
 * The film of a disc.
 *
 * @property script what FFmpeg reads like one file, together with [discInputArguments].
 * @property bitrate in bits per second.
 */
class Disc internal constructor(
    val script: Path,
    val bitrate: Long?,
    private val languages: Map<Int, String>,
) {
    /** The language of the stream with this index, null when the script tells it to FFmpeg. */
    fun languageOf(streamIndex: Int): String? = languages[streamIndex]
}

/** @property languages by the index of the stream, for what the [script] can't tell. */
internal class DiscTitle(
    val script: String,
    val duration: Duration,
    val sizeBytes: Long,
    val languages: Map<Int, String> = emptyMap(),
)

enum class DiscType { DVD, BLU_RAY }

/** Null for everything that isn't called like the folder of a disc. */
val Path.discType: DiscType?
    get() = when (fileName?.toString()?.uppercase()) {
        "VIDEO_TS" -> DiscType.DVD
        "BDMV" -> DiscType.BLU_RAY
        else -> null
    }

/** Whether a folder has the contents of a disc, not only its name. */
@Throws(IOException::class)
fun Path.isDiscFolder(): Boolean =
    when (discType) {
        DiscType.DVD -> isDirectory() && children().keys.any(TITLE_SET::matches)
        DiscType.BLU_RAY -> isDirectory() && children()["PLAYLIST"]?.isDirectory() == true
        null -> false
    }

/**
 * Find the film of the disc in [folder]. This reads files.
 *
 * @throws DiscException when it can't be played.
 */
fun openDisc(folder: Path): Disc {
    if ('\n' in folder.toString() || '\r' in folder.toString()) throw DiscException("The name of the folder has a line break")
    val title = try {
        if (folder.discType == DiscType.DVD) readDvd(folder) else readBluRay(folder)
    } catch (e: IOException) {
        throw DiscException("The disc can't be read", e)
    } catch (e: IndexOutOfBoundsException) {
        throw DiscException("The files of the disc are damaged", e)
    }
    val seconds = title.duration.toDouble(SECONDS)
    if (seconds <= 0) throw DiscException("No film was found on the disc")
    val script = try {
        writeScript(title.script)
    } catch (e: IOException) {
        throw DiscException("No temporary file could be written for the disc", e)
    }
    return Disc(script, (title.sizeBytes * 8 / seconds).toLong().takeIf { it > 0 }, title.languages)
}

/** The options of FFmpeg and ffprobe in front of [input], none unless it is the script of a disc. */
fun discInputArguments(input: Path): List<String> =
    if (input.extension == SCRIPT_EXTENSION) {
        listOf("-f", "concat", "-safe", "0", "-protocol_whitelist", "file,subfile,concat")
    } else {
        emptyList()
    }

/** What to tell the user when FFmpeg couldn't read the script of a disc. Needs its messages, so at least the log level "error". */
fun JaffreeException.toDiscException(): DiscException {
    val messages = (this as? JaffreeAbnormalExitException)?.processErrorLogMessages.orEmpty().mapNotNull { it.message }
    val isUnsupported = messages.any { message -> UNSUPPORTED.any { message.contains(it, ignoreCase = true) } }
    val reason = if (isUnsupported) {
        "This FFmpeg can't play discs, it needs version 5 or later with concat and subfile"
    } else {
        "The disc can't be read"
    }
    return DiscException(reason, this)
}

private val UNSUPPORTED = listOf("Unknown input format", "Protocol not found", "Unknown keyword", "Option not found")

/** By their name in upper case, not every system keeps the case of discs. */
internal fun Path.children(): Map<String, Path> = listFiles().associateBy { it.name.uppercase() }

@Throws(IOException::class)
internal fun Path.listFiles(): List<Path> =
    try {
        listDirectoryEntries()
    } catch (e: DirectoryIteratorException) {
        // The disk was disconnected meanwhile.
        throw IOException(e)
    }

/** In seconds, as FFmpeg reads it in scripts. */
internal fun Duration.toScriptTime(): String = "%.6f".format(Locale.ROOT, toDouble(SECONDS))

internal fun quote(url: String): String = "'${url.replace("'", "'\\''")}'"

private object ScriptDirectory {
    private var path: Path? = null

    /** Systems can clean up temporary files at any time. */
    @Synchronized
    fun get(): Path =
        path?.takeIf { it.exists() }
            ?: createTempDirectory("anystream-discs").also {
                it.toFile().deleteOnExit()
                path = it
            }
}

/** The same script is always the same file, as FFmpeg reads it again for every jump in the film. */
private fun writeScript(text: String): Path {
    val directory = ScriptDirectory.get()
    val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    val script = directory.resolve("${hash.take(16).joinToString("") { "%02x".format(it) }}.$SCRIPT_EXTENSION")
    if (script.exists()) return script
    val unfinished = createTempFile(directory)
    unfinished.writeText(text)
    unfinished.moveTo(script, ATOMIC_MOVE, REPLACE_EXISTING)
    script.toFile().deleteOnExit()
    return script
}
