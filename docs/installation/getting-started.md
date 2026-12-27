# Getting started

This page explains how to run the AnyStream server manually.
To run it in a container, see [Installation > Docker](docker.md).

### Read this first

AnyStream is a private streaming service for your media files. It uses third-party APIs and
optional external applications to improve your collection. You're responsible for any external applications that AnyStream
communicates with.

**To protect your privacy, we recommend that you run AnyStream with a VPN like [AirVPN](https://airvpn.org/)
or [Mullvad](https://mullvad.net/).**

## Requirements

### Java 21+

AnyStream requires Java 21 or later. Any compatible JDK or JRE distribution will work.
[Azul Zulu](https://www.azul.com/downloads/?version=java-21-lts&package=jre) builds are a good choice.

#### Windows

??? info "Install Manually"

    Download the [JRE 21](https://www.azul.com/downloads/?version=java-21-lts&os=windows&package=jre) MSI file and run
    the installer. Follow the instructions until the installation is complete. For more information see "[Install Azul
    Zulu with MSI
    installer](https://docs.azul.com/core/zulu-openjdk/install/windows#install-azul-zulu-with-msi-installer)"

??? info "Install with Chocolatey"

    ```shell
    choco install zulu21-jre
    ```

#### macOS

??? info "Install Manually"

    Download the [JRE 21 for
    Intel](https://www.azul.com/downloads/?version=java-21-lts&os=macos&architecture=x86-64-bit&package=jre) DMG file or
    [JRE 21 for Apple
    Silicon](https://www.azul.com/downloads/?version=java-21-lts&os=macos&architecture=arm-64-bit&package=jre). Double
    click the file and follow the instructions until the installation is complete.

??? info "Install with Homebrew"

    ```shell
    brew install --cask zulu@21
    ```

#### Linux

??? info "Install with APT (Debian/Ubuntu)"

    ```shell
    sudo apt install gnupg ca-certificates curl
    curl -s https://repos.azul.com/azul-repo.key | sudo gpg --dearmor -o /usr/share/keyrings/azul.gpg
    echo "deb [signed-by=/usr/share/keyrings/azul.gpg] https://repos.azul.com/zulu/deb stable main" | sudo tee /etc/apt/sources.list.d/zulu.list
    sudo apt update
    sudo apt install zulu21-jre-headless
    ```

??? info "Install with DNF (Fedora/RHEL)"

    ```shell
    sudo dnf install https://cdn.azul.com/zulu/bin/zulu-repo-1.0.0-1.noarch.rpm
    sudo dnf install zulu21-jre-headless
    ```

### FFmpeg

[FFmpeg](https://ffmpeg.org/) analyzes your media files and [transcodes](https://en.wikipedia.org/wiki/Transcoding)
them for devices that can't play the original. AnyStream requires version 6.1 or later. Some Linux distributions still
provide older versions.

AnyStream automatically searches for FFmpeg in your PATH and other common directories.
If it can't find FFmpeg, set the `FFMPEG_PATH` environment variable or config option to the directory containing the
`ffmpeg` and `ffprobe` binaries.

#### Windows

??? info "Install Manually"

    Download a recent FFmpeg build from [gyan.dev](https://www.gyan.dev/ffmpeg/builds/) or
    [BtbN/FFmpeg-Builds](https://github.com/BtbN/FFmpeg-Builds/releases).
    Extract the archive and add the `bin` folder to your system PATH, or set `FFMPEG_PATH` to point to the `bin` directory.

??? info "Install with Chocolatey"

    ```shell
    choco install ffmpeg
    ```

#### macOS

??? info "Install with Homebrew"

    ```shell
    brew install ffmpeg
    ```

??? info "Install with MacPorts"

    ```shell
    sudo port install ffmpeg
    ```

#### Linux

??? info "Install with APT (Debian/Ubuntu)"

    ```shell
    sudo apt install ffmpeg
    ```

??? info "Install with DNF (Fedora/RHEL)"

    ```shell
    sudo dnf install ffmpeg-free
    ```

## Download AnyStream

???+ tip "Stay up-to-date"

    We recommend that you always use the latest version of AnyStream. If you need an older version, you can find it on the
    [Releases](https://github.com/DrewCarlson/AnyStream/releases) page.

??? tip "One download for any Operating System"

    The same AnyStream server download works on Linux, macOS, and Windows.

See the latest release on the [GitHub Releases](https://github.com/drewcarlson/AnyStream/releases/latest) page,
or choose your preferred format:

|                                                                                                     **Download ZIP**                                                                                                      |                                                                                                       Download TAR                                                                                                        |
|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------:|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------:|
| [<span style="font-size:45pt;">:material-zip-box-outline:</span><br/>anystream-server-{{as_version}}.zip](https://github.com/DrewCarlson/AnyStream/releases/download/v{{as_version}}/anystream-server-{{as_version}}.zip) | [<span style="font-size:45pt;">:material-zip-box-outline:</span><br/>anystream-server-{{as_version}}.tar](https://github.com/DrewCarlson/AnyStream/releases/download/v{{as_version}}/anystream-server-{{as_version}}.tar) |

## Installation

AnyStream works without any configuration.

??? info "Configuration (Environment variables)"

    Use these options to customize AnyStream for your system.
    
    | Name              | Default                                                                                                          | Description                                                                                                             |
    |-------------------|------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------|
    | `PORT`            | `8888`                                                                                                           | The port used to serve the web client and API.                                                                          |
    | `HOST`            | `0.0.0.0`                                                                                                        | The bind address for the server.                                                                                        |
    | `DATA_PATH`       | macos = `/Users/<user>/anystream`<br/>linux = `/home/<user>/anystream`<br/>windows = `C:\Users\<user>\anystream` | The folder where all data generated by AnyStream will be stored. This is not the folder for your media collection.      |
    | `DATABASE_URL`    | `<DATA_PATH>/anystream.db`                                                                                       | The file path where the SQLite database will be stored.                                                                 |
    | `CONFIG_PATH`     | (none)                                                                                                           | Path to a YAML configuration file (`.yml` or `.yaml`). See [Configure Server](configure-server.md) for details.         |
    | `BASE_URL`        | (none)                                                                                                           | The public URL of your AnyStream instance (e.g. `https://stream.example.com`). Required when behind a reverse proxy.    |
    | `FFMPEG_PATH`     | (auto-detected)                                                                                                  | The directory containing [FFmpeg](https://www.ffmpeg.org/download.html) and FFprobe binaries.                           |
    | `TRANSCODE_PATH`  | `/tmp`                                                                                                           | The directory used for temporary transcode output files.                                                                |
    | `WEB_PATH`        | (none)                                                                                                           | The folder containing the web client files to serve. By default these files are provided by the server binary.         |
    | `HARDWARE_ENCODING` | `true`                                                                                                           | Set to `false` to turn off [hardware acceleration](hardware.md).                                       |
    | `EFFICIENT_CODECS` | `false`                                                                                                          | Set to `true` to transcode to [HEVC and AV1](../6-streaming.md#hevc-and-av1) where possible.                           |
    | `TRUSTED_PROXIES` | private addresses                                                                                                | Trusted reverse proxies. See [Reverse Proxy](configure-server.md#reverse-proxy).                     |

    Each environment variable above maps to its corresponding key in the YAML config file. Values set in the
    YAML file take precedence over environment variables. For download clients and OIDC, see
    [Connecting qBittorrent](../4-connecting-qbittorrent.md), [Connecting SABnzbd](../4-connecting-sabnzbd.md), and [OIDC Authentication](../5-oidc-authentication.md).

### Run on Windows

Newer versions of Windows 10 include `curl` and `tar`. If you have an older version, follow "Manual Download". Otherwise,
follow "Command Prompt Download".

??? info "Manual Download"

    1. Download [anystream-server-{{ as_version }}.zip](https://github.com/DrewCarlson/AnyStream/releases/download/v{{
       as_version }}/anystream-server-{{ as_version }}.zip)
    1. Right click `anystream-server-{{ as_version }}.zip`, click "Extract All...", then click "Extract" when the window appears
    1. Open the `anystream-server-{{ as_version }}/bin` folder
    1. Double click on `anystream.bat`

    A Command Prompt window opens and shows log messages from AnyStream.

??? info "Command Prompt Download"

    ```shell
    > curl -LO https://github.com/DrewCarlson/AnyStream/releases/download/v{{ as_version }}/anystream-server-{{ as_version }}.tar
    > tar -xvf anystream-server-{{ as_version }}.tar
    > cd anystream-server-{{ as_version }}/bin
    > set PORT=8888
    > anystream
    ```

    AnyStream runs and prints log messages until you close the window or press `ctrl + c`.

### Run on Linux or macOS

??? info "anystream from Terminal example"

    ```shell
    $ curl -LO https://github.com/DrewCarlson/AnyStream/releases/download/v{{ as_version }}/anystream-server-{{ as_version }}.tar
    $ tar -xvf anystream-server-{{ as_version }}.tar
    $ cd anystream-server-{{ as_version }}/bin
    $ PORT=8888 ./anystream
    ```

## Configure Server

Your server is now running and ready to use.
See [Installation > Configure Server](configure-server.md) for the next steps.
