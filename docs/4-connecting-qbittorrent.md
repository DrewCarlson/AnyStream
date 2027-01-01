# Connecting qBittorrent

*[qBittorrent](https://www.qbittorrent.org/) is a free and reliable P2P BitTorrent client.*

AnyStream can show and manage your qBittorrent downloads. It requires qBittorrent 5.0 or newer. For Usenet, see
[Connecting SABnzbd](4-connecting-sabnzbd.md). You can use both at the same time.

???+ warning

    You assume all responsibility and risk when using qBittorrent. The
    [BitTorrent](https://en.wikipedia.org/wiki/BitTorrent) protocol isn't designed for privacy. Make sure you've
    configured qBittorrent and network firewalls correctly. **It is recommended to use a VPN service like
    [AirVPN](https://airvpn.org/) or [Mullvad](https://mullvad.net/) with qBittorrent.**

## Setting Up qBittorrent

### With Docker

The easiest way to run qBittorrent alongside AnyStream is with Docker Compose.
See [Installation > Docker](installation/docker.md) for a complete example with both services.

### Standalone

1. [Download and install qBittorrent](https://www.qbittorrent.org/download) on your system.
2. Enable the Web UI in qBittorrent: Tools > Preferences > Web UI.
3. Set a port for the Web UI (e.g. `9090`) and note the username and password.

### VPN Configuration

It is strongly recommended to run qBittorrent through a VPN. If you are using Docker, the
[drewcarlson/docker-qbittorrentvpn](https://github.com/DrewCarlson/docker-qbittorrentvpn) image includes
built-in VPN support.

## Connecting It

This requires the **Configure the server** permission.

1. Open **Settings > Downloads** and choose **Add download client**.
2. Choose **qBittorrent** and enter the address of its Web UI, such as `http://localhost:9090`. If both run in Docker, use
   the name of the container, like `http://qbittorrent:9090`.
3. Enter the username and password of the Web UI. With qBittorrent 5.2 or later, you can use an API key instead.
4. Choose how long torrents [keep seeding](#seeding). Everything else has a default that usually fits.
5. Choose **Add download client**. AnyStream checks the connection first.

To change something later, open the client in **Settings > Downloads**. **Test** checks the connection again. These settings are
only needed for some setups:

| Setting         | Description                                                                                    |
|-----------------|------------------------------------------------------------------------------------------------|
| Category        | Torrents you add in AnyStream get this category in qBittorrent. The default is `anystream`.    |
| Download folder | Where these torrents are saved, as a path in qBittorrent. Leave it empty to use the category's folder. |
| Time limits     | How long AnyStream waits for the file details, the start, and progress before it gives up on a download, from 30 seconds to 30 days. |
| Path mapping    | Where AnyStream finds a folder of qBittorrent. See [Folders](#folders).                        |

### Seeding

Torrents that AnyStream has added to your library keep seeding until they reach their goal. AnyStream then removes them from
qBittorrent together with the files in the download folder. The files in your library stay. Torrents that were only partly added, or
whose files other torrents use, [keep their files](4-importing-downloads.md#after-the-import).

| Setting                   | Description                                                                              |
|---------------------------|------------------------------------------------------------------------------------------|
| After the download        | **Seed**, or [**Don't seed**](#dont-seed).                                               |
| Stop seeding at a ratio of | How much is uploaded, compared with the size. `1` is as much as was downloaded.         |
| Stop seeding after        | The number of days. Reaching either the ratio or the time is enough.                     |
| Remove finished downloads | Turn it off to keep all torrents until you remove them yourself.                         |

If both are set to **No limit**, the goal is a ratio of 1 or 7 days. This only applies to public trackers. Torrents of private
trackers stay until you remove them, because removing them too early could cost you your account there.

If a site states how long its torrents have to be seeded, they always stay at least that long. Torrents of private trackers are
removed after that, unless you set a [seeding goal](4-searching-for-releases.md#settings-of-a-site) for the site that takes longer. A
minimum ratio only counts if the site states no time. If your site asks for both, set a seeding goal for it with both of them, and
choose **Both are reached** under **Stop seeding when**.

qBittorrent may update the seeding time of a torrent that nobody loads only now and then, so it can stay a little longer than the days
that you set.

AnyStream never removes torrents that you added in qBittorrent, or in AnyStream without a title. The seeding limits of qBittorrent apply
to all torrents as well. Set them to stop torrents, not to remove them.

### Don't Seed

If you choose **Don't seed** under **After the download**, AnyStream stops a torrent as soon as it's complete, adds its files to your
library, and removes it from qBittorrent together with the downloaded files. You can also choose this for a single torrent, under
**More options** when you add it.

After an import, a torrent is only removed when all of its videos and subtitles are in your library, and AnyStream has looked again
that these files are there with the right size. Otherwise, it stays in qBittorrent and doesn't seed:

- When the import waits for something or needs your attention, for example because a disk is full or a folder can't be written to
- When only a part of it could be added to your library. The queue shows this under **Not seeding**, and you decide when to remove it.
  Samples, extras, and other files that are never added don't count. Neither do episodes that your library has in the same or a better
  quality.
- When its file isn't in your library anymore
- When **Remove finished downloads** is off

If another torrent in qBittorrent uses the same files, or if AnyStream can't tell, the torrent is removed and the files stay.

**Also for private trackers** is off. Most of them require seeding, so this can cost you your account there. While it's off, torrents
of private trackers [seed as usual](#seeding). The same goes for torrents as long as qBittorrent doesn't tell whether
they are private.

A change of these settings also applies to torrents that are loading or seeding. AnyStream stops or starts each torrent only once, so you
can still start one yourself in qBittorrent. Torrents that you added in qBittorrent, or in AnyStream without a title, are never stopped
or removed.

#### Refused Torrents

AnyStream refuses a torrent if its files aren't what they should be, such as a program, a sample, a broken video, or the wrong
quality or language. With **Don't seed**, a refused torrent of a public tracker is removed from qBittorrent **together with its
downloaded files**, and the next release is tried if there is one. It stays until you remove it:

- When it's from a private tracker, its site requires seeding, or qBittorrent doesn't tell whether it's private
- When any of its files has already been added to your library
- When a file in your library is one of its files or could be, for example a hard link, a download folder inside a library folder, or
  while a disk of a library is disconnected
- When some of its files may have been in the download folder before, for example from an earlier torrent whose files you kept, or
  when AnyStream couldn't see that folder before the start, which includes a folder that the first download creates
- When you added it in qBittorrent, or downloaded it without a title at first
- When **Remove finished downloads** is off

A torrent that is refused before anything of it was downloaded is removed without deleting files, as none of them are from it.

If a refused torrent stays before it's complete, AnyStream stops it once, so that it doesn't download the rest. You can start it again in
qBittorrent. A complete one keeps seeding. A torrent that you downloaded without a title at first isn't stopped.

The queue shows why it stays. If AnyStream asks you what to do, nothing is removed until you decide.

### Login

AnyStream stores the password or API key encrypted and never shows it again. If you change the address to another
server, enter it again. The key is `scrobbling.key` in the [data folder](installation/configure-server.md) and isn't
part of [backups](7-maintenance.md). If you restore a backup on another server, you also have to enter it again.

### Environment Variables and Config File

You can also set the first connection up before the server starts:

| Setting  | Environment Variable | YAML key               |
|----------|----------------------|------------------------|
| URL      | `QBT_URL`            | `qbittorrent.url`      |
| Username | `QBT_USER`           | `qbittorrent.user`     |
| Password | `QBT_PASSWORD`       | `qbittorrent.password` |

AnyStream copies these to its settings **once**, unless a qBittorrent is already set up there. Later changes to them have no
effect, so use **Settings > Downloads** instead. You can then remove them from your configuration.

## Folders

AnyStream has to find the files that qBittorrent downloads. This works without any further settings if a folder has the same
path in both. With Docker, use one parent folder for downloads and media and mount it into AnyStream as a whole, as in the
[example](installation/docker.md#one-folder-for-downloads-and-media).

If the paths are different, add a **path mapping**. For example, if qBittorrent saves to `/downloads` and AnyStream finds the same
folder at `/mnt/disk/downloads`, enter these two paths. The longest matching path is used. Windows paths like `D:\Downloads`
also work.

Don't save downloads inside a library folder, or unfinished files appear in your library.

| After the download        | **Seed**, or [**Don't seed**](#dont-seed).                                               |
| Stop seeding at a ratio of | How much is uploaded, compared with the size. `1` is as much as was downloaded.         |
| Stop seeding after        | The number of days. Reaching either the ratio or the time is enough.                     |

## Using qBittorrent in AnyStream

Once connected, users with the **Manage downloads** permission can:

- View all torrents with their progress and speed, and the files of each one
- Add torrents with a magnet link, a torrent file, or the public address of one
- Pause and resume torrents
- Remove torrents. Their downloaded files stay on the server, unless you select **Also delete the files from disk**

All of this is under **Downloads > All downloads** in the menu of the web client. Users who can only see some libraries or have an age
limit don't have access to it, even with the permission, because AnyStream can't tell what a torrent contains. They can still add
downloads for titles they have access to, and see these in the **Queue**.

## Adding Downloads to Your Library

Add a torrent for a movie or show, and AnyStream names the files and adds them to your library when it's finished. See
[Importing Downloads](4-importing-downloads.md).

## Troubleshooting

The **Downloads** page, **Test** in the settings, and [Health](7-maintenance.md#health) show these problems:

- **Couldn't connect to qBittorrent**. AnyStream must be able to open the address. If both run in Docker, use
  `http://qbittorrent:9090` instead of `http://localhost:9090`.
- **qBittorrent rejected the login**. The username or password is wrong. AnyStream doesn't try again until you change the settings,
  click **Test**, or restart the server, because qBittorrent blocks the server after several failed logins. Restart qBittorrent to
  unblock it.
- **This version of qBittorrent is too old**. AnyStream requires qBittorrent 5.0 or newer.
- **qBittorrent sent an unexpected response**. Another program uses the address.
- **The client reports an error for a finished torrent**. This can happen when qBittorrent is restarted while it moves the files to
  another disk. Click **Try again** in the queue, and qBittorrent checks the files and continues.
- **A finished torrent stays in the folder for incomplete ones**. qBittorrent doesn't always finish a move that a restart has
  interrupted. The files are complete. If the queue says that the folder wasn't found, add a **path mapping** for that folder as well and
  click **Try again**. To avoid this, keep both folders on the same disk. qBittorrent can leave an unfinished copy in
  the other folder, which you can delete.
- **qBittorrent removes finished downloads by itself**. Change what happens at the seeding limits under Tools > Preferences >
  BitTorrent to stop torrents instead of removing them.
