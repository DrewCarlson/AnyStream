# Docker


A complete Ubuntu (jammy) based docker image is provided for both amd64 and arm64
at [ghcr.io/drewcarlson/anystream](https://github.com/DrewCarlson/AnyStream/pkgs/container/anystream).

This image is based on [azul/zulu-openjdk:21-jre-latest](https://hub.docker.com/r/azul/zulu-openjdk)
([Dockerfile](https://github.com/zulu-openjdk/zulu-openjdk/blob/master/ubuntu/21-jre-headless-latest/Dockerfile)).

The image includes FFmpeg (via [jellyfin-ffmpeg](https://github.com/jellyfin/jellyfin-ffmpeg)) and runs as a
non-root user (UID/GID 1000 by default).

### Storage Folder

Create the folder for the data of AnyStream before the first start. Docker would create it for root, and the server couldn't
write to it:

```shell
mkdir -p /path/to/anystream && sudo chown 1000:1000 /path/to/anystream
```

The same user must be able to read your media. To run the server as another user, who owns the folder then, add
`--user UID:GID` to `docker run` or this to `docker-compose.yml`:

```yaml
services:
  anystream:
    user: "UID:GID"
```

Setting `PUID` and `PGID` has no effect, they are only arguments for building the image.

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
          - /path/to/media:/app/media
          - /path/to/qbittorrent/downloads:/app/downloads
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
          - /path/to/qbittorrent/downloads:/downloads
          - /path/to/media:/content
    ```

Once you've configured the `docker-compose.yml` file, start it with:

```shell
docker compose up -d
```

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
| `HARDWARE_ENCODING` | `true`                     | Set it to `false` to convert videos without the [graphics hardware](#graphics-hardware). |
| `EFFICIENT_CODECS` | `false`                     | Set it to `true` to convert to [HEVC and AV1](../6-streaming.md#hevc-and-av1) where possible. |
| `TRUSTED_PROXIES` | private addresses            | Reverse proxies whose headers are believed, see [Reverse Proxy](configure-server.md#reverse-proxy). |
| `WEB_PATH`       | `/app/client-web`             | Path to web client files (pre-installed in the image).                    |
| `QBT_URL`        | (none)                        | qBittorrent Web API URL (e.g. `http://qbittorrent:9090`).                |
| `QBT_USER`       | (none)                        | qBittorrent username.                                                     |
| `QBT_PASSWORD`   | (none)                        | qBittorrent password.                                                     |

### Volumes

| Container Path   | Description                                                   |
|------------------|---------------------------------------------------------------|
| `/app/storage`   | Persistent data directory (database, config, images).         |
| `/app/media`     | Your media library (mount your movies, TV shows, music, audiobooks, books here). |
| `/app/downloads` | Download directory (shared with qBittorrent if used).         |

### Health

Docker asks the server every 30 seconds whether it works and shows the answer in `docker ps`. See
[Backups and Maintenance](../7-maintenance.md#health) for what is checked.

It asks `127.0.0.1` at the port of the `PORT` environment variable, so a server that works is shown as unhealthy when:

- the config file has another `port`. The file wins over the variable, so remove `port` from it or use the same value.
  Files that older versions created contain it.
- `HOST`, or `host` in the config file, is one specific address. Then nothing answers at `127.0.0.1`.

Use your own health check in these cases, or turn it off with `--no-healthcheck`. With Docker Compose:

```yaml
    healthcheck:
      disable: true
```

### Backups

The server keeps backups of its database in `/app/storage/backups`. Mount another disk there to keep them apart:

```yaml
    volumes:
      - /path/to/anystream:/app/storage
      - /path/to/backups:/app/storage/backups
```

The folder must be writable for the user of the container (UID 1000). Docker creates missing folders for root, so create
it yourself. The server doesn't start with a new version when it can't save the database there before.

### Finding the Server

Apps [find the server](configure-server.md#finding-the-server-in-the-local-network) by an announcement that doesn't leave
the bridge networks of Docker. On Linux, use the network of the host instead of `ports`:

```yaml
services:
  anystream:
    network_mode: host
```

Set `PORT` when 8888 is already in use. Other containers then reach the server at the address of the host, and it reaches
them at the ports they publish, for example `QBT_URL: http://127.0.0.1:9090`. Remove `links` too. With Docker Desktop on
macOS and Windows the server can't be found, type its address in the apps.

### Graphics Hardware

The container needs access to the graphics hardware to [convert videos with it](../6-streaming.md#hardware-encoding). Add the
part for your hardware to the `anystream` service, then look at **Settings > Conversion** or
[test everything](hardware.md#test-everything):

```shell
docker exec anystream ./entrypoint.sh --check-hardware
```

On Linux, the user of the container also has to be in the groups that own the devices, which have other numbers on every
computer. There are two ways:

- `user: root` lets the container start as root. It looks up the groups of the devices, and starts the server as the usual user
  with UID 1000 and these groups. This is used in the examples.
- `group_add` with the numbers of the groups never uses root. Find them with `stat -c %g /dev/dri/renderD128`. Use this when the
  container has a `user` of its own, or may not change it because of `cap_drop` or `no-new-privileges`.

!!! example "Intel and AMD"

    ```yaml
    services:
      anystream:
        user: root
        devices:
          - /dev/dri:/dev/dri
    ```

    The drivers are part of the image. Only the one for OpenCL is older than Intel Arc and Core Ultra, so the processor
    may have to convert some HDR videos there. AMD cards convert HDR and draw subtitles with Vulkan, which needs nothing else.
    With `group_add` instead:

    ```yaml
    services:
      anystream:
        devices:
          - /dev/dri:/dev/dri
        group_add:
          - "105" # The number of your group
    ```

??? example "NVIDIA"

    Install the driver and the
    [NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html)
    on the host. The image already asks for the capabilities `compute`, `video` and `utility`.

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

    `docker exec anystream nvidia-smi` has to show the card. With `docker run`, use `--runtime=nvidia --gpus all`. If CUDA reports
    that there is no device, add the devices `/dev/nvidia0`, `/dev/nvidiactl` and `/dev/nvidia-uvm` too.

??? example "Rockchip (RK3588 and similar)"

    ```yaml
    services:
      anystream:
        user: root
        security_opt:
          # The library of Rockchip reads the model of the chip from /proc.
          - systempaths=unconfined
          - apparmor=unconfined
        devices:
          - /dev/dri:/dev/dri
          - /dev/dma_heap:/dev/dma_heap
          - /dev/mpp_service:/dev/mpp_service
          - /dev/rga:/dev/rga
    ```

    Needs the kernel of the maker, version 5.10 or 6.1. The processor converts HDR and deinterlaces, as the image doesn't
    contain the OpenCL driver for the Mali card.

??? example "Other boards"

    ```yaml
    services:
      anystream:
        user: root
        devices:
          - /dev/video11:/dev/video11 # The encoder, the number depends on the board
    ```

    The encoder is only used when it repeats its headers. The one of the Raspberry Pi 4 doesn't with FFmpeg, and the
    Raspberry Pi 5 has none.

With several cards, pass all of `/dev/dri`. AnyStream shares the videos between them, or uses the one first that you choose in
the settings.

#### Unraid

- **Intel and AMD**: edit the container, **Add another Path, Port, Variable, Label or Device**, and add the device `/dev/dri`. Turn on
  the advanced view and add `--user root` to **Extra Parameters**.
- **NVIDIA**: install the plugin **Nvidia Driver** from the Apps page, and add `--runtime=nvidia` to **Extra Parameters**.

#### Synology

Only models with Intel graphics have hardware for video, `ls -l /dev/dri` shows a `renderD128` on them. The pages of Container
Manager can't pass devices, so create a **Project** with the compose file for Intel. If the device belongs to the group `root`,
the test reports that it can't be used. Remove `user: root` then and set `group_add` to `"0"`.

## TVs Without an App

[TVs without an app](../3-clients-and-mobile.md#tvs-without-an-app) search the network for the server, which doesn't reach
containers in a Docker network of their own. Use the network of the host instead, on Linux:

```yaml
services:
  anystream:
    network_mode: host
```

Remove `ports` then, the server uses port 8888 of the host itself. Open TCP port 8888 and UDP port 1900 in the firewall for
your home network.

## Configure Server

Now your server is running and ready to be used!
See [Installation > Configure Server](configure-server.md) for what to do next.
