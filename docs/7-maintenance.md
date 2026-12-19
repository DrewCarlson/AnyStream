# Backups and Maintenance

Settings > Maintenance shows the state of the server, its backups, its tasks and its log, and leads to all settings of the
server. It needs the permission "Configure the server", backups are only for administrators.
[Webhooks](8-api-and-webhooks.md#webhooks) and [plugins](9-plugins.md) are in Settings > Integrations.

## Backups

The server saves its database once a day while it runs and keeps the last 7 of these backups. You can change both, and
create a backup whenever you like with "Back up now". Those are kept until you delete them.

It also saves the database:

- before a new version of AnyStream changes it,
- before another backup is restored.

The last 3 of each are kept. [Prepared versions](6-streaming.md#prepare-versions) of videos aren't part of a backup, and are
converted again when their files are missing.

If the database can't be saved before a new version changes it, for example because the disk is full or the folder isn't
writable, the server doesn't start and leaves the database as it is. The log tells why. Correct that and start the server
again, or go back to the version from before.

A backup contains users and what they may see, settings, libraries, titles, playback positions, what was watched, the
history, watchlists, playlists, collections, ratings, followed shows and problem reports. It doesn't contain:

- your media files,
- pictures, which are in the data folder next to the database,
- downloaded subtitles, which are in its folder `downloaded-subtitles`,
- the config file,
- [plugins](9-plugins.md) and their files, only their settings,
- sessions, so everybody has to sign in again after a restore.

!!! warning

    Backups contain the hashes of all passwords and PINs, the keys that create the codes for two-step login, the invites
    that are still valid, the [webhooks](8-api-and-webhooks.md#webhooks) with their secrets, the settings of
    [plugins](9-plugins.md) with their keys, the key and password of OpenSubtitles.com and the keys of Last.fm and Trakt when
    you use them. Keep them as private as the database itself. The [connected accounts](3-clients-and-mobile.md#connected-accounts)
    of users are encrypted. The key is the file `scrobbling.key` in the data folder, so on another server they have to be
    connected again unless you copy it as well. PINs are short enough to be found from their hash. Backups also keep what users have
    removed from their history since.

Backups are in the folder `backups` next to the database, and their names start with its name. They don't help when that disk breaks, so download some of
them, or copy the folder to another computer regularly. Every file is complete and can be copied at any time.

### Restore a Backup

1. Navigate to Settings > Maintenance.
2. Click "Restore" next to the backup. The server checks it and updates it to the current version, without changing
   anything yet.
3. Restart the server.

Everything that changed since the backup is lost, also what changes between the second and the third step. That
includes new limits of users, so check them afterwards. [API keys](8-api-and-webhooks.md#api-keys) that were revoked
since the backup work again, until you revoke them once more. You can cancel the restore until you restart the server.

The database from before is saved when the server starts. If the backup can't be used after all, the server continues
with the database it had and tells you why in Settings > Maintenance.

Backups of older versions of AnyStream can be restored, those of newer versions can't. To use a backup from another
server, copy it to the folder `backups`. The file name has to end with `.db`.

### When the Server Doesn't Start

1. Stop the server.
2. Copy a backup next to the database and name it like the database with `.restore` at the end:

    ```shell
    cp backups/anystream_2026-01-31_04-00-00_scheduled.db anystream.db.restore
    ```

3. Start the server.

A damaged database isn't deleted, it stays next to the new one as `anystream.db.damaged-` with the time.

If a new version of AnyStream doesn't start and you want to go back to the version from before, do the same with the
newest backup whose name ends with `before-update`, and start the old version. AnyStream versions from before backups
existed don't know `.restore`: replace `anystream.db` with the backup, and delete `anystream.db-wal` and
`anystream.db-shm`.

## Health

Settings > Maintenance checks the database, FFmpeg, the free space, all library folders and the backups, including
whether the last automatic one worked. A check without an answer after 5 seconds is shown as a problem, which is often
a network drive that is gone.

For monitoring, `/api/health` answers without a login. The status is 200 when the server and its database work,
and 503 otherwise. Missing disks and other problems don't change it, as starting the server again wouldn't solve them.
The [Docker image](installation/docker.md#health) uses it.

## Regular Work

| Task                          | When                                                                                  |
|-------------------------------|---------------------------------------------------------------------------------------|
| Back up the database          | Once a day, unless you change it.                                                     |
| Check the libraries           | Every hour. Scans libraries that weren't scanned for a day, or all when you start it. |
| Refresh metadata              | Every minute, for titles whose metadata is old.                                       |
| Download subtitles            | Every hour, when [languages](6-streaming.md#find-subtitles-online) are chosen for it.  |
| Find intros and credits       | Whenever files are new or changed and no stream needs the processor.                  |
| Create pictures for seeking   | Whenever videos have none and no stream needs the processor.                          |
| Measure the loudness of music | Whenever music is new or changed and no stream needs the processor.                   |

[Plugins](9-plugins.md) can add more. After a failed backup the server tries again after an hour.

## Log

The newest messages since the server started, warnings and errors are remembered longer than others. Passwords,
sessions and other secrets are removed, so you can download the log and send it to somebody who helps you. It still
contains the names of your files.

Messages from before a restart are only in the output of the server, for example with `docker logs anystream`.
