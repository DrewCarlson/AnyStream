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
package anystream.service.acquisition

import anystream.models.api.PolicyAnswer
import anystream.models.api.PolicyQuestion

/** The ids of the questions and their answers, which clients send back. */
internal object PolicyQuestions {
    const val PICTURE = "picture"
    const val PICTURE_720P = "720p"
    const val PICTURE_1080P = "1080p"
    const val PICTURE_4K = "2160p"
    const val PICTURE_BOTH = "both"

    const val FILES = "files"
    const val FILES_SMALL = "small"
    const val FILES_MIDDLE = "middle"
    const val FILES_EVERYWHERE = "everywhere"

    const val SOUND = "sound"
    const val SOUND_TV = "tv"
    const val SOUND_ATMOS = "atmos"
    const val SOUND_CINEMA = "cinema"

    const val LANGUAGE = "language"
    const val LANGUAGE_BOTH = "both"
    const val LANGUAGE_ORIGINAL = "original"
    const val LANGUAGE_SERVER = "server"

    const val ANIME = "anime"
    const val ANIME_ALL = "both_server_original"
    const val ANIME_BOTH_ORIGINAL = "both_original"
    const val ANIME_ORIGINAL = "original"

    const val EPISODES = "episodes"
    const val EPISODES_SHORT = "group_short"
    const val EPISODES_LONG = "group_long"
    const val EPISODES_SOON = "soon"
}

/** @param languageName of the server, like "English". */
internal fun createPolicyQuestions(languageName: String): List<PolicyQuestion> =
    listOf(
        PolicyQuestion(
            id = PolicyQuestions.PICTURE,
            title = "How sharp should the picture be?",
            text = "A sharper picture needs more space and a faster connection.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.PICTURE_720P,
                    name = "720p",
                    text = "Small files, good for phones and slow connections. A movie is often 1 to 3 GB.",
                    summary = "720p for movies and shows.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.PICTURE_1080P,
                    name = "1080p",
                    text = "Sharp on most screens. A movie is often 3 to 8 GB.",
                    summary = "1080p for movies and shows.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.PICTURE_4K,
                    name = "4K",
                    text = "For large 4K TVs. A movie is often 15 to 60 GB.",
                    summary = "4K if there is one, otherwise 1080p.",
                ),
                // The last sentence is there because second versions of shows and anime have one policy.
                PolicyAnswer(
                    id = PolicyQuestions.PICTURE_BOTH,
                    name = "Both 1080p and 4K",
                    text = "Keeps two versions of each title. You can turn the second one off for movies or shows later. " +
                        "Anime in 4K has the same languages as shows.",
                    summary = "Movies and shows in 1080p and in 4K.",
                ),
            ),
        ),
        PolicyQuestion(
            id = PolicyQuestions.FILES,
            title = "Small files, or files that play everywhere?",
            text = "Newer video formats save space. A device that can't play one gets a converted picture, which keeps the server busy.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.FILES_SMALL,
                    name = "Smallest files",
                    text = "Prefers AV1, then HEVC. Good for phones and TVs from recent years.",
                    summary = "Small files first: AV1, then HEVC, then H.264.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.FILES_MIDDLE,
                    name = "A good middle",
                    text = "Prefers HEVC. Most devices from the last years play it.",
                    summary = "HEVC first, then H.264.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.FILES_EVERYWHERE,
                    name = "Plays everywhere",
                    text = "Prefers H.264. Larger files, but almost every device plays them.",
                    summary = "H.264 first, as it plays everywhere.",
                ),
            ),
        ),
        PolicyQuestion(
            id = PolicyQuestions.SOUND,
            title = "What do you listen with?",
            text = "Better sound makes files larger. It only pays off with the right speakers.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.SOUND_TV,
                    name = "TV, headphones or a soundbar",
                    text = "Surround sound in a small format.",
                    summary = "5.1 sound in a small format.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.SOUND_ATMOS,
                    name = "A sound system with Atmos",
                    text = "Prefers Atmos, in a small format if possible.",
                    summary = "Atmos if there is one, otherwise 5.1.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.SOUND_CINEMA,
                    name = "A home cinema",
                    text = "Prefers sound without any loss, as on the disc.",
                    summary = "Lossless sound first, with Atmos if possible.",
                ),
            ),
        ),
        PolicyQuestion(
            id = PolicyQuestions.LANGUAGE,
            title = "Which language do you want to hear?",
            text = "This is for movies and shows in another language. Your language is $languageName.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.LANGUAGE_BOTH,
                    name = "Both in one file",
                    text = "You can switch while watching. If there is none, the original is used.",
                    summary = "Original and $languageName together, otherwise the original.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.LANGUAGE_ORIGINAL,
                    name = "The original",
                    text = "Always as it was made, with subtitles.",
                    summary = "The original language.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.LANGUAGE_SERVER,
                    name = languageName,
                    text = "A dubbed version if there is one, otherwise the original.",
                    summary = "$languageName, otherwise the original.",
                ),
            ),
        ),
        PolicyQuestion(
            id = PolicyQuestions.ANIME,
            title = "And for anime?",
            text = "Dubbed versions often come weeks after an episode airs.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.ANIME_ALL,
                    name = "Both, then $languageName, then Japanese",
                    text = "Takes what is there, and replaces it once both languages are in one file.",
                    summary = "Anime with both languages, then $languageName, then Japanese.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.ANIME_BOTH_ORIGINAL,
                    name = "Both, then Japanese",
                    text = "Watch each week in Japanese. Replaced once there is one with both.",
                    summary = "Anime with both languages, otherwise Japanese.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.ANIME_ORIGINAL,
                    name = "Japanese only",
                    text = "With subtitles.",
                    summary = "Anime in Japanese.",
                ),
            ),
        ),
        PolicyQuestion(
            id = PolicyQuestions.EPISODES,
            title = "How should new episodes arrive?",
            text = "A release group is the team that made a file. Keeping the same one gives a whole season the same look and sound.",
            answers = listOf(
                PolicyAnswer(
                    id = PolicyQuestions.EPISODES_SHORT,
                    name = "Same group, short wait",
                    text = "Waits 10 minutes for the group. Then takes another one and replaces it later.",
                    summary = "New episodes from the same group. Waits 10 minutes, then takes another one and replaces it later.",
                    isSelected = true,
                ),
                PolicyAnswer(
                    id = PolicyQuestions.EPISODES_LONG,
                    name = "Same group, longer wait",
                    text = "Waits up to a day before taking another one.",
                    summary = "New episodes from the same group. Waits up to a day.",
                ),
                PolicyAnswer(
                    id = PolicyQuestions.EPISODES_SOON,
                    name = "As soon as possible",
                    text = "Takes the best one that is there.",
                    summary = "New episodes as soon as there is a good one.",
                ),
            ),
        ),
    )
