# Connecting qBittorrent

*[qBittorrent](https://www.qbittorrent.org/) is a free and reliable P2P BitTorrent client.*

AnyStream can show and manage the downloads of qBittorrent, version 5.0 or newer.

???+ warning

    You assume all responsibility and risk when using qBittorrent.
    The [BitTorrent](https://en.wikipedia.org/wiki/BitTorrent) protocol is not designed
    for privacy, ensure you've configured qBittorrent and network firewalls correctly.
    **It is recommended to use a VPN service like [AirVPN](https://airvpn.org/) or [Mullvad](https://mullvad.net/) with qBittorrent.**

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

Restart AnyStream after changing them. The page **Downloads** of the web client tells when:

- **No torrent client is set up**, as there is no URL in the configuration.
- **qBittorrent can't be reached**. AnyStream has to be able to open the URL, which is `http://qbittorrent:9090` rather
  than `http://localhost:9090` when both run in Docker.
- **qBittorrent refused the login**. The username or password is wrong. After several failed logins qBittorrent blocks
  the server for a while, restart qBittorrent to end that. Select **Try again** once the login is right.
- **qBittorrent didn't answer as expected**. It is older than 5.0, or something else uses the URL.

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

Once connected, users with the permission **Manage downloads** can:

- View all torrents with their progress and speed, and the files of each one
- Add torrents with a magnet link
- Pause and resume torrents
- Remove torrents. Their downloaded files stay on the server, unless you select **Delete the files from the disk**

Torrent management is available under **Downloads** in the menu of the web client.

## Adding Downloads to Your Library

AnyStream doesn't choose a folder, so new torrents are saved in the default folder of qBittorrent and follow its other
settings. Finished downloads appear in your library when they are in one of
[its folders](2-library-management.md), which AnyStream watches and scans.

1. Give AnyStream and qBittorrent access to the same media folder. With Docker, mount it into both containers, as
   in the [example](installation/docker.md) where it is `/app/media` for AnyStream and `/content` for qBittorrent.
2. In qBittorrent, open Tools > Preferences > Downloads and set the **Default Save Path** to a folder outside of your
   libraries, or enable **Keep incomplete torrents in** with such a folder. AnyStream could add unfinished files otherwise.
3. Let finished downloads end up in the folder of a library. Create a category for each library, with the folder of the
   library as its save path, and set **Default Torrent Management Mode** to **Automatic**. Then choose the category of a
   download in qBittorrent. You can also move the files yourself.

Files have to be named as described in [Library Management](2-library-management.md) to be recognized. When a file is
moved out of the folder of qBittorrent without telling it, the torrent can't be shared any more.
