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
package anystream.acquisition.decision

import anystream.models.KNOWN_LANGUAGES
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyChoiceInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyMissing

/** The [PolicyItem.type]s, which are stored and can't change. */
internal object PolicyType {
    const val PICTURE = "picture"
    const val LANGUAGE = "language"
    const val GROUP_BEFORE = "group_before"
    const val GROUP = "group"
    const val CODEC = "codec"
    const val HDR = "hdr"
    const val SPEAKERS = "speakers"
    const val AUDIO = "audio"
    const val EXTRA_LANGUAGES = "extra_languages"
    const val SIZE = "size"
    const val SERVICE = "service"
    const val WORDS = "words"
    const val BIT_DEPTH = "bit_depth"
    const val SUBTITLES = "subtitles"
    const val PROTOCOL = "protocol"
    const val SITE = "site"
    const val FREELEECH = "freeleech"

    /** What a file doesn't have anymore once it's downloaded. */
    val OF_DOWNLOADS = setOf(PROTOCOL, SITE, FREELEECH)

    /** Everything else counts like nothing after the last text. */
    val OF_TEXTS = setOf(GROUP, SERVICE, WORDS, SITE, SUBTITLES)

    /** Releases with something that isn't in the list are refused. */
    val WITHOUT_OTHERS = setOf(PICTURE, LANGUAGE)
}

/** The [PolicyChoice.value]s of languages, next to codes and pairs like `original+deu`. */
internal object PolicyLanguage {
    const val ORIGINAL = "original"
    const val SERVER = "server"
    const val ANY = "any"
    const val BOTH = "$ORIGINAL+$SERVER"
}

private val PICTURE_NAMES = mapOf("2160p" to "4K", "1080p" to "1080p", "720p" to "720p", "sd" to "SD")
private val SOURCE_NAMES = mapOf("bluray" to "Blu-ray", "web" to "Web", "tv" to "TV", "remux" to "Remux")

/** What a policy can have. Titles in the texts are left out, so that the same ones fit everywhere. */
class PolicyItems(
    /** An ISO 639-2/T code. */
    serverLanguage: String,
) {
    private val serverName = nameLanguage(serverLanguage)

    val all: List<PolicyItemInfo> = listOf(
        PolicyItemInfo(
            type = PolicyType.PICTURE,
            name = "Picture quality",
            help = "Best first. Anything set to Never is refused, and so is what isn't in the list.",
            choices = PICTURE_NAMES.map { (value, name) -> PolicyChoiceInfo(value, name) } +
                PICTURE_NAMES.flatMap { (value, name) -> SOURCE_NAMES.map { PolicyChoiceInfo("$value/${it.key}", "$name ${it.value}") } },
            refusesOthers = true,
            item = item(PolicyType.PICTURE, 10, PolicyMissing.REPLACE_LATER, "1080p", "720p"),
        ),
        PolicyItemInfo(
            type = PolicyType.LANGUAGE,
            name = "Language",
            help = "Both languages in one file is called dual audio. What isn't in the list is refused.",
            choices = listOf(
                PolicyChoiceInfo(PolicyLanguage.BOTH, "Original and $serverName", "Dual audio"),
                PolicyChoiceInfo(PolicyLanguage.ORIGINAL, "Original"),
                PolicyChoiceInfo(PolicyLanguage.SERVER, serverName),
                PolicyChoiceInfo(PolicyLanguage.ANY, "Any language"),
            ) + languages,
            refusesOthers = true,
            item = item(
                PolicyType.LANGUAGE,
                5,
                PolicyMissing.REPLACE_LATER,
                PolicyLanguage.BOTH,
                PolicyLanguage.ORIGINAL,
                PolicyLanguage.SERVER,
            ),
        ),
        PolicyItemInfo(
            type = PolicyType.GROUP_BEFORE,
            name = "Same group as before",
            help = "Keeps the episodes of a season alike.",
            choices = listOf(PolicyChoiceInfo("same", "Same group"), PolicyChoiceInfo("other", "Other groups")),
            isFixed = true,
            isForShows = true,
            item = item(PolicyType.GROUP_BEFORE, 5, PolicyMissing.WAIT, "same", "other"),
        ),
        PolicyItemInfo(
            type = PolicyType.GROUP,
            name = "Release group",
            help = "Who made the release, which is the last part of its name. All others come after those in the list.",
            takesText = true,
            textLabel = "Group",
            item = item(PolicyType.GROUP, 3),
        ),
        PolicyItemInfo(
            type = PolicyType.CODEC,
            name = "Video codec",
            help = "AV1 and HEVC make smaller files. Older TVs may need the server to transcode them.",
            choices = listOf(
                PolicyChoiceInfo("av1", "AV1", "The smallest files, for newer devices"),
                PolicyChoiceInfo("hevc", "HEVC", "Small files, plays on most TVs"),
                PolicyChoiceInfo("h264", "H.264", "Larger files, plays everywhere"),
            ),
            item = item(PolicyType.CODEC, 3, PolicyMissing.TAKE_OTHER, "av1", "hevc", "h264"),
        ),
        PolicyItemInfo(
            type = PolicyType.HDR,
            name = "HDR",
            help = "Brighter highlights and more colors on TVs that support it.",
            choices = listOf(
                PolicyChoiceInfo("dv", "Dolby Vision", "Also plays as HDR10 on other TVs"),
                PolicyChoiceInfo("hdr10plus", "HDR10+"),
                PolicyChoiceInfo("hdr10", "HDR10"),
                PolicyChoiceInfo("hlg", "HLG"),
                PolicyChoiceInfo("none", "No HDR"),
                PolicyChoiceInfo("dv_only", "Only Dolby Vision", "Has wrong colors on TVs without it"),
            ),
            item = item(PolicyType.HDR, 3, PolicyMissing.TAKE_OTHER, "dv", "hdr10plus", "hdr10", "hlg", "none")
                .run { copy(choices = choices + PolicyChoice("dv_only", isNever = true)) },
        ),
        PolicyItemInfo(
            type = PolicyType.SPEAKERS,
            name = "Speakers",
            help = "5.1 is surround sound. It also plays on two speakers.",
            choices = listOf(PolicyChoiceInfo("5.1", "5.1"), PolicyChoiceInfo("7.1", "7.1"), PolicyChoiceInfo("stereo", "Stereo")),
            item = item(PolicyType.SPEAKERS, 3, PolicyMissing.TAKE_OTHER, "5.1", "7.1", "stereo"),
        ),
        PolicyItemInfo(
            type = PolicyType.AUDIO,
            name = "Audio format",
            help = "Small formats sound good on most systems. Lossless needs a receiver and much more space.",
            choices = listOf(
                PolicyChoiceInfo("small", "Small", "Dolby Digital, AAC and Opus"),
                PolicyChoiceInfo("atmos", "Atmos", "Sound from above, with a receiver or soundbar for it"),
                PolicyChoiceInfo("dts", "DTS"),
                PolicyChoiceInfo("lossless", "Lossless", "TrueHD, DTS-HD MA, FLAC and PCM"),
            ),
            item = item(PolicyType.AUDIO, 1, PolicyMissing.TAKE_OTHER, "small", "atmos", "lossless"),
        ),
        PolicyItemInfo(
            type = PolicyType.EXTRA_LANGUAGES,
            name = "No extra languages",
            help = "Prefers files without languages you did not ask for.",
            choices = listOf(PolicyChoiceInfo("none", "Only my languages"), PolicyChoiceInfo("some", "More languages")),
            isFixed = true,
            item = item(PolicyType.EXTRA_LANGUAGES, 1, PolicyMissing.TAKE_OTHER, "none", "some"),
        ),
        PolicyItemInfo(
            type = PolicyType.SIZE,
            name = "File size",
            help = "Compared to what is usual for the length and the picture quality.",
            choices = listOf(PolicyChoiceInfo("small", "Small"), PolicyChoiceInfo("large", "Large")),
            isFixed = true,
            item = item(PolicyType.SIZE, 1, PolicyMissing.TAKE_OTHER, "small", "large"),
        ),
        PolicyItemInfo(
            type = PolicyType.SERVICE,
            name = "Streaming service",
            help = "Its short name in releases, like NF or AMZN. All others come after those in the list.",
            takesText = true,
            textLabel = "Service",
            item = item(PolicyType.SERVICE, 1),
        ),
        PolicyItemInfo(
            type = PolicyType.WORDS,
            name = "Words in the name",
            help = "Looks for whole words. Upper and lower case don't matter.",
            takesText = true,
            textLabel = "Words",
            item = item(PolicyType.WORDS, 1),
        ),
        PolicyItemInfo(
            type = PolicyType.BIT_DEPTH,
            name = "Color depth",
            help = "10-bit has smoother colors. Most phones and TVs play it only in HEVC and AV1.",
            choices = listOf(PolicyChoiceInfo("10", "10-bit"), PolicyChoiceInfo("8", "8-bit")),
            item = item(PolicyType.BIT_DEPTH, 1, PolicyMissing.TAKE_OTHER, "10", "8"),
        ),
        PolicyItemInfo(
            type = PolicyType.SUBTITLES,
            name = "Subtitles",
            help = "Languages of the subtitles in the file.",
            choices = listOf(PolicyChoiceInfo(PolicyLanguage.SERVER, serverName)) + languages,
            item = item(PolicyType.SUBTITLES, 1, PolicyMissing.TAKE_OTHER, PolicyLanguage.SERVER),
        ),
        PolicyItemInfo(
            type = PolicyType.PROTOCOL,
            name = "Download type",
            help = "Where the download comes from.",
            choices = listOf(PolicyChoiceInfo("torrent", "Torrent"), PolicyChoiceInfo("usenet", "Usenet")),
            item = item(PolicyType.PROTOCOL, 1, PolicyMissing.TAKE_OTHER, "torrent", "usenet"),
        ),
        PolicyItemInfo(
            type = PolicyType.SITE,
            name = "Site",
            help = "All others come after those in the list.",
            item = item(PolicyType.SITE, 1),
        ),
        PolicyItemInfo(
            type = PolicyType.FREELEECH,
            name = "Freeleech",
            help = "The site doesn't count what you download.",
            choices = listOf(PolicyChoiceInfo("yes", "Freeleech"), PolicyChoiceInfo("no", "Counts")),
            isFixed = true,
            item = item(PolicyType.FREELEECH, 1, PolicyMissing.TAKE_OTHER, "yes", "no"),
        ),
    )

    private val byType = all.associateBy { it.type }
    private val names = all.associate { info -> info.type to info.choices.associate { it.value to it.name } }

    fun find(type: String): PolicyItemInfo? = byType[type]

    /** What people know a choice by. Pairs of languages aren't in the list, and texts of users stand for themselves. */
    fun nameChoice(
        type: String,
        value: String,
    ): String {
        val known = names[type].orEmpty()
        val isPair = type == PolicyType.LANGUAGE && '+' in value
        return known[value] ?: if (isPair) value.split('+').joinToString(" and ") { known[it] ?: it } else value
    }

    private companion object {
        val languages: List<PolicyChoiceInfo> by lazy { KNOWN_LANGUAGES.map { (code, name) -> PolicyChoiceInfo(code, name) } }

        fun item(
            type: String,
            points: Int,
            missing: PolicyMissing = PolicyMissing.TAKE_OTHER,
            vararg choices: String,
        ) = PolicyItem(type, points, choices.map { PolicyChoice(it) }, missing)
    }
}

internal fun nameLanguage(code: String): String = KNOWN_LANGUAGES[code] ?: code
