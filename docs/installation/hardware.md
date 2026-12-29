# Hardware Acceleration

If possible, AnyStream [transcodes videos](../6-streaming.md#hardware-acceleration) with your server's GPU. It detects
and tests the hardware automatically, so there's nothing to turn on. This page covers what your computer needs for that,
and what to do if it doesn't work. For what each type of hardware supports, see [Streaming and
Transcoding](../6-streaming.md#hardware-support).

Users who can configure the server see the detected hardware, and the reason for anything that doesn't work, in **Settings >
Transcoding**. After you change a driver, device, or permission, choose **Check again** there. If
you add the user to a group, restart the server.

## Linux

If possible, use [Docker](docker.md#hardware-acceleration). The image includes `jellyfin-ffmpeg` with the drivers for
Intel and AMD, which supports more hardware steps than the FFmpeg of most distributions. Without Docker, install the
package `jellyfin-ffmpeg8` from its [releases](https://github.com/jellyfin/jellyfin-ffmpeg/releases) and set
`FFMPEG_PATH` to `/usr/lib/jellyfin-ffmpeg`.

- **Intel and AMD** require access to `/dev/dri/renderD128`. Find the group that owns it, usually `render` or `video`,
  and add the user that runs AnyStream to it. Then restart the server:

    ```shell
    ls -l /dev/dri
    sudo usermod -aG render anystream
    ```

- **Intel** also requires OpenCL to convert HLG and Dolby Vision. On Debian and Ubuntu, install the package
  `intel-opencl-icd`. For Docker, there's an [image that includes it](docker.md#intel-opencl).
- **NVIDIA** requires the official NVIDIA driver, not Nouveau. Some distributions have separate packages for the video
  libraries, such as `libnvcuvid1` and `libnvidia-encode1` on Debian.
- **Rockchip** requires the manufacturer's kernel (5.10 or 6.1) and `jellyfin-ffmpeg`. `/dev/mpp_service`, `/dev/rga`,
  `/dev/dma_heap`, and `/dev/dri` must exist, and the user must be in the group that owns them. To convert HDR and
  deinterlace, it also requires the OpenCL driver for the Mali GPU and access to `/dev/mali0`.
- **Raspberry Pi** transcodes with the CPU. With FFmpeg, the Raspberry Pi 4 encoder doesn't repeat its headers, and the
  Raspberry Pi 5 has no encoder.

Fedora, openSUSE, and Manjaro include Mesa without H.264 and HEVC. AMD cards then only work with the complete driver from another
repository, or with Docker.

New Intel graphics require a recent kernel: 6.2 for Arc A, 6.7 for Meteor Lake, 6.11 for Arrow Lake, and 6.12 for Lunar
Lake and Arc B. Arc B also requires Resizable BAR in the BIOS. Jasper Lake and Elkhart Lake, like the N5105, only encode
in low-power mode. AnyStream detects this, but the kernel has to load the firmware for it. See [Low-Power
Encoding](https://jellyfin.org/docs/general/post-install/transcoding/hardware-acceleration/intel#low-power-encoding).

## macOS

VideoToolbox is part of macOS and works on every Mac, including with FFmpeg from Homebrew. Run AnyStream without Docker,
because containers can't use a Mac's GPU. Macs from 2017 or later decode and encode HEVC, and those with an M3 or later
also decode AV1.

`jellyfin-ffmpeg` supports more hardware steps, like burning in subtitles. Download `portable_macarm64` or
`portable_mac64` from its [releases](https://github.com/jellyfin/jellyfin-ffmpeg/releases), extract it, and set
`FFMPEG_PATH` to the folder.

## Windows

Install the current driver from [NVIDIA](https://www.nvidia.com/drivers), [AMD](https://www.amd.com/support), or
[Intel](https://www.intel.com/content/www/us/en/download-center/home.html) instead of relying on the one included with
Windows. The [recommended FFmpeg builds](getting-started.md#ffmpeg) support all three, as does `portable_win64` of
[jellyfin-ffmpeg](https://github.com/jellyfin/jellyfin-ffmpeg/releases).

- If hardware acceleration stops working while you're connected with Remote Desktop, disable **Use hardware graphics
  adapters for all Remote Desktop Services sessions** in the group policies.
- Green video with HDR on Intel is caused by drivers 31.0.101.5186 to 31.0.101.5534. Errors with an AMD RX 5000 or later
  are caused by Adrenalin 24.1.1 to 24.4.1. Install a newer driver.
- Docker Desktop only gives containers access to NVIDIA cards. For others, run AnyStream without Docker.

## Proxmox and LXC

The kernel driver comes from the host, so set it up there first. `ls -l /dev/dri` on the host has to list a `renderD128`.

1. With Proxmox 8 or later, open the container and choose **Resources > Add > Device Passthrough** as `root`. Enter
   `/dev/dri/renderD128`. In the advanced options, enter the number of the `render` group **inside** the container,
   which you can find with `getent group render`.
2. Restart the container, and add the AnyStream user to the group inside it.
3. If AnyStream runs in Docker inside the container, continue with [Docker](docker.md#hardware-acceleration) there.

With Proxmox 7, use a privileged container and add this to `/etc/pve/lxc/<number>.conf`:

```conf
lxc.cgroup2.devices.allow: c 226:128 rwm
lxc.mount.entry: /dev/dri/renderD128 dev/dri/renderD128 none bind,optional,create=file
```

For NVIDIA, install the same driver version on the host and in the container, but without the kernel module in the
container (`--no-kernel-module`). Then pass `/dev/nvidia0`, `/dev/nvidiactl`, and `/dev/nvidia-uvm`. A virtual machine
needs the entire card instead, and the host can't use it then.

## Run the Full Test

At startup, AnyStream only runs a short test. This command transcodes videos in every way that AnyStream uses, compares
the results with the CPU's, and prints a report. It takes a few minutes and also works while the server is running:

```shell
# Docker
docker exec anystream ./entrypoint.sh --check-hardware

# Linux and macOS
./anystream --check-hardware

# Windows
anystream --check-hardware
```

Use the same environment variables as for the server, especially `FFMPEG_PATH`.

- **OK** shows what the hardware did, how much faster than real time it was, and the average colors. The colors of
  converted HDR videos differ slightly from the CPU's.
- **FAILED** shows the FFmpeg message and the command, so you can run it again yourself. The files it needs are kept.
  Below it, AnyStream tries again with fewer hardware steps, like it does during playback.

Attach the entire report when you [report a problem](https://github.com/DrewCarlson/AnyStream/issues). It contains the
names of your hardware and folders, but nothing about your library.

## Troubleshooting

Run these commands as the server's user. With Docker, put `docker exec anystream` in front of them. A container with
`user: root` runs them as root, which can use every device, so only the test above shows missing permissions there. The
paths are those of the Docker image. Otherwise, use your own `ffmpeg`.

| Question | Command |
|---|---|
| Does the device exist, and which group owns it? | `ls -ln /dev/dri` |
| Which groups is the user in? | `id` |
| What does the Intel or AMD driver support? | `/usr/lib/jellyfin-ffmpeg/vainfo --display drm --device /dev/dri/renderD128` |
| Does the NVIDIA driver work? | `nvidia-smi` |
| Which encoders does FFmpeg include? | `/usr/lib/jellyfin-ffmpeg/ffmpeg -hide_banner -encoders` |
| Does OpenCL work on Intel? In Docker, only the image with Intel OpenCL has it | `/usr/lib/jellyfin-ffmpeg/ffmpeg -v verbose -init_hw_device vaapi=va:/dev/dri/renderD128 -init_hw_device opencl@va` |
| Does Vulkan work on AMD? | `/usr/lib/jellyfin-ffmpeg/ffmpeg -v verbose -init_hw_device drm=dr:/dev/dri/renderD128 -init_hw_device vulkan@dr` |

The last two end with an error about a missing output file, which you can ignore. The lines before it show whether it works.

To encode a test video without AnyStream:

```shell
# NVIDIA. Use h264_qsv for Intel, h264_amf for AMD on Windows, h264_videotoolbox for Macs, h264_rkmpp for Rockchip.
ffmpeg -f lavfi -i testsrc2=s=1920x1080 -t 5 -pix_fmt yuv420p -c:v h264_nvenc -f null -

# Intel and AMD on Linux
ffmpeg -vaapi_device /dev/dri/renderD128 -f lavfi -i testsrc2=s=1920x1080 -t 5 -vf format=nv12,hwupload -c:v h264_vaapi -f null -
```

| Message | Cause |
|---|---|
| `Failed to open /dev/dri/renderD128`, `No VA display found` | The user doesn't have access to the device, or the driver is missing |
| `No usable encoding profile found` | The distribution removed the codecs from Mesa, or the card can't encode them |
| `Cannot load libnvidia-encode.so.1`, `Cannot load libcuda.so.1` | The driver is missing, or the container doesn't have access to it |
| `Driver does not support the required nvenc API version` | The NVIDIA driver is too old. The message contains the required version |
| `OpenEncodeSessionEx failed` | Too many videos at once for the driver of a GeForce card. Newer drivers allow more |
| `Failed setup for format` | The card can't decode this file, so AnyStream decodes it with the CPU |

If videos play but look wrong, turn off **Hardware tone mapping** or the video's format under **Advanced** in
**Settings > Transcoding**. Please report it with the output of the test above.
