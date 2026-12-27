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
package anystream.service.acquisition

import anystream.acquisition.importing.PlayingFiles
import anystream.di.ServerScope
import anystream.jobs.DownloadConversions
import anystream.jobs.PreparedVersionScheduler
import anystream.models.MediaLinkId
import anystream.service.stream.StreamService
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.util.concurrent.ConcurrentHashMap

/** Files that somebody watches or downloads, or that are converted. */
@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<PlayingFiles>(),
)
@Inject
class StreamedFiles(
    private val streams: StreamService,
    private val conversions: DownloadConversions,
    private val preparedVersions: PreparedVersionScheduler,
    private val sentFiles: SentFiles,
) : PlayingFiles {
    override suspend fun findPlaying(): Set<MediaLinkId> =
        streams.findPlayedFiles() + sentFiles.findAll() + setOfNotNull(conversions.convertedFile, preparedVersions.convertedFile)
}

/** The original files that devices are downloading. */
@SingleIn(ServerScope::class)
@Inject
class SentFiles {
    private val counts = ConcurrentHashMap<MediaLinkId, Int>()

    fun findAll(): Set<MediaLinkId> = counts.keys.toSet()

    /** The file counts as sent until the [block] ends. */
    suspend fun <T> during(
        id: MediaLinkId,
        block: suspend () -> T,
    ): T {
        counts.merge(id, 1) { present, added -> present + added }
        try {
            return block()
        } finally {
            counts.compute(id) { _, count -> count?.minus(1)?.takeIf { it > 0 } }
        }
    }
}
