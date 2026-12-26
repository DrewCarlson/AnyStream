/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.library.workers

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.metadata.core.episodeTitleKey
import anystream.metadata.core.episodeTitleKeys
import anystream.models.Metadata

/** How alike two titles are at least when they are the same with small differences in their spelling. */
private const val SAME_TITLE = 0.8
private const val CERTAIN_TITLE = 0.85

/** How much more alike a title has to be than any other. */
private const val TITLE_MARGIN = 0.1

/** Titles that share this much are probably translated differently. */
private const val SIMILAR_TITLE = 0.5

/** Shorter titles are often part of others by chance. */
private const val MIN_CONTAINED_LENGTH = 8

/** A single title this long, that isn't one of the [COMMON_TITLES], hardly appears in two shows. */
private const val DISTINCTIVE_LENGTH = 10
private val COMMON_TITLES = setOf(
    "seriesfinale",
    "seasonfinale",
    "seriespremiere",
    "christmasspecial",
    "thebeginning",
    "homecoming",
    "thanksgiving",
)

private val DIGITS = Regex("""\d+""")

/** What the name of a file tells about its episode. Files in the same [folder] are of the same season. */
internal data class NamedEpisode(
    val path: String,
    val folder: String,
    val episode: EpisodeFile,
    val title: String?,
)

/**
 * Finds the episodes of all [files] of a show at once. Databases divide shows into other seasons or have another order, so the
 * titles in the names of the files tell which numbers are different, also for files between them without a usable title.
 *
 * @param showTitles Aren't titles of episodes.
 */
internal class EpisodeOrder(
    files: List<NamedEpisode>,
    episodes: List<Metadata>,
    showTitles: List<String> = emptyList(),
) {
    private val found = HashMap<NamedEpisode, FoundEpisodes>()

    /** Whether the titles in the names show that it is this show and no other with a similar name. */
    val isShowConfirmed: Boolean

    /** Whether the titles or seasons of the files speak for another show. */
    val isShowContradicted: Boolean

    init {
        val ignored = showTitles.mapNotNull(::episodeTitleKey).toSet()
        val (specials, regular) = episodes.filter { it.index != null && it.parentIndex != null }.partition { it.parentIndex == 0 }
        val (specialFiles, regularFiles) = files.partition { it.episode.seasonNumber == 0 }
        // Specials often have the titles of regular episodes, and their numbers are different everywhere.
        val pools = listOf(EpisodePool(regularFiles, regular, ignored, false), EpisodePool(specialFiles, specials, ignored, true))
        pools.forEach { found += it.solve() }
        val titled = pools.flatMap { it.titles }.toSet()
        val known = pools.flatMap { it.knownTitles }.toSet()
        isShowConfirmed = if (known.size == 1) {
            titled.size == 1 && known.single().run { length >= DISTINCTIVE_LENGTH && this !in COMMON_TITLES }
        } else {
            known.isNotEmpty() && known.size * 2 >= titled.size
        }
        val seasons = regular.mapNotNull { it.parentIndex }.toSet()
        // Seasons named by their year are numbered from one elsewhere.
        val hasOtherSeasons = regularFiles.any { file -> file.episode.seasonNumber?.let { it in 1..<1000 && it !in seasons } == true }
        val hasOtherTitles = titled.size >= 3 && known.size * 4 < titled.size
        isShowContradicted = !isShowConfirmed && titled.size >= 2 && (hasOtherSeasons || hasOtherTitles)
    }

    operator fun get(file: NamedEpisode): FoundEpisodes? = found[file]
}

private class EpisodePool(
    files: List<NamedEpisode>,
    episodes: List<Metadata>,
    ignoredTitles: Set<String>,
    private val isSpecial: Boolean,
) {
    private class Entry(
        val metadata: Metadata,
        /** Counts through all seasons. */
        val position: Int,
        val title: TitleKey?,
    )

    private inner class File(
        val name: NamedEpisode,
        val title: TitleKey?,
        val numbered: FoundEpisodes?,
    ) {
        val group = name.folder to name.episode.seasonNumber
        val first: Int? = name.episode.run { episodeNumber ?: absoluteNumber }
        val last: Int? = name.episode.lastEpisodeNumber ?: first
        val number: Any = name.episode.copy(lastEpisodeNumber = null)
        val count = (last ?: 0) - (first ?: 0) + 1
        val numberedEntries: List<Entry>? = numbered?.episodes?.map { entriesById.getValue(it.id) }
        val titled: List<Entry>? by lazy { findByTitle(this) }
    }

    private enum class Evidence { NUMBER, OTHER_TITLE, POSITION, OFFSET, SIMILAR_TITLE, TITLE, NUMBER_AND_TITLE }

    private inner class Match(
        val entries: List<Entry>,
        val evidence: Evidence,
        val isCertain: Boolean,
    ) {
        val hasTitle: Boolean get() = evidence >= Evidence.SIMILAR_TITLE
        val positions: IntRange get() = entries.first().position..entries.last().position
    }

    /** A file whose title tells its episode, and how far its numbers are away from the positions in the show. */
    private inner class Anchor(
        file: File,
        val match: Match,
    ) {
        val first = file.first!!
        val last = file.last!!
        val position = match.positions.first
        val offsetBefore = match.positions.first - first
        val offsetBehind = match.positions.last - last
    }

    private val entries = episodes
        .sortedWith(compareBy(Metadata::parentIndex, Metadata::index))
        .mapIndexed { position, episode -> Entry(episode, position, episodeTitleKey(episode.title)?.let(::TitleKey)) }
    private val entriesById = entries.associateBy { it.metadata.id }
    private val entriesByTitle = entries.filter { it.title != null }.groupBy { it.title!!.text }
    private val files = files.map { file ->
        val title = episodeTitleKey(file.title)?.takeUnless { it in ignoredTitles }?.let(::TitleKey)
        File(file, title, episodes.findEpisodes(file.episode))
    }

    /** Several files can be the same episode, but one title can't be the one of two numbers. */
    private val numbersOfTitles = this.files
        .filter { it.title != null }
        .groupBy({ it.title!!.text }, { it.number })
        .mapValues { it.value.toSet().size }

    private val matches = LinkedHashMap<File, Match>()

    val titles: List<String> = this.files.mapNotNull { it.title?.text }
    val knownTitles: List<String>
        get() = matches.filter { (_, match) -> match.evidence >= Evidence.TITLE }.keys.mapNotNull { it.title?.text }

    fun solve(): Map<NamedEpisode, FoundEpisodes> {
        val titled = files.mapNotNull { file -> matchByTitle(file)?.let { file to it } }.toMap()
        // Only a few of the titles would fit when it is the wrong show or another language.
        val isTrusted = titled.size >= MIN_TITLES || titled.size * 4 >= titles.size
        val names = titles.toSet()
        val isOtherShow = names.size >= MIN_OTHER_TITLES && titled.keys
            .mapNotNull { it.title?.text }
            .toSet()
            .size * 10 < names.size
        files.groupBy { it.group }.values.forEach { solveGroup(it, titled, isTrusted, isOtherShow) }
        val claims = matches.entries
            .flatMap { (file, match) -> match.entries.map { it.position to file.number } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet().size }
        return matches.entries.associate { (file, match) ->
            val isClaimedTwice = match.evidence != Evidence.NUMBER_AND_TITLE && match.entries.any { claims.getValue(it.position) > 1 }
            val isCertain = match.isCertain && !isClaimedTwice
            file.name to FoundEpisodes(
                episodes = match.entries.map { it.metadata },
                isCertain = isCertain,
                isByTitle = match.evidence >= Evidence.OFFSET,
                hasSameTitle = match.evidence == Evidence.TITLE && !isClaimedTwice,
                canBeOutdated = when (match.evidence) {
                    Evidence.NUMBER, Evidence.NUMBER_AND_TITLE -> match.entries.size < file.count
                    Evidence.POSITION, Evidence.OFFSET -> !isCertain
                    else -> false
                },
            )
        }
    }

    private fun matchByTitle(file: File): Match? {
        val title = file.title ?: return null
        val numbered = file.numberedEntries
        val titled = file.titled
        if (numbered != null) {
            val isSame = titled == numbered || (titled != null && titled.size == 1 && titled.single() in numbered)
            if (isSame || (titled == null && numbered.any { it.title != null && it.title.similarityTo(title) >= SAME_TITLE })) {
                // Two episodes in the name can be a single one elsewhere, which then has the whole title.
                val isComplete = numbered.size == file.count || (numbered.size == 1 && titled == numbered)
                return Match(numbered, Evidence.NUMBER_AND_TITLE, isCertain = isComplete)
            }
        }
        return titled?.let { Match(it, Evidence.TITLE, isCertain = true) }
    }

    private fun findByTitle(file: File): List<Entry>? {
        val title = file.title ?: return null
        if (numbersOfTitles.getValue(title.text) > 1) return null
        val exact = entriesByTitle[title.text]
        if (exact != null) return exact.takeIf { it.size == 1 }
        return episodeTitleKeys(file.name.title).firstNotNullOfOrNull { keys ->
            val found = keys.map { entriesByTitle[it]?.singleOrNull() ?: return@firstNotNullOfOrNull null }
            found.takeIf { it.zipWithNext().all { (a, b) -> b.position == a.position + 1 } }
        }
    }

    private fun solveGroup(
        group: List<File>,
        titled: Map<File, Match>,
        isShowTrusted: Boolean,
        isOtherShow: Boolean,
    ) {
        val found = group.mapNotNull { file -> titled[file]?.let { file to it } }
        val titleCount = group.count { it.title != null }
        val moved = found.count { (_, match) -> match.evidence == Evidence.TITLE }
        val isReordered = moved >= MIN_ANCHORS && moved * 2 > found.size - moved
        val isTrusted = isShowTrusted &&
            (found.size * 3 >= titleCount || titleCount < MIN_ANCHORS || (found.size >= MIN_ANCHORS && found.anchors().isAscending()))

        for ((file, match) in found) {
            val numbered = file.numberedEntries
            matches[file] = when {
                match.evidence == Evidence.NUMBER_AND_TITLE -> match
                numbered == null || isSpecial || isReordered || isSwapped(file, match, found) -> match.copyWith(isTrusted)
                else -> Match(numbered, Evidence.OTHER_TITLE, isCertain = false)
            }
        }
        val open = group.filter { it !in matches && (it.numberedEntries == null || isReordered) }
        val claimed = matches.values
            .filter { it.hasTitle }
            .flatMap { it.entries }
            .map { it.position }
            .toMutableSet()
        open.forEach { file -> matchSimilarTitle(file, claimed, isTrusted) }
        if (!isSpecial) {
            val anchors = group.mapNotNull { file -> matches[file]?.takeIf { it.hasTitle }?.let { file to it } }.anchors()
            open.filter { it !in matches }.forEach { file -> matchBetween(file, anchors, claimed, isTrusted) }
            matchContinuedSeason(group, claimed)
        }
        for (file in group) {
            val numbered = file.numbered
            if (file in matches || numbered == null) continue
            val numberedEntries = file.numberedEntries!!
            val hasOtherTitle = isSpecial && file.title != null && numberedEntries.any { it.title != null }
            // The numbers of the others were wrong too.
            val isDoubtful = isOtherShow || (isReordered && !file.isSimilarTo(numberedEntries))
            matches[file] = Match(numberedEntries, Evidence.NUMBER, numbered.isCertain && !hasOtherTitle && !isDoubtful)
        }
    }

    private fun File.isSimilarTo(entries: List<Entry>): Boolean =
        title != null && entries.any { it.title != null && it.title.similarityTo(title) >= SIMILAR_TITLE }

    private fun Match.copyWith(isCertain: Boolean) = Match(entries, evidence, isCertain)

    /** Whether another file has the number of the episode with the title of [file], and the other way around. */
    private fun isSwapped(
        file: File,
        match: Match,
        others: List<Pair<File, Match>>,
    ): Boolean {
        val numbered = file.numberedEntries.orEmpty()
        val moved = others.filter { (other, found) -> other != file && found.evidence == Evidence.TITLE }
        return moved.any { (_, found) -> found.entries.any { it in numbered } } &&
            moved.any { (other, _) -> other.numberedEntries.orEmpty().any { it in match.entries } }
    }

    private fun matchSimilarTitle(
        file: File,
        claimed: MutableSet<Int>,
        isTrusted: Boolean,
    ) {
        val title = file.title?.takeIf { numbersOfTitles.getValue(it.text) == 1 } ?: return
        var best: Entry? = null
        var bestSimilarity = 0.0
        var nextSimilarity = 0.0
        for (entry in entries) {
            if (entry.title == null || entry.position in claimed || !title.canBeSameAs(entry.title)) continue
            val similarity = title.similarityTo(entry.title)
            if (similarity > bestSimilarity) {
                nextSimilarity = bestSimilarity
                bestSimilarity = similarity
                best = entry
            } else if (similarity > nextSimilarity) {
                nextSimilarity = similarity
            }
        }
        if (best == null || bestSimilarity < SAME_TITLE || bestSimilarity - nextSimilarity < TITLE_MARGIN) return
        matches[file] = Match(listOf(best), Evidence.SIMILAR_TITLE, isTrusted && bestSimilarity >= CERTAIN_TITLE)
        claimed += best.position
    }

    /** The numbers of files between two with known titles go on like theirs. */
    private fun matchBetween(
        file: File,
        anchors: List<Anchor>,
        claimed: Set<Int>,
        isTrusted: Boolean,
    ) {
        val first = file.first ?: return
        val last = file.last ?: return
        val before = anchors.lastOrNull { it.last < first }
        val behind = anchors.firstOrNull { it.first > last }
        val isBetween = before != null && behind != null && before.offsetBehind == behind.offsetBefore
        val hasSingleOffset = anchors.size >= MIN_ANCHORS && anchors.flatMap { listOf(it.offsetBefore, it.offsetBehind) }.toSet().size == 1
        val isAtEdge = (before == null) != (behind == null) && hasSingleOffset
        if (!isBetween && !isAtEdge) return
        val offset = before?.offsetBehind ?: behind!!.offsetBefore
        val positions = first + offset..last + offset
        if (positions.first < 0 || positions.last > entries.lastIndex || positions.any { it in claimed }) return

        val found = entries.slice(positions)
        val isSimilar = file.isSimilarTo(found)
        if (!isBetween) {
            // Behind the last episode of a season follows one that isn't known yet, and not the next season.
            val match = (before ?: behind!!).match
            val season = (if (before == null) match.entries.first() else match.entries.last()).metadata.parentIndex
            val isOtherSeason = found.any { it.metadata.parentIndex != season }
            if (isOtherSeason && (match.evidence == Evidence.NUMBER_AND_TITLE || !isSimilar)) return
        }
        val isAdjacent = isBetween && first - before!!.last == 1 && behind!!.first - last == 1
        val hasNoTitle = file.title == null || found.all { it.title == null }
        val isOrdered = anchors.size >= MIN_ANCHORS && anchors.isAscending()
        val isCertain = isTrusted && (isSimilar || isAdjacent || (isBetween && (hasNoTitle || isOrdered)))
        matches[file] = Match(found, Evidence.OFFSET, isCertain)
    }

    /** The numbers of a season can go on from the one before, while those of the files start again. */
    private fun matchContinuedSeason(
        group: List<File>,
        claimed: Set<Int>,
    ) {
        val number = group
            .first()
            .name.episode.seasonNumber ?: return
        val season = entries.filter { it.metadata.parentIndex == number }
        val start = season.firstOrNull()?.metadata?.index ?: return
        if (start <= 1 || season.last().metadata.index!! - start != season.size - 1) return
        val isOtherOrder = group.any { file ->
            val match = matches[file]
            val expected = season.first().position + (file.first ?: 0) - 1
            match != null && match.evidence != Evidence.OTHER_TITLE && match.positions.first != expected
        }
        if (isOtherOrder) return
        for (file in group) {
            val first = file.first ?: continue
            val last = file.last ?: continue
            if (file in matches || file.numberedEntries != null || first < 1 || last > season.size) continue
            val found = season.subList(first - 1, last)
            if (found.none { it.position in claimed }) matches[file] = Match(found, Evidence.POSITION, isCertain = false)
        }
    }

    private fun List<Pair<File, Match>>.anchors(): List<Anchor> =
        filter { (file, _) -> file.first != null }.map { (file, match) -> Anchor(file, match) }.sortedBy { it.first }

    private fun List<Anchor>.isAscending(): Boolean = zipWithNext().all { (a, b) -> a.first == b.first || a.position < b.position }

    private companion object {
        const val MIN_ANCHORS = 3
        const val MIN_TITLES = 10

        /** Fewer unknown titles can just be translated or spelled differently. */
        const val MIN_OTHER_TITLES = 5
    }
}

/** The key of a title, prepared to be compared with those of all episodes. */
private class TitleKey(
    val text: String,
) {
    private val letters = text.toCharArray().apply { sort() }
    private val digits = DIGITS.findAll(text).map { it.value }.toList()

    /** Quickly rules out most titles that aren't similar. */
    fun canBeSameAs(other: TitleKey): Boolean =
        text in other.text || other.text in text ||
            countCommonLetters(other) >= SAME_TITLE * maxOf(text.length, other.text.length)

    /** From 0 to 1. Titles with other numbers are never the same. */
    fun similarityTo(other: TitleKey): Double {
        if (text == other.text) return 1.0
        val shorter = if (text.length < other.text.length) text else other.text
        val longer = if (shorter === text) other.text else text
        val hasSameNumbers = digits == other.digits
        if (shorter.length >= MIN_CONTAINED_LENGTH && shorter in longer && hasSameNumbers) return 0.9
        if (shorter.length < 0.6 * longer.length) return 0.0
        val similarity = 1 - distance(shorter, longer) / longer.length.toDouble()
        return if (hasSameNumbers) similarity else minOf(similarity, 0.7)
    }

    private fun countCommonLetters(other: TitleKey): Int {
        var count = 0
        var index = 0
        var otherIndex = 0
        while (index < letters.size && otherIndex < other.letters.size) {
            val order = letters[index].compareTo(other.letters[otherIndex])
            if (order == 0) count++
            if (order <= 0) index++
            if (order >= 0) otherIndex++
        }
        return count
    }

    /** The number of letters to add, remove or replace. */
    private fun distance(
        a: String,
        b: String,
    ): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (row in a.indices) {
            current[0] = row + 1
            for (column in b.indices) {
                val replaced = previous[column] + if (a[row] == b[column]) 0 else 1
                current[column + 1] = minOf(replaced, previous[column + 1] + 1, current[column] + 1)
            }
            previous = current.also { current = previous }
        }
        return previous[b.length]
    }
}
