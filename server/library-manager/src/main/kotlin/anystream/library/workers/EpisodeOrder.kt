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
import anystream.models.MetadataId
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** How alike two titles are at least when they are the same with small differences in their spelling. */
private const val SAME_TITLE = 0.8
private const val CERTAIN_TITLE = 0.85

/** How much more alike a title has to be than any other. */
private const val TITLE_MARGIN = 0.1

/** The share of common words of titles that only differ in a few small ones. */
private const val SAME_WORDS = 0.6

/** Titles that share this much are probably translated differently. */
private const val SIMILAR_TITLE = 0.5

/** Shorter titles are often part of others by chance. */
private const val MIN_CONTAINED_LENGTH = 8

/** A title that is only a smaller part of another one is a different one without further evidence. */
private const val CONTAINED_SHARE = 0.75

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

/** Whether [this] key of a title is enough to tell the show. */
internal fun String.isDistinctiveTitle(): Boolean = length >= DISTINCTIVE_LENGTH && this !in COMMON_TITLES

private val DIGITS = Regex("""\d+""")
private const val FIRST_YEAR = 1900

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
 * @param otherTitles Of episodes, which files can also have.
 */
internal class EpisodeOrder(
    files: List<NamedEpisode>,
    episodes: List<Metadata>,
    showTitles: List<String> = emptyList(),
    otherTitles: Map<MetadataId, String> = emptyMap(),
) {
    private val found = HashMap<NamedEpisode, FoundEpisodes>()

    /** Whether the titles in the names show that it is this show and no other with a similar name. */
    val isShowConfirmed: Boolean

    /** Whether the titles or seasons of the files speak for another show. */
    val isShowContradicted: Boolean

    private val confirmedGroups: Set<Any>
    private val foreignGroups: Set<Any>

    init {
        val ignored = showTitles.mapNotNull(::episodeTitleKey).toSet()
        val (specials, regular) = episodes.filter { it.index != null && it.parentIndex != null }.partition { it.parentIndex == 0 }
        val (specialFiles, regularFiles) = files.partition { it.episode.seasonNumber == 0 }
        // Specials often have the titles of regular episodes, and their numbers are different everywhere.
        val specialPool = EpisodePool(specialFiles, specials, ignored, true, otherTitles)
        val regularPool = EpisodePool(regularFiles, regular, ignored, false, otherTitles, others = specialPool)
        val pools = listOf(specialPool, regularPool)
        pools.forEach { found += it.solve() }
        val titled = pools.flatMap { it.titles }.toSet()
        val known = pools.flatMap { it.knownTitles }.toSet()
        confirmedGroups = pools.flatMap { it.confirmedGroups }.toSet()
        foreignGroups = regularPool.foreignGroups
        isShowConfirmed = if (known.size == 1) {
            titled.size == 1 && known.single().isDistinctiveTitle()
        } else {
            known.isNotEmpty() && known.size * 2 >= titled.size
        }
        val seasons = regular.mapNotNull { it.parentIndex }.toSet()
        // Seasons named by their year are numbered from one elsewhere.
        val hasOtherSeasons = regularFiles.any { file -> file.episode.seasonNumber?.let { it in 1..<1000 && it !in seasons } == true }
        val hasOtherTitles = regularPool.hasRealTitles && titled.size >= 3 && known.size * 4 < titled.size
        isShowContradicted = !isShowConfirmed && titled.size >= 2 && (hasOtherSeasons || hasOtherTitles)
    }

    operator fun get(file: NamedEpisode): FoundEpisodes? = found[file]

    /** Whether the titles show that [file] belongs to this show, those of its own season are enough. */
    fun isConfirmed(file: NamedEpisode): Boolean = isShowConfirmed || file.group in confirmedGroups

    /** Whether nothing in the season of [file] fits, while other seasons do. It can be a show of its own elsewhere. */
    fun isForeign(file: NamedEpisode): Boolean = file.group in foreignGroups
}

private val NamedEpisode.group: Any get() = folder to episode.seasonNumber

private val NUMERAL = Regex("[IVXLC]+")

private class EpisodePool(
    files: List<NamedEpisode>,
    episodes: List<Metadata>,
    ignoredTitles: Set<String>,
    private val isSpecial: Boolean,
    otherTitles: Map<MetadataId, String>,
    /** Where files are looked up whose number is missing here. */
    private val others: EpisodePool? = null,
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
        val group = name.group
        val first: Int? = name.episode.run { episodeNumber ?: absoluteNumber }
        val last: Int? = name.episode.lastEpisodeNumber ?: first
        val number: Any = name.episode.copy(lastEpisodeNumber = null)
        val count = (last ?: 0) - (first ?: 0) + 1
        val numberedEntries: List<Entry>? = numbered?.episodes?.map { entriesById.getValue(it.id) }
        val titled: List<Entry>? by lazy { findByTitle(this) }
        val hasDistinctiveTitle = title?.text?.isDistinctiveTitle() == true
        val similarities: Map<Int, Double> by lazy { words.compare(name.title) }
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
    private val entriesByTitle = entries
        .flatMap { entry -> setOfNotNull(entry.title?.text, episodeTitleKey(otherTitles[entry.metadata.id])).map { it to entry } }
        .groupBy({ it.first }, { it.second })

    /** By titles like "Show: The Trial" without the name of the show. */
    private val entriesByShortTitle = entries
        .filter { it.title != null }
        .groupBy { entry -> ignoredTitles.firstNotNullOfOrNull { entry.title!!.text.withoutStart(it) } }
    private val words by lazy { TitleWords(entries.map { it.metadata.title }) }
    private val files = files.map { file ->
        val title = episodeTitleKey(file.title)?.takeUnless { it in ignoredTitles }?.let(::TitleKey)
        File(file, title, episodes.findEpisodes(file.episode))
    }

    /** Several files can be the same episode, but one title can't be the one of two numbers. */
    private val numbersOfTitles = this.files
        .filter { it.title != null }
        .groupBy({ it.title!!.text }, { it.number })
        .mapValues { it.value.toSet().size }

    /** Titles like "XIV" can't contradict those of the files. */
    val hasRealTitles: Boolean = entries.count { it.title != null && !NUMERAL.matches(it.metadata.title.orEmpty()) } * 2 >= entries.size

    private val matches = LinkedHashMap<File, Match>()

    /** Files whose title fits, also when it was translated differently. */
    private val known = HashSet<File>()

    val titles: List<String> = this.files.mapNotNull { it.title?.text }
    val knownTitles: List<String> get() = known.mapNotNull { it.title?.text }

    val confirmedGroups: Set<Any>
        get() = titlesByGroup { titles, known -> known >= MIN_ANCHORS && known * 2 >= titles }

    val foreignGroups: Set<Any>
        get() = if (known.isEmpty()) emptySet() else titlesByGroup { titles, known -> titles >= MIN_OTHER_TITLES && known * 10 < titles }

    private fun titlesByGroup(isIncluded: (titles: Int, known: Int) -> Boolean): Set<Any> =
        files
            .filter { it.title != null }
            .groupBy { it.group }
            .filterValues { group ->
                isIncluded(
                    group.map { it.title!!.text }.toSet().size,
                    group
                        .filter { it in known }
                        .map { it.title!!.text }
                        .toSet()
                        .size,
                )
            }.keys

    fun solve(): Map<NamedEpisode, FoundEpisodes> {
        val titled = files.mapNotNull { file -> matchByTitle(file)?.let { file to it } }.toMap()
        // Only a few of the titles would fit when it is the wrong show or another language.
        val isTrusted = titled.size >= MIN_TITLES || titled.size * 4 >= titles.size
        val names = titles.toSet()
        val isOtherShow = hasRealTitles && names.size >= MIN_OTHER_TITLES && titled.keys
            .mapNotNull { it.title?.text }
            .toSet()
            .size * 10 < names.size
        files.groupBy { it.group }.values.forEach { solveGroup(it, titled, isTrusted, isOtherShow) }
        matches.forEach { (file, match) -> if (match.evidence >= Evidence.TITLE) known += file }
        val claims = matches.entries.countClaims()
        // Another season of these files that has nothing in common with this show doesn't count.
        val foreign = titlesByGroup { titles, known -> titles >= MIN_ANCHORS && known == 0 }
        val ownClaims = matches.entries
            .filter { (file, match) -> match.evidence != Evidence.NUMBER || file.group !in foreign }
            .countClaims()
        val confirmed = confirmedGroups
        val titleClaims = matches.entries.filter { it.value.hasTitle }.countClaims()
        val elsewhere = findElsewhere()
        known += elsewhere.keys
        val found = elsewhere.entries.associate { (file, entry) ->
            file.name to FoundEpisodes(listOf(entry), isCertain = true, isByTitle = true, hasSameTitle = true)
        }
        return found + matches.entries.associate { (file, match) ->
            // Only a number says less than a title.
            val others = when {
                match.hasTitle -> titleClaims
                file.group in confirmed -> ownClaims
                else -> claims
            }
            val isClaimedTwice = match.evidence != Evidence.NUMBER_AND_TITLE && match.entries.any { others.getValue(it.position) > 1 }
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

    private fun Collection<Map.Entry<File, Match>>.countClaims(): Map<Int, Int> =
        flatMap { (file, match) -> match.entries.map { it.position to file.number } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet().size }

    /** The special episodes of files whose number is missing in the seasons. */
    private fun findElsewhere(): Map<File, Metadata> {
        val pool = others ?: return emptyMap()
        val found = files.filter { it !in matches }.mapNotNull { file -> pool.findOther(file.name)?.let { file to it } }.toMap()
        val isTrusted = known.size + found.size >= MIN_ANCHORS
        return found.filterKeys { isTrusted || it.hasDistinctiveTitle }
    }

    /** The episode with the title of a [file] from another pool, for which there is no file here. */
    private fun findOther(file: NamedEpisode): Metadata? {
        val key = episodeTitleKey(file.title) ?: return null
        val entry = (entriesByTitle[key] ?: entriesByShortTitle[key])?.singleOrNull() ?: return null
        return entry.metadata.takeIf { matches.values.none { entry in it.entries } }
    }

    private fun matchByTitle(file: File): Match? {
        val titled = file.titled
        val title = file.title ?: return titled?.let { Match(it, Evidence.TITLE, isCertain = true) }
        val numbered = file.numberedEntries
        if (numbered != null) {
            val isSame = titled == numbered || (titled != null && titled.size == 1 && titled.single() in numbered)
            if (isSame || (titled == null && numbered.any { it.hasTitleOf(file, title) })) {
                // Two episodes in the name can be a single one elsewhere, which then has the whole title.
                val isComplete = numbered.map { it.metadata.index }.distinct().size == file.count ||
                    (numbered.size == 1 && (titled == numbered || numbered.single().isWhole(title)))
                return Match(numbered, Evidence.NUMBER_AND_TITLE, isCertain = isComplete)
            }
        }
        return titled?.let { Match(it, Evidence.TITLE, isCertain = true) }
    }

    /** Whether the number is right, so that the titles can differ more. */
    private fun Entry.hasTitleOf(
        file: File,
        key: TitleKey,
    ): Boolean {
        if (title == null) return false
        // The name of the part comes first in "Night 1 - Brothers in Arms".
        val end = file.name.title
            ?.substringAfterLast(" - ", "")
            ?.let(::episodeTitleKey)
            ?.let(::TitleKey)
        return title.similarityTo(key) >= SAME_TITLE || (end != null && title.similarityTo(end) >= SAME_TITLE) || isWhole(key) ||
            (file.similarities[position] ?: 0.0) >= SAME_WORDS
    }

    /** Whether this episode has all parts of [title], like "The Trial (1) / The Trial (2)" and "The Trial, Parts One and Two". */
    private fun Entry.isWhole(title: TitleKey): Boolean =
        episodeTitleKeys(metadata.title).any { parts -> parts.all { it.trimEnd(Char::isDigit) == title.text } }

    private fun findByTitle(file: File): List<Entry>? {
        val title = file.title ?: return findByNumericTitle(file)
        if (numbersOfTitles.getValue(title.text) > 1) return null
        val exact = entriesByTitle[title.text] ?: entriesByShortTitle[title.text]
        if (exact != null) return exact.takeIf { it.size == 1 }
        return episodeTitleKeys(file.name.title).firstNotNullOfOrNull { keys ->
            val found = keys.map { entriesByTitle[it]?.singleOrNull() ?: return@firstNotNullOfOrNull null }
            found.takeIf { it.zipWithNext().all { (a, b) -> b.position == a.position + 1 } }
        }
    }

    /** There are episodes called "42", but "S01E05 - 5" only repeats the number. */
    private fun findByNumericTitle(file: File): List<Entry>? {
        val title = file.name.title?.takeIf { it.length > 1 && it.all(Char::isDigit) } ?: return null
        if (title.toIntOrNull() in setOf(file.first, file.last, null)) return null
        return entries.filter { it.metadata.title == title }.takeIf { it.size == 1 }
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
                isShowTrusted && titled.size >= MIN_ANCHORS && isMoved(file, match, titled) -> match
                else -> Match(numbered, Evidence.OTHER_TITLE, isCertain = false)
            }
        }
        val claimed = matches.values
            .filter { it.hasTitle }
            .flatMap { it.entries }
            .map { it.position }
            .toMutableSet()
        if (!isSpecial) matchAligned(group, claimed)
        val open = group.filter { it !in matches && (it.numberedEntries == null || isReordered) }
        open.forEach { file -> matchSimilarTitle(file, claimed, isTrusted) }
        if (!isSpecial) {
            val anchors = group.mapNotNull { file -> matches[file]?.takeIf { it.hasTitle }?.let { file to it } }.anchors()
            open.filter { it !in matches }.forEach { file -> matchBetween(file, anchors, claimed, isTrusted) }
            matchContinuedSeason(group, claimed)
            group.filter { it !in matches && it.numberedEntries == null }.forEach { matchInYear(it) ?: matchDoubleEpisode(it) }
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

    /** Whether [file] is an episode of the same season that is at another place there, and no other file could be it. */
    private fun isMoved(
        file: File,
        match: Match,
        titled: Map<File, Match>,
    ): Boolean {
        if (!file.hasDistinctiveTitle) return false
        val season = file.name.episode.seasonNumber
        if (match.entries.any { it.metadata.parentIndex != season } || file.isSimilarTo(file.numberedEntries.orEmpty())) return false
        return files.none { other ->
            other.number != file.number && other.numberedEntries.orEmpty().any { it in match.entries } &&
                titled[other]?.evidence != Evidence.TITLE
        }
    }

    /** Titles can be translated differently, but then all files around have the same distance to their episodes. */
    private fun matchAligned(
        group: List<File>,
        claimed: MutableSet<Int>,
    ) {
        val numbered = group.filter { it.first != null }.map { file ->
            EpisodeAlignment.Numbered(file, file.first!!, file.title != null, similaritiesOf(file))
        }
        for ((file, aligned) in EpisodeAlignment(numbered).align()) {
            val isRelated = aligned.similarity >= RELATED_WORDS
            val positions = aligned.position..<aligned.position + file.count
            if (positions.first < 0 || positions.last > entries.lastIndex) continue
            val found = entries.slice(positions)
            if (found == file.numberedEntries) {
                if (isRelated) known += file
                continue
            }
            val match = matches[file]
            if (match != null && match.positions == positions) matches[file] = match.copyWith(isCertain = true)
            if (match != null || positions.any { it in claimed }) continue
            // The number is only wrong when the title is the one of the other episode.
            if (file.numberedEntries != null && !isRelated) continue
            val isSameSeason = found.all { it.metadata.parentIndex == entries[aligned.closest].metadata.parentIndex }
            if (!isRelated && !aligned.isEnclosed && !(isSameSeason && aligned.support > MIN_ANCHORS)) continue
            matches[file] = Match(found, if (isRelated) Evidence.SIMILAR_TITLE else Evidence.OFFSET, isCertain = true)
            if (isRelated) known += file
            claimed += positions
        }
    }

    private fun similaritiesOf(file: File): Map<Int, Double> {
        val titled = matches[file]?.takeIf { it.hasTitle }?.positions?.first
            ?: return if (file.title == null) emptyMap() else file.similarities
        return mapOf(titled to 1.0)
    }

    /** Seasons can be named by their year, and only count the episodes of it. */
    private fun matchInYear(file: File): Match? {
        val year = file.name.episode.seasonNumber
            ?.takeIf { it >= FIRST_YEAR } ?: return null
        val aired = entries
            .filter {
                it.metadata.firstAvailableAt
                    ?.toLocalDateTime(TimeZone.UTC)
                    ?.year == year
            }.sortedBy { it.metadata.firstAvailableAt }
        val numbered = file.first?.let { aired.getOrNull(it - 1) }
        val similarity = numbered?.let { file.similarities[it.position] } ?: 0.0
        val related = aired.filter { (file.similarities[it.position] ?: 0.0) >= maxOf(RELATED_WORDS, similarity) }
        val found = numbered?.takeIf { similarity >= RELATED_WORDS } ?: related.singleOrNull() ?: return null
        // Another one than the number says needs a title that is almost the same.
        val isCertain = found == numbered || file.similarities.getValue(found.position) >= SAME_WORDS
        return Match(listOf(found), Evidence.SIMILAR_TITLE, isCertain).also { matches[file] = it }
    }

    /** "The Trial (2)" has no number of its own when "The Trial" is the last episode and contains both parts. */
    private fun matchDoubleEpisode(file: File) {
        val title = file.title
            ?.text
            ?.takeIf { it.last() == '2' }
            ?.dropLast(1) ?: return
        val season = entries.filter { it.metadata.parentIndex == file.name.episode.seasonNumber }
        val last = season.lastOrNull()?.takeIf { it.title?.text == title && it.metadata.index == file.first?.minus(1) } ?: return
        matches[file] = Match(listOf(last), Evidence.NUMBER_AND_TITLE, isCertain = true)
    }

    private fun File.isSimilarTo(entries: List<Entry>): Boolean =
        title != null &&
            entries.any {
                (it.title != null && it.title.similarityTo(title) >= SIMILAR_TITLE) || (similarities[it.position] ?: 0.0) >= RELATED_WORDS
            }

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
        val isAdjacent = isBetween && first - before.last == 1 && behind.first - last == 1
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
internal class TitleKey(
    val text: String,
) {
    private val letters = text.toCharArray().apply { sort() }
    private val digits = DIGITS.findAll(text).map { it.value }.toList()

    /** Quickly rules out most titles that aren't similar. */
    fun canBeSameAs(other: TitleKey): Boolean =
        isPartOf(other, CONTAINED_SHARE) || other.isPartOf(this, CONTAINED_SHARE) ||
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

    private fun isPartOf(
        other: TitleKey,
        share: Double,
    ): Boolean = text.length >= share * other.text.length && text in other.text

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

private fun String.withoutStart(start: String): String? =
    removePrefix(start).takeIf { it.length < length && it.length >= MIN_CONTAINED_LENGTH }
