# Docker


A complete Docker image based on Ubuntu 26.04 is available for amd64 and arm64
at [ghcr.io/drewcarlson/anystream](https://github.com/DrewCarlson/AnyStream/pkgs/container/anystream).

This image is based on [eclipse-temurin:21-jre-resolute](https://hub.docker.com/_/eclipse-temurin)
([Dockerfile](https://github.com/adoptium/containers/blob/main/21/jre/ubuntu/resolute/Dockerfile)).

The image includes FFmpeg (via [jellyfin-ffmpeg](https://github.com/jellyfin/jellyfin-ffmpeg)) and runs as a
non-root user (UID/GID 1000 by default).

### Storage Folder

Create the folder for AnyStream's data before you start the container for the first time. Otherwise, Docker creates it as root and
the server can't write to it:

```shell
mkdir -p /path/to/anystream && sudo chown 1000:1000 /path/to/anystream
```

The same user must be able to read your media. To run the server as another user, make that user the owner of the folder and add
`--user UID:GID` to `docker run`, or this to `docker-compose.yml`:

```yaml
services:
  anystream:
    user: "UID:GID"
```

Setting `PUID` and `PGID` has no effect. They're only used to build the image.

### Docker CLI

!!! example "Docker CLI example"

    ```shell
    docker run -d --name anystream \
        -v /path/to/anystream:/app/storage \
        -v /path/to/media:/app/media \
        -p 8888:8888 \
        ghcr.io/drewcarlson/anystream:main
    ```

### Docker Compose

Create a `docker-compose.yml` and copy one of the following examples:

!!! example "Without qBittorrent"

    ```yaml
    services:
      anystream:
        container_name: anystream
        image: ghcr.io/drewcarlson/anystream:main
        restart: unless-stopped
        ports:
          - "8888:8888"
        volumes:
          - /path/to/anystream:/app/storage
          - /path/to/media:/app/media
    ```

??? example "With qBittorrent"

    ```yaml
    services:
      anystream:
        container_name: anystream
        image: ghcr.io/drewcarlson/anystream:main
        restart: unless-stopped
        ports:
          - "8888:8888"
        environment:
          QBT_URL: http://qbittorrent:9090
          QBT_USER: admin
          QBT_PASSWORD: adminadmin
        volumes:
          - /path/to/anystream:/app/storage
          - /path/to/data:/data
        links:
          - qbittorrent
        depends_on:
          - qbittorrent
    
      qbittorrent:
        image: drewcarlson/docker-qbittorrentvpn
        container_name: qbittorrent
        restart: unless-stopped
        cap_add:
          - NET_ADMIN
        sysctls:
          - net.ipv6.conf.all.disable_ipv6=0
        privileged: true
        environment:
          - VPN_ENABLED=yes
          - NAME_SERVERS=1.1.1.1,8.8.8.8
          - WEBUI_PORT=9090
          - TZ=America/Los_Angeles
          - UMASK_SET=022
        volumes:
          - /path/to/qbittorrent/config:/config
          - /path/to/data:/data
    ```

    In qBittorrent, set the **Default Save Path** to `/data/downloads`. `QBT_URL`, `QBT_USER`, and `QBT_PASSWORD` are only used
    for the first start, see [Connecting qBittorrent](../4-connecting-qbittorrent.md). To add SABnzbd, see
    [Connecting SABnzbd](../4-connecting-sabnzbd.md#docker).

Once you've configured the `docker-compose.yml` file, start it with:

```shell
docker compose up -d
```

### One Folder for Downloads and Media

If you download with qBittorrent or SABnzbd, keep downloads and media in one parent folder on the same disk:

```
/path/to/data
├── downloads
└── media
    ├── Movies
    └── TV
```

- Mount the parent folder into AnyStream as a whole, like `/path/to/data:/data`. With one mount for downloads and another one for
  media, files can't be hard linked between them and would take up space twice, even on the same disk.
- Use the same path inside every container, so AnyStream finds the files where the download client saved them. Otherwise, add a
  [path mapping](../4-connecting-qbittorrent.md#folders).
- Add `/data/media/Movies` and `/data/media/TV` to your libraries, but not `/data` or `/data/media`.
- The containers need the same user, or a group with write access to these folders. AnyStream runs with UID and GID 1000.

If you already mount your media at `/app/media`, keep that mount until you've added the new paths to your libraries.

### Environment Variables

The following environment variables can be set on the AnyStream container:

| Variable         | Default                       | Description                                                               |
|------------------|-------------------------------|---------------------------------------------------------------------------|
| `PORT`           | `8888`                        | The port the server listens on.                                           |
| `DATA_PATH`      | `/app/storage/`               | Where AnyStream stores its data inside the container.                     |
| `DATABASE_URL`   | `/app/storage/anystream.db`   | The file path for the SQLite database.                                    |
| `CONFIG_PATH`    | `/app/storage/anystream.yml`  | Path to a configuration file. Mount your config file into this location.  |
| `FFMPEG_PATH`    | `/usr/lib/jellyfin-ffmpeg`    | Path to FFmpeg binaries (pre-installed in the image).                     |
| `BASE_URL`       | (none)                        | Public URL when behind a reverse proxy (e.g. `https://stream.example.com`). |
| `TRANSCODE_PATH` | `/tmp`                        | Directory for temporary transcode files.                                  |
| `HARDWARE_ENCODING` | `true`                     | Set to `false` to turn off [hardware acceleration](#hardware-acceleration). |
| `EFFICIENT_CODECS` | `false`                     | Set to `true` to transcode to [HEVC and AV1](../6-streaming.md#hevc-and-av1) where possible. |
| `TRUSTED_PROXIES` | private addresses            | Trusted reverse proxies. See [Reverse Proxy](configure-server.md#reverse-proxy). |
| `WEB_PATH`       | `/app/client-web`             | Path to web client files (pre-installed in the image).                    |
| `QBT_URL`        | (none)                        | Address of [qBittorrent](../4-connecting-qbittorrent.md) (e.g. `http://qbittorrent:9090`). Only used once. |
| `QBT_USER`       | (none)                        | qBittorrent username. Only used once.                                     |
| `QBT_PASSWORD`   | (none)                        | qBittorrent password. Only used once.                                     |

### Volumes

| Container Path   | Description                                                   |
|------------------|---------------------------------------------------------------|
| `/app/storage`   | Persistent data directory (database, config, images).         |
| `/app/media`     | Your media library (mount your movies, TV shows, music, audiobooks, books here). |
| `/data`          | One parent folder for [downloads and media](#one-folder-for-downloads-and-media), if you use a download client. Any path works. |

### Health

Docker checks every 30 seconds whether the server works and shows the result in `docker ps`. See
[Backups and Maintenance](../7-maintenance.md#health) for what's checked.

The check uses `127.0.0.1` and the port in the `PORT` environment variable, so a working server is shown as unhealthy if:

- the config file sets a different `port`. The config file overrides the variable, so remove `port` from it or use the same
  value. Config files created by older versions contain it.
- `HOST`, or `host` in the config file, is a specific address. The server then doesn't respond at `127.0.0.1`.

In these cases, use your own health check, or turn it off with `--no-healthcheck`. With Docker Compose:

```yaml
    healthcheck:
      disable: true
```

### Backups

The server keeps backups of its database in `/app/storage/backups`. To store them on another disk, mount it there:

```yaml
    volumes:
      - /path/to/anystream:/app/storage
      - /path/to/backups:/app/storage/backups
```

The container's user (UID 1000) needs write access to the folder. Docker creates missing folders as root, so create it
yourself. If the server can't back up its database there, new versions don't start.

### Finding the Server

Apps [find the server](configure-server.md#finding-the-server-in-the-local-network) through an announcement that doesn't leave
Docker's bridge networks. On Linux, use the host network instead of `ports`:

```yaml
services:
  anystream:
    network_mode: host
```

If port 8888 is already in use, set `PORT`. Other containers then reach the server at the host's address, and the server
reaches them at their published ports, for example `QBT_URL: http://127.0.0.1:9090`. Remove `links` too. With Docker
Desktop on macOS and Windows, apps can't find the server, so enter its address manually.

### Hardware Acceleration

To [transcode videos with hardware acceleration](../6-streaming.md#hardware-acceleration), the container needs access to
your GPU. Add the section for your hardware to the `anystream` service. Then check
**Settings > Transcoding**, or [run the full test](hardware.md#run-the-full-test):

```shell
docker exec anystream ./entrypoint.sh --check-hardware
```

On Linux, the container's user also has to be in the groups that own the devices. Their numbers are different on every
computer. There are two ways to set this up:

- `user: root` starts the container as root. It looks up the groups of the devices, and then starts the server as the
  regular user with UID 1000 and these groups. The examples use this.
- `group_add` with the group numbers never uses root. Find the numbers with `stat -c %g /dev/dri/renderD128`. Use this
  if the container has its own `user`, or can't change it because of `cap_drop` or `no-new-privileges`.

!!! example "Intel and AMD"

    ```yaml
    services:
      anystream:
        user: root
        devices:
          - /dev/dri:/dev/dri
    ```

    The image includes the drivers. AMD cards convert HDR and burn in subtitles with Vulkan, which doesn't require
    anything else. Intel graphics convert HDR10. If you also want them to convert HLG and Dolby Vision, use the
    [image with Intel OpenCL](#intel-opencl).

    To use `group_add` instead of `user: root`:

    ```yaml
    services:
      anystream:
        devices:
          - /dev/dri:/dev/dri
        group_add:
          - "105" # The number of your group
    ```

??? example "NVIDIA"

    Install the driver and the [NVIDIA Container
    Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html) on the host.
    You don't need a special image. The regular image already requests the `compute`, `video`, and `utility`
    capabilities.

    ```yaml
    services:
      anystream:
        runtime: nvidia
        deploy:
          resources:
            reservations:
              devices:
                - driver: nvidia
                  count: all
                  capabilities: [gpu]
    ```

    `docker exec anystream nvidia-smi` has to list your card. With `docker run`, use `--runtime=nvidia --gpus all`. If
    CUDA reports that there's no device, also add the devices `/dev/nvidia0`, `/dev/nvidiactl`, and `/dev/nvidia-uvm`.

??? example "Rockchip (RK3588 and similar)"

    ```yaml
    services:
      anystream:
        user: root
        security_opt:
          # The Rockchip library reads the chip model from /proc.
          - systempaths=unconfined
          - apparmor=unconfined
        devices:
          - /dev/dri:/dev/dri
          - /dev/dma_heap:/dev/dma_heap
          - /dev/mpp_service:/dev/mpp_service
          - /dev/rga:/dev/rga
    ```

    This requires the manufacturer's kernel, version 5.10 or 6.1. The CPU converts HDR and deinterlaces, because the
    image doesn't include the OpenCL driver for the Mali GPU.

??? example "Other boards"

    ```yaml
    services:
      anystream:
        user: root
        devices:
          - /dev/video11:/dev/video11 # The encoder. The number depends on the board
    ```

    The encoder is only used if it repeats its headers. With FFmpeg, the Raspberry Pi 4 encoder doesn't, and the
    Raspberry Pi 5 has no encoder.

#### Intel OpenCL

With the regular image, Intel graphics convert HDR10 to SDR, and the CPU converts HLG and Dolby Vision. There's a larger
image that includes Intel's OpenCL driver. With it, the GPU converts all of them, and the brightness of HDR10 is closer to
the CPU's result. It's only available for amd64. Add `-intel` to the tag to use it:

```yaml
services:
  anystream:
    image: ghcr.io/drewcarlson/anystream:main-intel
```

Releases have `latest-intel` and tags like `1.0.0-intel`. You can switch between the images at any time.

#### Several GPUs

If you have several GPUs, pass all of `/dev/dri`. AnyStream distributes the videos between them, or prefers the one you
choose in the settings.

#### Unraid

- **Intel and AMD**: Edit the container, choose **Add another Path, Port, Variable, Label or Device**, and add the
  device `/dev/dri`. Turn on the advanced view and add `--user root` to **Extra Parameters**.
- **NVIDIA**: Install the **Nvidia Driver** plugin from the Apps page, and add `--runtime=nvidia` to **Extra Parameters**.

#### Synology

Only models with Intel graphics support hardware acceleration. On these, `ls -l /dev/dri` lists a `renderD128`.
Container Manager can't pass devices in its interface, so create a **Project** with the compose file for Intel. If the
device belongs to the `root` group, the test reports that it can't be used. In that case, remove `user: root` and set
`group_add` to `"0"`.

## DLNA

Devices that support [DLNA](../3-clients-and-mobile.md#dlna) search your network for the server, but this doesn't reach
containers in their own Docker network. On Linux, use the host network instead:

```yaml
services:
  anystream:
    network_mode: host
```

Remove `ports`, because the server then uses port 8888 of the host directly. Allow TCP port 8888 and UDP port 1900 in
the firewall for your home network.

## Configure Server

Your server is now running and ready to use.
See [Installation > Configure Server](configure-server.md) for the next steps.
