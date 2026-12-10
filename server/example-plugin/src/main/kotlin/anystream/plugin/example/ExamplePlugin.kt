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
package anystream.plugin.example

import anystream.plugin.api.AnyStreamPlugin
import anystream.plugin.api.MetadataProvider
import anystream.plugin.api.Notifier
import anystream.plugin.api.PluginContext
import anystream.plugin.api.ScheduledTask
import anystream.plugin.api.SubtitleProvider
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.days

/** Shows every part of the interface. A real plugin only overrides what it needs. */
class ExamplePlugin : AnyStreamPlugin() {
    override var metadataProvider: MetadataProvider? = null
        private set
    override var subtitleProvider: SubtitleProvider? = null
        private set
    override var notifier: Notifier? = null
        private set
    override var tasks: List<ScheduledTask> = emptyList()
        private set

    override suspend fun start(context: PluginContext) {
        // The server has checked the type of each value.
        val keptTime = context.settings
            .getValue("keptDays")
            .toLong()
            .days
        val watchLog = WatchLog(context.dataPath.resolve("watched.tsv"))
        metadataProvider = FolderMetadata(context.dataPath.resolve("titles"))
        subtitleProvider = context.settings["subtitleFolder"]?.ifEmpty { null }?.let { FolderSubtitles(Path(it)) }
        notifier = watchLog
        tasks = listOf(CleanUp(watchLog, keptTime, context.log))
    }
}
