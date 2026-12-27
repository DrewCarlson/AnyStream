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
package anystream.models.api

import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.ReleaseNumbering
import anystream.models.TitleAvailability
import anystream.models.TolerantEnumSerializer
import anystream.models.WantedVersionId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

const val WANTED_VERSION_LABEL_LENGTH_MAX = 32

internal object TitleAvailabilitySerializer : TolerantEnumSerializer<TitleAvailability>(TitleAvailability.entries)

internal object MonitoringRuleSerializer : TolerantEnumSerializer<MonitoringRule>(MonitoringRule.entries)

internal object ReleaseNumberingSerializer : TolerantEnumSerializer<ReleaseNumbering>(ReleaseNumbering.entries)

/** A movie or show of the metadata provider. */
@Poko
@Serializable
class WantedLookupResult(
    /** For [AddWantedBody], also for titles that the server doesn't have. */
    val remoteId: String,
    val mediaKind: MediaKind,
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    /** The complete address of the picture at the provider. */
    val posterUrl: String? = null,
    /** Set when the server has it, maybe without files. */
    val metadataId: MetadataId? = null,
    val hasFiles: Boolean = false,
    /** Null when it isn't wanted, or not in a library of the user. */
    val wanted: WantedTitleInfo? = null,
)

@Poko
@Serializable
class WantedLookupResponse(
    val results: List<WantedLookupResult> = emptyList(),
)

/** Where a title goes, and in which quality. */
@Poko
@Serializable
class WantedVersion(
    /** Null for a new one. */
    val id: WantedVersionId? = null,
    val libraryId: LibraryId,
    /** Null for the folder that new titles of the library go to. */
    val directoryId: DirectoryId? = null,
    /** The folder of the title in it, null until something was imported. */
    val folder: String? = null,
    /** Null for the default one. */
    val qualityProfileId: QualityProfileId? = null,
    /** Tells several versions apart, only shown when there are some. */
    val label: String? = null,
)

/** Adds a movie or show, with everything that is known about it. Adding it again only adds another library. */
@Poko
@Serializable
class AddWantedBody(
    /** From [WantedLookupResult], or the id of a title of the server. */
    val remoteId: String,
    val version: WantedVersion,
    /** Whether the server searches it by itself. */
    val isMonitored: Boolean = false,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
)

@Poko
@Serializable
class WantedTitleInfo(
    val metadataId: MetadataId,
    val isMonitored: Boolean = false,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
    /** Usually one. */
    val versions: List<WantedVersion> = emptyList(),
)

/** Replaces everything that is set for a wanted title. */
@Poko
@Serializable
class UpdateWantedBody(
    val isMonitored: Boolean = false,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
    /** Limited users only get, and only change, those in their libraries. */
    val versions: List<WantedVersion>,
)
