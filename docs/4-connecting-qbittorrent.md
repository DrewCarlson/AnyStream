# Connecting qBittorrent

*[qBittorrent](https://www.qbittorrent.org/) is a free and reliable P2P BitTorrent client.*

AnyStream can show and manage your qBittorrent downloads. It requires qBittorrent 5.0 or newer.

???+ warning

    You assume all responsibility and risk when using qBittorrent. The
    [BitTorrent](https://en.wikipedia.org/wiki/BitTorrent) protocol isn't designed for privacy. Make sure you've
    configured qBittorrent and network firewalls correctly. **It is recommended to use a VPN service like
    [AirVPN](https://airvpn.org/) or [Mullvad](https://mullvad.net/) with qBittorrent.**

## Configuration

qBittorrent integration is configured using three settings that point to the qBittorrent Web API:

| Setting  | Environment Variable | Description                                                 |
|----------|----------------------|-------------------------------------------------------------|
| URL      | `QBT_URL`            | The qBittorrent Web API URL (e.g. `http://localhost:9090`). |
| Username | `QBT_USER`           | The qBittorrent Web UI username.                            |
| Password | `QBT_PASSWORD`       | The qBittorrent Web UI password.                            |

These can also be set in the config file:

```yaml
qbittorrent:
  url: http://localhost:9090
  user: admin
  password: adminadmin
```

Restart AnyStream after changing these settings. The **Downloads** page of the web client shows a message if:

- **No torrent client is set up**. The configuration has no URL.
- **Couldn't connect to qBittorrent**. AnyStream must be able to open the URL. If both run in Docker, use
  `http://qbittorrent:9090` instead of `http://localhost:9090`.
- **qBittorrent rejected the login**. The username or password is wrong. After several failed logins, qBittorrent blocks
  the server for a while. Restart qBittorrent to unblock it. Select **Try again** after you fix the login.
- **qBittorrent sent an unexpected response**. It's older than 5.0, or another program uses the URL.

## Setting Up qBittorrent

### With Docker

The easiest way to run qBittorrent alongside AnyStream is with Docker Compose.
See [Installation > Docker](installation/docker.md) for a complete example with both services.

### Standalone

1. [Download and install qBittorrent](https://www.qbittorrent.org/download) on your system.
2. Enable the Web UI in qBittorrent: Tools > Preferences > Web UI.
3. Set a port for the Web UI (e.g. `9090`) and note the username and password.
4. Configure AnyStream with the qBittorrent connection settings as shown above.

### VPN Configuration

It is strongly recommended to run qBittorrent through a VPN. If you are using Docker, the
[drewcarlson/docker-qbittorrentvpn](https://github.com/DrewCarlson/docker-qbittorrentvpn) image includes
built-in VPN support.

## Using qBittorrent in AnyStream

Once connected, users with the **Manage downloads** permission can:

- View all torrents with their progress and speed, and the files of each one
- Add torrents with a magnet link
- Pause and resume torrents
- Remove torrents. Their downloaded files stay on the server, unless you select **Also delete the files from disk**

Torrent management is under **Downloads** in the menu of the web client.

## Adding Downloads to Your Library

AnyStream doesn't choose a folder, so new torrents use qBittorrent's default folder and settings. Finished downloads
appear in your library if they're in one of [its folders](2-library-management.md), which AnyStream watches and scans.

1. Give AnyStream and qBittorrent access to the same media folder. With Docker, mount it into both containers, as
   in the [example](installation/docker.md), where it's `/app/media` for AnyStream and `/content` for qBittorrent.
2. In qBittorrent, open Tools > Preferences > Downloads and set the **Default Save Path** to a folder outside of your
   libraries, or enable **Keep incomplete torrents in** with such a folder. Otherwise, AnyStream could add unfinished files.
3. Send finished downloads to a library folder. Create a category for each library, with the library's folder as its save
   path, and set **Default Torrent Management Mode** to **Automatic**. Then choose a category for
   each download in qBittorrent. You can also move the files yourself.

Name your files as described in [Library Management](2-library-management.md) so AnyStream can recognize them. If you move a
file outside of qBittorrent, qBittorrent can't seed the torrent anymore.
