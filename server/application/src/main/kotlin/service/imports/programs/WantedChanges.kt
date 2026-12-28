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
package anystream.service.imports.programs

import anystream.acquisition.AcquisitionException
import anystream.acquisition.wanted.WantedItems
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AutomationPreview
import anystream.service.acquisition.TitleImporter
import anystream.service.acquisition.WantedLists
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What the import needs of the wanted movies. */
interface WantedChanges {
    /**
     * Adds a movie that the server doesn't have. Throws an [AcquisitionException] when that isn't possible.
     *
     * @param store adds it to a library.
     */
    suspend fun <T> add(
        id: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T

    /** Brings the files and dates of the movies up to date. */
    suspend fun refresh(ids: Collection<MetadataId>)

    /** What would be downloaded for the versions. */
    suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>,
    ): AutomationPreview
}

@SingleIn(ServerScope::class)
@ContributesBinding(ServerScope::class)
@Inject
class StoredWantedChanges(
    private val items: WantedItems,
    private val lists: WantedLists,
    private val titles: TitleImporter,
) : WantedChanges {
    override suspend fun <T> add(
        id: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T = titles.import(id, userId, store)

    override suspend fun refresh(ids: Collection<MetadataId>) = items.refresh(ids)

    override suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>,
    ): AutomationPreview = lists.preview(access, versionIds)
}
