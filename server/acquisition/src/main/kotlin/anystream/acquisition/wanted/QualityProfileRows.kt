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
package anystream.acquisition.wanted

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.format
import anystream.db.QualityProfileDao
import anystream.models.QualityProfileRow
import anystream.models.api.ReleasePolicy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val profileJson = Json {
    ignoreUnknownKeys = true
}

/** With the language of the server, which only policies need. */
suspend fun QualityProfileDao.read(row: QualityProfileRow): QualityProfile {
    val profile = row.toProfile()
    return if (profile.policy == null) profile else profile.copy(serverLanguage = findServerLanguage() ?: profile.serverLanguage)
}

fun QualityProfileRow.toProfile(): QualityProfile =
    QualityProfile(
        id = id,
        name = name,
        isDefault = isDefault,
        tiers = profileJson.decodeFromString(tiers),
        targetTier = targetTier,
        targetPoints = targetPoints,
        minimumPoints = minimumPoints,
        audioLanguage = AudioLanguage.parse(audioLanguage),
        waitMinutes = waitMinutes,
        preferredProtocol = preferredProtocol,
        protocolWaitMinutes = protocolWaitMinutes,
        sizes = profileJson.decodeFromString(sizes),
        preferences = profileJson.decodeFromString(preferences),
        policy = policy?.let { profileJson.decodeFromString<ReleasePolicy>(it) },
        policySavedAt = policySavedAt,
        policyReplacedAt = policyReplacedAt,
    )

fun QualityProfile.toRow(): QualityProfileRow =
    QualityProfileRow(
        id = id,
        name = name,
        isDefault = isDefault,
        tiers = profileJson.encodeToString(tiers),
        targetTier = targetTier,
        targetPoints = targetPoints,
        minimumPoints = minimumPoints,
        audioLanguage = audioLanguage.format(),
        waitMinutes = waitMinutes,
        preferredProtocol = preferredProtocol,
        protocolWaitMinutes = protocolWaitMinutes,
        sizes = profileJson.encodeToString(sizes),
        preferences = profileJson.encodeToString(preferences),
        policy = policy?.let { profileJson.encodeToString(it) },
        policySavedAt = policySavedAt,
        policyReplacedAt = policyReplacedAt,
    )
