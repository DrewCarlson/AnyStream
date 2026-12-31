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

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** Names of releases are far shorter. Others would only cost time. */
private const val MAX_LENGTH = 500

private val IMDB_ID = anyCase("""[\[({]?(?:imdb(?:id)?[-=: ])?<A>(tt\d{7,9})<Z>[\])}]?""")
private val TMDB_ID = anyCase("""[\[({]tmdb(?:id)?[-=: ](\d{1,9})[\])}]""")
private val TVDB_ID = anyCase("""[\[({]tvdb(?:id)?[-=: ](\d{1,9})[\])}]""")
private val EDITION_TAG = anyCase("""\{edition-([^{}]+)\}""")
private val CHECKSUM = exactCase("""[\[(]([0-9A-Fa-f]{8})[\])]""")
private val DATE_IN_CHECKSUM = Regex("""(?:19|20)\d{6}""")

private val GROUP_IN_FRONT = Regex("""^\s*\[([^\]]+)\][ _.-]*(?=\S)""")
private val NEXT_BRACKETS = Regex("""^\[([^\]]+)\]""")
private val GROUP_AT_THE_END = exactCase("""(?<![\s-])-\[?([^\W_][\w@$!&.']*?)\]?(?:\s*[\[(][^\])]*[\])])*$""")
private val GROUP_IN_BRACKETS = exactCase("""[\[(]([^\W_][\w.&@!-]*)[\])]$""")
private val GROUP_AS_LAST_WORD = exactCase("""[\[(]([^\[\]()]*[ .])(\p{L}\w+)\)$""")
private val WORD = exactCase("""<L>+""")
private val ONLY_NUMBERS = Regex("""[\d. ]+""")

private val YEAR = exactCase("""<A>(18[89]\d|19\d\d|20\d\d)<Z>""")
private val YEAR_IN_FRONT = Regex("""^\s*[\[(](\d{4})[\])][ -]*(?=\S)""")
private val VERSION_OF_TITLE = Regex(""" v\d\s*$""")
private val VERSION_OF_EPISODE = exactCase("""\dv([2-9])<Z>""")
private val VERSION_IN_FRONT = exactCase("""^v\d<Z>\s*""")
private val BRACKET_IN_FRONT = Regex("""^(?:v\d)?\s*[\[(]""")
private val STARTS_WITH_VERSION = Regex("""^v\d""")
private val LAST_EPISODE_WORDS = setOf("END", "FINAL", "End")
private val PART_NUMBER = anyCase("""<A>(?:(?:cd|dis[ck])[ -]?|dvd[ -]?(?![59]))(\d)<Z>""")
private val LANGUAGE_LIST_SIGN = Regex(""" ?[+&,/ -] ?""")
private val STATED_SEVERAL = anyCase("""<A>(?:MULTI|DL|ML|DUAL)<Z>""")

private val HEIGHTS = mapOf(
    2160 to Resolution.P2160,
    1440 to Resolution.P1080,
    1080 to Resolution.P1080,
    960 to Resolution.P720,
    720 to Resolution.P720,
    576 to Resolution.P576,
    540 to Resolution.P480,
    480 to Resolution.P480,
    360 to Resolution.P480,
)

/** Sound that only a disc or a remux of it has. */
private val LOSSLESS = setOf(AudioCodec.DTS_HD_MA, AudioCodec.TRUEHD, AudioCodec.PCM, AudioCodec.DTS_X, AudioCodec.FLAC)

/**
 * Reads the names of releases. What they don't say stays open, and what can be read in several ways is listed in
 * [ReleaseName.unclear], as a wrong download is worse than a missed one.
 */
class ReleaseParser(
    private val clock: Clock = Clock.System,
) {
    /** Null when the name has no title, or one that only a program can read. */
    fun parse(name: String): ReleaseName? {
        if (name.length > MAX_LENGTH) return null
        val clean = cleanName(name)
        if (isObfuscated(clean.text)) return null
        val reader = ReleaseNameReader(name, clean, today())
        val release = reader.read()
        val title = release.titles.firstOrNull() ?: return null
        if (isObfuscatedTitle(title)) return null
        // Without anything else, a word with digits is rather a made up name than a title.
        if (!reader.isDescribed && title.split(' ').any { word -> word.any(Char::isDigit) && word.any(Char::isLetter) }) return null
        return release
    }

    /** Reads the name of a file inside of a release, which often has no title. */
    fun parseFile(name: String): ReleaseName = name.takeLast(MAX_LENGTH).let { ReleaseNameReader(it, cleanName(it), today()).read() }

    private fun today(): LocalDate = clock.now().toLocalDateTime(TimeZone.UTC).date
}

/** Reads one name. All texts have the same length, so that a position means the same in each of them. */
private class ReleaseNameReader(
    private val name: String,
    private val clean: CleanName,
    private val today: LocalDate,
) {
    /** Whether anything but the title was found. */
    var isDescribed = false
        private set

    /** The name as it's written, without the parts that were read already. */
    private var original = clean.text

    /** The same with spaces instead of dots. */
    private var text = ""

    private val unclear = mutableSetOf<ReleasePart>()
    private val editions = mutableListOf<String>()
    private var titleStart = 0
    private var hasDots = false

    fun read(): ReleaseName {
        takeFirst(EDITION_TAG)?.let(editions::add)
        val imdbId = takeFirst(IMDB_ID)
        val tmdbId = takeFirst(TMDB_ID)?.toInt()
        val tvdbId = takeFirst(TVDB_ID)?.toInt()
        val checksum = takeChecksum()
        original = original.trimEnd()
        val groupInFront = takeGroupInFront()
        val isAnime = groupInFront != null
        val content = clean.text.drop(titleStart).trim()
        val dots = content.count { it == '.' || it == '_' }
        hasDots = ' ' !in content || (dots >= 3 && dots > 2 * content.count { it == ' ' })
        text = spacedText(original)

        val yearInFront = if (isAnime) null else takeYearInFront()
        val description = DESCRIPTION.findAll(text).map { it.range.first }.firstOrNull { it > titleStart }
        val groupAtTheEnd = if (isAnime) null else findGroupAtTheEnd(description)
        if (groupAtTheEnd != null) text = text.blank(groupAtTheEnd.start, groupAtTheEnd.end)
        val descriptionStart = description ?: groupAtTheEnd?.start ?: text.length

        val years = YEAR.findAll(text).filter { it.value.toInt().isYearOfRelease(today) }.toList()
        val found = EpisodeSearch(text, descriptionStart, isAnime, today).find()?.takeUnless { found ->
            found.isTitleBeforeYear && years.any { it.range.first in found.end..<descriptionStart }
        }
        if (found?.isUnclear == true) unclear += ReleasePart.EPISODES
        val titleLimit = found?.start ?: descriptionStart
        val yearMatch = findYear(years.filter { it.range.last < titleLimit })
        var year = yearMatch?.value?.toInt() ?: yearInFront
        if (year == null && found == null) {
            years.lastOrNull { it.range.first > descriptionStart }?.let { last ->
                year = last.value.toInt()
                text = text.blank(last.range.first, last.range.last + 1)
            }
        }

        isDescribed = description != null || year != null || found != null
        val title = readTitles(titleLimit, descriptionStart, description != null, yearMatch, found, isAnime)
        var details = " ".repeat(title.detailsStart) + text.drop(title.detailsStart)
        if (yearMatch != null) details = details.blank(yearMatch.range.first, yearMatch.range.last + 1)
        val isBetweenTags = found == null && yearMatch != null && yearMatch.range.last < descriptionStart
        var isBonusMaterial = isBetweenTags && BONUS_MATERIAL.containsMatchIn(details.substring(title.detailsStart, descriptionStart))
        var episodeTitle: String? = null
        if (found != null) {
            details = details.blank(found.numberStart, found.end)
            val named = findEpisodeTitle(details, found, descriptionStart)
            episodeTitle = named.title
            isBonusMaterial = episodeTitle != null && BONUS_MATERIAL.matches(episodeTitle)
            details = named.details
        }

        val editionWords = editions + EDITION.findAll(details).map { readableText(original.substring(it.range), hasDots) } +
            listOfNotNull("DC".takeIf { SHORT_DIRECTORS_CUT.containsMatchIn(details) })
        val (audio, detailsWithoutAudio) = findAudio(details)
        val videoCodec = VIDEO_CODECS
            .mapNotNull { (codec, pattern) -> pattern.find(details)?.let { codec to it.range.first } }
            .minByOrNull { it.second }
            ?.first
        val languages = LanguageSearch(detailsWithoutAudio).find()
        if (languages.isUnclear) unclear += ReleasePart.LANGUAGES
        return ReleaseName(
            name = name,
            titles = title.titles,
            year = year,
            episodes = found?.episodes,
            episodeTitle = episodeTitle,
            edition = editionWords.joinToString(" ").ifEmpty { null },
            quality = findQuality(details, videoCodec, audio, languages.isDual),
            revision = findRevision(details, found),
            videoCodec = videoCodec,
            bitDepth = BIT_DEPTH
                .find(details)
                ?.groupValues
                ?.get(1)
                ?.toInt() ?: 10.takeIf { TEN_BITS.containsMatchIn(details) },
            hdr = HDR_KINDS.filter { (_, pattern) -> pattern.containsMatchIn(details) }.map { it.first }.toSet(),
            audio = audio,
            languages = languages.languages,
            is3d = THREE_D.containsMatchIn(details),
            service = findService(details),
            group = groupInFront ?: groupAtTheEnd?.name,
            part = if (found == null && !isAnime) {
                PART_NUMBER
                    .find(details)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
            } else {
                null
            },
            imdbId = imdbId,
            tmdbId = tmdbId,
            tvdbId = tvdbId,
            checksum = checksum,
            unclear = unclear.toSet(),
            isBonusMaterial = isBonusMaterial,
        )
    }

    /** Removes the first match, and returns its first group. */
    private fun takeFirst(pattern: Regex): String? {
        val match = pattern.find(original) ?: return null
        original = original.blank(match.range.first, match.range.last + 1)
        return match.groupValues[1]
    }

    private fun takeChecksum(): String? {
        val match = CHECKSUM.findAll(original).firstOrNull { !DATE_IN_CHECKSUM.matches(it.groupValues[1]) } ?: return null
        original = original.blank(match.range.first, match.range.last + 1)
        return match.groupValues[1].uppercase()
    }

    /** Anime starts with the group in brackets. */
    private fun takeGroupInFront(): String? {
        val match = GROUP_IN_FRONT.find(original) ?: return null
        val group = match.groupValues[1].trim()
        if (group.all(Char::isDigit) || DESCRIPTION.containsMatchIn(spacedText(group))) return null
        titleStart = match.range.last + 1
        original = original.blank(0, titleStart)
        // Some put everything in brackets, also the title.
        NEXT_BRACKETS.find(original.substring(titleStart))?.let { title ->
            original = original.replaceRange(titleStart, titleStart + title.value.length, " ${title.groupValues[1]} ")
        }
        return group
    }

    private fun takeYearInFront(): Int? {
        val match = YEAR_IN_FRONT.find(text) ?: return null
        val year = match.groupValues[1].toInt().takeIf { it.isYearOfRelease(today) } ?: return null
        titleStart = match.range.last + 1
        text = text.blank(0, titleStart)
        return year
    }

    private class Group(
        val start: Int,
        val end: Int,
        val name: String,
    )

    private fun findGroupAtTheEnd(description: Int?): Group? {
        KNOWN_GROUP
            .find(original)
            ?.groups
            ?.get(1)
            ?.let { return Group(it.range.first, original.length, it.value) }
        if (description != null || hasDots) {
            val language = GROUP_WITH_LANGUAGE.find(original)?.groups?.get(1)
            val withoutLanguage = if (language == null) original else original.take(language.range.last + 1)
            GROUP_AT_THE_END.find(withoutLanguage)?.let { match ->
                val group = match.groupValues[1].trim('.')
                val start = match.range.first
                if (start > titleStart && start >= (description ?: 0) && !isTag(spacedText(group))) {
                    return Group(start, match.range.last + 1, group)
                }
            }
        }
        if (description == null) return null
        GROUP_IN_BRACKETS.find(original)?.let { match ->
            val group = match.groupValues[1]
            val words = spacedText(group)
            val isOther = ONLY_NUMBERS.matches(group) ||
                BRACKET_TAGS.any { it.containsMatchIn(words) } ||
                WORD.findAll(group).all { languageOf(it.value, isListed = true) != null }
            if (match.range.first > description && !isOther) return Group(match.range.first, match.range.last + 1, group)
        }
        // Like in "(1080p BluRay x265 GROUP)".
        val match = GROUP_AS_LAST_WORD.find(original) ?: return null
        val group = match.groups[2]!!
        val isGroup = DESCRIPTION.containsMatchIn(spacedText(match.groupValues[1])) &&
            !isTag(spacedText(group.value)) &&
            languageOf(group.value, isListed = true) == null
        return if (isGroup) Group(group.range.first, group.range.last + 1, group.value) else null
    }

    /** The last one is the year, others before it are part of the title. */
    private fun findYear(years: List<MatchResult>): MatchResult? {
        val candidates = years.filter { text.substring(titleStart, it.range.first).any { char -> char !in " [(" } }
        val inBrackets = candidates.lastOrNull {
            text[it.range.first - 1] in "[(" && text.getOrNull(it.range.last + 1)?.let { char -> char in "])" } == true
        }
        if (inBrackets != null) return inBrackets
        var year = candidates.firstOrNull() ?: return null
        for (next in candidates.drop(1)) {
            // "1978 Remastered 2010" says when it was changed.
            if (EDITION.containsMatchIn(text.substring(year.range.last + 1, next.range.first))) break
            year = next
        }
        return year
    }

    private class Title(
        val titles: List<String>,
        val detailsStart: Int,
    )

    private fun readTitles(
        limit: Int,
        descriptionStart: Int,
        hasDescription: Boolean,
        year: MatchResult?,
        found: FoundEpisodes?,
        isAnime: Boolean,
    ): Title {
        var end = minOf(limit, year?.range?.first ?: limit).coerceAtLeast(titleStart)
        var detailsStart = end
        var longEnd: Int? = null
        if (year == null && hasDescription && (found == null || found.start == descriptionStart)) {
            val tags = startOfTags(text, titleStart, descriptionStart)
            if (tags < descriptionStart && text.substring(titleStart, tags).any { it !in " -[(" }) {
                end = tags
                detailsStart = tags
                val words = text.substring(tags, descriptionStart)
                // "Title German 1080p" is in German, or has it in its title.
                if (LONG_LANGUAGE_TAG.containsMatchIn(words) && !STATED_SEVERAL.containsMatchIn(words)) {
                    longEnd = descriptionStart
                    unclear += ReleasePart.TITLE
                    unclear += ReleasePart.LANGUAGES
                }
            }
        }
        if (year != null || found != null) {
            val beforeYear = text.substring(titleStart, end).trimEnd(' ', '[', '(', '-')
            val edition = EDITION_BEFORE_YEAR.find(beforeYear)
            if (edition != null && beforeYear.take(edition.range.first).isNotBlank()) {
                longEnd = end
                end = titleStart + edition.range.first
                editions += readableText(original.substring(end, titleStart + edition.range.last + 1), hasDots)
            }
        }
        if (isAnime) {
            VERSION_OF_TITLE.find(text.substring(titleStart, end))?.let {
                end = titleStart + it.range.first
                detailsStart = end
            }
        }
        val titles = LinkedHashSet(titlesUntil(end))
        longEnd?.let { titles += titlesUntil(it) }
        if (found?.canBeTitle == true) titles += titlesUntil(found.end)
        return Title(titles.toList(), detailsStart)
    }

    private fun titlesUntil(end: Int): List<String> = findTitles(original.substring(titleStart, end), hasDots)

    private class NamedDetails(
        val title: String?,
        val details: String,
    )

    /** What is between the numbers and the description, except for tags. */
    private fun findEpisodeTitle(
        details: String,
        found: FoundEpisodes,
        descriptionStart: Int,
    ): NamedDetails {
        if (found.end >= descriptionStart) return NamedDetails(null, details)
        val end = startOfTags(details, found.end, descriptionStart)
        val words = original.substring(found.end, end)
        val title = readableText(words, hasDots)
            .trim(' ', ')', ']')
            .replace(VERSION_IN_FRONT, "")
            .trim(' ', '-')
        if (title.isEmpty()) return NamedDetails(null, details)
        val hasTitle = when (found.episodes) {
            is ReleaseEpisodes.Numbers,
            is ReleaseEpisodes.AirDate,
            is ReleaseEpisodes.Absolute,
            is ReleaseEpisodes.Parts,
            -> true

            else -> false
        }
        val isTitle = hasTitle &&
            title.any(Char::isLetter) &&
            title.none { it == '[' || it == ']' } &&
            title !in LAST_EPISODE_WORDS &&
            !BRACKET_IN_FRONT.containsMatchIn(words)
        val hasVersion = STARTS_WITH_VERSION.containsMatchIn(details.substring(found.end))
        return NamedDetails(title.takeIf { isTitle }, details.blank(if (hasVersion) minOf(found.end + 2, end) else found.end, end))
    }

    private fun findQuality(
        details: String,
        videoCodec: VideoCodec?,
        audio: List<AudioFormat>,
        isDual: Boolean,
    ): Quality {
        val resolution = findResolution(details)
        val source = findSource(details)
        if (source != null && source <= ReleaseSource.REGIONAL) return Quality(resolution, source)

        val isSmall = resolution == Resolution.P480 || resolution == Resolution.P576
        if (REMUX.containsMatchIn(details)) {
            return Quality(resolution, source ?: ReleaseSource.BLURAY.takeUnless { isSmall }, QualityModifier.REMUX)
        }
        val hasLosslessAudio = audio.any { it.codec in LOSSLESS }
        // Discs are known by their codec, as encoders name theirs x264 or x265.
        val isPlainDisc = source == ReleaseSource.BLURAY &&
            !isSmall &&
            resolution != Resolution.P720 &&
            hasLosslessAudio &&
            DISC_CODEC.containsMatchIn(details) &&
            PLAIN_BLURAY.containsMatchIn(details)
        val modifier = when {
            clean.isDiscImage -> QualityModifier.DISC

            DISC.containsMatchIn(details) && !isUntouchedStream(details, source) -> QualityModifier.DISC

            RAW_HD.containsMatchIn(details) -> QualityModifier.RAW

            source == ReleaseSource.TV && videoCodec == VideoCodec.MPEG2 -> QualityModifier.RAW

            // German groups name their remuxes like discs.
            isPlainDisc -> if (isDual) QualityModifier.REMUX else QualityModifier.DISC

            else -> QualityModifier.NONE
        }
        return Quality(resolution, source, modifier)
    }

    private fun isUntouchedStream(
        details: String,
        source: ReleaseSource?,
    ): Boolean = source != ReleaseSource.BLURAY && UNTOUCHED.containsMatchIn(details)

    private fun findResolution(details: String): Resolution? {
        val matches = RESOLUTION.findAll(details).toList()
        matches.firstNotNullOfOrNull { it.groups[3]?.value }?.let { return HEIGHTS[it.toInt()] }
        val resolutions = matches
            .mapNotNull { match ->
                val height = (match.groups[1] ?: match.groups[2])!!.value.toInt()
                HEIGHTS[height] ?: Resolution.P1080.takeIf { height >= 800 }
            }.distinct()
        if (resolutions.size > 1) unclear += ReleasePart.QUALITY
        return resolutions.firstOrNull()
            ?: BARE_RESOLUTION.find(details)?.let { HEIGHTS[it.groupValues[1].toInt()] }
            ?: Resolution.P1080.takeIf { FULL_HD.containsMatchIn(details) }
            ?: Resolution.P2160.takeIf { ULTRA_HD.containsMatchIn(details) }
    }

    private fun findSource(details: String): ReleaseSource? {
        var rest = details
        val found = mutableListOf<Pair<ReleaseSource, Int>>()
        for ((source, patterns) in SOURCES) {
            for (pattern in patterns) {
                val match = pattern.find(rest) ?: continue
                if (found.none { it.first == source }) found += source to match.range.first
                // "DVDSCR" isn't also a DVD.
                rest = rest.without(pattern)
            }
        }
        found.firstOrNull { (source, _) -> source <= ReleaseSource.REGIONAL }?.let { return it.first }
        if (found.size > 1) unclear += ReleasePart.QUALITY
        return found.minByOrNull { it.second }?.first
    }

    private fun findRevision(
        details: String,
        found: FoundEpisodes?,
    ): Revision {
        val repacks = REPACK.findAll(details).toList()
        val corrections = (repacks + PROPER.findAll(details)).map { (it.groups[1]?.value?.toInt() ?: 1) + 1 }
        val episodeVersion = found?.let {
            VERSION_OF_EPISODE.find(original.substring(it.start, minOf(it.end + 2, original.length)))
        }
        val version = (episodeVersion ?: VERSION.find(details))?.groupValues?.get(1)?.toInt()
        return Revision(
            version = (corrections + listOfNotNull(version)).maxOrNull() ?: 1,
            real = REAL.findAll(details).count(),
            isRepack = repacks.isNotEmpty(),
        )
    }
}

private fun String.without(pattern: Regex): String = pattern.replace(this) { " ".repeat(it.value.length) }

private class FoundLanguages(
    val languages: ReleaseLanguages,
    /** Whether it has a second language next to German, which such releases call "DL". */
    val isDual: Boolean,
    val isUnclear: Boolean,
)

/** Finds the languages in the [text] of a description. Everything that was read is removed, so that nothing counts twice. */
private class LanguageSearch(
    private var text: String,
) {
    private val audio = sortedSetOf<String>()
    private val subtitles = sortedSetOf<String>()
    private var hasOriginal = false

    fun find(): FoundLanguages {
        // First, as other tags are removed from the text.
        val listed = take(LISTED_SUBTITLES)
        for (source in SOURCE_TAGS) text = text.without(source)
        val burnedIn = take(BURNED_IN)
        if (burnedIn.any { it.groups[1] != null }) subtitles += "kor"
        val hasBurnedInSubtitles = take(SHORT_BURNED_IN).isNotEmpty() || burnedIn.isNotEmpty()
        findSubtitles(listed)

        if (take(BRAZILIAN).isNotEmpty()) audio += "por"
        val several = take(SEVERAL_LANGUAGES).map { it.value }
        val hasSeveral = several.isNotEmpty()
        val dual = take(DUAL_LANGUAGE).map { it.value }
        val original = take(ORIGINAL_LANGUAGE) + take(SHORT_ORIGINAL_LANGUAGE)
        if (original.isNotEmpty()) hasOriginal = true
        val isDubbed = take(DUBBED).isNotEmpty()
        findWords()
        if (dual.isNotEmpty() && audio.isNotEmpty()) {
            hasOriginal = true
            if ("ML" in dual) audio += "eng"
        }
        return FoundLanguages(
            languages = ReleaseLanguages(
                audio = audio.toSet(),
                hasOriginal = hasOriginal,
                hasSeveral = hasSeveral || dual.isNotEmpty(),
                isDual = several.all(TWO_LANGUAGES::containsMatchIn) && "ML" !in dual && (hasSeveral || dual.isNotEmpty()),
                subtitles = subtitles.toSet(),
                hasBurnedInSubtitles = hasBurnedInSubtitles,
            ),
            isDual = dual.isNotEmpty(),
            // Another language than the original, but which one?
            isUnclear = isDubbed && audio.isEmpty() && !hasSeveral && dual.isEmpty(),
        )
    }

    private fun take(pattern: Regex): List<MatchResult> {
        val matches = pattern.findAll(text).toList()
        if (matches.isNotEmpty()) text = text.without(pattern)
        return matches
    }

    private fun findSubtitles(listed: List<MatchResult>) {
        if (take(ORIGINAL_WITH_FRENCH_SUBTITLES).isNotEmpty()) {
            subtitles += "fra"
            hasOriginal = true
        }
        take(SEVERAL_SUBTITLES)
        if (take(ENGLISH_SUBTITLES).isNotEmpty()) subtitles += "eng"
        if (take(NORDIC).isNotEmpty()) subtitles += listOf("dan", "fin", "nor", "swe")
        for (match in listed + take(LANGUAGES_WITH_SUBTITLES) + take(SUBTITLES_WITH_LANGUAGES)) {
            LANGUAGE_WORD.findAll(match.groupValues[1]).mapNotNullTo(subtitles) { LANGUAGES[it.value.lowercase()] }
        }
        take(SUBTITLES)
    }

    private fun findWords() {
        val words = WORD.findAll(text).toList()
        words.forEachIndexed { index, word ->
            val previous = words.getOrNull(index - 1)
            val next = words.getOrNull(index + 1)
            val isListed = areListed(previous, word) || areListed(word, next) || isInBrackets(word) ||
                word.value != withoutTrackCount(word.value)
            languageOf(word.value, isListed)?.let(audio::add)
        }
    }

    private fun areListed(
        first: MatchResult?,
        second: MatchResult?,
    ): Boolean {
        if (first == null || second == null || !first.canBeLanguage() || !second.canBeLanguage()) return false
        return LANGUAGE_LIST_SIGN.matches(text.substring(first.range.last + 1, second.range.first))
    }

    private fun MatchResult.canBeLanguage(): Boolean {
        val word = withoutTrackCount(value)
        return word.lowercase() in LANGUAGES && (word.last().isUpperCase() || (word.length > 2 && word.first().isUpperCase()))
    }

    private fun isInBrackets(word: MatchResult): Boolean {
        val isOpened = text.getOrNull(word.range.first - 1)?.let { it in "[(" } == true
        return isOpened && text.getOrNull(word.range.last + 1)?.let { it in "])" } == true
    }
}
