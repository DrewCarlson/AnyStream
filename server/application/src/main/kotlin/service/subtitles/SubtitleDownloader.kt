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
package anystream.service.subtitles

import anystream.db.DownloadedSubtitleDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.models.MediaLink
import anystream.models.normalizeLanguage
import anystream.service.stream.StreamService
import anystream.service.stream.subtitle.SubtitleStore
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private val NEW_FOR = 7.days

/** Subtitles for new episodes often appear some hours later. */
private val SEARCH_INTERVAL = 1.days

/** The provider allows a few requests per second, and users come first. */
private val PAUSE = 1.seconds

/** Finds subtitles for new videos in the languages that an administrator has chosen. */
@SingleIn(ServerScope::class)
@Inject
class SubtitleDownloader(
    private val service: SubtitleService,
    private val store: SubtitleStore,
    private val dao: DownloadedSubtitleDao,
    private val settings: SettingsDao,
    private val streamService: StreamService,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun isEnabled(): Boolean = findLanguages().isNotEmpty()

    private suspend fun findLanguages(): List<String> =
        settings
            .getText("subtitles.auto_languages")
            .split(',', ';', ' ')
            .mapNotNull { normalizeLanguage(it.trim()) }
            .distinct()

    /**
     * Calls [onDownloaded] for each subtitle, as others can follow until it fails.
     *
     * @throws SubtitleProviderException when the provider doesn't answer or its limit is reached.
     */
    suspend fun tick(onDownloaded: () -> Unit = {}) {
        store.deleteForgotten()
        val languages = findLanguages().ifEmpty { return }
        val now = Clock.System.now()
        val searches = dao.findSearches(now - SEARCH_INTERVAL)
        for (video in dao.findNewVideos(addedAfter = now - NEW_FOR)) {
            for (language in languages) {
                if (video.id to language !in searches) findSubtitle(video, language, onDownloaded)
            }
        }
    }

    private suspend fun findSubtitle(
        video: MediaLink,
        language: String,
        onDownloaded: () -> Unit,
    ) {
        // A file that can't be read may still be copied.
        val hasSubtitles = streamService.hasSubtitles(video, language) ?: return
        // Reading the file is slow, and nothing has to be found anymore.
        if (hasSubtitles) return dao.saveSearch(video.id, language, Clock.System.now() + NEW_FOR)
        try {
            val subtitle = service.search(video, language).firstOrNull { !it.isForced && !it.isMachineTranslated }
            if (subtitle != null) {
                service.download(video.id, subtitle)
                onDownloaded()
                logger.info("Downloaded subtitles ({}) for {}", language, video.filePath)
            }
        } catch (e: SubtitleProviderException) {
            if (e.isLimit) throw e
            logger.warn("No subtitles ({}) for {}: {}", language, video.filePath, e.message)
        }
        dao.saveSearch(video.id, language)
        delay(PAUSE)
    }
}
