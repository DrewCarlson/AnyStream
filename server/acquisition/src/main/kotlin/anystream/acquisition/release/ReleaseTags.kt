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

/*
 * Patterns use <L> for a letter or digit, <A> for the start of a word and <Z> for its end. They're applied to a text in
 * which dots and underscores were replaced by spaces, see spacedText.
 */

private const val LETTER = """[\p{L}\p{N}]"""

private fun pattern(
    text: String,
    options: Set<RegexOption>,
): Regex {
    val complete = text
        .replace("<A>", "(?<!$LETTER)")
        .replace("<Z>", "(?!$LETTER)")
        .replace("<L>", LETTER)
    // Letters and digits of all languages count.
    return Regex("(?U)$complete", options)
}

internal fun anyCase(text: String): Regex = pattern(text, setOf(RegexOption.IGNORE_CASE))

internal fun exactCase(text: String): Regex = pattern(text, emptySet())

/** The words of releases for languages, by their ISO 639-2/T code. */
private val LANGUAGE_WORDS = mapOf(
    "eng" to "english en eng",
    "deu" to "german deutsch de ger deu deutsche deutscher",
    "fra" to "french francais français truefrench vff vfq vfi vf vf2 fr fre fra",
    "ita" to "italian italiano it ita",
    "spa" to "spanish castellano espanol español latino es spa esp",
    "jpn" to "japanese ja jpn jap",
    "kor" to "korean ko kor",
    "zho" to "chinese mandarin cantonese zh chi zho chs cht",
    "rus" to "russian ru rus",
    "pol" to "polish pldub pllek pl pol",
    "nld" to "dutch flemish nl dut nld",
    "dan" to "danish da dan",
    "swe" to "swedish sv swe",
    "nor" to "norwegian no nor",
    "fin" to "finnish fi fin",
    "isl" to "icelandic ice isl",
    "por" to "portuguese dublado brazilian pt por",
    "ces" to "czech cz cs cze ces",
    "slk" to "slovak sk slo slk",
    "hun" to "hungarian hu hun",
    "ron" to "romanian rodubbed ro rum ron",
    "bul" to "bulgarian bgaudio bg bul",
    "ukr" to "ukrainian uk ukr",
    "tur" to "turkish dublaj tr tur",
    "ell" to "greek el gre ell",
    "heb" to "hebrew hebdubbed heb he",
    "ara" to "arabic ar ara",
    "hin" to "hindi hin hi",
    "tam" to "tamil tam",
    "tel" to "telugu tel",
    "mal" to "malayalam mal",
    "kan" to "kannada kan",
    "ben" to "bengali ben",
    "mar" to "marathi",
    "pan" to "punjabi",
    "guj" to "gujarati",
    "urd" to "urdu urd",
    "fas" to "persian farsi per fas",
    "tha" to "thai tha",
    "vie" to "vietnamese vie",
    "ind" to "indonesian ind",
    "msa" to "malay",
    "tgl" to "tagalog filipino",
    "cat" to "catalan",
    "eus" to "basque",
    "glg" to "galician",
    "hrv" to "croatian hrv",
    "srp" to "serbian srp",
    "slv" to "slovenian slv",
    "bos" to "bosnian",
    "mkd" to "macedonian",
    "sqi" to "albanian",
    "lit" to "lithuanian lit",
    "lav" to "latvian lav lat",
    "est" to "estonian",
    "kat" to "georgian",
    "mon" to "mongolian",
)
internal val LANGUAGES: Map<String, String> = LANGUAGE_WORDS.flatMap { (code, words) -> words.split(' ').map { it to code } }.toMap()

/** Short words that also count without another language next to them. */
private val SAFE_SHORT_LANGUAGES = setOf("PL", "NL", "CZ", "FR", "VF", "VFF", "VFQ", "VFI", "VF2")

private fun anyOf(words: Collection<String>): String =
    words.sortedWith(compareBy({ -it.length }, { it })).joinToString("|", prefix = "(?:", postfix = ")")

private val LANGUAGE = anyOf(LANGUAGES.keys)
private val LONG_LANGUAGE = anyOf(LANGUAGES.keys.filter { it.length > 3 })
internal val LANGUAGE_WORD = anyCase(LANGUAGE)
internal val LONG_LANGUAGE_TAG = anyCase("<A>$LONG_LANGUAGE<Z>")
private val SHORT_LANGUAGE_TAG = exactCase(
    "<A>${anyOf(LANGUAGES.keys.filter { it.length == 3 }.flatMap(::withCapitals) + SAFE_SHORT_LANGUAGES)}<Z>",
)

/** `ITA`, and `iTA` as groups like to write it. */
private fun withCapitals(word: String): List<String> =
    listOf(word.uppercase()) + word.indices.map { index -> word.uppercase().replaceRange(index, index + 1, word[index].toString()) }

private val TRACK_COUNT = Regex("""^\d[xX]""")

internal fun withoutTrackCount(word: String): String = word.replace(TRACK_COUNT, "")

/**
 * The language that [taggedWord] stands for. Short ones like `IT` and `no` are usually something else, unless they're
 * in a list with other languages.
 */
internal fun languageOf(
    taggedWord: String,
    isListed: Boolean,
): String? {
    val word = withoutTrackCount(taggedWord)
    val code = LANGUAGES[word.lowercase()] ?: return null
    val isUppercase = word == word.uppercase()
    val isCertain = when {
        word in SAFE_SHORT_LANGUAGES -> true
        word.length <= 2 -> isListed && isUppercase
        word.length == 3 -> word.count(Char::isUpperCase) >= 2 || (isListed && word.first().isUpperCase())
        else -> true
    }
    return code.takeIf { isCertain }
}

/** Group 1 or 2 has the height, or group 3 the one after converting it. */
internal val RESOLUTION = anyCase(
    """<A>(?:(\d{3,4}) ?[pi](?:\d{2})?(?:hevc|avc)?<Z>|""" +
        """\d{3,4} ?x ?(2160|1440|1080|1036|960|816|800|720|576|540|480|360)<Z>|(?:4k ?to ?)(\d{4})p?<Z>)""",
)
internal val BARE_RESOLUTION = anyCase("""[\[(](1080|720|2160)[\])]""")
internal val FULL_HD = anyCase("""<A>full ?hd<Z>|<A>fhd<Z>""")
internal val ULTRA_HD = anyCase("""<A>(?:4k|uhd|ultra ?hd|uhd ?rip|uhd ?remux)<Z>""")

private val WORKPRINT = listOf(anyCase("""<A>work ?print<Z>"""), exactCase("""<A>WP<Z>"""))
private val CAM = listOf(
    anyCase("""<A>(?:hd|hq|new|web)[ -]?cam(?:[ -]?rip)?<Z>|<A>cam[ -]?rip<Z>"""),
    exactCase("""<A>(?:CAM|Cam)<Z>"""),
)
private val TELESYNC = listOf(
    anyCase(
        """<A>(?:hd|hq|pdvd)[ -]?ts(?:rip)?<Z>|<A>ts[ -]?rip<Z>|<A>tele[ -]?synch?<Z>|""" +
            """<A>pre?[ -]?dvd(?:[ -]?rip)?<Z>|<A>pdvd(?:rip)?<Z>""",
    ),
    exactCase("""<A>TS<Z>"""),
)
private val TELECINE = listOf(
    anyCase("""<A>hd[ -]?tc(?:rip)?<Z>|<A>tele[ -]?cine<Z>"""),
    exactCase("""<A>TC<Z>"""),
)
private val SCREENER = listOf(anyCase("""<A>(?:dvd|bd|br|web|hd)?[ -]?scr(?:eener)?<Z>"""))
private val REGIONAL = listOf(exactCase("""<A>R[3-6]<Z>"""))
private val BLURAY = listOf(
    anyCase(
        """<A>(?:uhd[ -]?)?blu[ -]?ray(?:[ -]?rip)?<Z>|<A>b[dr][ -]?rip<Z>|<A>bd[ -]?mux<Z>|<A>(?:uhd|bd)[ -]?remux<Z>|""" +
            """<A>bd(?:25|50|66|100|mv)<Z>|<A>uhd[ -]?rip<Z>|<A>hd[ -]?dvd(?:rip)?<Z>""",
    ),
    // Not the country in "PT-BR" or "POR-BR".
    exactCase("""<A>BD<Z>|(?<![Pp][Tt][ -])(?<![Pp][Oo][Rr][ -])<A>BR<Z>"""),
)
private val WEB_RIP = listOf(anyCase("""<A>web[ -]?rip<Z>|<A>web[ -]?cap<Z>"""))
private val WEB_DL = listOf(
    anyCase("""<A>web[ -]?(?:dl|hd|mux)(?:[ -]?mux|[ -]?rip)?<Z>|<A>dl[ -]?mux<Z>|<A>itunes[ -]?hd<Z>"""),
    exactCase("""<A>(?:WEB|Web)<Z>|<A>web<Z>(?= [xhXH] ?26)"""),
)
private val TV = listOf(
    anyCase(
        """<A>(?:a|u)?hdtv(?:[ -]?rip)?<Z>|<A>[ps]dtv<Z>|<A>dsr(?:ip)?<Z>|<A>(?:tv|sat|dth|iptv|dvb)[ -]?rip<Z>|""" +
            """<A>dvb(?:-?[stc]2?)?<Z>|<A>raw[ -]?hd<Z>""",
    ),
)
private val DVD = listOf(anyCase("""<A>dvd[ -]?(?:rip|mux|[59r])<Z>"""), exactCase("""<A>DVD<Z>"""))

/** In the order in which they're looked for. */
internal val SOURCES: List<Pair<ReleaseSource, List<Regex>>> = listOf(
    ReleaseSource.WORKPRINT to WORKPRINT,
    ReleaseSource.CAM to CAM,
    ReleaseSource.TELESYNC to TELESYNC,
    ReleaseSource.TELECINE to TELECINE,
    ReleaseSource.SCREENER to SCREENER,
    ReleaseSource.REGIONAL to REGIONAL,
    ReleaseSource.BLURAY to BLURAY,
    ReleaseSource.WEB_RIP to WEB_RIP,
    ReleaseSource.WEB_DL to WEB_DL,
    ReleaseSource.TV to TV,
    ReleaseSource.DVD to DVD,
)
internal val SOURCE_TAGS: List<Regex> = SOURCES.flatMap { it.second }

internal val REMUX = anyCase("""<A>(?:(?:bd|uhd|hybrid|web|dvd|blu-?ray)[ -]?)?remux<Z>""")
internal val DISC = anyCase(
    """<A>(?:complete|full)[ -]?(?:uhd[ -]?)?(?:blu[ -]?ray|bd|disc|dvd)<Z>|<A>bd(?:25|50|66|100|mv)<Z>|""" +
        """<A>dvd[ -]?[59r]<Z>|<A>untouched<Z>""",
)
internal val UNTOUCHED = anyCase("""<A>untouched<Z>""")
internal val RAW_HD = anyCase("""<A>raw[ -]?hd<Z>""")
internal val PLAIN_BLURAY = anyCase("""<A>(?:uhd[ -]?)?blu[ -]?ray<Z>""")

/** How the codec is written for discs, encoders write x264 or H.264. */
internal val DISC_CODEC = anyCase("""<A>(?:avc|vc-?1|hevc)<Z>""")
internal val VIDEO_CODECS: List<Pair<VideoCodec, Regex>> = listOf(
    VideoCodec.H265 to anyCase("""<A>(?:[xh] ?265|hevc(?:10)?)<Z>|\d{3,4}phevc<Z>"""),
    VideoCodec.H264 to anyCase("""<A>(?:[xh] ?264|avc|hi10p?)<Z>|\d{3,4}pavc<Z>"""),
    VideoCodec.AV1 to anyCase("""<A>av1<Z>"""),
    VideoCodec.VP9 to anyCase("""<A>vp9<Z>"""),
    VideoCodec.VC1 to anyCase("""<A>vc-?1<Z>"""),
    VideoCodec.MPEG2 to anyCase("""<A>mpeg-?2<Z>"""),
    VideoCodec.MPEG4 to anyCase("""<A>(?:xvid|divx|mpeg-?4)<Z>"""),
)
internal val BIT_DEPTH = anyCase("""<A>(8|10|12)[ -]?bits?<Z>""")
internal val TEN_BITS = anyCase("""<A>hi10p?<Z>|<A>hevc10<Z>""")
private val HDR = anyCase("""<A>hdr(?:10)?<Z>(?!\+)""")
private val SHORT_DOLBY_VISION = exactCase("""<A>DV<Z>""")
internal val HDR_KINDS: List<Pair<HdrKind, Regex>> = listOf(
    HdrKind.HDR10_PLUS to anyCase("""<A>hdr10(?:\+|p<Z>|[ -]?plus<Z>)"""),
    HdrKind.HDR10 to HDR,
    HdrKind.DOLBY_VISION to anyCase("""<A>(?:dovi|dolby ?vision)<Z>"""),
    HdrKind.DOLBY_VISION to SHORT_DOLBY_VISION,
    HdrKind.HLG to anyCase("""<A>hlg<Z>"""),
)

private val AUDIO_WORDS: List<Pair<AudioCodec, String>> = listOf(
    AudioCodec.DTS_HD_MA to """dts-?hd[ -]?ma|dts-?ma""",
    AudioCodec.DTS_X to """dts-?x""",
    AudioCodec.DTS_HD to """dts-?hd(?:[ -]?hra?)?""",
    AudioCodec.DTS_ES to """dts-?es""",
    AudioCodec.DTS to """dts""",
    AudioCodec.TRUEHD to """true-?hd""",
    AudioCodec.EAC3 to """e-?ac-?3|ddpa?|dd\+a?""",
    AudioCodec.AC3 to """ac-?3|dd(?=[ -]?\d)""",
    AudioCodec.AAC to """(?:he-?)?aac""",
    AudioCodec.FLAC to """flac""",
    AudioCodec.PCM to """l?pcm""",
    AudioCodec.OPUS to """opus""",
    AudioCodec.MP3 to """mp3""",
    AudioCodec.VORBIS to """vorbis|ogg""",
)
private val AUDIO = anyCase(
    """<A>(?:\dx)?(?:(atmos)[ -]?)?(?:""" + AUDIO_WORDS.joinToString("|") { "(${it.second})" } +
        """)(?:[ .-]?(\d\.\d)(?!\d)|([257]1|20|10)(?!\d))?(?:[ -]?(atmos))?(?:[ .-]?(\d\.\d)(?!\d))?<Z>""",
)
private val AUDIO_WITH_ATMOS = anyCase("""ddpa|dd\+a""")
private val CHANNELS = anyCase("""(?<![\d.])([1-9]\.[0-2])(?![\d.])|<A>([268])ch<Z>""")
private val CHANNEL_COUNTS = mapOf("2" to "2.0", "6" to "5.1", "8" to "7.1")
private val ATMOS = anyCase("""<A>atmos<Z>""")

/** The sound stated in [text], and what is left of the text. */
internal fun findAudio(text: String): Pair<List<AudioFormat>, String> {
    val formats = LinkedHashSet<AudioFormat>()
    val rest = AUDIO.replace(text) { match ->
        val groups = match.groups.map { it?.value }
        val index = AUDIO_WORDS.indices.first { groups[it + 2] != null }
        val (channels, digits, atmos, lastChannels) = groups.drop(AUDIO_WORDS.size + 2)
        formats += AudioFormat(
            codec = AUDIO_WORDS[index].first,
            channels = channels ?: digits?.let { "${it[0]}.${it[1]}" } ?: lastChannels,
            isAtmos = groups[1] != null || atmos != null || AUDIO_WITH_ATMOS.containsMatchIn(match.value),
        )
        " ".repeat(match.value.length)
    }
    val hasAtmos = ATMOS.containsMatchIn(rest)
    val channels = CHANNELS.find(rest)?.let { it.groups[1]?.value ?: CHANNEL_COUNTS[it.groups[2]?.value] }
    val found = formats.toList()
    if (!hasAtmos && channels == null) return found to rest
    val complete = when (found.size) {
        0 -> {
            listOf(AudioFormat(channels = channels, isAtmos = hasAtmos))
        }

        1 -> {
            found.map { it.copy(channels = it.channels ?: channels, isAtmos = it.isAtmos || hasAtmos) }
        }

        else -> {
            val index = found.indexOfFirst { hasAtmos && (it.codec == AudioCodec.TRUEHD || it.codec == AudioCodec.EAC3) }
            found.mapIndexed { i, format -> if (i == index) format.copy(isAtmos = true) else format }
        }
    }
    return complete to rest
}

internal val THREE_D = anyCase("""<A>3d<Z>|<A>h(?:alf)?[ -]?(?:sbs|ou)<Z>""")

/** How the services are written, with their usual short name. */
private val SERVICES = mapOf(
    "AMZN" to "AMZN",
    "AMAZON" to "AMZN",
    "NF" to "NF",
    "NETFLIX" to "NF",
    "DSNP" to "DSNP",
    "DISNEY" to "DSNP",
    "DSNY" to "DSNP",
    "STARZ" to "STZ",
    "ATV" to "ATVP",
) + listOf(
    "HMAX",
    "ATVP",
    "HULU",
    "PCOK",
    "PMTP",
    "STAN",
    "CRAV",
    "VUDU",
    "ROKU",
    "STZ",
    "TUBI",
    "VIKI",
    "HIDI",
    "FUNI",
    "SKST",
    "VRV",
    "BCORE",
    "JOYN",
    "WOWTV",
    "DCU",
    "iP",
    "iT",
    "CR",
    "MAX",
    "MA",
    "RED",
    "NOW",
    "SHO",
    "ALL4",
    "ITV",
    "CBS",
    "CBC",
    "RTL",
    "ADN",
    "ZDF",
    "ARD",
).associateWith { it }
private val SERVICE_BEFORE_WEB = exactCase("""<A>(<L>+)\+? (?=(?:WEB|Web|web)[ -]?(?:DL|Dl|dl|RIP|Rip|rip|HD)?<Z>)""")

/** Those that can't be anything else, so that they also count at other places. */
private val CLEAR_SERVICE = exactCase(
    """<A>(AMAZON|AMZN|ATV|ATVP|BCORE|DISNEY|DSNP|DSNY|HMAX|HULU|NETFLIX|NF|PCOK|PMTP)<Z>""",
)

internal fun findService(text: String): String? =
    SERVICE_BEFORE_WEB
        .findAll(text)
        .map { it.groupValues[1] }
        .firstNotNullOfOrNull { word -> SERVICES[word] ?: SERVICES[word.uppercase()]?.takeIf { word.length > 3 } }
        ?: CLEAR_SERVICE.find(text)?.let { SERVICES[it.value] }

internal val REPACK = anyCase("""<A>(?:repack|rerip) ?(\d)?<Z>""")
internal val PROPER = anyCase("""<A>proper ?(\d)?<Z>""")

/** Only in capital letters, since it's also a word of titles. */
internal val REAL = exactCase("""<A>REAL<Z>""")
internal val VERSION = anyCase("""(?:(?<=\d)|(?<=\d[pi])|(?<=[ \[(]))v([2-9])<Z>""")

private const val ANNIVERSARY = """\d{2,3}(?:st|nd|rd|th) anniversary(?: (?:edition|cut))?"""
internal val EDITION = anyCase(
    """<A>(?:director'?s[ -]cut|directors[ -]edition|extended(?: (?:cut|edition|version|directors cut))?|""" +
        """(?:the )?final[ -]cut|theatrical(?: (?:cut|edition|version|release))?|""" +
        """unrated(?: (?:cut|edition|version|directors cut))?|uncut(?: (?:edition|version))?|uncensored|""" +
        """special[ -]edition|collector'?s[ -]edition|""" +
        """ultimate(?: (?:cut|edition|collector'?s edition|hunter edition))|imax(?: (?:edition|enhanced))?|""" +
        """open[ -]matte|redux|assembly[ -]cut|despeciali[sz]ed(?: edition)?|(?:4k )?remastered|""" + ANNIVERSARY +
        """|criterion(?: (?:collection|edition))?|alternat(?:e|ive) (?:cut|ending)|rogue[ -]cut|producer'?s[ -]cut|""" +
        """international[ -]cut|[2-4]in1|encore edition|restored|""" +
        """(?:signature|diamond|platinum|anniversary|limited|deluxe) edition|superbit)<Z>""",
)
internal val SHORT_DIRECTORS_CUT = exactCase("""<A>DC<Z>""")

/** At the end of a title, in front of the year. */
internal val EDITION_BEFORE_YEAR = anyCase(
    """(?<= )(?:director'?s cut|extended(?: (?:cut|edition|version|directors cut))?|final cut|""" +
        """theatrical(?: (?:cut|edition|version))?|unrated(?: (?:cut|edition|version))?|uncut(?: version)?|""" +
        """special edition|collector'?s edition|ultimate (?:cut|edition)|open matte|redux|assembly cut|""" +
        """despecialized(?: edition)?|remastered|""" + ANNIVERSARY + """|rogue cut) *$""",
)

internal val ORIGINAL_WITH_FRENCH_SUBTITLES = anyCase("""<A>vost(?:fr|f|a|e)?<Z>""")
internal val BURNED_IN = anyCase("""<A>(?:hard[ -]?coded(?:[ -]?subs?)?|hc[ -]?subs?|hard[ -]?sub(?:s|bed)?|(kor)[ -]?subs?)<Z>""")
internal val SHORT_BURNED_IN = exactCase("""<A>HC<Z>""")
internal val SEVERAL_SUBTITLES = anyCase("""<A>(?:multi(?:ple)?|m|dual|\d+)[ -]?sub(?:s|titles?|bed)?<Z>""")
internal val ENGLISH_SUBTITLES = anyCase("""<A>e[ -]?subs?<Z>""")
internal val LANGUAGES_WITH_SUBTITLES = anyCase(
    """<A>($LANGUAGE(?:[ ]?[+&,/-][ ]?$LANGUAGE)*)[ -]?(?:soft|forced)?[ -]?sub(?:s|bed|titles?|titled|title)?<Z>""",
)
internal val SUBTITLES_WITH_LANGUAGES = anyCase(
    """<A>sub(?:s|titles?|bed)?[ :-]*($LANGUAGE(?:(?: ?[+&,/-] ?| )$LANGUAGE)*)<Z>""",
)

/** Each in brackets of its own, like `[Multiple Subtitle][ENG][POR-BR]`. */
internal val LISTED_SUBTITLES = anyCase("""<A>multiple subtitles?] ?((?:\[$LANGUAGE(?:-[a-z]{2,3})?] ?)+)""")
internal val NORDIC = anyCase("""<A>nordic(?:[ -]?subs?)?<Z>""")
internal val SUBTITLES = anyCase("""<A>(?:sub(?:s|bed|titles?)?|(?:legendado))<Z>""")
internal val SEVERAL_LANGUAGES = anyCase(
    """<A>(?:multi(?:[ -]?(?:\d|audio|lang(?:uages?)?))?|(?:dual|tri|triple)(?:[ -]?audio)?|\d ?audios?)<Z>""",
)

/** What of [SEVERAL_LANGUAGES] means exactly two. */
internal val TWO_LANGUAGES = Regex("^(?:dual|2)", RegexOption.IGNORE_CASE)

/** German releases: with the original language, and "ML" also with English. */
internal val DUAL_LANGUAGE = exactCase("""<A>(DL|ML)<Z>""")
internal val ORIGINAL_LANGUAGE = anyCase("""<A>(?:original|orig)(?: audio)?<Z>(?! (?:cut|version|edition))""")
internal val SHORT_ORIGINAL_LANGUAGE = exactCase("""<A>VO<Z>""")
internal val BRAZILIAN = anyCase("""<A>(?:pt|por)[ -]?br<Z>""")
internal val DUBBED = anyCase("""<A>(?:dub(?:s|bed)?|dabing|dual[ -]?dub)<Z>""")

/** Without the movie or episode, unless it's added to it. */
internal val BONUS_MATERIAL = anyCase(
    """(?<![+&]|[+&] |with |incl |plus )<A>(?:extras|bonus(?: (?:disc|dvd|material|features))?|featurettes?|trailers?|teasers?|""" +
        """sample|(?:the )?making ?of|behind the scenes|deleted scenes)<Z>""",
)

private val OTHER_TAGS = anyCase(
    """<A>(?:internal|limited|read ?nfo|nfofix|dirfix|ws|fs|hybrid|retail|pal|ntsc|sdr|untouched|custom|festival|""" +
        """complete|batch|hdrip|hdlight|mhd|x?hq|10b|eac3d|encode|hfr|60fps|50fps|dubbed|subbed|dub|sub|dabing|dualaudio)<Z>""",
)

/** Never part of a title, so the title ends before it. */
internal val DESCRIPTION = anyCase(
    """<A>(?:\d{3,4}[pi](?:\d\d)?(?:hevc|avc)?|\d{3,4}x\d{3,4}|4kto\d+p?|[xh] ?26[456]|hevc|xvid|divx|""" +
        """(?:uhd[ -]?)?blu-?ray(?:[ -]?rip)?|b[dr]-?rip|(?:bd|uhd)?-?remux|web-?(?:dl|rip|hd|mux)(?:mux)?|dl-?mux|""" +
        """(?:a|u)?hdtv(?:rip)?|[ps]dtv|dsrip|dvd-?rip|dvd-?[59]|dvd-?scr|(?:hd|hq)-?(?:ts|cam|tc)(?:rip)?|cam-?rip|""" +
        """telesynch?|telecine|hdr10(?:p|plus)?|dovi|uhd|bd(?:25|50|66|100|mv)|truehd|e?ac3|aac(?:2\.0|5\.1)?|""" +
        """dd[p+]?\d\.\d|dts(?:-?hd)?(?:-?ma)?(?:-?x)?|flac|\d{1,2}-?bits?|hi10p?|av1|vp9|web(?= [xh] ?26))<Z>""",
)

/** Also words of titles, so they only count next to other tags. */
private val WEAK_TAGS: List<Regex> = SOURCE_TAGS + HDR_KINDS.map { it.second } + listOf(
    REMUX,
    DISC,
    ULTRA_HD,
    FULL_HD,
    EDITION,
    SHORT_DIRECTORS_CUT,
    REPACK,
    PROPER,
    REAL,
    SEVERAL_LANGUAGES,
    DUAL_LANGUAGE,
    SHORT_ORIGINAL_LANGUAGE,
    ORIGINAL_WITH_FRENCH_SUBTITLES,
    BURNED_IN,
    SHORT_BURNED_IN,
    SEVERAL_SUBTITLES,
    LANGUAGES_WITH_SUBTITLES,
    SUBTITLES_WITH_LANGUAGES,
    NORDIC,
    ENGLISH_SUBTITLES,
    THREE_D,
    OTHER_TAGS,
    SERVICE_BEFORE_WEB,
    CLEAR_SERVICE,
    AUDIO,
    BIT_DEPTH,
)
private val TAGS_BEFORE_DESCRIPTION = WEAK_TAGS + listOf(LONG_LANGUAGE_TAG, SHORT_LANGUAGE_TAG, DESCRIPTION)

/** A tag behind one of these words is part of a title, like in "The French". */
private val WORD_BEFORE_TITLE = anyCase(
    """<A>(?:the|a|an|my|our|his|her|of|in|to|for|from|and|good|no|this|that|le|la|der|die|das)[ -]+$""",
)

/** Where the tags directly in front of [end] start, [end] without any. */
internal fun startOfTags(
    text: String,
    start: Int,
    end: Int,
): Int {
    val tags = TAGS_BEFORE_DESCRIPTION
        .flatMap { tag -> tag.findAll(text).map { it.range.first to it.range.last + 1 } }
        .filter { (first, last) -> first >= start && last in first + 1..end }
    var position = end
    while (true) {
        var wordEnd = position
        while (wordEnd > start && !text[wordEnd - 1].isLetterOrDigit()) wordEnd--
        val next = tags.filter { it.second in wordEnd..position }.minOfOrNull { it.first } ?: return position
        if (next >= position || WORD_BEFORE_TITLE.containsMatchIn(text.substring(start, next))) return position
        position = next
    }
}

private val TECHNICAL_WORD = anyCase(
    """^(?:dl|rip|hd|es|x|ma|hdma|ray|mux|\d+|\d{1,2}bit|sub(?:s|bed)?|end|part\d*|cd\d|disc\d|(?:s\d+)?e\d+(?:v\d)?|s\d+)$""",
)
private val NOT_A_GROUP: List<Regex> =
    WEAK_TAGS + VIDEO_CODECS.map { it.second } + listOf(DESCRIPTION, RESOLUTION, SUBTITLES, DUBBED, ORIGINAL_LANGUAGE, TECHNICAL_WORD)

/** Whether the complete [word] describes the release, so that it isn't the name of a group. */
internal fun isTag(word: String): Boolean = NOT_A_GROUP.any { it.matches(word) }

/** What brackets at the end can have besides the group. */
internal val BRACKET_TAGS: List<Regex> = SOURCE_TAGS + listOf(
    DESCRIPTION,
    AUDIO,
    RESOLUTION,
    BIT_DEPTH,
    SEVERAL_LANGUAGES,
    DUBBED,
    SUBTITLES,
    REMUX,
    EDITION,
    SEVERAL_SUBTITLES,
    ENGLISH_SUBTITLES,
    LANGUAGES_WITH_SUBTITLES,
    anyCase("""<A>batch<Z>"""),
)

internal val GROUP_WITH_LANGUAGE = anyCase("""(-[^\W_]\w*)[ .]$LONG_LANGUAGE$""")
