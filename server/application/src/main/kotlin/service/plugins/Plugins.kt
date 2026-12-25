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

import anystream.db.ServerPluginDao
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.json
import anystream.metadata.core.ChangingProviders
import anystream.metadata.core.api.MetadataProvider
import anystream.models.ServerPlugin
import anystream.models.api.PluginBody
import anystream.models.api.PluginInfo
import anystream.models.api.PluginSettingInfo
import anystream.models.api.PluginSettingType
import anystream.models.api.PluginsResponse
import anystream.models.api.WebhookEvent
import anystream.service.subtitles.SubtitleProvider
import anystream.service.tasks.ScheduledTask
import anystream.service.webhook.WebhookMessage
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.createDirectories

private const val MAX_SETTING_LENGTH = 10_000

/** Why a plugin can't be changed like that, in words for administrators. */
class PluginChangeException(
    override val message: String,
) : Exception(message)

/**
 * The plugins in the folder `plugins` of the data path. Only administrators of the computer can put them there, and
 * nothing of a plugin runs before an administrator of the server has enabled it. It can do everything then that the
 * server can: its own class loader and threads protect the server from mistakes, not from malice.
 */
@SingleIn(ServerScope::class)
@ContributesBinding(scope = ServerScope::class, binding = binding<ChangingProviders>())
@Inject
class Plugins(
    private val dao: ServerPluginDao,
    @param:Named(DATA_PATH)
    dataPath: Path,
    private val http: HttpClient,
) : ChangingProviders {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val folder = dataPath.resolve("plugins")
    private val pluginFiles = PluginFiles(folder)

    /** Everything below only changes with it, but can be read at any time. */
    private val lock = Mutex()

    @Volatile
    private var files: List<PluginFile> = emptyList()

    @Volatile
    private var folderProblem: String? = null

    /** By id, in a fixed order. */
    @Volatile
    private var running: Map<String, RunningPlugin> = emptyMap()

    /** Why enabled plugins didn't start, by id. */
    @Volatile
    private var startProblems: Map<String, String> = emptyMap()

    override fun findProviders(): List<MetadataProvider> = running.values.mapNotNull { it.metadataProvider }

    val subtitleProviders: List<SubtitleProvider> get() = running.values.mapNotNull { it.subtitleProvider }

    internal val tasks: List<ScheduledTask> get() = running.values.flatMap { it.tasks }

    internal fun wants(event: WebhookEvent): Boolean = running.values.any { it.wants(event.id) }

    /** Doesn't wait until the plugins have handled it. */
    internal fun send(message: WebhookMessage) {
        // Each gets its own, as a plugin could change it.
        running.values.filter { it.wants(message.event) }.forEach { it.send(message.toServerEvent()) }
    }

    /** Never fails, as the server also works without plugins. */
    suspend fun start() {
        try {
            reload()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("The plugins could not be started", e)
        }
    }

    suspend fun stop() =
        lock.withLock {
            val plugins = running.values
            running = emptyMap()
            try {
                coroutineScope { plugins.forEach { launch { it.stop() } } }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { pluginFiles.deleteCopies() }
            }
        }

    /** Looks for new, changed and removed files, and tries again what didn't start. */
    suspend fun reload(): PluginsResponse {
        lock.withLock {
            try {
                files = withContext(Dispatchers.IO) { pluginFiles.find(known = files) }
                folderProblem = null
            } catch (e: IOException) {
                // What runs doesn't need the folder.
                logger.warn("The plugins folder can't be read", e)
                folderProblem = "Couldn't read the folder: $e"
                return@withLock
            }
            val stored = dao.findAll().associateBy { it.id }
            startProblems = emptyMap()
            for ((id, plugin) in running) {
                if (findUsable(id) !== plugin.file || stored[id]?.isEnabled != true) end(id)
            }
            files.mapNotNull { it.manifest?.id }.distinct().forEach { id ->
                val file = findUsable(id)
                if (file != null && id !in running) stored[id]?.takeIf { it.isEnabled }?.let { start(file, it) }
            }
        }
        return find()
    }

    suspend fun find(): PluginsResponse {
        val stored = dao.findAll().associateBy { it.id }
        val files = files
        val ids = files.mapNotNull { it.manifest?.id }.toSet()
        val gone = stored.values.filter { it.isEnabled && it.id !in ids }.map { plugin ->
            PluginInfo(
                id = plugin.id,
                fileName = null,
                name = plugin.id,
                isEnabled = true,
                isUsable = false,
                problem = "The plugin's file is missing or can't be read. Turning the plugin off deletes its settings.",
            )
        }
        return PluginsResponse(
            folder = folder.toString(),
            plugins = (files.map { it.toInfo(stored[it.manifest?.id]) } + gone).sortedBy { it.name.lowercase() },
            problem = folderProblem,
        )
    }

    /**
     * Returns null when there is no such plugin.
     *
     * @throws PluginChangeException when nothing was changed.
     */
    suspend fun update(
        id: String,
        change: PluginBody,
    ): PluginInfo? {
        lock.withLock {
            val stored = dao.find(id)
            val manifest = files.firstOrNull { it.manifest?.id == id }?.manifest
            if (manifest == null) {
                if (stored == null) return null
                if (change.isEnabled) throw PluginChangeException("The plugin's file is missing.")
                dao.delete(id)
                return PluginInfo(id = id, fileName = null, name = id, isUsable = false)
            }
            val file = findUsable(id)
            if (change.isEnabled && file == null) throw PluginChangeException("This plugin can't be used.")
            val known = stored?.readSettings().orEmpty()
            // Without a clear file, it isn't clear either which settings the plugin has.
            val settings = if (file == null) known else manifest.merge(known, change.settings)
            if (change.isEnabled) {
                manifest.findMissing(settings)?.let { throw PluginChangeException("Enter \"${it.title}\" first.") }
            }
            val plugin = ServerPlugin(id = id, isEnabled = change.isEnabled, settings = json.encodeToString(settings))
            dao.save(plugin)
            if (change.isEnabled && stored?.isEnabled != true) logger.info("The plugin '{}' was enabled", id)
            end(id)
            if (file != null && change.isEnabled) start(file, plugin)
        }
        val current = files.firstOrNull { it.manifest?.id == id } ?: return null
        return current.toInfo(dao.find(id))
    }

    /** Of what administrators entered, only for settings that the plugin has. */
    private fun PluginManifest.merge(
        stored: Map<String, String>,
        changes: Map<String, String>,
    ): Map<String, String> =
        buildMap {
            for (setting in settings) {
                val changed = changes[setting.key]?.let { if (setting.knownType == PluginSettingType.SECRET) it else it.trim() }
                if (changed != null && (changed.length > MAX_SETTING_LENGTH || (changed.isNotEmpty() && !setting.accepts(changed)))) {
                    throw PluginChangeException("The value for \"${setting.title}\" isn't valid.")
                }
                (changed ?: stored[setting.key])?.takeIf { it.isNotEmpty() }?.let { put(setting.key, it) }
            }
        }

    /** Null when there is none, or when it isn't clear which one it is. */
    private fun findUsable(id: String): PluginFile? = files.filter { it.manifest?.id == id }.singleOrNull()?.takeIf { it.problem == null }

    /** Only with the [lock]. */
    private suspend fun start(
        file: PluginFile,
        plugin: ServerPlugin,
    ) {
        val manifest = checkNotNull(file.manifest)
        startProblems = startProblems - manifest.id
        try {
            val stored = plugin.readSettings()
            // A new version can need more.
            manifest.findMissing(stored)?.let { throw PluginException("Enter \"${it.title}\" in its settings.") }
            val dataPath = folder.resolve("data").resolve(manifest.id)
            withContext(Dispatchers.IO) { dataPath.createDirectories() }
            val started = RunningPlugin.start(file, manifest.settings.associate { it.key to it.valueOf(stored[it.key]) }, dataPath, http)
            running = (running + (manifest.id to started)).toSortedMap()
            logger.info("The plugin '{}' {} runs", manifest.name, manifest.version)
        } catch (e: PluginException) {
            startProblems = startProblems + (manifest.id to e.message)
        } catch (e: IOException) {
            logger.warn("The plugin '{}' could not be started", manifest.name, e)
            startProblems = startProblems + (manifest.id to "Couldn't start the plugin: $e")
        }
    }

    /** Only with the [lock]. */
    private suspend fun end(id: String) {
        startProblems = startProblems - id
        val plugin = running[id] ?: return
        // It gets nothing anymore while it ends.
        running = running - id
        plugin.stop()
    }

    private fun PluginFile.toInfo(stored: ServerPlugin?): PluginInfo {
        val manifest = manifest ?: return PluginInfo(id = null, fileName = name, name = name, isUsable = false, problem = problem)
        val others = files.filter { it.manifest?.id == manifest.id && it !== this }
        val fileProblem = problem ?: others.ifEmpty { null }?.let { found ->
            "Several files contain this plugin: ${found.joinToString { it.name }}. Delete all but one."
        }
        val runningPlugin = running[manifest.id]?.takeIf { it.file === this }
        val settings = stored?.readSettings().orEmpty()
        return PluginInfo(
            id = manifest.id,
            fileName = name,
            name = manifest.name,
            version = manifest.version,
            author = manifest.author,
            description = manifest.description,
            isEnabled = stored?.isEnabled == true,
            isUsable = fileProblem == null,
            isRunning = runningPlugin != null,
            features = runningPlugin?.features.orEmpty(),
            problem = fileProblem ?: startProblems[manifest.id],
            lastFailure = runningPlugin?.lastFailure,
            settings = manifest.settings.map { setting ->
                val value = setting.valueOf(settings[setting.key])
                PluginSettingInfo(
                    key = setting.key,
                    title = setting.title,
                    description = setting.description,
                    type = setting.knownType,
                    choices = setting.choices,
                    isRequired = setting.isRequired,
                    value = value.takeIf { setting.knownType != PluginSettingType.SECRET }.orEmpty(),
                    hasValue = value.isNotEmpty(),
                )
            },
        )
    }

    private fun ServerPlugin.readSettings(): Map<String, String> =
        try {
            json.decodeFromString<Map<String, String>>(settings)
        } catch (e: IllegalArgumentException) {
            logger.warn("The settings of the plugin '{}' can't be read", id, e)
            emptyMap()
        }
}
