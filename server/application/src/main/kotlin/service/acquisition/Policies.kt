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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.PolicyItems
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.includedProfiles
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.policy.PolicyEffects
import anystream.acquisition.policy.PolicyPreviews
import anystream.acquisition.policy.PreviewKind
import anystream.acquisition.policy.toPolicy
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.findNames
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.read
import anystream.acquisition.wanted.toRow
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseProviderDao
import anystream.db.TitleSearchDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.QualityProfileId
import anystream.models.RefreshDepth
import anystream.models.api.AcquisitionProblem
import anystream.models.api.POLICY_CHOICES_MAX
import anystream.models.api.POLICY_ITEMS_MAX
import anystream.models.api.POLICY_NAME_LENGTH_MAX
import anystream.models.api.POLICY_POINTS_MAX
import anystream.models.api.POLICY_VALUE_LENGTH_MAX
import anystream.models.api.POLICY_WAIT_MINUTES_MAX
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyChoiceInfo
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.SavePolicyBody
import anystream.models.api.TitlePolicy
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import kotlin.time.Clock

private const val SITE_ITEM = "site"
private const val TYPE_LENGTH_MAX = 40
private val WAIT_MINUTES = 0..POLICY_WAIT_MINUTES_MAX
private val CHECK_MINUTES = 1..POLICY_WAIT_MINUTES_MAX
private val STOP_AFTER_DAYS = 1..3_650
private val SECOND_USES = setOf(PolicyUse.SECOND_MOVIES, PolicyUse.SECOND_SHOWS)

/** Settings that can't be saved, like a policy without a name. */
class InvalidPolicyException(
    message: String,
) : Exception(message)

enum class PolicyChange {
    DONE,
    NOT_FOUND,
    IN_USE,

    /** Somebody else has saved it since. */
    CHANGED,
}

/**
 * Which releases are chosen, and for which titles. A policy is stored with the quality profile of older versions, and those without one
 * are shown like a policy.
 */
@SingleIn(ServerScope::class)
@Inject
class Policies(
    private val profileDao: QualityProfileDao,
    private val providerDao: ReleaseProviderDao,
    private val sites: ReleaseProviderFactory,
    private val wantedDao: WantedTitleDao,
    private val searchDao: TitleSearchDao,
    private val metadataDao: MetadataDao,
    private val library: LibraryCoordinator,
    private val wantedItems: WantedItems,
    private val previews: PolicyPreviews,
    private val effects: PolicyEffects,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val updateLock = Mutex()

    suspend fun findAll(): PoliciesResponse {
        val rows = profileDao.findAll()
        val assignments = profileDao.findAssignments()
        val counts = profileDao.countTitles()
        val policies = rows.map { row ->
            val policy = profileDao.readWithLanguage(row.id)!!.toPolicy()
            PolicyInfo(
                id = row.id,
                name = row.name,
                policy = policy,
                isOfOlderVersion = row.policy == null,
                titleCount = counts[row.id] ?: 0,
                uses = PolicyUse.entries.filter { assignments[it] == row.id },
                version = versionOf(row.name, policy),
            )
        }
        return PoliciesResponse(
            policies = policies.sortedWith(
                compareBy({ policy -> policy.uses.minOfOrNull { it!!.ordinal } ?: PolicyUse.entries.size }, { it.name.lowercase() }),
            ),
            assignments = PolicyUse.entries.map { PolicyAssignment(it, assignments[it]) },
            items = findItems(policies),
            isSetUp = rows.any { it.policy != null },
        )
    }

    /** The language is also needed for a profile that has no policy yet. */
    private suspend fun QualityProfileDao.readWithLanguage(id: QualityProfileId): QualityProfile? =
        find(id)?.let { read(it) }?.let { it.copy(serverLanguage = findServerLanguage() ?: it.serverLanguage) }

    /** With the names of the sites that somebody has set up, or that a policy has. */
    private suspend fun findItems(policies: List<PolicyInfo>): List<PolicyItemInfo> {
        val language = profileDao.findServerLanguage() ?: includedProfiles.first().serverLanguage
        val used = policies
            .flatMap { it.policy.items }
            .filter { it.type == SITE_ITEM }
            .flatMap { it.choices }
            .map { it.value }
        val names = sites.findNames(providerDao.findAll()).mapKeys { it.key.value }
        // Those that were removed since stay in the policy.
        val removed = (used - names.keys).distinct().associateWith { sites.find(it)?.name ?: "Removed site" }
        val choices = (names + removed).map { (id, name) -> PolicyChoiceInfo(id, name) }.sortedBy { it.name.lowercase() }
        return PolicyItems(language).all.mapNotNull { item ->
            when {
                item.type != SITE_ITEM -> item
                choices.isEmpty() -> null
                else -> PolicyItemInfo(item.type, item.name, item.help, choices, item = item.item)
            }
        }
    }

    suspend fun create(body: SavePolicyBody): QualityProfileId {
        val name = checkName(body.name)
        check(body.policy)
        val base = includedProfiles.first()
        val id = QualityProfileId(ObjectId.next())
        val profile = base
            .copy(id = id, name = name, isDefault = false, serverLanguage = profileDao.findServerLanguage() ?: base.serverLanguage)
            .withPolicy(body.policy, savedAt = clock.now())
        profileDao.save(profile.toRow())
        return id
    }

    /** Files that are there aren't compared with it, see [replaceFiles]. */
    suspend fun update(
        id: QualityProfileId,
        body: SavePolicyBody,
    ): PolicyChange {
        check(body.policy)
        return updateLock.withLock {
            val row = profileDao.find(id) ?: return PolicyChange.NOT_FOUND
            // One of an older version can have a longer name.
            val name = if (body.name == row.name) row.name else checkName(body.name)
            val profile = profileDao.readWithLanguage(id) ?: return PolicyChange.NOT_FOUND
            if (body.version != null && body.version != versionOf(row.name, profile.toPolicy())) return PolicyChange.CHANGED
            if (profile.policy == body.policy) {
                // Another name asks for nothing new.
                profileDao.save(row.copy(name = name))
            } else {
                profileDao.save(profile.copy(name = name).withPolicy(body.policy, savedAt = clock.now()).toRow())
                refreshTitles(id)
            }
            PolicyChange.DONE
        }
    }

    suspend fun delete(id: QualityProfileId): PolicyChange =
        when {
            profileDao.delete(id) -> PolicyChange.DONE
            profileDao.find(id) == null -> PolicyChange.NOT_FOUND
            else -> PolicyChange.IN_USE
        }

    /** What new titles get. Those that are there keep theirs. */
    suspend fun assign(assignments: List<PolicyAssignment>) {
        val changes = assignments.associate { assignment ->
            val use = assignment.use ?: throw InvalidPolicyException("Unknown use")
            if (assignment.policyId == null && use !in SECOND_USES) throw InvalidPolicyException("Every title needs a policy")
            use to assignment.policyId
        }
        if (!profileDao.assign(changes)) throw InvalidPolicyException("Unknown policy")
    }

    suspend fun preview(
        body: PolicyPreviewBody,
        access: ContentAccess,
    ): PolicyPreview {
        check(body.policy)
        return previews.find(body.policy, body.metadataId, if (body.isForShows) PreviewKind.ALL_SHOWS else PreviewKind.MOVIES, access)
    }

    /** Which files [replaceFiles] would look for a better release for, null when the policy doesn't exist. */
    suspend fun findEffect(
        id: QualityProfileId,
        policy: ReleasePolicy,
        access: ContentAccess,
    ): PolicyEffect? {
        check(policy)
        return profileDao.readWithLanguage(id)?.let { effects.find(it, policy, access) }
    }

    /**
     * Compares the files from before as well. Nothing is replaced here, the server looks for better releases bit by bit, like for all
     * other files.
     */
    suspend fun replaceFiles(id: QualityProfileId): PolicyChange {
        if (!profileDao.replaceOlderFiles(id, clock.now())) {
            // One of an older version has compared them all the time.
            return if (profileDao.find(id) == null) PolicyChange.NOT_FOUND else PolicyChange.IN_USE
        }
        refreshTitles(id)
        return PolicyChange.DONE
    }

    /** There can be thousands of them, which nobody has to wait for. */
    private fun refreshTitles(id: QualityProfileId) {
        scope.launch {
            try {
                val titles = wantedDao.findAllWanted().filter { title -> title.versions.any { it.qualityProfileId == id } }
                wantedItems.refresh(titles.map { it.title.metadataId })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Everything is checked again regularly.
                logger.warn("Couldn't update the titles of a policy", e)
            }
        }
    }

    /** Throws an [AcquisitionException] when the title isn't wanted. */
    suspend fun findTitle(
        id: MetadataId,
        access: ContentAccess,
    ): TitlePolicy {
        val title = wantedDao.find(id, access) ?: throw titleNotFound()
        val anime = searchDao.findAnimeStates(listOf(id)).getValue(id)
        return TitlePolicy(anime.byMetadata, anime.chosen, title.title.replacesOwnFiles == true)
    }

    /** The policies of its versions stay as they are, only what is searched and how it's numbered changes. */
    suspend fun updateTitle(
        id: MetadataId,
        policy: TitlePolicy,
        access: ContentAccess,
    ) {
        wantedDao.find(id, access) ?: throw titleNotFound()
        val all = wantedDao.find(id) ?: throw titleNotFound()
        if (!all.versions.isAllVisible(access)) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        val wasAnime = searchDao.isAnime(id)
        searchDao.chooseAnime(id, policy.isAnime)
        if (wasAnime && !searchDao.isAnime(id)) removeVoices(id)
        wantedDao.setReplacesOwnFiles(id, policy.replacesOwnFiles, clock.now())
        wantedItems.refresh(listOf(id))
    }

    /** It gets its usual cast back, and not only with the next refresh. */
    private suspend fun removeVoices(id: MetadataId) {
        val isMovie = metadataDao.find(id)?.mediaType == MediaType.MOVIE
        library.refreshMetadata(if (isMovie) MetadataTarget.Movie(id) else MetadataTarget.Show(id), RefreshDepth.SELF_ONLY)
    }
}

/** Clients only compare it, as they can know less of a policy than the server. */
private fun versionOf(
    name: String,
    policy: ReleasePolicy,
): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest("$name\n${Json.encodeToString(policy)}".encodeToByteArray())
        .toHexString()

private fun checkName(name: String): String {
    val text = name.trim()
    if (text.isEmpty() || text.length > POLICY_NAME_LENGTH_MAX || text.any(Char::isISOControl)) throw InvalidPolicyException("Invalid name")
    return text
}

/** What this server doesn't know is kept, as it can come from a newer version. */
private fun check(policy: ReleasePolicy) {
    val items = policy.items
    val isValid = policy.waitMinutes in WAIT_MINUTES &&
        policy.checkMinutes in CHECK_MINUTES &&
        policy.stopAfterDays in STOP_AFTER_DAYS &&
        items.size <= POLICY_ITEMS_MAX &&
        items.distinctBy { it.type }.size == items.size &&
        items.all { item ->
            isText(item.type, TYPE_LENGTH_MAX) &&
                item.points in 0..POLICY_POINTS_MAX &&
                item.choices.size <= POLICY_CHOICES_MAX &&
                item.choices.distinctBy { it.value }.size == item.choices.size &&
                item.choices.all { isText(it.value, POLICY_VALUE_LENGTH_MAX) }
        }
    if (!isValid) throw InvalidPolicyException("Invalid policy")
}

private fun isText(
    text: String,
    length: Int,
): Boolean = text.isNotBlank() && text.length <= length && text.none(Char::isISOControl)
