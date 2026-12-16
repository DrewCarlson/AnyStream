# Graphics Hardware

AnyStream [converts videos](../6-streaming.md#hardware-encoding) with the graphics hardware of the server when it can. It
finds and tests the hardware by itself, so there is nothing to turn on. This page is about what the computer needs for that,
and what to do when it doesn't work. Which hardware can do what is in
[Streaming and Transcoding](../6-streaming.md#which-hardware-can-do-what).

Administrators see what was found in **Settings > Conversion**, with the reason for everything that doesn't work. After you
changed a driver, a device or a permission, click **Check again** there. A new group of the user needs a restart of the server.

## Linux

Use [Docker](docker.md#graphics-hardware) when you can. The image contains the FFmpeg of Jellyfin with the drivers for Intel and
AMD, which does more on the hardware than the one of most distributions. Without Docker, install the package
`jellyfin-ffmpeg8` from its [releases](https://github.com/jellyfin/jellyfin-ffmpeg/releases) and set `FFMPEG_PATH` to
`/usr/lib/jellyfin-ffmpeg`.

- **Intel and AMD** need access to `/dev/dri/renderD128`. Find the group that owns it, usually `render` or `video`, and add
  the user that runs AnyStream. Then restart the server:

    ```shell
    ls -l /dev/dri
    sudo usermod -aG render anystream
    ```

- **Intel** also needs OpenCL to convert some HDR videos, from the package `intel-opencl-icd` on Debian and Ubuntu.
- **NVIDIA** needs the driver of NVIDIA, not Nouveau. On some distributions the libraries for video are packages of their
  own, `libnvcuvid1` and `libnvidia-encode1` on Debian.
- **Rockchip** needs the kernel of the maker (5.10 or 6.1) and the FFmpeg of Jellyfin. `/dev/mpp_service`, `/dev/rga`,
  `/dev/dma_heap` and `/dev/dri` have to exist, and the user needs the group that owns them.
  To convert HDR and deinterlace, it also needs the OpenCL driver of the Mali card and access to `/dev/mali0`.
- **Raspberry Pi** converts with the processor. The encoder of the Raspberry Pi 4 doesn't repeat its headers with FFmpeg, and
  the Raspberry Pi 5 has none.

Fedora, openSUSE and Manjaro ship Mesa without H.264 and HEVC. AMD cards then only work with the complete driver from another
repository, or with Docker.

New Intel graphics need a new kernel: 6.2 for Arc A, 6.7 for Meteor Lake, 6.11 for Arrow Lake, 6.12 for Lunar Lake and Arc B.
Arc B also needs Resizable BAR in the BIOS. Jasper Lake and Elkhart Lake, like the N5105, only encode with the
low power mode. AnyStream finds that out, but the kernel has to load the firmware for it, see
[Low-Power Encoding](https://jellyfin.org/docs/general/post-install/transcoding/hardware-acceleration/intel#low-power-encoding).

## macOS

VideoToolbox is part of macOS and works with every Mac, also with the FFmpeg of Homebrew. Run AnyStream without Docker, as
containers can't use the graphics hardware of a Mac. Macs from 2017 on decode and encode HEVC, those with an M3 or later also
decode AV1.

The FFmpeg of Jellyfin does a bit more on the hardware, like drawing subtitles. Download `portable_macarm64` or
`portable_mac64` from its [releases](https://github.com/jellyfin/jellyfin-ffmpeg/releases), unpack it and set `FFMPEG_PATH` to
the folder.

## Windows

Install the current driver from [NVIDIA](https://www.nvidia.com/drivers), [AMD](https://www.amd.com/support) or
[Intel](https://www.intel.com/content/www/us/en/download-center/home.html), not only the one that Windows brings. The
[recommended FFmpeg builds](getting-started.md#ffmpeg) support all three, and so does `portable_win64` of the
[FFmpeg of Jellyfin](https://github.com/jellyfin/jellyfin-ffmpeg/releases).

- When it stops working while you are connected with Remote Desktop, disable **Use hardware graphics adapters for all Remote
  Desktop Services sessions** in the group policies.
- Green pictures with HDR videos on Intel come from drivers 31.0.101.5186 to 31.0.101.5534, and errors with an AMD
  RX 5000 or later from Adrenalin 24.1.1 to 24.4.1. Install a newer driver.
- Docker Desktop only gives containers access to NVIDIA cards. Run AnyStream without Docker for the others.

## Proxmox and LXC

The driver of the kernel comes from the host, so set it up there first until `ls -l /dev/dri` shows a `renderD128`.

1. With Proxmox 8 or later, open the container, then **Resources > Add > Device Passthrough** as `root`. Enter
   `/dev/dri/renderD128`, and in the advanced options the number of the group `render` **inside** the container, from
   `getent group render`.
2. Restart the container, and add the user of AnyStream to the group in it.
3. When AnyStream runs with Docker inside the container, continue with [Docker](docker.md#graphics-hardware) there.

With Proxmox 7, use a privileged container and add this to `/etc/pve/lxc/<number>.conf`:

```conf
lxc.cgroup2.devices.allow: c 226:128 rwm
lxc.mount.entry: /dev/dri/renderD128 dev/dri/renderD128 none bind,optional,create=file
```

For NVIDIA, install the same version of the driver on the host and in the container, there without its kernel module
(`--no-kernel-module`), and pass `/dev/nvidia0`, `/dev/nvidiactl` and `/dev/nvidia-uvm`. A virtual machine needs the whole
card instead, which the host then can't use.

## Test Everything

The start only tests short pictures. This command converts videos in all ways that AnyStream uses, compares them with those of
the processor, and prints a report. It takes some minutes, and works while the server is running:

```shell
# Docker
docker exec anystream ./entrypoint.sh --check-hardware

# Linux and macOS
./anystream --check-hardware

# Windows
anystream --check-hardware
```

Set the same environment variables as for the server, above all `FFMPEG_PATH`.

- **OK** shows what the hardware did, how many times faster than playing it was, and the average colors. The colors of
  converted HDR videos differ a bit from those of the processor.
- **FAILED** has the message of FFmpeg and the command, to run it again by hand. The files for it are kept. Below it, AnyStream
  tries again with less help of the hardware, like it does while you watch.

Attach the whole report when you [report a problem](https://github.com/DrewCarlson/AnyStream/issues). It contains the
names of your hardware and folders, but nothing about your library.

## Find Faults

Run these commands as the user of the server, in Docker with `docker exec anystream` before them. A container with
`user: root` runs them as root, who may use every device, so only the test above shows missing permissions there. The paths
are those of the Docker image, use your own `ffmpeg` otherwise.

| Question | Command |
|---|---|
| Is the device there, and which group owns it? | `ls -ln /dev/dri` |
| Which groups does the user have? | `id` |
| What can the driver of Intel or AMD do? | `/usr/lib/jellyfin-ffmpeg/vainfo --display drm --device /dev/dri/renderD128` |
| Does the NVIDIA driver work? | `nvidia-smi` |
| Which encoders does FFmpeg have? | `/usr/lib/jellyfin-ffmpeg/ffmpeg -hide_banner -encoders` |
| Does OpenCL work on Intel? | `/usr/lib/jellyfin-ffmpeg/ffmpeg -v verbose -init_hw_device vaapi=va:/dev/dri/renderD128 -init_hw_device opencl@va` |
| Does Vulkan work on AMD? | `/usr/lib/jellyfin-ffmpeg/ffmpeg -v verbose -init_hw_device drm=dr:/dev/dri/renderD128 -init_hw_device vulkan@dr` |

The last two end with an error about a missing output file, which is no problem. What counts are the lines before it.

Encode a test picture without AnyStream:

```shell
# NVIDIA. Use h264_qsv for Intel, h264_amf for AMD on Windows, h264_videotoolbox for Macs, h264_rkmpp for Rockchip.
ffmpeg -f lavfi -i testsrc2=s=1920x1080 -t 5 -pix_fmt yuv420p -c:v h264_nvenc -f null -

# Intel and AMD on Linux
ffmpeg -vaapi_device /dev/dri/renderD128 -f lavfi -i testsrc2=s=1920x1080 -t 5 -vf format=nv12,hwupload -c:v h264_vaapi -f null -
```

| Message | Cause |
|---|---|
| `Failed to open /dev/dri/renderD128`, `No VA display found` | The user may not use the device, or the driver is missing |
| `No usable encoding profile found` | The distribution removed the codecs from Mesa, or the card can't encode them |
| `Cannot load libnvidia-encode.so.1`, `Cannot load libcuda.so.1` | The driver is missing, or the container has no access to it |
| `Driver does not support the required nvenc API version` | The NVIDIA driver is too old, the message contains the one that is needed |
| `OpenEncodeSessionEx failed` | More videos at once than the driver of a GeForce card allows, newer ones allow more |
| `Failed setup for format` | The card can't decode this file, AnyStream decodes it with the processor instead |

When videos work but look wrong, turn off **Convert HDR with the hardware**, or the format of the video, in
**Settings > Conversion**. Please report it with the output of the test above.
