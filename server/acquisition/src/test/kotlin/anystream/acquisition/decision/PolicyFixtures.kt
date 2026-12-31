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

import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.TEST_PARSER
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy

internal fun nameOf(text: String): ReleaseName = checkNotNull(TEST_PARSER.parse(text))

/** @param choices those with a `!` are never taken. */
internal fun item(
    type: String,
    vararg choices: String,
    points: Int = 10,
    missing: PolicyMissing = PolicyMissing.TAKE_OTHER,
) = PolicyItem(type, points, choices.map { PolicyChoice(it.removePrefix("!"), isNever = it.startsWith('!')) }, missing)

internal fun policyOf(
    vararg items: PolicyItem,
    waitMinutes: Int = 10,
) = profile.withPolicy(ReleasePolicy(items.toList(), waitMinutes), savedAt = null)

/** A French show on an English server, as in the example of the settings. */
internal val showPolicy = policyOf(
    item(PolicyType.PICTURE, "1080p", "720p", "!2160p", missing = PolicyMissing.REPLACE_LATER),
    item(PolicyType.LANGUAGE, "original+server", "original", "!server", points = 5, missing = PolicyMissing.REPLACE_LATER),
    item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT),
    item(PolicyType.CODEC, "av1", "hevc", "h264", points = 3),
    item(PolicyType.SPEAKERS, "5.1", "7.1", "stereo", points = 3),
    item(PolicyType.AUDIO, "small", "atmos", "lossless", points = 1),
    item(PolicyType.EXTRA_LANGUAGES, "none", "some", points = 1),
)

internal val torrentSite = ReleaseOffer(DownloadProtocol.TORRENT, "site", "Site")

internal fun subject(
    name: String,
    original: String? = "eng",
    multi: Set<String> = emptySet(),
    streams: List<StreamEncoding> = emptyList(),
    followedGroup: String? = null,
    isShow: Boolean = false,
    source: ReleaseOffer? = torrentSite,
) = PreferenceSubject(
    release = nameOf(name),
    originalLanguage = original,
    multiLanguages = multi,
    streams = streams,
    source = source,
    isShow = isShow,
    followedGroup = followedGroup,
)

internal fun QualityProfile.scoreOf(subject: PreferenceSubject): PolicyScore = checkNotNull(score(subject))

internal fun video(
    codec: String = "h264",
    height: Int = 1080,
    pixFmt: String? = "yuv420p",
    transfer: String? = "bt709",
    colorSpace: String? = null,
) = StreamEncoding(
    id = StreamEncodingId("video"),
    codecName = codec,
    width = height * 16 / 9,
    height = height,
    pixFmt = pixFmt,
    colorTransfer = transfer,
    colorSpace = colorSpace,
    type = StreamEncodingType.VIDEO,
    mediaLinkId = MediaLinkId("file"),
    default = true,
)

internal fun sound(
    language: String?,
    codec: String = "eac3",
    channels: Int = 6,
    profile: String? = null,
    title: String? = null,
) = StreamEncoding(
    id = StreamEncodingId("sound"),
    codecName = codec,
    language = language,
    channels = channels,
    profile = profile,
    title = title,
    type = StreamEncodingType.AUDIO,
    mediaLinkId = MediaLinkId("file"),
    default = true,
)

internal fun subtitle(language: String) = sound(language, codec = "subrip").copy(type = StreamEncodingType.SUBTITLE, channels = null)
