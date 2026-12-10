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

import anystream.models.api.PluginSettingType
import anystream.plugin.api.PLUGIN_API_VERSION
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipFile

internal const val MANIFEST_PATH = "META-INF/anystream-plugin.json"
private const val MAX_MANIFEST_SIZE = 256 * 1024
private const val MAX_ID_LENGTH = 100
private const val MAX_NAME_LENGTH = 100

/** The dot keeps them apart from the providers of the server, whose ids are stored next to those of plugins. */
private val ID = Regex("[a-z0-9_]+([.-][a-z0-9_]+)*")
private val SETTING_KEY = Regex("[A-Za-z0-9_.-]{1,100}")

/** Newer plugins may have more fields, which must not hide that they need a newer server. */
private val manifestJson = Json { ignoreUnknownKeys = true }

/** Why a file can't be used as a plugin, in words for administrators. */
internal class InvalidPluginException(
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** What a plugin says about itself. It is read without running anything of the plugin, see `docs/development/plugins.md`. */
@Serializable
internal class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val apiVersion: Int,
    /** The class that extends [anystream.plugin.api.AnyStreamPlugin]. */
    val main: String,
    val description: String = "",
    val author: String? = null,
    val settings: List<PluginSetting> = emptyList(),
) {
    /** Null when it can be used. */
    fun findProblem(): String? {
        val wrongSetting = settings.firstOrNull { !it.isValid() }
        return when {
            id.length > MAX_ID_LENGTH || '.' !in id || !ID.matches(id) -> {
                "Its id is not valid. It has to look like org.example.plugin."
            }

            name.isBlank() || name.length > MAX_NAME_LENGTH || version.isBlank() -> {
                "Its name or version is missing or too long."
            }

            apiVersion > PLUGIN_API_VERSION -> {
                "It needs a newer version of AnyStream."
            }

            apiVersion < 1 -> {
                "Its version of the plugin interface doesn't exist."
            }

            wrongSetting != null -> {
                "Its setting ${wrongSetting.key} is not valid."
            }

            settings.distinctBy { it.key }.size != settings.size -> {
                "Several of its settings have the same key."
            }

            else -> {
                null
            }
        }
    }

    /** The first required setting without a value. */
    fun findMissing(stored: Map<String, String>): PluginSetting? =
        settings.firstOrNull { it.isRequired && it.valueOf(stored[it.key]).isBlank() }
}

@Serializable
internal class PluginSetting(
    val key: String,
    val title: String,
    val description: String = "",
    /** The name of a [PluginSettingType] in lower case. */
    val type: String = "text",
    val default: String = "",
    val choices: List<String> = emptyList(),
    val isRequired: Boolean = false,
) {
    val knownType: PluginSettingType? get() = PluginSettingType.entries.firstOrNull { it.name.lowercase() == type }

    fun isValid(): Boolean =
        SETTING_KEY.matches(key) && title.isNotBlank() && knownType != null &&
            (knownType != PluginSettingType.CHOICE || choices.isNotEmpty()) &&
            (default.isEmpty() || accepts(default))

    fun accepts(value: String): Boolean =
        when (knownType) {
            PluginSettingType.NUMBER -> value.toLongOrNull() != null
            PluginSettingType.SWITCH -> value == "true" || value == "false"
            PluginSettingType.CHOICE -> value in choices
            PluginSettingType.TEXT, PluginSettingType.SECRET -> true
            null -> false
        }

    /** The [stored] value, or the default when it is missing or from another version of the plugin. */
    fun valueOf(stored: String?): String = stored?.takeIf { it.isNotEmpty() && accepts(it) } ?: default
}

/** @throws InvalidPluginException when the [jar] isn't a plugin. */
internal fun readManifest(jar: Path): PluginManifest =
    try {
        // Not as a JarFile, which also fails because of wrong signatures.
        ZipFile(jar.toFile()).use { file ->
            val entry = file.getEntry(MANIFEST_PATH)
                ?: throw InvalidPluginException("It isn't a plugin of AnyStream, $MANIFEST_PATH is missing.")
            val content = file.getInputStream(entry).use { it.readNBytes(MAX_MANIFEST_SIZE + 1) }
            if (content.size > MAX_MANIFEST_SIZE) throw InvalidPluginException("Its manifest is too large.")
            manifestJson.decodeFromString<PluginManifest>(content.decodeToString())
        }
    } catch (e: SerializationException) {
        throw InvalidPluginException("Its manifest can't be read: ${e.message?.lineSequence()?.first()}", e)
    } catch (e: IOException) {
        throw InvalidPluginException("The file is damaged or not complete.", e)
    }
