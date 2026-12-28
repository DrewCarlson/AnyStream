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
package anystream.models

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** From when on a movie is searched. */
enum class TitleAvailability {
    DIGITAL_OR_DISC,
    CINEMA,
    ANY_TIME,
}

/** Which episodes of a show are searched. Seasons and episodes can differ from it. */
enum class MonitoringRule {
    ALL,

    /** Those that air after the rule was set, or have no date. */
    NEW,
    NONE,
}

/** How releases of a show count its episodes. */
enum class ReleaseNumbering {
    /** By season and episode. */
    STANDARD,

    /** By the day they aired. */
    DAILY,

    /** Through all seasons, like most anime. */
    ABSOLUTE,
}

/** Whether sites have another show of the same name. A release needs a year, a country or an id then. */
enum class Namesake {
    NONE,
    FOUND,

    /** There is one, but a person said that the releases are right. */
    ACCEPTED,
}

internal object NamesakeSerializer : TolerantEnumSerializer<Namesake>(Namesake.entries)

/** Where an episode is in the order that sites use for a show. */
@Poko
@Serializable
class OrderPlace(
    /** 0 for specials. */
    val season: Int,
    val number: Int,
    /** Null when the show doesn't have it. */
    val episodeId: MetadataId? = null,
)

/** What replaces a colon in file names. */
enum class ColonStyle {
    /** `Title Part` */
    DELETE,

    /** `Title- Part` */
    DASH,

    /** `Title - Part`, for a colon with a space behind it. */
    SPACE_DASH,

    /** `Title -  Part` */
    SPACE_DASH_SPACE,

    /** A dash with spaces when a space follows, otherwise only a dash. */
    SMART,
}

/** How the numbers of a file with several episodes are written, here for the first three of season 1. */
enum class EpisodeStyle {
    /** `S01E01-02-03` */
    EXTEND,

    /** `S01E01.S01E02.S01E03` */
    DUPLICATE,

    /** `S01E01E02E03` */
    REPEAT,

    /** `S01E01-E02-E03` */
    SCENE,

    /** `S01E01-03` */
    RANGE,

    /** `S01E01-E03` */
    PREFIXED_RANGE,
}
