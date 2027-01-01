import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.ForcedType
import org.jooq.meta.jaxb.Logging

fun Configuration.anystreamConfig(dbUrl: String) {
    logging = Logging.ERROR
    jdbc.apply {
        driver = "org.sqlite.JDBC"
        url = "$dbUrl?foreign_keys=on;"
    }
    generator.apply {
        name = "Generator"
        strategy.name = "JooqStrategy"
        target.packageName = "anystream.db"
        generate.apply {
            isDaos = false
            isRecords = true
            isKotlinNotNullRecordAttributes = true
            isKotlinNotNullInterfaceAttributes = true
            isJavaTimeTypes = false
            // Pojos as simple data classes
            isSerializablePojos = false
            isImmutablePojos = true
            isPojosToString = false
            isPojosEqualsAndHashCode = false
            isPojosAsKotlinDataClasses = true
            isKotlinNotNullPojoAttributes = true
        }
        database.apply {
            name = "org.jooq.meta.sqlite.SQLiteDatabase"
            forcedTypes.addAll(forcedTypes())
            excludes = listOf(
                // Exclude flyway migration tables
                "flyway_.*",
                // Exclude search meta tables
                "searchable_content_.*",
                "searchable_person_.*",
            ).joinToString("|")
        }
    }
}

fun forcedType(
    userType: String,
    includeExpression: String,
    converter: String? = null,
    isEnumConverter: Boolean = false,
): ForcedType =
    ForcedType().apply {
        this.userType = userType
        this.includeExpression = includeExpression
        this.isEnumConverter = isEnumConverter
        this.converter = converter
    }

fun forcedTypeEnum(
    userType: String,
    includeExpression: String,
): ForcedType = forcedType(userType, includeExpression, isEnumConverter = true)

fun forcedTypes(): List<ForcedType> =
    listOf(
        ForcedType().apply {
            includeTypes = "TEXT"
            includeExpression = ".*_at|takes_old_until|improves_until"
            userType = "kotlin.time.Instant"
            binding = "anystream.db.converter.JooqInstantBinding"
        },
        ForcedType().apply {
            userType = "kotlin.time.Duration"
            binding = "anystream.db.converter.DurationBinding"
            includeTypes = "TEXT"
            includeExpression = listOf(
                "metadata.runtime",
                "playback_state.runtime",
                "playback_state.position",
                "audiobook_state.position",
                "stream_encoding.duration",
            ).joinToString("|")
        },
        // The limits can also be parts of a minute, which SQLite stores in these columns as well.
        ForcedType().apply {
            name = "DOUBLE"
            includeExpression = "download_client.(metadata|start|stalled)_limit_minutes"
        },
        forcedType(
            userType = "anystream.models.Permission",
            includeExpression = "user_permission.value",
            converter = "anystream.db.converter.PermissionConverter",
        ),
        forcedType(
            userType = "kotlin.Set<anystream.models.Permission>",
            includeExpression = "invite_code.permissions|api_key.permissions",
            converter = "anystream.db.converter.PermissionSetConverter",
        ),
        forcedType(
            userType = "anystream.models.ContentAccess",
            includeExpression = "invite_code.access",
            converter = "anystream.db.converter.ContentAccessConverter",
        ),
        forcedType(
            userType = "anystream.models.api.ViewingLimits",
            includeExpression = "viewing_limit.limits",
            converter = "anystream.db.converter.ViewingLimitsConverter",
        ),
        forcedTypeEnum("anystream.models.StreamEncodingType", "stream_encoding.type"),
        forcedTypeEnum("anystream.models.MediaType", "media_type"),
        forcedTypeEnum("anystream.models.MediaLinkType", "media_link.type"),
        forcedTypeEnum("anystream.models.MediaKind", "media_kind"),
        forcedTypeEnum("anystream.models.Descriptor", "descriptor"),
        forcedTypeEnum("anystream.models.AuthSource", "user.auth_source"),
        forcedTypeEnum("anystream.models.AvatarColor", "user.avatar_color"),
        forcedTypeEnum("anystream.models.TagType", "tag.type"),
        forcedTypeEnum("anystream.models.CreditType", "metadata_credit.type"),
        forcedTypeEnum("anystream.models.CreditJob", "metadata_credit.job"),
        forcedTypeEnum("anystream.models.ShowStatus", "metadata.show_status"),
        forcedTypeEnum("anystream.models.MediaMarkerType", "detected_marker.type"),
        forcedTypeEnum("anystream.models.PreparedVersionState", "prepared_version.state"),
        forcedTypeEnum("anystream.models.ProblemType", "problem_report.type"),
        forcedTypeEnum("anystream.models.PlaybackMethod", "problem_report.method|playback_history.method"),
        forcedTypeEnum("anystream.models.api.ActivityKind", "background_failure.kind"),
        forcedTypeEnum("anystream.models.api.ScrobbleService", "scrobble.service|scrobble_account.service"),
        forcedTypeEnum("anystream.models.DownloadClientType", "download_client.type"),
        forcedTypeEnum("anystream.models.DownloadProtocol", "download_client.protocol|quality_profile.preferred_protocol|acquisition.protocol|acquisition_event.protocol|blocked_release.protocol|release_search_result.protocol"),
        forcedTypeEnum("anystream.models.ProviderProblem", "release_provider_status.problem"),
        forcedTypeEnum("anystream.models.TitleAvailability", "wanted_title.availability"),
        forcedTypeEnum("anystream.models.MonitoringRule", "wanted_title.rule"),
        forcedTypeEnum("anystream.models.ReleaseNumbering", "wanted_title.numbering"),
        forcedTypeEnum("anystream.models.Namesake", "wanted_title.namesake"),
        forcedTypeEnum("anystream.models.FileTransfer", "library_import_check.transfer|acquisition_file.transfer"),
        forcedTypeEnum("anystream.models.AcquisitionFileKind", "acquisition_file.kind"),
        forcedTypeEnum("anystream.models.api.ClientDownloadState", "acquisition.client_state"),
        forcedTypeEnum("anystream.models.AcquisitionState", "acquisition.state"),
        forcedTypeEnum("anystream.models.AcquisitionReason", "acquisition.reason|acquisition_file.problem|acquisition_event.reason|blocked_release.reason"),
        forcedTypeEnum("anystream.models.AcquisitionWaitingReason", "acquisition.waiting_reason"),
        forcedTypeEnum("anystream.models.AcquisitionStart", "acquisition.started_by|acquisition_event.started_by"),
        forcedTypeEnum("anystream.models.AcquisitionRemoval", "acquisition.client_removal"),
        forcedTypeEnum("anystream.models.AcquisitionKeptReason", "acquisition.kept_reason"),
        forcedTypeEnum("anystream.models.AcquisitionItemState", "acquisition_item.state"),
        forcedTypeEnum("anystream.models.ImportStep", "acquisition_file.step"),
        forcedTypeEnum("anystream.models.AcquisitionEventKind", "acquisition_event.kind"),
        forcedTypeEnum("anystream.models.ReleaseOrigin", "media_link_release.origin"),
        forcedTypeEnum("anystream.models.ColonStyle", "library_import.colon_style"),
        forcedTypeEnum("anystream.models.EpisodeStyle", "library_import.episode_style"),
        forcedTypeEnum("anystream.models.ImportProgram", "import_source.program"),
        forcedTypeEnum("anystream.models.ImportRecordKind", "import_record.kind"),
        forcedTypeEnum("anystream.models.StoredSearchPurpose", "release_search.purpose"),
        forcedTypeEnum("anystream.models.ChosenBy", "release_search.chosen_by|acquisition.chosen_by"),
        forcedTypeEnum("anystream.models.RequestPurpose", "release_provider_request.purpose"),
        forcedTypeEnum("anystream.models.AvailabilityBasis", "wanted_item.availability_basis"),
        forcedTypeEnum("anystream.models.WantedFileState", "wanted_item.file_state"),
        forcedTypeEnum("anystream.models.SuggestReason", "wanted_item.suggests_because"),
        forcedTypeEnum("anystream.models.ReleaseDateType", "title_release_date.type"),
        forcedTypeEnum("anystream.models.SearchCategory", "release_feed.category"),
        forcedTypeEnum("anystream.models.AutomationMode", "automation_state.mode"),
        forcedTypeEnum("anystream.models.RequestState", "media_request.state"),
        forcedTypeEnum("anystream.models.RequestIssue", "media_request.issue"),
        forcedTypeEnum("anystream.models.RequestNews", "media_request.news"),
        forcedTypeEnum("anystream.models.HouseholdRequestState", "household_request.state"),
        forcedType(
            userType = "kotlin.collections.List<anystream.models.MetadataId>",
            includeExpression = "acquisition_file.metadata_ids|recycled_file.metadata_ids|release_search.item_ids",
            converter = "anystream.db.converter.MetadataIdListConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<anystream.models.PresentFileVersion>",
            includeExpression = "acquisition.present_files",
            converter = "anystream.db.converter.PresentFileListConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<kotlin.String>",
            includeExpression = "release_feed.known_ids",
            converter = "anystream.db.converter.StringListConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<anystream.models.ImportFolder>",
            includeExpression = "import_source.folders",
            converter = "anystream.db.converter.ImportFolderListConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<anystream.models.OrderPlace>",
            includeExpression = "release_order.places",
            converter = "anystream.db.converter.OrderPlaceListConverter",
        ),
        forcedType(
            userType = "anystream.models.WantedSearchResult",
            includeExpression = "wanted_item.last_result",
            converter = "anystream.db.converter.WantedSearchResultConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<anystream.models.GrantedItemChange>",
            includeExpression = "media_request.changed_items",
            converter = "anystream.db.converter.GrantedItemChangeListConverter",
        ),
        forcedType(
            userType = "anystream.models.RefusedEpisodes",
            includeExpression = "media_request.refused",
            converter = "anystream.db.converter.RefusedEpisodesConverter",
        ),
        forcedType(
            userType = "kotlin.collections.List<kotlin.Int>",
            includeExpression = "release_search.request_ids",
            converter = "anystream.db.converter.IntListConverter",
        ),
        forcedType(
            userType = "kotlinx.datetime.LocalDate",
            includeExpression = "title_release_date.date",
            converter = "anystream.db.converter.LocalDateConverter",
        ),
        forcedType("kotlin.String", "searchable_content.content"),
        // ID type converters
        forcedType(
            userType = "anystream.models.UserId",
            includeExpression = listOf(
                "user.id",
                "user.household_id",
                "user.joined_household_id",
                "user_permission.user_id",
                "user_identity.user_id",
                "session.user_id",
                "invite_code.created_by_user_id",
                "invite_use.user_id",
                "playback_state.user_id",
                "watched_media.user_id",
                "kept_watched.user_id",
                "hidden_next_up.user_id",
                "user_title_tracks.user_id",
                "user_access.user_id",
                "user_library.user_id",
                "user_limits.user_id",
                "viewing_limit.user_id",
                "viewing_time.user_id",
                "user_two_step.user_id",
                "user_recovery_code.user_id",
                "download_conversion.user_id",
                "playback_history.user_id",
                "user_list.user_id",
                "user_list_share.user_id",
                "user_rating.user_id",
                "api_key.user_id",
                "imported_state.user_id",
                "imported_playlist.user_id",
                "problem_report.user_id",
                "show_follow.user_id",
                "new_episodes_state.user_id",
                "calendar_feed.user_id",
                "podcast_subscription.user_id",
                "podcast_episode_state.user_id",
                "user_music_preferences.user_id",
                "user_cinema_mode.user_id",
                "music_listen.user_id",
                "audiobook_listen.user_id",
                "scrobble.user_id",
                "scrobble_account.user_id",
                "audiobook_state.user_id",
                "reading_state.user_id",
                "wanted_title.added_by",
                "monitored_season.user_id",
                "monitored_episode.user_id",
                "acquisition.user_id",
                "acquisition_event.user_id",
                "blocked_release.user_id",
                "release_search.user_id",
                "wanted_item.search_requested_by",
                "automation_state.paused_by",
                "media_request.user_id",
                "media_request.decided_by",
                "deleted_profile_request.user_id",
                "household_request.owner_id",
                "household_request.user_id",
                "household_block.user_id",
                "household_block.blocked_user_id",
                "user_privacy.user_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.UserIdConverter",
        ),
        forcedType(
            userType = "anystream.models.SessionId",
            includeExpression = "session.id",
            converter = "anystream.db.converter.SessionIdConverter",
        ),
        forcedType(
            userType = "anystream.models.MetadataId",
            includeExpression = listOf(
                "metadata.id",
                "metadata.root_id",
                "metadata.parent_id",
                "media_link.metadata_id",
                "media_link.root_metadata_id",
                "media_link_episode.metadata_id",
                "metadata_company.metadata_id",
                "metadata_genre.metadata_id",
                "metadata_network.metadata_id",
                "metadata_credit.metadata_id",
                "metadata_rating.metadata_id",
                "metadata_nfo.metadata_id",
                "metadata_recommendation.metadata_id",
                "playback_state.metadata_id",
                "watched_media.metadata_id",
                "hidden_next_up.metadata_id",
                "user_title_tracks.metadata_id",
                "marker_scan.title_id",
                "playback_history.metadata_id",
                "playback_history.show_id",
                "podcast.id",
                "podcast_episode.id",
                "podcast_episode.podcast_id",
                "podcast_subscription.podcast_id",
                "podcast_episode_state.episode_id",
                "user_list_item.metadata_id",
                "title_collection_item.metadata_id",
                "user_rating.metadata_id",
                "music_title.metadata_id",
                "music_listen.metadata_id",
                "audiobook_listen.metadata_id",
                "scrobble.metadata_id",
                "imported_state.metadata_id",
                "problem_report.metadata_id",
                "show_follow.show_id",
                "audiobook_title.metadata_id",
                "audiobook_state.metadata_id",
                "book_title.metadata_id",
                "reading_state.metadata_id",
                "book_details.metadata_id",
                "book_details_author.metadata_id",
                "wanted_title.metadata_id",
                "wanted_version.metadata_id",
                "release_order.metadata_id",
                "monitored_season.metadata_id",
                "monitored_episode.metadata_id",
                "monitored_episode.episode_id",
                "acquisition.metadata_id",
                "acquisition_item.metadata_id",
                "acquisition_event.metadata_id",
                "acquisition_event.root_metadata_id",
                "blocked_release.metadata_id",
                "release_search.metadata_id",
                "title_alias.metadata_id",
                "title_search_info.metadata_id",
                "title_cast_request.metadata_id",
                "wanted_item.metadata_id",
                "title_release_date.metadata_id",
                "recycled_file.root_metadata_id",
                "media_request.metadata_id",
                "deleted_title.metadata_id",
                "season_group.episode_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.MetadataIdConverter",
        ),
        forcedType("kotlin.String", "searchable_content.id"),
        forcedType("kotlin.String", "searchable_person.id|searchable_person.name"),
        forcedType(
            userType = "anystream.models.MediaLinkId",
            includeExpression = listOf(
                "media_link.id",
                "media_link_episode.media_link_id",
                "original_file_name.media_link_id",
                "kept_watched.media_link_id",
                "playback_state.media_link_id",
                "playback_history.media_link_id",
                "stream_encoding.media_link_id",
                "detected_marker.media_link_id",
                "marker_scan.media_link_id",
                "music_file.media_link_id",
                "prepared_version.media_link_id",
                "problem_report.media_link_id",
                "download_conversion.media_link_id",
                "music_loudness.media_link_id",
                "background_failure.media_link_id",
                "acquisition_file.media_link_id",
                "acquisition_replaced_file.media_link_id",
                "media_link_release.media_link_id",
                "recycled_file.media_link_id",
                "audiobook_file.media_link_id",
                "audiobook_state.media_link_id",
                "book_link.media_link_id",
                "reading_state.media_link_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.MediaLinkIdConverter",
        ),
        forcedType(
            userType = "anystream.models.LibraryId",
            includeExpression = listOf(
                "library.id",
                "directory.library_id",
                "user_library.library_id",
                "title_collection.library_id",
                "library_nfo.library_id",
                "playback_history.library_id",
                "job.library_id",
                "wanted_version.library_id",
                "library_import.library_id",
                "recycled_file.library_id",
                "acquisition.library_id",
                "acquisition_event.library_id",
                "blocked_release.library_id",
                "release_search.library_id",
                "media_request.library_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.LibraryIdConverter",
        ),
        forcedType(
            userType = "anystream.models.DirectoryId",
            includeExpression = listOf(
                "directory.id",
                "directory.parent_id",
                "media_link.directory_id",
                "job.directory_id",
                "theme_music.directory_id",
                "skipped_file.directory_id",
                "wanted_version.directory_id",
                "library_import.directory_id",
                "library_import_check.directory_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.DirectoryIdConverter",
        ),
        forcedType(
            userType = "anystream.models.DownloadClientId",
            includeExpression = listOf(
                "download_client.id",
                "acquisition.client_id",
                "library_import_check.client_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.DownloadClientIdConverter",
        ),
        forcedType(
            userType = "anystream.models.QualityProfileId",
            includeExpression = listOf(
                "quality_profile.id",
                "wanted_version.quality_profile_id",
                "media_request.profile_id",
                "policy_assignment.profile_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.QualityProfileIdConverter",
        ),
        forcedType(
            userType = "anystream.models.WantedVersionId",
            includeExpression = listOf(
                "wanted_version.id",
                "wanted_version.follows_id",
                "acquisition.version_id",
                "media_link_release.version_id",
                "release_search.version_id",
                "wanted_item.version_id",
                "media_request.version_id",
                "season_group.version_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.WantedVersionIdConverter",
        ),
        forcedType(
            userType = "anystream.models.AcquisitionId",
            includeExpression = listOf(
                "acquisition.id",
                "acquisition.previous_id",
                "acquisition_source.acquisition_id",
                "acquisition_item.acquisition_id",
                "acquisition_file.acquisition_id",
                "acquisition_event.acquisition_id",
                "acquisition_replaced_file.acquisition_id",
                "media_link_release.acquisition_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.AcquisitionIdConverter",
        ),
        forcedType(
            userType = "anystream.models.ReleaseProviderId",
            includeExpression = listOf(
                "release_provider.id",
                "release_provider_status.provider_id",
                "release_provider_request.provider_id",
                "release_thanks.provider_id",
                "release_search_result.provider_id",
                "acquisition.provider_id",
                "blocked_release.provider_id",
                "release_feed.provider_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.ReleaseProviderIdConverter",
        ),
        forcedType(
            userType = "anystream.models.ReleaseSearchId",
            includeExpression = "release_search.id|release_search_result.search_id|acquisition.search_id|wanted_item.stored_search_id",
            converter = "anystream.db.converter.ReleaseSearchIdConverter",
        ),
        forcedType(
            userType = "anystream.models.ImportSourceId",
            includeExpression = "import_source.id|import_record.source_id|wanted_version.managed_by",
            converter = "anystream.db.converter.ImportSourceIdConverter",
        ),
        forcedType(
            userType = "anystream.models.RecycledFileId",
            includeExpression = listOf(
                "recycled_file.id",
                "recycled_file.parent_id",
                "acquisition_event.recycled_id",
                "acquisition_replaced_file.recycled_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.RecycledFileIdConverter",
        ),
        forcedType(
            userType = "anystream.models.TagId",
            includeExpression = listOf(
                "tag.id",
                "metadata_company.company_id",
                "metadata_genre.genre_id",
                "metadata_credit.person_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.TagIdConverter",
        ),
        forcedType(
            userType = "anystream.models.PlaybackStateId",
            includeExpression = "playback_state.id",
            converter = "anystream.db.converter.PlaybackStateIdConverter",
        ),
        forcedType(
            userType = "anystream.models.StreamEncodingId",
            includeExpression = "stream_encoding.id",
            converter = "anystream.db.converter.StreamEncodingIdConverter",
        ),
        forcedType(
            userType = "anystream.models.CollectionId",
            includeExpression = listOf(
                "metadata_collection.id",
                "metadata_collection_item.collection_id",
                "title_collection.id",
                "title_collection_item.collection_id",
            ).joinToString("|"),
            converter = "anystream.db.converter.CollectionIdConverter",
        ),
        forcedType(
            userType = "anystream.models.LibraryQuery",
            includeExpression = "title_collection.filter",
            converter = "anystream.db.converter.LibraryQueryConverter",
        ),
        forcedType(
            userType = "anystream.models.UserListId",
            includeExpression = "user_list.id|user_list_item.list_id|user_list_share.list_id|imported_playlist.list_id",
            converter = "anystream.db.converter.UserListIdConverter",
        ),
    )
