/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.metadata.core.networkKey
import anystream.models.api.ChannelCatalog
import anystream.models.api.ChannelTemplate
import java.util.UUID
import kotlin.math.absoluteValue

private val palette = listOf("#893053", "#285479", "#1e665b", "#75368a", "#964121", "#344881", "#356136")

private fun ChannelTemplate.branded(): ChannelTemplate {
    if (initials.isNotBlank()) return this
    val words = name.split(' ', '-', '/').filter { it.firstOrNull()?.isLetterOrDigit() == true }
    val letters = when {
        words.size >= 2 -> words.take(3).joinToString("") { it.take(1) }
        else -> name.take(2)
    }
    return copy(initials = letters.uppercase(), color = palette[(id.hashCode() % palette.size).absoluteValue])
}

/** Count distinct titles once per facet. Hundreds of cast and studio rules must not rescan every episode. */
internal fun discoverChannels(
    source: ChannelCatalog,
    programs: List<Program>,
    saved: Set<String> = emptySet(),
): Map<ChannelTemplate, Int> {
    val eligible = programs.filter { it.season != 0 }
    val titles = eligible.distinctBy { it.titleId }
    val rules = source.templates.filter { it.minimumRuleVersion <= 2 }
    val networks = rules.filter { it.networks.size == 1 }.associateBy { it.networks.single() }

    // Networks of several countries can have the same name. Only the id tells which one it is.
    val networksByName = networks.values
        .groupBy { networkKey(it.name) }
        .filterValues { it.size == 1 }
        .mapValues { it.value.single() }
    val result = linkedMapOf<ChannelTemplate, Int>()
    val counts = mutableMapOf<String, Int>()
    val labels = mutableMapOf<String, String>()
    val pairs = mutableMapOf<Pair<String, String>, Int>()

    // The shows that only have the name of their network, by its key.
    val unidentified = mutableMapOf<String, Int>()

    for (title in titles) {
        for ((key, label) in title.facets) {
            if (key.startsWith("keyword:") || key.startsWith("kind:")) continue
            counts[key] = counts.getOrDefault(key, 0) + 1
            labels.putIfAbsent(key, label)
            if (key.startsWith(NETWORK_NAME) && title.facets.hasOnlyNetworkName(label)) {
                unidentified.merge(key.removePrefix(NETWORK_NAME), 1, Int::plus)
            }
        }
        val periods = title.facets.keys.filter { it.startsWith("decade:") || it.startsWith("language:") }
        for (genre in title.facets.keys.filter { it.startsWith("genre:") }) {
            for (period in periods) {
                val pair = period to genre
                pairs[pair] = pairs.getOrDefault(pair, 0) + 1
            }
        }
    }

    // Animation in Japanese is what the anime templates are for.
    val existing = mutableSetOf(setOf("language:ja", "genre:animation"))
    for (rule in rules) {
        if (rule.networks.size == 1) continue
        val count = when (rule.id) {
            "one-show" -> {
                titles.count { !it.movie }
            }

            else -> {
                eligible
                    .asSequence()
                    .filter { it.matches(rule) }
                    .map { it.titleId }
                    .distinct()
                    .count()
            }
        }
        if (count > 0 || rule.id in saved) result[rule.branded()] = count
        if (rule.allOf.isNotEmpty()) existing.add(rule.allOf)
        if (rule.genres.size == 1 && rule.maxMinutes == null && rule.yearFrom == null &&
            rule.yearTo == null && rule.maxAge == null && rule.continuous
        ) {
            existing.add(setOf("genre:${rule.genres.single().lowercase()}"))
        }
    }

    fun suggest(
        name: String,
        category: String,
        keys: Set<String>,
        count: Int,
        threshold: Int = 2,
        formats: Set<String> = setOf("Shows", "Movies"),
    ) {
        if (keys in existing || name.isBlank() || name.length > 100) return
        val id = "local-" + UUID.nameUUIDFromBytes(keys.sorted().joinToString("\u0000").toByteArray())
        if (count < threshold && id !in saved) return
        val rule = ChannelTemplate(id, name, formats = formats, allOf = keys, minimumRuleVersion = 2, category = category)
        result[rule.branded()] = count
    }

    fun findNetwork(key: String): ChannelTemplate {
        val id = key.removePrefix(NETWORK_ID).toInt()
        return networks[id] ?: ChannelTemplate("network-$id", labels.getValue(key), networks = setOf(id), formats = setOf("Shows"))
    }
    val identified = counts.keys
        .filter { it.startsWith(NETWORK_ID) }
        .map { networkKey(findNetwork(it).name) }
        .toSet()

    for ((key, count) in counts) {
        val label = labels.getValue(key)
        val keys = setOf(key)
        when (key.substringBefore(':')) {
            "network" -> {
                val rule = findNetwork(key)
                result[rule.copy(category = "Networks").branded()] = count + (unidentified[networkKey(rule.name)] ?: 0)
            }

            "network-name" -> {
                val name = key.removePrefix(NETWORK_NAME)
                val rule = networksByName[name]
                when {
                    // All of these shows are on a card with an id, which can have another name by now.
                    name in identified || name !in unidentified -> Unit

                    rule != null -> result[rule.copy(category = "Networks").branded()] = unidentified.getValue(name)

                    else -> suggest(label, "Networks", keys, count, 1, setOf("Shows"))
                }
            }

            "studio" -> {
                suggest(label, "Studios", keys, count)
            }

            "actor" -> {
                suggest("Starring $label", "People", keys, count, 3)
            }

            "director" -> {
                suggest("Directed by $label", "People", keys, count)
            }

            "creator" -> {
                suggest("Created by $label", "People", keys, count)
            }

            "franchise" -> {
                suggest(label, "Franchises", keys, count)
            }

            "country" -> {
                suggest(label, "Countries", keys, count)
            }

            "language" -> {
                suggest("$label language", "Languages", keys, count)
            }

            "decade" -> {
                suggest(label, "Decades", keys, count)
            }

            "genre" -> {
                suggest(label, "Genres", keys, count, 1)
            }

            "theme" -> {
                suggest(label, "Themes", keys, count, 1)
            }
        }
    }
    for ((pair, count) in pairs) {
        val (period, genre) = pair
        val category = if (period.startsWith("decade:")) "Decades" else "Languages"
        suggest("${labels.getValue(period)} ${labels.getValue(genre)}", category, setOf(period, genre), count, 3)
    }
    return result
}
