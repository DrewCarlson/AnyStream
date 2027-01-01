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
package anystream.service.plugins

import anystream.metadata.core.api.MetadataProvider
import anystream.models.api.PluginFailure
import anystream.models.api.PluginFeature
import anystream.plugin.api.AnyStreamPlugin
import anystream.plugin.api.Notifier
import anystream.plugin.api.PluginContext
import anystream.plugin.api.PluginLog
import anystream.plugin.api.ServerEvent
import anystream.plugin.api.TitleKind
import anystream.service.subtitles.SubtitleProvider
import anystream.service.tasks.ScheduledTask
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import anystream.plugin.api.MetadataProvider as PluginMetadataProvider
import anystream.plugin.api.ScheduledTask as PluginTask
import anystream.plugin.api.SubtitleProvider as PluginSubtitleProvider

private const val MAX_WAITING_EVENTS = 100
private val START_TIMEOUT = 30.seconds
private val STOP_TIMEOUT = 10.seconds
private val TASK_TIMEOUT = 6.hours

/** The server has other things to do right after it started. */
private val FIRST_TASK_WAIT = 2.minutes
private val TASK_ID = Regex("[a-z0-9-]{1,50}")

/** A plugin that was started, and what the server uses of it. */
internal class RunningPlugin private constructor(
    val file: PluginFile,
    private val parts: Parts,
    private val runner: PluginRunner,
    private val classLoader: PluginClassLoader,
    http: HttpClient,
) {
    /** All that the server reads from the properties of a plugin, whose code must not run anywhere else. */
    private class Parts(
        val plugin: AnyStreamPlugin,
        val metadata: PluginMetadataProvider?,
        val metadataKinds: Set<TitleKind>,
        val subtitles: PluginSubtitleProvider?,
        val notifier: Notifier?,
        /** Null for all. */
        val events: Set<String>?,
        val tasks: List<Task>,
    ) {
        class Task(
            val id: String,
            val name: String,
            val description: String,
            val interval: Duration,
            val task: PluginTask,
        )
    }

    private val manifest = checkNotNull(file.manifest)

    /** For everything that isn't code of the plugin. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val start = TimeSource.Monotonic.markNow()
    private val logger = LoggerFactory.getLogger("plugin.${manifest.id}")

    /** How many events were dropped and not logged yet. */
    private val missed = AtomicInteger()
    private val events = Channel<ServerEvent>(MAX_WAITING_EVENTS, BufferOverflow.DROP_OLDEST) { missed.incrementAndGet() }

    val metadataProvider: MetadataProvider? =
        parts.metadata?.let { PluginMetadata(manifest.id, manifest.name, it, parts.metadataKinds, runner, http) }

    val subtitleProvider: SubtitleProvider? =
        parts.subtitles?.let { PluginSubtitles(manifest.id, manifest.name, it, runner) }

    val tasks: List<ScheduledTask> = parts.tasks.map { task ->
        ScheduledTask(
            id = "plugin.${manifest.id}.${task.id}",
            name = "${task.name} (${manifest.name})",
            description = task.description,
            findWait = { sinceLastStart -> sinceLastStart?.let { task.interval - it } ?: (FIRST_TASK_WAIT - start.elapsedNow()) },
        ) { runner.callAlways("Task '${task.name}'", TASK_TIMEOUT) { task.task.run() } }
    }

    val features: Set<PluginFeature> = setOfNotNull(
        PluginFeature.METADATA.takeIf { metadataProvider != null },
        PluginFeature.SUBTITLES.takeIf { subtitleProvider != null },
        PluginFeature.NOTIFICATIONS.takeIf { parts.notifier != null },
        PluginFeature.TASKS.takeIf { tasks.isNotEmpty() },
    )

    val lastFailure: PluginFailure? get() = runner.lastFailure

    init {
        tasks.forEach { scope.launch { it.run() } }
        parts.notifier?.let { notifier -> scope.launch { deliver(notifier) } }
    }

    private suspend fun deliver(notifier: Notifier) {
        for (event in events) {
            val count = missed.getAndSet(0)
            if (count > 0) logger.warn("The plugin '{}' is too slow and missed {} notifications", manifest.name, count)
            try {
                runner.call("Notification about ${event.type}") { notifier.send(event) }
            } catch (_: PluginException) {
                // Is already logged, and the next one may arrive.
            }
        }
    }

    fun wants(eventType: String): Boolean = parts.notifier != null && (parts.events == null || eventType in parts.events)

    /** Never waits for the plugin. */
    fun send(event: ServerEvent) {
        events.trySend(event)
    }

    suspend fun stop() {
        scope.cancel()
        try {
            runner.callAlways("Shutdown", STOP_TIMEOUT) { parts.plugin.stop() }
        } catch (_: PluginException) {
            // Is already logged, and it ends in any case.
        } finally {
            runner.close()
            classLoader.close()
        }
    }

    companion object {
        /** @throws PluginException when it doesn't start, nothing of it runs then. */
        suspend fun start(
            file: PluginFile,
            settings: Map<String, String>,
            dataPath: Path,
            http: HttpClient,
        ): RunningPlugin {
            val manifest = checkNotNull(file.manifest)
            val classLoader = PluginClassLoader(manifest.id, file.copy)
            val runner = PluginRunner(manifest.id, manifest.name, classLoader)
            val context = Context(settings, dataPath, runner.pluginScope, Log(manifest.id))
            var isStarted = false
            try {
                val parts = runner.callAlways("Startup", START_TIMEOUT) { startPlugin(manifest.main, classLoader, context) }
                return RunningPlugin(file, parts, runner, classLoader, http).also { isStarted = true }
            } finally {
                if (!isStarted) {
                    runner.close()
                    classLoader.close()
                }
            }
        }

        private suspend fun startPlugin(
            main: String,
            classLoader: ClassLoader,
            context: PluginContext,
        ): Parts {
            val instance = classLoader.loadClass(main).getDeclaredConstructor().newInstance()
            val plugin = checkNotNull(instance as? AnyStreamPlugin) { "$main doesn't extend AnyStreamPlugin" }
            plugin.start(context)
            val metadata = plugin.metadataProvider
            val notifier = plugin.notifier
            val tasks = plugin.tasks.map { task ->
                check(TASK_ID.matches(task.id)) { "The task ID '${task.id}' isn't valid" }
                Parts.Task(task.id, task.name, task.description, task.interval.coerceAtLeast(1.minutes), task)
            }
            check(tasks.distinctBy { it.id }.size == tasks.size) { "Several tasks have the same ID" }
            return Parts(
                plugin = plugin,
                metadata = metadata,
                metadataKinds = metadata?.kinds.orEmpty().toSet(),
                subtitles = plugin.subtitleProvider,
                notifier = notifier,
                events = notifier?.events?.toSet(),
                tasks = tasks,
            )
        }
    }

    private class Context(
        override val settings: Map<String, String>,
        override val dataPath: Path,
        override val scope: CoroutineScope,
        override val log: PluginLog,
    ) : PluginContext

    private class Log(
        id: String,
    ) : PluginLog {
        private val logger = LoggerFactory.getLogger("plugin.$id")

        override fun debug(message: String) = logger.debug(message)

        override fun info(message: String) = logger.info(message)

        override fun warn(
            message: String,
            cause: Throwable?,
        ) = logger.warn(message, cause)

        override fun error(
            message: String,
            cause: Throwable?,
        ) = logger.error(message, cause)
    }
}
