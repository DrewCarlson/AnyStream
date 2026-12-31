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
package anystream.acquisition.release

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

private const val FIRST_YEAR = 1888
private const val FIRST_YEAR_OF_TV = 1940

/** Some releases come out a few days early, and the time zones differ. */
private const val DAYS_IN_FUTURE = 14

/** More aren't in one file or season, so that such a range is something else. */
private const val MAX_EPISODES = 200
private const val MAX_ABSOLUTE_EPISODES = 3000
private const val MAX_SEASONS = 60

private const val NUMBER_WORD = "(?:one|two|three|four|five|six|seven|eight|nine|ten|viii|vii|vi|iv|ix|iii|ii|i|v|x)"
private val NUMBER_WORDS = mapOf(
    "one" to 1,
    "two" to 2,
    "three" to 3,
    "four" to 4,
    "five" to 5,
    "six" to 6,
    "seven" to 7,
    "eight" to 8,
    "nine" to 9,
    "ten" to 10,
    "i" to 1,
    "ii" to 2,
    "iii" to 3,
    "iv" to 4,
    "v" to 5,
    "vi" to 6,
    "vii" to 7,
    "viii" to 8,
    "ix" to 9,
    "x" to 10,
)
private val ORDINALS = mapOf("first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5)
private const val SEASON_WORD = "(?:season|staffel|saison|temporada|stagione|seizoen|sezon|series|сезон)"
private const val EPISODE_WORD =
    "(?:episodes?|épisodes?|episodios?|episódios?|folgen?|capitulos?|capítulos?|aflevering|odcinek|сери[ияй]|eps?|afl)"

/** Between two episodes, for a list or a range. */
private const val AND_OR_TO = """(?: ?[-~+&,] ?| (?:to|and) )"""

/** All episodes behind the first one, see [readFollowing]. */
private const val MORE_EPISODES = """((?:(?:v\d)?$AND_OR_TO(?:$EPISODE_WORD ?|e)?\d{1,4}(?!\d))*)"""

/** Behind a number at the end of a name or in front of brackets. */
private const val NUMBER_END = """(?= *(?:$|[\[()\]]| - ))"""

/** `S01E02` and everything that can follow, also `S01E02E03`, `S01E02-E03`, `S01E02-04` and `S01E02a`. */
private val SEASON_EPISODE = anyCase(
    """<A>s(\d{1,2}|(?:19|20)\d\d)[ ._-]*(?:ep?)[ ._]?(\d{1,5})(?!\d)""" +
        """((?:[ ._+&,/~-]*(?:(?:to|and) )?(?:s\d{1,4}[ ._-]*)?ep?\d{1,5}(?!\d))+|""" +
        """(?:(?:-| ?[~+&,] ?| (?:to|and) )\d{1,5}<Z>)+)?([a-d]<Z>)?""",
)
private val NEXT_EPISODE = anyCase("""(?:s(\d{1,4})[ ._-]*)?ep?(\d{1,5})""")
private val OF_EPISODES = Regex("""^ of \d+""")

/** `1x02`, but neither in `DDP5.1x264` nor the shape of the picture. */
private val SEASON_X_EPISODE = anyCase(
    """<A>(?<!\d\.)(?!(?:16x9|4x3)<Z>)(\d{1,2}|(?:19|20)\d\d)x(\d{1,3})(?!\d)""" +
        """((?:[ ._+&,/~-]*(?:(?:to|and) )?(?:\d{1,2})?x\d{1,3}(?!\d))+|""" +
        """(?:(?:-| ?[~+&,] ?| (?:to|and) )\d{1,3}<Z>)+)?<Z>""",
)
private val NEXT_X_EPISODE = anyCase("""(\d{1,2})?x(\d{1,3})""")
private val SEASON_WORD_EPISODE = anyCase(
    """<A>$SEASON_WORD[ -]?(\d{1,2})[ ,-]*$EPISODE_WORD[ -]*(\d{1,4})$MORE_EPISODES<Z>""",
)

/** `S2 - 05` and `Season 2 (01-12)` in names of anime. */
private val SEASON_DASH_EPISODE = anyCase(
    """<A>(?:s|$SEASON_WORD ?)(\d{1,2})(?: - | ?[\[(])(\d{1,4})$MORE_EPISODES(?:v\d)?$NUMBER_END""",
)

/** `(01-10)`, `[E01-E10]`, `01-10 of 24` and `/ Серии: 1-4 из 10` behind a season. */
private val EPISODES_OF_SEASON = anyCase(
    """^[ ,:/-]*[\[(]?(?:($EPISODE_WORD|e)[ .:-]*)?[\[(]?(\d{1,4})$MORE_EPISODES(?: ?(?:of|von|de|из|/) ?(\d{1,4}))?<Z>[ \])]*""",
)
private val SEASON_ORDINAL_EPISODE = anyCase(
    """<A>(\d{1,2})(?:st|nd|rd|th) season(?: - |[ ]?[\[(]|[ ]e?)(\d{1,4})$MORE_EPISODES(?:v\d)?$NUMBER_END""",
)

/** Two seasons or an episode, only anime writes it for both. */
private val COMPACT_SEASON_EPISODE = anyCase("""<A>s\d{1,2}-\d{2,3}(?:v\d)?<Z>""")

private val YEAR_MONTH_DAY = Regex("""(?<!\d)((?:19|20)\d\d)([ .-])(\d\d)\2(\d\d)(?!\d)""")
private val DATE_DIGITS = Regex("""(?<!\d)((?:19|20)\d\d)(\d\d)(\d\d)(?!\d)""")
private val DAY_MONTH_YEAR = Regex("""(?<!\d)(\d\d)([ .-])(\d\d)\2((?:19|20)\d\d)(?!\d)""")
private val PART_OF_DAY = anyCase("""^ *(?:part|pt) ?(\d)<Z>""")

private val SEASONS = anyCase(
    """<A>(?:complete )?s(\d{1,2}|(?:19|20)\d\d)((?: ?[-~+&,] ?s?\d{1,2}<Z>| ?(?:to )?s\d{1,2}<Z>)*)<Z>""",
)
private val SEASON_WORDS = anyCase(
    """<A>(?:complete )?${SEASON_WORD}s?[ -]?(\d{1,2})""" +
        """((?: ?(?:[-~+&,]|to|and|,? ?&) ?(?:$SEASON_WORD ?)?\d{1,2}<Z>)*)<Z>""",
)
private val NAMED_SEASON = anyCase(
    """<A>(\d{1,2})(?:st|nd|rd|th|\.)? $SEASON_WORD<Z>|<A>(first|second|third|fourth|fifth) season<Z>|""" +
        """<A>$SEASON_WORD (one|two|three|four|five|six)<Z>""",
)
private val SEASON_DISC = anyCase("""<A>s(\d{1,2})d(\d{1,2})<Z>""")
private val PART_OF_SEASON = anyCase(
    """^[ ,-]*(?:(?:part|pt|vol(?:ume)?|dis[ck]|cour|teil)[ ]?(\d{1,2}|$NUMBER_WORD)|d(\d{1,2}))<Z>""",
)
private val EXTRAS = anyCase("""^[ -]*(?:extras?|subpack|bonus(?: (?:disc|features))?|featurettes)<Z>""")
private val SPECIAL_OF_SEASON = anyCase("""^[ -]*((?:<L>+ ){0,3}special)<Z>""")
private val COMPLETE_SERIES = anyCase(
    """<A>(?:the )?(?:complete[ -]?(?:tv[ -]?)?(?:series|collection)|int[eé]grale|(?:tv )?series complete)<Z>""",
)

/** Not for a complete disc. */
private val COMPLETE = exactCase("""<A>(?:COMPLETE|Complete)<Z>(?! ?-?(?:UHD|BLU|Blu|BD|DVD|bluray|BluRay))""")
private val BATCH = anyCase("""<A>batch<Z>""")
private val BATCH_IN_BRACKETS = anyCase("""[\[(][^\[\]()]*<A>batch<Z>""")

/** Spanish releases put season and episode in one number, like `Cap.102`. */
private val CHAPTER = anyCase("""<A>cap(?:[íi]tulo)?[ .]?(\d{1,2})(\d\d)(?:[_ -](\d{1,2})(\d\d))?<Z>""")
private val EPISODE = anyCase(
    """<A>(?:$EPISODE_WORD[ .#-]*|e)(\d{1,4})$MORE_EPISODES(?:v\d)?(?: (\d{6}))?<Z>""",
)
private val PART = anyCase("""<A>(?:part|pt|teil|parte|partie)[ ]?(\d{1,2}|$NUMBER_WORD)(?: ?(?:&|-|and) ?(\d{1,2}))?<Z>""")
private val PART_OF_TOTAL = anyCase("""<A>(\d{1,2})(?: ?- ?(\d{1,2}))? ?(of|von|de|из) ?(\d{1,2})<Z>""")

/** The season that Russian names have in front of the episodes, like `Сезон: 2 / Серии: 1-10 из 10` and `ТВ-2`. */
private val RUSSIAN_SEASON = anyCase("""<A>(?:сезон(?:ы|а|ов)? ?:? ?|(?:тв|tv)[ -]?)(\d{1,2})<Z>( ?[-,&+] ?\d)?""")

/** Between that season and the episodes, everything else is the other half of the title. */
private val BEFORE_RUSSIAN_EPISODES = anyCase("""^(?:[^\p{L}\d]|сери[ияй]|эпизод(?:ы|ов)?)*$""")
private val WORD_BEFORE_PART = anyCase("""<A>(?:part|pt|episode|ep|teil|folge) *$""")
private val NUMBERED_EXTRA = anyCase(
    """<A>(?:ova|oad|ona|special|sp|ncop|nced|op|ed|pv|menu)(?: ?- ?| )?(\d{1,2})?(?:v\d)?(?= *(?:$|[\[(]))""",
)
private val DECIMAL_EPISODE = exactCase(""" - (\d{1,4}\.5)<Z>""")
private val DASH_NUMBER = exactCase(
    """ - #?(\d{1,4})$MORE_EPISODES(?:v\d)?(?= *(?:$|[\[(]| - | (?:END|FINAL|End)<Z>))""",
)
private val DASH_NUMBER_WORDS = exactCase(""" - (\d{2,4})(?:v\d)?(?= )""")
private val BRACKET_NUMBER = exactCase(
    """[\[(](\d{1,4})$MORE_EPISODES(?:v\d)?(?: ?(?:END|Fin|FIN|Batch|Complete))?[\])]""",
)
private val SPACE_NUMBER = exactCase(""" (\d{2,4})(?:v\d)?(?: ?[-~] ?(\d{2,4}))?(?:v\d)?(?= *(?:$|[\[(]))""")
private val HEIGHTS = setOf("480", "720", "1080", "2160")
private val ABSOLUTE_BEHIND = exactCase("""^ *(?:[\[(](\d{2,4})[\])]|- (\d{2,4})(?= - | *$| *[\[(]))""")
private val ABSOLUTE_IN_FRONT = exactCase(""" - (\d{2,4}) - *$""")
private val YEAR_BEHIND = exactCase("""^ *[\[(](?:18|19|20)\d\d[\])]""")

/** `103` for the third episode of the first season. */
private val SHORT_NUMBER = exactCase("""<A>(\d{1,3})(\d\d)<Z>""")
private val DESCRIPTION_OF_EPISODE = anyCase(
    """^ +(?:proper |repack |internal )?(?:(?:720|1080)[pi] )?""" +
        """(?:web(?:-?(?:dl|rip))? (?=[xh] ?264|xvid)|hdtv|pdtv|dsr|web-?dl|webrip)""",
)
private val DIGITS = Regex("""\d+""")

/** Not the version in `05v2`. */
private val EPISODE_DIGITS = anyCase("""(?<!v|\d)\d+""")
private val LIST_SIGN = anyCase("""[+&,/]|<A>and<Z>""")
private val RANGE_SIGN = anyCase("""[~-]|<A>to<Z>""")
private val WORD_BETWEEN = anyCase("""<A>(?:to|and) \d""")
private val EPISODE_LETTER = anyCase("""e(?:p|ps)?\d|\dx\d""")

/** Goes on with another episode in a way that wasn't read. */
private val MORE_BEHIND = anyCase("""^(?: ?[+&,/~] ?| (?:to|and) )(?:s\d{1,4}[ ._-]*)?(?:(?:ep?|\d{1,2}x)\d|\d{1,4}<Z>)""")
private val YEAR_DIRECTLY_BEHIND = Regex("""^ *[\[(]?((?:18|19|20)\d\d)(?![\p{L}\d])""")
private val SEASON_LIST_SIGN = Regex("""[+&,]""")

/** Where the episodes are in a name, and what they are. */
internal class FoundEpisodes(
    val start: Int,
    val end: Int,
    /** Null when there are numbers that make no sense, or can be read in two ways. */
    val episodes: ReleaseEpisodes?,
    val isUnclear: Boolean = episodes == null,
    /** Whether a year behind it shows that it's part of the title of a movie. */
    val isTitleBeforeYear: Boolean = false,
    /** Where the numbers start, when [start] is a word further in front. */
    val numberStart: Int = start,
    /** Whether the title can have the number as well. */
    val canBeTitle: Boolean = false,
)

/**
 * Finds the episodes in a [text] whose description starts at [descriptionStart].
 *
 * @param isAnime Whether the name starts with a group, where a plain number is an episode.
 */
internal class EpisodeSearch(
    private val text: String,
    private val descriptionStart: Int,
    private val isAnime: Boolean,
    private val today: LocalDate,
) {
    /** Where the numbers usually are, since those of the description mean something else. */
    private val front = text.take(descriptionStart)

    /** From the clearest form to the ones that can be something else. */
    fun find(): FoundEpisodes? =
        findSeasonEpisode()
            ?: findSeasonWordEpisode()
            ?: findSeasonDashEpisode()
            ?: findSeasonXEpisode()
            ?: findChapter()
            ?: findDate()
            ?: findSeasons()
            ?: findPartOfTotal()
            ?: DECIMAL_EPISODE.find(front)?.found(ReleaseEpisodes.Special())
            ?: findDashNumber()
            ?: findEpisodeWord()
            ?: findAnimeNumber()
            ?: findPart()
            ?: findComplete()
            ?: findShortNumber()

    private fun findSeasonEpisode(): FoundEpisodes? {
        val match = SEASON_EPISODE.find(text) ?: return null
        val season = match.groupValues[1].toInt()
        val episodes = readFollowing(match, NEXT_EPISODE, season) ?: return match.found(null)
        var start = match.range.first
        var end = match.range.last + 1
        OF_EPISODES.find(text.substring(end))?.let { end += it.value.length }

        var absolute: Int? = null
        if (episodes.size == 1) {
            val behind = ABSOLUTE_BEHIND.find(text.substring(end))
            val inFront = ABSOLUTE_IN_FRONT.find(text.substring(0, start))
            if (behind != null) {
                absolute = behind.groupValues
                    .drop(1)
                    .first(String::isNotEmpty)
                    .toInt()
                    .takeUnless { isYear(it) }
                if (absolute != null) end += behind.value.length
            } else if (inFront != null) {
                absolute = inFront.groupValues[1].toInt().takeUnless { isYear(it) }
                if (absolute != null) start = inFront.range.first
            }
        }
        return FoundEpisodes(
            start = start,
            end = end,
            episodes = ReleaseEpisodes.Numbers(season, episodes, listOfNotNull(absolute)),
            // Half of an episode.
            isUnclear = match.groups[4] != null,
        )
    }

    /** The first episode in group 2 and all others in group 3, null when they don't fit together. */
    private fun readFollowing(
        match: MatchResult,
        next: Regex,
        season: Int,
    ): List<Int>? {
        val end = match.range.last + 1
        if (MORE_BEHIND.containsMatchIn(text.substring(end))) return null
        val others = match.groupValues[3]
        val named = next.findAll(others).toList()
        // "S01E10-S02E01" is no range of a season.
        if (named.any { match ->
                match.groups[1]
                    ?.value
                    ?.toInt()
                    ?.let { it != season } == true
            }
        ) {
            return null
        }
        val numbers = named.map { it.groupValues[2] }.ifEmpty { EPISODE_DIGITS.findAll(others).map { it.value }.toList() }
        return readList(match.groupValues[2], others, end, numbers, hasNames = named.isNotEmpty())
    }

    /**
     * All episodes from [first] on. Null when it isn't clear which ones the [others] mean, since a wrong download is worse than
     * a missed one.
     *
     * @param end where they end in the text.
     */
    private fun readList(
        first: String,
        others: String,
        end: Int,
        numbers: List<String> = EPISODE_DIGITS.findAll(others).map { it.value }.toList(),
        hasNames: Boolean = EPISODE_LETTER.containsMatchIn(others),
        size: Int = MAX_EPISODES,
    ): List<Int>? {
        val all = (listOf(first) + numbers).map(String::toInt)
        if (all.size == 1) return all
        // "S01E05 and 12 Others" has a title.
        val isBehindWord = WORD_BETWEEN.containsMatchIn(others)
        if (isBehindWord && !hasNames && hasWordBefore(descriptionStart, end)) return null
        if (all.size == 2 && all[0] == all[1] && hasNames) return all.take(1)
        val isList = LIST_SIGN.containsMatchIn(others)
        val isRange = RANGE_SIGN.containsMatchIn(others)
        return when {
            all.size == 2 && isRange && !isList -> rangeOf(all[0], all[1], size)

            // Some mean a range with "E01E03".
            all.size == 2 && !isList -> all.takeIf { it.isWithoutGaps() }

            // Only names like "E03+E05" surely leave out what is between them.
            hasNames && !isRange -> all.distinct().sorted().takeIf { it.size == all.size }

            else -> all.takeIf { it.isWithoutGaps() }
        }
    }

    private fun hasWordBefore(
        limit: Int,
        start: Int,
    ): Boolean {
        val rest = text.substring(start, maxOf(start, limit)).let { it.drop(OF_EPISODES.find(it)?.value?.length ?: 0) }
        return rest.any(Char::isLetterOrDigit)
    }

    private fun findSeasonWordEpisode(): FoundEpisodes? {
        val match = SEASON_WORD_EPISODE.find(front) ?: return null
        val total = OF_EPISODES.find(front.substring(match.range.last + 1))?.value.orEmpty()
        return FoundEpisodes(match.range.first, match.range.last + 1 + total.length, match.toNumbers())
    }

    private fun findSeasonDashEpisode(): FoundEpisodes? {
        for (pattern in listOf(SEASON_DASH_EPISODE, SEASON_ORDINAL_EPISODE)) {
            for (match in pattern.findAll(front)) {
                if (isYear(match.groupValues[2])) continue
                match.toNumbers()?.let { return match.found(it) }
            }
        }
        return if (isAnime) COMPACT_SEASON_EPISODE.find(front)?.found(null) else null
    }

    private fun MatchResult.toNumbers(): ReleaseEpisodes.Numbers? =
        readList(groupValues[2], groupValues[3], range.last + 1)?.let { ReleaseEpisodes.Numbers(groupValues[1].toInt(), it) }

    private fun findSeasonXEpisode(): FoundEpisodes? {
        // "10x10 (2018)" is a movie.
        val match = SEASON_X_EPISODE.find(front)?.takeUnless { isBeforeYear(it) } ?: return null
        val season = match.groupValues[1].toInt()
        val episodes = readFollowing(match, NEXT_X_EPISODE, season)
        return match.found(episodes?.let { ReleaseEpisodes.Numbers(season, it) })
    }

    private fun findChapter(): FoundEpisodes? {
        val match = CHAPTER.find(text) ?: return null
        val (season, first, lastSeason, last) = match.destructured
        // "Ice Cap 2012" is a movie.
        if (lastSeason.isEmpty() && isYear(season + first)) return null
        if (lastSeason.isNotEmpty() && lastSeason.toInt() != season.toInt()) return match.found(null)
        val episodes = readRange(first, last) ?: return match.found(null)
        val start = match.range.first
        return FoundEpisodes(
            start = SEASON_WORDS.find(front.take(start))?.range?.first ?: start,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Numbers(season.toInt(), episodes),
            numberStart = start,
        )
    }

    private fun findDate(): FoundEpisodes? {
        for (match in YEAR_MONTH_DAY.findAll(front)) {
            val (year, _, month, day) = match.destructured
            airDateOf(year, month, day)?.let { return dated(match, it) }
            // It's a date, but one that can't be right.
            if (match.range.first > 0 && month.toInt() in 1..12 && day.toInt() in 1..31) return match.found(null)
        }
        for (match in DATE_DIGITS.findAll(front)) {
            val (year, month, day) = match.destructured
            airDateOf(year, month, day)?.let { return dated(match, it) }
        }
        for (match in DAY_MONTH_YEAR.findAll(front)) {
            val (first, _, second, year) = match.destructured
            val dates = setOfNotNull(airDateOf(year, second, first), airDateOf(year, first, second))
            // "05.06.2024" is in May or June.
            if (dates.size > 1) return match.found(null)
            dates.singleOrNull()?.let { return dated(match, it) }
        }
        return null
    }

    private fun airDateOf(
        year: String,
        month: String,
        day: String,
    ): LocalDate? =
        runCatching { LocalDate(year.toInt(), month.toInt(), day.toInt()) }
            .getOrNull()
            ?.takeIf { it.year >= FIRST_YEAR_OF_TV && it <= today.plus(DatePeriod(days = DAYS_IN_FUTURE)) }

    private fun dated(
        match: MatchResult,
        date: LocalDate,
    ): FoundEpisodes {
        val end = match.range.last + 1
        val part = PART_OF_DAY.find(front.substring(end))
        return FoundEpisodes(
            start = match.range.first,
            end = end + (part?.value?.length ?: 0),
            episodes = ReleaseEpisodes.AirDate(date, part?.groupValues?.get(1)?.toInt()),
        )
    }

    private fun findSeasons(): FoundEpisodes? {
        SEASON_DISC.findInside(front)?.let { match ->
            val (season, disc) = match.destructured
            return match.found(ReleaseEpisodes.Seasons(listOf(season.toInt()), part = disc.toInt()))
        }
        // "Open Season 3 2010" is a movie.
        val match = SEASONS.findInside(front) ?: SEASON_WORDS.findInside(front)?.takeUnless { isBeforeYear(it) }
        if (match != null) {
            val others = match.groupValues[2]
            val numbers = listOf(match.groupValues[1].toInt()) + DIGITS.findAll(others).map { it.value.toInt() }
            val seasons = when {
                numbers.size != 2 -> numbers.takeIf { it.isAscending() }
                SEASON_LIST_SIGN.containsMatchIn(others) -> numbers.distinct().sorted()
                else -> rangeOf(numbers[0], numbers[1], MAX_SEASONS)
            } ?: return match.found(null)
            return readSeasons(match, seasons)
        }
        COMPLETE_SERIES.findInside(front)?.let { return it.found(ReleaseEpisodes.CompleteSeries) }
        val named = NAMED_SEASON.findInside(front)?.takeUnless { isBeforeYear(it) } ?: return null
        val (number, ordinal, word) = named.destructured
        val season = number.toIntOrNull() ?: ORDINALS[ordinal.withoutCase()] ?: numberOf(word)
        return readSeasons(named, listOf(season))
    }

    private fun readSeasons(
        match: MatchResult,
        seasons: List<Int>,
    ): FoundEpisodes {
        findEpisodesOf(match, seasons)?.let { return it }
        var end = match.range.last + 1
        val part = PART_OF_SEASON.find(text.substring(end))
        if (part != null) end += part.value.length
        val extras = EXTRAS.find(text.substring(end))
        if (extras != null) end += extras.value.length
        val special = SPECIAL_OF_SEASON.find(text.substring(end, maxOf(end, descriptionStart)))
        if (special != null && seasons.size == 1 && part == null) {
            val episode = ReleaseEpisodes.Special(special.groupValues[1], seasons.single())
            return FoundEpisodes(match.range.first, end + special.value.length, episode)
        }
        val number = part
            ?.groupValues
            ?.drop(1)
            ?.first(String::isNotEmpty)
            ?.let(::numberOf)
        return FoundEpisodes(match.range.first, end, ReleaseEpisodes.Seasons(seasons, number, extras != null))
    }

    /** Null when nothing says that only some episodes of the season are there. */
    private fun findEpisodesOf(
        season: MatchResult,
        seasons: List<Int>,
    ): FoundEpisodes? {
        val match = EPISODES_OF_SEASON.find(front.substring(season.range.last + 1)) ?: return null
        val (word, first, others, total) = match.destructured
        if (total.isEmpty() && word.isEmpty()) return null
        val end = season.range.last + 1 + match.value.length
        val numbers = readList(first, others, end)
        // "24 of 24" is complete. "10 of 24" is one episode, or how many there are.
        if (word.isEmpty() && others.isEmpty()) {
            return if (first.toInt() == total.toInt()) null else FoundEpisodes(season.range.first, end, null)
        }
        if (total.isNotEmpty() && numbers == (1..total.toInt()).toList()) return null
        val episodes = seasons.singleOrNull()?.let { number -> numbers?.let { ReleaseEpisodes.Numbers(number, it) } }
        return FoundEpisodes(season.range.first, end, episodes)
    }

    private fun findPartOfTotal(): FoundEpisodes? {
        val match = PART_OF_TOTAL.find(front)?.takeIf { it.range.first > 0 } ?: return null
        val (first, last, word, total) = match.destructured
        val isRussian = word.withoutCase() == "из"
        val parts = when {
            !isRussian || last.isNotEmpty() || first.toInt() == 1 -> readRange(first, last)

            // Russian sites count what is there, so "08 из 08" has all of them.
            first.toInt() == total.toInt() -> readRange("1", total)

            // One episode, or the first ones up to it.
            else -> return match.found(null)
        }?.takeIf { it.last() <= total.toInt() } ?: return null
        val start = match.range.first
        val season = RUSSIAN_SEASON.findAll(front.take(start)).lastOrNull { it.range.first > 0 }?.takeIf { isRussian }
        if (season != null) {
            val (number, others) = season.destructured
            val isTogether = BEFORE_RUSSIAN_EPISODES.matches(front.substring(season.range.last + 1, start))
            return FoundEpisodes(
                start = if (isTogether) season.range.first else start,
                end = match.range.last + 1,
                // Nobody knows which episode of several seasons they are.
                episodes = if (others.isEmpty()) ReleaseEpisodes.Numbers(number.toInt(), parts) else null,
            )
        }
        return FoundEpisodes(
            start = WORD_BEFORE_PART
                .find(front.take(start))
                ?.range
                ?.first
                ?.takeIf { it > 0 } ?: start,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Parts(parts, total.toInt()),
            isTitleBeforeYear = !isRussian,
        )
    }

    private fun findDashNumber(): FoundEpisodes? {
        for (match in DASH_NUMBER.findAll(front)) {
            if (match.range.first == 0) continue
            val isMovie = !isAnime &&
                (match.groupValues[1].length < 2 || YEAR_BEHIND.containsMatchIn(text.substring(match.range.last + 1)))
            if (!isMovie) absolute(match, match.groupValues[1], match.groupValues[2])?.let { return it }
        }
        return DASH_NUMBER_WORDS
            .findAll("$front ")
            .filter { it.range.first > 0 }
            .firstNotNullOfOrNull { absolute(it, it.groupValues[1]) }
    }

    /** Null when it's a year. */
    private fun absolute(
        match: MatchResult,
        first: String,
        others: String = "",
    ): FoundEpisodes? {
        if (others.isEmpty() && isYear(first)) return null
        val episodes = readList(first, others, match.range.last + 1, size = MAX_ABSOLUTE_EPISODES) ?: return match.found(null)
        return FoundEpisodes(
            start = match.range.first,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Absolute(episodes, isPack = episodes.size > 1),
            isTitleBeforeYear = !isAnime,
        )
    }

    private fun findEpisodeWord(): FoundEpisodes? {
        val match = EPISODE.find(front)?.takeIf { it.range.first > 0 } ?: return null
        val (first, others) = match.destructured
        if (others.isEmpty() && isYear(first)) return null
        val episodes = readList(first, others, match.range.last + 1) ?: return match.found(null)
        return FoundEpisodes(
            start = match.range.first,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Absolute(episodes, isPack = episodes.size > 3),
            isTitleBeforeYear = true,
        )
    }

    private fun findAnimeNumber(): FoundEpisodes? {
        if (!isAnime) return null
        NUMBERED_EXTRA.find(front)?.takeIf { it.range.first > 0 }?.let { match ->
            return match.found(ReleaseEpisodes.Special(match.value.trim()))
        }
        val inBrackets = BRACKET_NUMBER.findAll(text).filter { it.groupValues[1] !in HEIGHTS }
        return (inBrackets + SPACE_NUMBER.findAll(front))
            .filter { it.range.first > 0 }
            .firstNotNullOfOrNull { absolute(it, it.groupValues[1], it.groupValues[2]) }
    }

    /** Also the names of some movies. */
    private fun findPart(): FoundEpisodes? {
        val match = PART.find(front)?.takeIf { it.range.first > 0 } ?: return null
        val first = numberOf(match.groupValues[1])
        val last = match.groups[2]?.value?.toInt() ?: first
        return FoundEpisodes(
            start = match.range.first,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Parts(rangeOf(first, last) ?: return null),
            isUnclear = true,
            isTitleBeforeYear = true,
            canBeTitle = true,
        )
    }

    private fun findComplete(): FoundEpisodes? {
        // It's also a word of titles.
        (if (isAnime) BATCH else BATCH_IN_BRACKETS).find(text)?.let { match ->
            val start = minOf(match.range.first, descriptionStart)
            return FoundEpisodes(start, start, ReleaseEpisodes.CompleteSeries, isUnclear = true, isTitleBeforeYear = !isAnime)
        }
        val match = COMPLETE.findAll(text).firstOrNull { it.range.last < descriptionStart }?.takeIf { it.range.first > 0 }
        return match?.run {
            FoundEpisodes(range.first, range.last + 1, ReleaseEpisodes.CompleteSeries, isUnclear = true, isTitleBeforeYear = true)
        }
    }

    private fun findShortNumber(): FoundEpisodes? {
        if (" - " in front) return null
        val match = SHORT_NUMBER.findAll(front).lastOrNull { it.range.first > 0 } ?: return null
        val number = match.value
        if (!DESCRIPTION_OF_EPISODE.containsMatchIn(text.substring(match.range.last + 1) + " ")) return null
        if (number.toInt() in FIRST_YEAR..2100) return null
        val episodes = when {
            // "10708" has two episodes.
            number.length == 5 -> listOf(number.substring(1, 3).toInt(), number.substring(3).toInt()).takeIf { it[1] == it[0] + 1 }

            number.length == 3 && number.startsWith('0') -> null

            else -> listOf(number.takeLast(2).toInt()).takeIf { it[0] > 0 }
        } ?: return null
        val season = if (number.length == 5) number.take(1) else number.dropLast(2)
        return FoundEpisodes(
            start = match.range.first,
            end = match.range.last + 1,
            episodes = ReleaseEpisodes.Numbers(season.toInt(), episodes),
            isUnclear = true,
            canBeTitle = true,
        )
    }

    private fun MatchResult.found(episodes: ReleaseEpisodes?): FoundEpisodes = FoundEpisodes(range.first, range.last + 1, episodes)

    /** Something has to be in front, since the name of a release starts with the title. */
    private fun Regex.findInside(text: String): MatchResult? = findAll(text).firstOrNull { it.range.first > 0 }

    private fun isBeforeYear(match: MatchResult): Boolean =
        YEAR_DIRECTLY_BEHIND.find(text.substring(match.range.last + 1))?.let { isYear(it.groupValues[1]) } == true

    private fun isYear(number: String): Boolean = number.length == 4 && isYear(number.toInt())

    private fun isYear(number: Int): Boolean = number.isYearOfRelease(today)

    private fun readRange(
        first: String,
        last: String,
        size: Int = MAX_EPISODES,
    ): List<Int>? = if (last.isEmpty()) listOf(first.toInt()) else rangeOf(first.toInt(), last.toInt(), size)
}

/** The first films were made in the 1880s. */
internal fun Int.isYearOfRelease(today: LocalDate): Boolean = this in FIRST_YEAR..today.year + 1

private fun numberOf(text: String): Int = text.toIntOrNull() ?: NUMBER_WORDS.getValue(text.withoutCase())

/** Compares letters like patterns do, for which "ı" is the same as "i". */
private fun String.withoutCase(): String = String(CharArray(length) { this[it].uppercaseChar().lowercaseChar() })

/** Null when [last] comes before [first], or it has too many to be a range. */
private fun rangeOf(
    first: Int,
    last: Int,
    size: Int = MAX_EPISODES,
): List<Int>? = if (last >= first && last - first < size) (first..last).toList() else null

private fun List<Int>.isWithoutGaps(): Boolean = zipWithNext().all { (first, second) -> first + 1 == second }

private fun List<Int>.isAscending(): Boolean = zipWithNext().all { (first, second) -> first < second }
