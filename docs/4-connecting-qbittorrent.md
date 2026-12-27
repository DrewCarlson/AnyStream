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

1. Open **Settings > Downloads** in the web client and click **Add a download client**.
2. Choose **qBittorrent** and enter the address of its Web UI, such as `http://localhost:9090`. If both run in Docker, use
   the name of the container, like `http://qbittorrent:9090`.
3. Enter the username and password of the Web UI.
4. Click **Test**, then **Save**.

These settings are under **Advanced**:

| Setting         | Description                                                                                    |
|-----------------|------------------------------------------------------------------------------------------------|
| Category        | Torrents you add in AnyStream get this category in qBittorrent. The default is `anystream`.    |
| Download folder | Where these torrents are saved, as a path in qBittorrent. Leave it empty to use the category's folder. |
| Path mapping    | Where AnyStream finds a folder of qBittorrent. See [Folders](#folders).                        |

The seeding limits of qBittorrent apply to these torrents.

AnyStream stores the password encrypted and never shows it again. If you change the address to another
server, enter the password again. The key is `scrobbling.key` in the
[data folder](installation/configure-server.md) and isn't part of [backups](7-maintenance.md). If you restore a backup on
another server, enter the password again.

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

**Test** checks all of this, and whether files can be **hard linked** from the download folder into your movie and TV libraries. A
hard link lets the library and the torrent share one file, so it doesn't take up space twice. It only works on the same disk, and in
Docker only within the same mount.

## Using qBittorrent in AnyStream

Once connected, users with the **Manage downloads** permission can:

- View all torrents with their progress and speed, and the files of each one
- Add torrents with a magnet link, a torrent file, or the public address of one
- Pause and resume torrents
- Remove torrents. Their downloaded files stay on the server, unless you select **Also delete the files from disk**

Torrent management is under **Downloads** in the menu of the web client. Users who can only see some libraries or have an age
limit don't have access to it, even with the permission, because AnyStream can't tell what a torrent contains.

## Adding Downloads to Your Library

Finished downloads appear in your library if they're in one of [its folders](2-library-management.md), which AnyStream
watches and scans.

1. Give AnyStream and qBittorrent access to the same media folder. With Docker, mount it into both containers.
2. In qBittorrent, open Tools > Preferences > Downloads and set the **Default Save Path** to a folder outside of your
   libraries, or enable **Keep incomplete torrents in** with such a folder. Otherwise, AnyStream could add unfinished files.
3. Send finished downloads to a library folder. Create a category for each library, with the library's folder as its save
   path. In qBittorrent, right-click a download, turn on **Automatic Torrent Management** and choose the category. Torrents that you
   add in AnyStream are always in the category `anystream` first and don't follow the category's folder until you turn this on. You can also use
   **Set location** instead, or move the files yourself.

Name your files as described in [Library Management](2-library-management.md) so AnyStream can recognize them. If you move a
file outside of qBittorrent, qBittorrent can't seed the torrent anymore.

## Troubleshooting

The **Downloads** page, **Test** in the settings, and [Health](7-maintenance.md#health) show these problems:

- **Couldn't connect to qBittorrent**. AnyStream must be able to open the address. If both run in Docker, use
  `http://qbittorrent:9090` instead of `http://localhost:9090`.
- **qBittorrent rejected the login**. The username or password is wrong. AnyStream doesn't try again until you change the settings,
  click **Test**, or restart the server, because qBittorrent blocks the server after several failed logins. Restart qBittorrent to
  unblock it.
- **This version of qBittorrent is too old**. AnyStream requires qBittorrent 5.0 or newer.
- **qBittorrent sent an unexpected response**. Another program uses the address.
- **qBittorrent removes finished downloads by itself**. Change what happens at the seeding limits under Tools > Preferences >
  BitTorrent to stop torrents instead of removing them.
