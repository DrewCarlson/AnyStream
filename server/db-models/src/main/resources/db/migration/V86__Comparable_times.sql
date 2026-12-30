-- Times are compared as text, where 10:00:00Z came after 10:00:00.5Z. All of them get nine digits after the point now.

UPDATE user
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END,
    last_login_at = CASE WHEN last_login_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(last_login_at, 1, 19) || '.' || substr(rtrim(substr(last_login_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE last_login_at END
WHERE length(created_at) < 30
   OR length(updated_at) < 30
   OR length(last_login_at) < 30;

UPDATE invite_code
SET expires_at = CASE WHEN expires_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(expires_at, 1, 19) || '.' || substr(rtrim(substr(expires_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE expires_at END,
    created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    ended_at = CASE WHEN ended_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(ended_at, 1, 19) || '.' || substr(rtrim(substr(ended_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE ended_at END
WHERE length(expires_at) < 30
   OR length(created_at) < 30
   OR length(ended_at) < 30;

UPDATE metadata
SET first_available_at = CASE WHEN first_available_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(first_available_at, 1, 19) || '.' || substr(rtrim(substr(first_available_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE first_available_at END,
    created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(first_available_at) < 30
   OR length(created_at) < 30
   OR length(updated_at) < 30;

UPDATE media_link
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(created_at) < 30
   OR length(updated_at) < 30;

UPDATE playback_state
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(created_at) < 30
   OR length(updated_at) < 30;

UPDATE user_identity
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE watched_media
SET watched_at = CASE WHEN watched_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(watched_at, 1, 19) || '.' || substr(rtrim(substr(watched_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE watched_at END
WHERE length(watched_at) < 30;

UPDATE hidden_next_up
SET hidden_at = CASE WHEN hidden_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(hidden_at, 1, 19) || '.' || substr(rtrim(substr(hidden_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE hidden_at END
WHERE length(hidden_at) < 30;

UPDATE session
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    last_seen_at = CASE WHEN last_seen_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(last_seen_at, 1, 19) || '.' || substr(rtrim(substr(last_seen_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE last_seen_at END
WHERE length(created_at) < 30
   OR length(last_seen_at) < 30;

UPDATE playback_history
SET started_at = CASE WHEN started_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(started_at, 1, 19) || '.' || substr(rtrim(substr(started_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE started_at END,
    ended_at = CASE WHEN ended_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(ended_at, 1, 19) || '.' || substr(rtrim(substr(ended_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE ended_at END
WHERE length(started_at) < 30
   OR length(ended_at) < 30;

UPDATE user_list
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE offline_playback
SET started_at = CASE WHEN started_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(started_at, 1, 19) || '.' || substr(rtrim(substr(started_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE started_at END,
    updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(started_at) < 30
   OR length(updated_at) < 30;

UPDATE forgotten_position
SET forgotten_at = CASE WHEN forgotten_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(forgotten_at, 1, 19) || '.' || substr(rtrim(substr(forgotten_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE forgotten_at END
WHERE length(forgotten_at) < 30;

UPDATE title_collection
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE user_rating
SET rated_at = CASE WHEN rated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(rated_at, 1, 19) || '.' || substr(rtrim(substr(rated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE rated_at END
WHERE length(rated_at) < 30;

UPDATE downloaded_subtitle
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE subtitle_search
SET searched_at = CASE WHEN searched_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(searched_at, 1, 19) || '.' || substr(rtrim(substr(searched_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE searched_at END
WHERE length(searched_at) < 30;

UPDATE imported_state
SET changed_at = CASE WHEN changed_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(changed_at, 1, 19) || '.' || substr(rtrim(substr(changed_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE changed_at END
WHERE length(changed_at) < 30;

UPDATE api_key
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    expires_at = CASE WHEN expires_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(expires_at, 1, 19) || '.' || substr(rtrim(substr(expires_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE expires_at END,
    last_used_at = CASE WHEN last_used_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(last_used_at, 1, 19) || '.' || substr(rtrim(substr(last_used_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE last_used_at END
WHERE length(created_at) < 30
   OR length(expires_at) < 30
   OR length(last_used_at) < 30;

UPDATE webhook
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    last_sent_at = CASE WHEN last_sent_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(last_sent_at, 1, 19) || '.' || substr(rtrim(substr(last_sent_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE last_sent_at END
WHERE length(created_at) < 30
   OR length(last_sent_at) < 30;

UPDATE problem_report
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    closed_at = CASE WHEN closed_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(closed_at, 1, 19) || '.' || substr(rtrim(substr(closed_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE closed_at END
WHERE length(created_at) < 30
   OR length(closed_at) < 30;

UPDATE download_conversion
SET used_at = CASE WHEN used_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(used_at, 1, 19) || '.' || substr(rtrim(substr(used_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE used_at END
WHERE length(used_at) < 30;

UPDATE audiobook_state
SET updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(updated_at) < 30;

UPDATE reading_state
SET updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(updated_at) < 30;

UPDATE music_listen
SET started_at = CASE WHEN started_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(started_at, 1, 19) || '.' || substr(rtrim(substr(started_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE started_at END
WHERE length(started_at) < 30;

UPDATE scrobble_account
SET retry_at = CASE WHEN retry_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(retry_at, 1, 19) || '.' || substr(rtrim(substr(retry_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE retry_at END
WHERE length(retry_at) < 30;

UPDATE scrobble
SET played_at = CASE WHEN played_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(played_at, 1, 19) || '.' || substr(rtrim(substr(played_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE played_at END
WHERE length(played_at) < 30;

UPDATE book_author
SET loaded_at = CASE WHEN loaded_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(loaded_at, 1, 19) || '.' || substr(rtrim(substr(loaded_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE loaded_at END
WHERE length(loaded_at) < 30;

UPDATE viewing_time
SET open_until_at = CASE WHEN open_until_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(open_until_at, 1, 19) || '.' || substr(rtrim(substr(open_until_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE open_until_at END
WHERE length(open_until_at) < 30;

UPDATE user_list_share
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE podcast
SET checked_at = CASE WHEN checked_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(checked_at, 1, 19) || '.' || substr(rtrim(substr(checked_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE checked_at END
WHERE length(checked_at) < 30;

UPDATE podcast_episode
SET published_at = CASE WHEN published_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(published_at, 1, 19) || '.' || substr(rtrim(substr(published_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE published_at END
WHERE length(published_at) < 30;

UPDATE podcast_subscription
SET subscribed_at = CASE WHEN subscribed_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(subscribed_at, 1, 19) || '.' || substr(rtrim(substr(subscribed_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE subscribed_at END
WHERE length(subscribed_at) < 30;

UPDATE podcast_episode_state
SET updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(updated_at) < 30;

UPDATE download_client
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE wanted_title
SET rule_set_at = CASE WHEN rule_set_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(rule_set_at, 1, 19) || '.' || substr(rtrim(substr(rule_set_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE rule_set_at END,
    added_at = CASE WHEN added_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(added_at, 1, 19) || '.' || substr(rtrim(substr(added_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE added_at END
WHERE length(rule_set_at) < 30
   OR length(added_at) < 30;

UPDATE wanted_version
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    monitored_at = CASE WHEN monitored_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(monitored_at, 1, 19) || '.' || substr(rtrim(substr(monitored_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE monitored_at END,
    takes_old_until = CASE WHEN takes_old_until GLOB '????-??-??T??:??:??*Z'
        THEN substr(takes_old_until, 1, 19) || '.' || substr(rtrim(substr(takes_old_until, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE takes_old_until END
WHERE length(created_at) < 30
   OR length(monitored_at) < 30
   OR length(takes_old_until) < 30;

UPDATE library_import_check
SET checked_at = CASE WHEN checked_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(checked_at, 1, 19) || '.' || substr(rtrim(substr(checked_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE checked_at END
WHERE length(checked_at) < 30;

UPDATE acquisition
SET waiting_at = CASE WHEN waiting_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(waiting_at, 1, 19) || '.' || substr(rtrim(substr(waiting_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE waiting_at END,
    gave_up_at = CASE WHEN gave_up_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(gave_up_at, 1, 19) || '.' || substr(rtrim(substr(gave_up_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE gave_up_at END,
    published_at = CASE WHEN published_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(published_at, 1, 19) || '.' || substr(rtrim(substr(published_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE published_at END,
    progress_at = CASE WHEN progress_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(progress_at, 1, 19) || '.' || substr(rtrim(substr(progress_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE progress_at END,
    created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    completed_at = CASE WHEN completed_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(completed_at, 1, 19) || '.' || substr(rtrim(substr(completed_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE completed_at END,
    imported_at = CASE WHEN imported_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(imported_at, 1, 19) || '.' || substr(rtrim(substr(imported_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE imported_at END,
    finished_at = CASE WHEN finished_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(finished_at, 1, 19) || '.' || substr(rtrim(substr(finished_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE finished_at END
WHERE length(waiting_at) < 30
   OR length(gave_up_at) < 30
   OR length(published_at) < 30
   OR length(progress_at) < 30
   OR length(created_at) < 30
   OR length(completed_at) < 30
   OR length(imported_at) < 30
   OR length(finished_at) < 30;

UPDATE acquisition_event
SET happened_at = CASE WHEN happened_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(happened_at, 1, 19) || '.' || substr(rtrim(substr(happened_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE happened_at END
WHERE length(happened_at) < 30;

UPDATE media_link_release
SET imported_at = CASE WHEN imported_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(imported_at, 1, 19) || '.' || substr(rtrim(substr(imported_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE imported_at END
WHERE length(imported_at) < 30;

UPDATE recycled_file
SET planned_at = CASE WHEN planned_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(planned_at, 1, 19) || '.' || substr(rtrim(substr(planned_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE planned_at END,
    moved_at = CASE WHEN moved_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(moved_at, 1, 19) || '.' || substr(rtrim(substr(moved_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE moved_at END,
    delete_at = CASE WHEN delete_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(delete_at, 1, 19) || '.' || substr(rtrim(substr(delete_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE delete_at END
WHERE length(planned_at) < 30
   OR length(moved_at) < 30
   OR length(delete_at) < 30;

UPDATE blocked_release
SET published_at = CASE WHEN published_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(published_at, 1, 19) || '.' || substr(rtrim(substr(published_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE published_at END,
    blocked_at = CASE WHEN blocked_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(blocked_at, 1, 19) || '.' || substr(rtrim(substr(blocked_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE blocked_at END,
    expires_at = CASE WHEN expires_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(expires_at, 1, 19) || '.' || substr(rtrim(substr(expires_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE expires_at END
WHERE length(published_at) < 30
   OR length(blocked_at) < 30
   OR length(expires_at) < 30;

UPDATE release_provider_status
SET failed_at = CASE WHEN failed_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(failed_at, 1, 19) || '.' || substr(rtrim(substr(failed_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE failed_at END,
    failing_at = CASE WHEN failing_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(failing_at, 1, 19) || '.' || substr(rtrim(substr(failing_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE failing_at END,
    succeeded_at = CASE WHEN succeeded_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(succeeded_at, 1, 19) || '.' || substr(rtrim(substr(succeeded_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE succeeded_at END,
    retry_at = CASE WHEN retry_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(retry_at, 1, 19) || '.' || substr(rtrim(substr(retry_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE retry_at END
WHERE length(failed_at) < 30
   OR length(failing_at) < 30
   OR length(succeeded_at) < 30
   OR length(retry_at) < 30;

UPDATE release_provider_request
SET requested_at = CASE WHEN requested_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(requested_at, 1, 19) || '.' || substr(rtrim(substr(requested_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE requested_at END
WHERE length(requested_at) < 30;

UPDATE release_search
SET searched_at = CASE WHEN searched_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(searched_at, 1, 19) || '.' || substr(rtrim(substr(searched_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE searched_at END,
    found_at = CASE WHEN found_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(found_at, 1, 19) || '.' || substr(rtrim(substr(found_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE found_at END,
    decide_at = CASE WHEN decide_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(decide_at, 1, 19) || '.' || substr(rtrim(substr(decide_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE decide_at END
WHERE length(searched_at) < 30
   OR length(found_at) < 30
   OR length(decide_at) < 30;

UPDATE release_search_result
SET published_at = CASE WHEN published_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(published_at, 1, 19) || '.' || substr(rtrim(substr(published_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE published_at END
WHERE length(published_at) < 30;

UPDATE title_search_info
SET dates_loaded_at = CASE WHEN dates_loaded_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(dates_loaded_at, 1, 19) || '.' || substr(rtrim(substr(dates_loaded_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE dates_loaded_at END
WHERE length(dates_loaded_at) < 30;

UPDATE audiobook_listen
SET started_at = CASE WHEN started_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(started_at, 1, 19) || '.' || substr(rtrim(substr(started_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE started_at END,
    ended_at = CASE WHEN ended_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(ended_at, 1, 19) || '.' || substr(rtrim(substr(ended_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE ended_at END
WHERE length(started_at) < 30
   OR length(ended_at) < 30;

UPDATE import_source
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    started_at = CASE WHEN started_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(started_at, 1, 19) || '.' || substr(rtrim(substr(started_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE started_at END,
    imported_at = CASE WHEN imported_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(imported_at, 1, 19) || '.' || substr(rtrim(substr(imported_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE imported_at END,
    handed_over_at = CASE WHEN handed_over_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(handed_over_at, 1, 19) || '.' || substr(rtrim(substr(handed_over_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE handed_over_at END
WHERE length(created_at) < 30
   OR length(started_at) < 30
   OR length(imported_at) < 30
   OR length(handed_over_at) < 30;

UPDATE import_record
SET updated_at = CASE WHEN updated_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(updated_at, 1, 19) || '.' || substr(rtrim(substr(updated_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE updated_at END
WHERE length(updated_at) < 30;

UPDATE wanted_item
SET available_at = CASE WHEN available_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(available_at, 1, 19) || '.' || substr(rtrim(substr(available_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE available_at END,
    next_search_at = CASE WHEN next_search_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(next_search_at, 1, 19) || '.' || substr(rtrim(substr(next_search_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE next_search_at END,
    last_search_at = CASE WHEN last_search_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(last_search_at, 1, 19) || '.' || substr(rtrim(substr(last_search_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE last_search_at END,
    search_requested_at = CASE WHEN search_requested_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(search_requested_at, 1, 19) || '.' || substr(rtrim(substr(search_requested_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE search_requested_at END,
    early_release_at = CASE WHEN early_release_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(early_release_at, 1, 19) || '.' || substr(rtrim(substr(early_release_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE early_release_at END,
    attempts_reset_at = CASE WHEN attempts_reset_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(attempts_reset_at, 1, 19) || '.' || substr(rtrim(substr(attempts_reset_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE attempts_reset_at END,
    releases_reset_at = CASE WHEN releases_reset_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(releases_reset_at, 1, 19) || '.' || substr(rtrim(substr(releases_reset_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE releases_reset_at END,
    request_granted_at = CASE WHEN request_granted_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(request_granted_at, 1, 19) || '.' || substr(rtrim(substr(request_granted_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE request_granted_at END
WHERE length(available_at) < 30
   OR length(next_search_at) < 30
   OR length(last_search_at) < 30
   OR length(search_requested_at) < 30
   OR length(early_release_at) < 30
   OR length(attempts_reset_at) < 30
   OR length(releases_reset_at) < 30
   OR length(request_granted_at) < 30;

UPDATE release_feed
SET read_at = CASE WHEN read_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(read_at, 1, 19) || '.' || substr(rtrim(substr(read_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE read_at END
WHERE length(read_at) < 30;

UPDATE automation_state
SET paused_at = CASE WHEN paused_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(paused_at, 1, 19) || '.' || substr(rtrim(substr(paused_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE paused_at END,
    resume_at = CASE WHEN resume_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(resume_at, 1, 19) || '.' || substr(rtrim(substr(resume_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE resume_at END,
    stopped_at = CASE WHEN stopped_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(stopped_at, 1, 19) || '.' || substr(rtrim(substr(stopped_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE stopped_at END
WHERE length(paused_at) < 30
   OR length(resume_at) < 30
   OR length(stopped_at) < 30;

UPDATE release_order
SET loaded_at = CASE WHEN loaded_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(loaded_at, 1, 19) || '.' || substr(rtrim(substr(loaded_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE loaded_at END
WHERE length(loaded_at) < 30;

UPDATE monitored_season
SET chosen_at = CASE WHEN chosen_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(chosen_at, 1, 19) || '.' || substr(rtrim(substr(chosen_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE chosen_at END
WHERE length(chosen_at) < 30;

UPDATE monitored_episode
SET chosen_at = CASE WHEN chosen_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(chosen_at, 1, 19) || '.' || substr(rtrim(substr(chosen_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE chosen_at END
WHERE length(chosen_at) < 30;

UPDATE media_request
SET granted_at = CASE WHEN granted_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(granted_at, 1, 19) || '.' || substr(rtrim(substr(granted_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE granted_at END,
    applied_at = CASE WHEN applied_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(applied_at, 1, 19) || '.' || substr(rtrim(substr(applied_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE applied_at END,
    chosen_at = CASE WHEN chosen_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(chosen_at, 1, 19) || '.' || substr(rtrim(substr(chosen_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE chosen_at END,
    prepared_at = CASE WHEN prepared_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(prepared_at, 1, 19) || '.' || substr(rtrim(substr(prepared_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE prepared_at END,
    suspended_at = CASE WHEN suspended_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(suspended_at, 1, 19) || '.' || substr(rtrim(substr(suspended_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE suspended_at END,
    created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    decided_at = CASE WHEN decided_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(decided_at, 1, 19) || '.' || substr(rtrim(substr(decided_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE decided_at END,
    ready_at = CASE WHEN ready_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(ready_at, 1, 19) || '.' || substr(rtrim(substr(ready_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE ready_at END,
    news_at = CASE WHEN news_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(news_at, 1, 19) || '.' || substr(rtrim(substr(news_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE news_at END,
    seen_at = CASE WHEN seen_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(seen_at, 1, 19) || '.' || substr(rtrim(substr(seen_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE seen_at END
WHERE length(granted_at) < 30
   OR length(applied_at) < 30
   OR length(chosen_at) < 30
   OR length(prepared_at) < 30
   OR length(suspended_at) < 30
   OR length(created_at) < 30
   OR length(decided_at) < 30
   OR length(ready_at) < 30
   OR length(news_at) < 30
   OR length(seen_at) < 30;

UPDATE deleted_profile_request
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;

UPDATE deleted_title
SET deleted_at = CASE WHEN deleted_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(deleted_at, 1, 19) || '.' || substr(rtrim(substr(deleted_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE deleted_at END
WHERE length(deleted_at) < 30;

UPDATE invite_use
SET used_at = CASE WHEN used_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(used_at, 1, 19) || '.' || substr(rtrim(substr(used_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE used_at END
WHERE length(used_at) < 30;

UPDATE household_request
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END,
    decided_at = CASE WHEN decided_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(decided_at, 1, 19) || '.' || substr(rtrim(substr(decided_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE decided_at END
WHERE length(created_at) < 30
   OR length(decided_at) < 30;

UPDATE household_block
SET created_at = CASE WHEN created_at GLOB '????-??-??T??:??:??*Z'
        THEN substr(created_at, 1, 19) || '.' || substr(rtrim(substr(created_at, 21), 'Z') || '000000000', 1, 9) || 'Z' ELSE created_at END
WHERE length(created_at) < 30;
