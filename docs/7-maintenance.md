# Backups and Maintenance

**Settings > Overview** shows how your server is doing. **Health and log** has all checks and the log, and **Activity** shows
what the server is working on and its scheduled tasks. This requires the **Configure the server** permission. Backups are in
**Settings > Backups and import**, and only administrators can manage them.

## Backups

The server backs up its database once a day while it's running and keeps the last 7 backups. You can change both in
**Settings > Backups and import**, and create a backup at any time with **Create backup**. Manual backups are kept until
you delete them.

The server also backs up the database before:

- a new version of AnyStream updates it
- another backup is restored

The last 3 of each are kept. [Optimized versions](6-streaming.md#optimized-versions) of videos aren't part of a backup.
The server creates them again if their files are missing.

If the database can't be backed up before an update, for example because the disk is full or the folder isn't writable, the
server doesn't start and leaves the database unchanged. The log shows the reason. Fix the problem and start the server
again, or go back to the previous version.

A backup contains users and their access limits, settings, libraries, metadata, playback positions, watched states, watch
history, watchlists, playlists, collections, ratings, followed shows, and problem reports. It doesn't contain:

- your media files
- artwork, which is in the data folder next to the database
- downloaded subtitles, which are in the `downloaded-subtitles` folder
- the config file
- [plugins](9-plugins.md) and their files, only their settings
- sessions, so everyone has to sign in again after a restore

!!! warning

    Backups contain the hashes of all passwords and PINs, the keys for two-step login codes, open invites,
    [webhooks](8-api-and-webhooks.md#webhooks) with their secrets, [plugin](9-plugins.md) settings with their keys, and your
    OpenSubtitles.com, Last.fm, and Trakt keys. Keep them as private as the database itself. PINs are short enough to be
    guessed from their hash. Backups also contain history that users have removed since.

    The [connected accounts](3-clients-and-mobile.md#connected-accounts) of users are encrypted. The key is the
    `scrobbling.key` file in the data folder. If you move to another server, copy this file too, or users have to connect
    their accounts again. The logins of download clients are encrypted with the same key.

Backups are in the `backups` folder next to the database, and their names start with the name of the database. They don't help
if that disk fails, so download backups or copy the folder to another computer regularly. Every file is complete and can be
copied at any time.

### Restore a Backup

1. Open **Settings > Backups and import**.
2. Open the backup and choose **Restore**. The server checks the backup and updates it to the current version. Nothing
   changes yet.
3. Restart the server.
4. Scan your libraries before you resume [automatic downloads](4-automatic-downloads.md#pause), so that no movie is downloaded that you
   already have.

You lose everything that changed since the backup, including changes made between steps 2 and 3. This includes user limits, so
check them afterward. [API keys](8-api-and-webhooks.md#api-keys) that you revoked since the backup work again until you
revoke them once more. You can cancel the restore until you restart the server.

The server saves the current database before it restores the backup. If the backup can't be used, the server keeps the current
database and shows the reason in **Settings > Backups and import**.

You can restore backups from older versions of AnyStream, but not from newer ones. To use a backup from another server, copy it
to the `backups` folder. The file name must end with `.db`.

### If the Server Doesn't Start

1. Stop the server.
2. Copy a backup next to the database, and name it like the database with `.restore` at the end:

    ```shell
    cp backups/anystream_2026-01-31_04-00-00_scheduled.db anystream.db.restore
    ```

3. Start the server.

The damaged database isn't deleted. It stays next to the new one as `anystream.db.damaged-` followed by the time.

If a new version of AnyStream doesn't start and you want to go back to the previous one, follow the same steps with the latest
backup whose name ends with `before-update`, and start the old version. AnyStream versions from before backups were added don't
support `.restore`. For those, replace `anystream.db` with the backup, and delete `anystream.db-wal` and `anystream.db-shm`.

## Health

**Settings > Overview > Health and log** checks the database, FFmpeg, free disk space, all library folders, and backups,
including whether the last automatic backup worked. If you use [qBittorrent](4-connecting-qbittorrent.md) or
[SABnzbd](4-connecting-sabnzbd.md), it also checks their connection and download folders, and whether downloads have
been waiting for you. A check that doesn't respond within 5 seconds is shown as a problem. This is often caused by a
disconnected network drive.

For monitoring, `/api/health` responds without a login. It returns status 200 if the server and its database work, and 503
otherwise. Missing disks and other problems don't change the status, because restarting the server wouldn't fix them.
The [Docker image](installation/docker.md#health) uses this address.

## Scheduled Tasks

**Settings > Overview > Activity** lists the tasks that run automatically. Choose **Run now** to start one yourself. If
its schedule can be changed, **Change schedule** in its menu leads to the setting.

| Task                      | When it runs                                                                                             |
|---------------------------|----------------------------------------------------------------------------------------------------------|
| Back up the database      | Once a day by default.                                                                                   |
| Scan libraries            | Every hour, for libraries that weren't scanned in the last day. If you start it, it scans all libraries. |
| Refresh metadata          | Every minute, for titles with outdated metadata.                                                         |
| Download subtitles        | Every hour, if you've chosen [languages](6-streaming.md#find-subtitles-online) for it.                   |
| Check for new podcast episodes | Every hour.                                                                                         |
| Delete unused files       | Once a day.                                                                                              |
| Empty the recycle bin     | Every hour. Deletes files that a [download replaced](4-importing-downloads.md#replaced-files) more than 7 days ago. |
| Detect intros and credits | When files are new or changed and no stream is transcoding.                                              |
| Create preview thumbnails | When videos don't have thumbnails and no stream is transcoding.                                          |
| Analyze music loudness    | When music is new or changed and no stream is transcoding.                                               |

[Plugins](9-plugins.md) can add more tasks. After a failed backup, the server tries again after an hour.

**Scan libraries** and **Refresh metadata** are shown as running while the server scans any library or refreshes metadata.

### Pause Background Work

**Pause background work** in **Settings > Overview > Activity** pauses the work that nobody is waiting for, for an hour,
until tomorrow, or until you resume it. The pause also continues after a restart. It covers preview thumbnails,
detecting intros and credits, analyzing loudness, and [optimized versions](6-streaming.md#optimized-versions). The
server finishes the files it's working on first. It still creates preview thumbnails you ask for, transcodes [files for
devices](6-streaming.md#transcoding-for-saved-titles), and scans libraries.

### Files That Fail

The server remembers for which files it couldn't create preview thumbnails, detect intros and credits, or analyze the
loudness, and why. It doesn't try most of them again until they change, but you can have it try all of them once more.

### Unused Files

**Delete unused files** removes artwork, preview thumbnails, and extracted subtitles of titles that are no longer in the
database, and MOBI books that were converted for reading but not opened for 30 days. It never touches your media files. If it finds an unusually large number of unused files, it leaves them alone until you
start the task yourself.

## Log

The log in **Settings > Overview > Health and log** shows the latest messages since the server started. Warnings and
errors are kept longer than other messages. Passwords, sessions, and other secrets are removed, so you can download the
log and share it with someone who's helping you. It still contains the names of your files.

Messages from before a restart are only in the output of the server, for example with `docker logs anystream`.
