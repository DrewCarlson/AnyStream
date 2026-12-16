/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Broken drivers wait forever. */
private val TIMEOUT = 15.seconds

/** Also happens when the computer is busy. */
internal const val TIMED_OUT_PROBLEM = "Timed out after"

internal val QUIET_OPTIONS = listOf("-nostdin", "-hide_banner", "-loglevel", "error")

private val FILTER_LINE = Regex("""^ [TSC.]{2,3} (\S+) +\S+->\S+ .*""")
private val ENCODER_LINE = Regex("""^ [VAS][A-Z.]{5} (\S+) .*""")

/** @param problem why it failed, null when it worked. */
internal class FFmpegResult(
    val output: String,
    val problem: String? = null,
)

/** Runs short commands. A program that can't be started is a [FFmpegResult.problem], too. */
internal fun interface FFmpegRunner {
    suspend fun run(arguments: List<String>): FFmpegResult
}

internal class FFmpegProcessRunner(
    private val ffmpeg: Path,
    private val timeout: Duration = TIMEOUT,
) : FFmpegRunner {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun run(arguments: List<String>): FFmpegResult =
        withContext(IO) {
            try {
                // Not read from a pipe, as ffmpeg would wait while nobody reads it.
                val output = createTempFile("hardware", ".log")
                try {
                    val process = ProcessBuilder(listOf(ffmpeg.toString()) + QUIET_OPTIONS + arguments)
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile())
                        .start()
                    val exitCode = try {
                        withTimeoutOrNull(timeout) {
                            while (process.isAlive) delay(20.milliseconds)
                            process.exitValue()
                        }
                    } finally {
                        process.destroyForcibly()
                    }
                    val text = output.readText()
                    when (exitCode) {
                        0 -> FFmpegResult(text)
                        null -> FFmpegResult(text, "$TIMED_OUT_PROBLEM $timeout")
                        else -> FFmpegResult(text, text.trim().ifEmpty { "ffmpeg failed with exit code $exitCode" })
                    }
                } finally {
                    output.deleteIfExists()
                }
            } catch (e: IOException) {
                logger.warn("Failed to run ffmpeg", e)
                FFmpegResult("", e.message ?: e.toString())
            }
        }
}

/** What an ffmpeg was compiled with. The hardware for it can still be missing. */
@Serializable
internal data class FFmpegBuild(
    val version: String,
    val encoders: Set<String> = emptySet(),
    val filters: Set<String> = emptySet(),
    /** Only for [HardwarePlatform.inspectedFilters]. */
    private val filterHelp: Map<String, String> = emptyMap(),
) {
    /** Has corrections for hardware that can't be recognized by a filter or an option. */
    val isFromJellyfin: Boolean get() = "Jellyfin" in version

    fun hasFilter(name: String): Boolean = name in filters

    /** Whether [filter] has this option, or one of its options has a value with this name. */
    fun hasOption(
        filter: String,
        name: String,
    ): Boolean = Regex("""(?m)^\s+${Regex.escape(name)}\s""").containsMatchIn(filterHelp[filter].orEmpty())
}

/** Null when ffmpeg can't be started. */
internal suspend fun FFmpegRunner.readBuild(inspectedFilters: Set<String>): FFmpegBuild? {
    val version = run(listOf("-version")).takeIf { it.problem == null } ?: return null
    val filters = readNames("-filters", FILTER_LINE)
    return FFmpegBuild(
        version = version.output
            .lineSequence()
            .first()
            .removePrefix("ffmpeg version ")
            .substringBefore(" Copyright"),
        encoders = readNames("-encoders", ENCODER_LINE),
        filters = filters,
        filterHelp = inspectedFilters.filter { it in filters }.associateWith { run(listOf("-h", "filter=$it")).output },
    )
}

private suspend fun FFmpegRunner.readNames(
    list: String,
    line: Regex,
): Set<String> =
    run(listOf(list))
        .output
        .lineSequence()
        .mapNotNull {
            line
                .matchEntire(it)
                ?.groupValues
                ?.get(1)
        }.toSet()
