/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.service.stream.downloads

import anystream.models.ClientCapabilities
import anystream.service.stream.INTERRUPTED_EXIT_CODES
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.encoding.chooseAudioOutput
import anystream.service.stream.prepared.PreparedVersionException
import anystream.service.stream.runInBackground
import java.io.IOException
import java.nio.file.Path
import kotlin.time.Duration.Companion.microseconds

/** Of `-progress`, all other lines are errors. */
private val PROGRESS_LINE = Regex("\\w+=.*")
private const val POSITION_KEY = "out_time_us="

/** Repackages files whose video every player shows, but whose container or sound the device doesn't support. */
class DownloadRemuxer(
    private val ffmpeg: Path,
    private val probe: MediaFileProbe,
    private val processRegistry: ProcessRegistry,
) {
    /**
     * Write an MP4 with the same video and all audio tracks in AAC to [target]. Takes little of the processor, so it is
     * never paused.
     *
     * @param onProgress gets values from 0 to 1.
     * @throws PreparedVersionException when that isn't possible with this file.
     * @throws IOException for problems that have nothing to do with it.
     */
    suspend fun remux(
        file: Path,
        target: Path,
        onProgress: (Float) -> Unit,
    ) {
        val info = probe.probeFile(file) ?: throw PreparedVersionException("The file can't be read")
        val video = info.video ?: throw PreparedVersionException("The file has no video")
        // Players choose the tracks of the original by their position.
        if (info.audioTracks.withIndex().any { (position, track) -> track.index != position }) {
            throw PreparedVersionException("The file has audio in an unknown format")
        }
        val (exitCode, message) = runInBackground(
            command = createCommand(file, info, video, target),
            errors = ProcessBuilder.Redirect.PIPE,
            onStart = { processRegistry.add(it.toHandle()) },
        ) { output ->
            var lastError: String? = null
            output.bufferedReader().forEachLine { line ->
                if (!PROGRESS_LINE.matches(line)) {
                    lastError = line
                } else if (line.startsWith(POSITION_KEY)) {
                    line.removePrefix(POSITION_KEY).toLongOrNull()?.microseconds?.let {
                        onProgress((it / info.runtime).toFloat().coerceIn(0f, 1f))
                    }
                }
            }
            lastError
        }
        if (exitCode in INTERRUPTED_EXIT_CODES) throw IOException("ffmpeg was ended with exit code $exitCode")
        if (exitCode != 0) throw PreparedVersionException(message ?: "ffmpeg failed with exit code $exitCode")
        if (probe.probeFile(target)?.video == null) throw PreparedVersionException("The converted file can't be read")
    }

    private fun createCommand(
        file: Path,
        info: MediaInfo,
        video: MediaInfo.VideoTrack,
        target: Path,
    ): List<String> {
        val audioArguments = info.audioTracks.flatMapIndexed { index, track ->
            listOf("-map", "0:a:$index") + if (track.codec == "aac") {
                listOf("-c:a:$index", "copy")
            } else {
                val output = chooseAudioOutput(
                    audio = MediaInfo.AudioTrack(index = track.index, codec = track.codec, channels = track.channels),
                    capabilities = ClientCapabilities(),
                    mode = null,
                    maxBitrate = null,
                    isLastResort = false,
                )
                listOf("-c:a:$index", "aac", "-b:a:$index", "${output.bitrate}", "-ac:a:$index", "${output.channels}") +
                    if (output.filters.isEmpty()) emptyList() else listOf("-filter:a:$index", output.filters.joinToString(","))
            }
        }
        // AVI files have no timestamps.
        return listOf(ffmpeg.toString(), "-nostdin", "-y", "-loglevel", "error", "-nostats", "-progress", "pipe:1", "-fflags", "+genpts") +
            listOf("-i", file.toString(), "-map", "0:${video.index}", "-c:v", "copy") +
            audioArguments +
            (if (info.audioTracks.isEmpty()) emptyList() else listOf("-disposition:a", "0", "-disposition:a:0", "default")) +
            listOf("-map_chapters", "-1", "-movflags", "+faststart", "-f", "mp4", target.toString())
    }
}
