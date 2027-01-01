# Streaming and Transcoding

AnyStream plays the original file whenever your device supports it. Everything else is delivered with
[HLS (HTTP Live Streaming)](https://en.wikipedia.org/wiki/HTTP_Live_Streaming) or [MPEG-DASH](#hls-and-dash), and only the parts
your device can't play are transcoded.

## How It Works

When you start playing something, the player tells the server what it supports: combinations of container, codec, profile,
level, resolution, frame rate, HDR format, and audio channels. The server compares this with the file and uses the first
method that works:

1. **Direct play**: The original file is sent unchanged in full quality. This uses almost no server resources.
2. **Direct stream**: The video and audio stay the same but are repackaged as a stream, for example because a browser doesn't
   support the file's container.
3. **Transcoding video** or **transcoding audio**: One of them is transcoded, and the other stays the same.
4. **Transcoding both**: Video is transcoded to H.264 (or [HEVC and AV1](#hevc-and-av1)), and audio to AAC in
   [stereo or 5.1](#surround-sound).

Sometimes players report support for a format they can't actually play. If the picture or sound is missing or the player
reports an error, it continues with the next method from the same position.

Every player has its own stream. You can watch the same title on two devices, and the last reported position is saved.

### Good to Know

- Direct play and direct stream use the full bitrate of the file. If your connection isn't fast enough, choose a lower
  [quality](#quality).
- HDR video is sent unchanged to devices that support it, even if their screen doesn't. For all other devices, it's converted to
  SDR.
- If a player can't switch to the audio track you chose, the server uses direct stream instead.
- Anyone who can watch a file can also download it while playing it.
- Reverse proxies must forward the `Range` header and WebSocket connections. Most do this by default or have a setting for
  WebSockets.

### HLS and DASH

Streams use HLS unless DASH keeps more of the original. The server decides this for every file, so there's nothing to set up:

- **Chrome, Edge, and Firefox** get HEVC, VP9, and AV1 video and Opus audio unchanged with DASH, if the browser supports them.
  With HLS, these videos would have to be transcoded.
- **Android phones and TVs** get VP9 and AV1 video unchanged if only the audio has to be transcoded, for example DTS or in
  [night mode](#night-mode).
- **iPhone, iPad, Safari, and AirPlay** only support HLS. The desktop app and [DLNA](3-clients-and-mobile.md#dlna)
  devices also use it.

If a player can't play the DASH stream, it continues with HLS from the same position. Music always uses HLS.

Other API clients can request either format. See [DASH](development/dash.md).

### DVDs and Blu-rays

[Disc folders](2-library-management.md#dvds-and-blu-rays) play like files, but never directly. The server joins the
parts of the movie and always transcodes the video. Users who aren't allowed to transcode video can only play an
[optimized version](#optimized-versions). This requires FFmpeg 5 or later with the `concat` and `subfile` protocols,
which most builds include. The file's page and the player tell you if your FFmpeg doesn't support them, or if a disc is
encrypted or incomplete.

## Quality

Media plays in its original quality unless you choose a lower one in the player options. Your choice is a maximum.
Smaller files still play unchanged, and nothing is upscaled. Each device remembers its own quality, so your phone can
use less than your TV. You can also set it in **Settings > Playback**.

Phones and tablets can use less data away from Wi-Fi. Choose **Maximum quality on mobile data** in **Settings >
Playback**, for example 720p at 3 Mbps. It also applies to hotspots and metered Wi-Fi networks, and matches your Wi-Fi
quality until you change it. A quality you choose in the player is only remembered for the type of network you're on. If
the network changes during playback, the current video keeps its quality, and the next one uses the other setting.

A lower quality always requires transcoding, which uses more server resources than the original. HDR video that's converted to SDR
for a device is delivered in 1080p unless you choose 4K.

### Automatic Quality

If your connection varies, for example on the go, choose **Automatic** in the player options. The player lowers the
quality to as little as 360p while the connection is slow, and raises it again when it gets faster. The options show the
current quality. Automatic quality is off by default and is remembered on the device like any other quality.

- The quality you chose before stays the maximum. If you didn't choose one, the maximum is 1080p at 8 Mbps.
- The video is always transcoded, even if your connection is fast enough for the original. At home, **Original** is the better
  choice.
- The server only transcodes the quality that's playing. Switching takes a moment, which the player usually covers with
  video it has already loaded.
- It never exceeds your [bandwidth limit](#limit-users).
- It isn't available if the file, your maximum quality, or your bandwidth limit is too low for more than one quality, or if your
  account can't transcode videos.

## Music and Audiobooks

Music and audiobooks play unchanged if the device supports the file's format, such as MP3, FLAC, or AAC. Everything else is
transcoded to AAC, for example WMA, or ALAC in most browsers.

Choose how your music sounds on all your devices in **Settings > Playback**:

- **Normalize volume** plays every track or every album at a similar volume, or leaves the volume unchanged. If you choose albums,
  quiet tracks stay quieter than the rest of their album. Tracks are only made quieter, never louder, to avoid distortion, so very
  quiet recordings stay a bit quieter than the rest. New tracks play unchanged until the server has
  [analyzed their loudness](2-library-management.md#music).
- **Crossfade** blends the end of a track into the start of the next one for 2 to 12 seconds. Tracks from the same album never
  overlap unless they're shuffled.

The next track loads 30 seconds before it starts, so there's no gap between tracks:

| App     | Normalize volume | Gapless    | Crossfade |
|---------|------------------|------------|-----------|
| Android | Yes              | Yes        | Yes       |
| iOS     | Yes              | Yes        | Yes       |
| Web     | Yes              | Almost     | Yes       |
| Desktop | Yes              | No         | No        |

Browsers can't start one file exactly after another, so you may hear a very short gap. Some browsers only let you start
music yourself. In those, the next track loads after the current one ends. Browsers on iPhones and iPads can't change
the volume, so normalization and crossfade don't work there. Some MP3 files and other formats contain silence at the
start and end, which can cause a gap in any app. While two tracks are loaded, they count as one stream toward the
[user's limit](#limit-users).

On phones and tablets, music keeps playing when something goes wrong:

- A track that can't be played is skipped. After three of them in a row, the music stops.
- If the connection is lost, what has already loaded keeps playing. The app then tries to reconnect for up to 10 minutes and
  continues where it stopped. iOS only allows about 30 seconds of this in the background. After that, playback continues once you
  open the app again.

Audiobooks also reconnect, but a file that can't be played is never skipped.

## Audio and Subtitles

Choose a different audio track or subtitles in the player options. Your choice is remembered for the movie or the whole
show, and the player tells you so. For everything else, choose your **Audio language** in **Settings > Playback**. In
**Settings > Subtitles**, choose the subtitle language and when to show subtitles: never, only for foreign dialogue, when
the audio is in another language, or always.

AnyStream supports these subtitles:

- **Embedded** text subtitles, such as SubRip, ASS, and the text format of MP4 files.
- **Files** next to the video or in a `Subs` or `Subtitles` folder, such as `Movie.en.srt`, `Movie.en.forced.srt`, or
  `Subs/English.srt`. SRT, ASS, SSA, and WebVTT files are supported.

Choose the **size**, **color**, **background**, and **position** of text subtitles for each device in **Settings >
Subtitles**. On Android, subtitles can also use the system caption settings, except for the position. You can't change
how image subtitles look.

If text subtitles are too early or too late, adjust **Subtitle timing** in the player options by up to a minute. The
device remembers it for the file. The desktop app can also shift the audio. The players on Android, iOS, and in browsers
don't support this.

ASS subtitles are shown with simplified styles. Text subtitles aren't visible in browser picture-in-picture.

The server extracts embedded text subtitles the first time they're needed and keeps them in the `subtitles` folder of
the data path.

### Find Subtitles Online

With an [OpenSubtitles.com](https://www.opensubtitles.com/en/consumers) API key, you can find missing subtitles without
leaving AnyStream. Someone with the **Configure the server** permission creates the key there and enters it under
**OpenSubtitles.com** in **Settings > Metadata and subtitles**. The username and password are optional and allow more
downloads per day.

Users who can manage libraries can then choose **Find subtitles…** in the player options or **Find subtitles** in the
menu of a movie or episode. The best results are listed first: subtitles made for exactly this file, then those with the
most similar release name. Downloaded subtitles appear immediately in the player and are available to everyone who can
watch the file. You can remove them from the title's menu.

To find subtitles for new files automatically, choose the languages in **Download subtitles automatically** on the same
page. Every hour, the server looks for subtitles for videos added in the last 7 days that don't have any in these
languages. Without a language, this is off. If you reach the daily limit, the server continues the next day. Episodes
without a known season and episode number only get subtitles that were made for exactly their file.

OpenSubtitles.com receives the title or its IDs, the season and episode, the language, and a checksum of the file. Nothing is sent
without a key. [Plugins](9-plugins.md) can also find subtitles and receive the same data. Downloaded subtitles are stored in the
`downloaded-subtitles` folder of the data path. Your media folders aren't changed.

### Image Subtitles

Subtitles from Blu-rays (PGS), DVDs (VobSub), and TV recordings (DVB) are images. They work if they're embedded in the
video file, but not as separate `.sup`, `.idx`, or `.sub` files.

The server burns them into the video, which has a cost:

- The video is always transcoded, even if your device could play the original. This uses as many resources as any other
  transcode, and HDR is converted to SDR. The audio stays the same if possible.
- The file is read twice at the same time, which matters on slow or remote storage.
- Turning them on or off, or choosing different ones, restarts the stream at the same position.
- Black bars that were cropped are added back, because they can contain subtitles.
- If you skip to the middle of a subtitle that's shown for more than 30 seconds, it may be missing.

For this reason, AnyStream prefers text subtitles in any of your languages. If there are none, it uses image subtitles
automatically when your settings ask for full subtitles. Image subtitles for foreign parts are only used if the video is
transcoded anyway. If you choose image subtitles yourself, your choice is remembered, but other episodes use text
subtitles in the same language if they have them.

## Surround Sound

Audio that your device can't play, such as DTS or TrueHD on most devices, is transcoded:

- **To 5.1** if your device reports that it can play it: Android devices connected to a receiver by HDMI or USB, iOS devices and
  browsers with surround speakers, and headphones with spatial audio in the Android and iOS apps.
- **To stereo** everywhere else. Dialogue is louder than in regular stereo mixes, compared to music and effects.

With a [quality](#quality) below 3 Mbps, audio is always transcoded to stereo. [Automatic quality](#automatic-quality)
keeps the same audio while the picture changes, so only its highest quality counts. TVs that pass audio to a receiver over
ARC usually only accept stereo from apps, unless they support the original audio. The same applies to TVs that only
accept surround sound as Dolby Digital. The app checks connected devices when playback starts, so restart playback after
you connect something else.

### Night Mode

Turn on **Night mode** in the player options to watch at a low volume. Quiet dialogue gets louder, and loud effects get
quieter. The device remembers it until you turn it off.

Night mode always transcodes the audio but keeps the video if possible. VP9 and AV1 video is only kept with
[DASH](#hls-and-dash), otherwise it's transcoded too.

## Supported Codecs

Whether something plays without transcoding depends on your device:

| | Direct play | Direct stream |
|---|---|---|
| **Containers** | MP4, MOV, MKV, WebM, and AVI, if the player supports them | MP4, MOV, and MKV, with DASH also WebM |
| **Video** | Whatever the player supports, such as H.264, HEVC, VP9, and AV1 | H.264 and HEVC, with DASH also VP9 and AV1 |
| **Audio** | Whatever the player supports, such as AAC, MP3, Opus, FLAC, AC-3, and E-AC-3 | AAC, AC-3, and E-AC-3, with DASH also Opus |

The desktop app plays almost any file directly. Phones and browsers support fewer formats, and MKV files are always repackaged
for iOS and Safari. Video that doesn't fit either column is transcoded. So is video with very few keyframes that can't be played
directly.

## FFmpeg Requirement

AnyStream uses [FFmpeg](https://ffmpeg.org/) for all transcoding, so it must be installed on the server. The Docker
image includes it. For manual installations, see the [FFmpeg requirements](installation/getting-started.md#ffmpeg) in
the Getting Started guide.

If AnyStream can't find FFmpeg automatically, set its location with the `FFMPEG_PATH` environment variable or the
`paths.ffmpeg_path` config option.

## Hardware Acceleration

If FFmpeg and your server support it, AnyStream uses the GPU to encode video, which is much faster than the CPU. Where
possible, the GPU also decodes, deinterlaces, and scales the video, converts HDR to SDR, and burns in subtitles.
AnyStream tests all of this when it starts and lists what works in the log. The first test takes up to a minute. It runs
again when FFmpeg, the driver, or the hardware changes. With AMD and Intel on Windows, small boards, Vulkan, or a
missing `nvidia-smi`, AnyStream can't detect changes and runs the test at every start.

If something fails during a video, transcoding continues with fewer hardware steps, and finally with only the CPU. The
server doesn't try a failed step again for this file for an hour. If a step fails for two similar files, it skips the
step for all similar files.

| Hardware | Encoder | Requirements |
|---|---|---|
| NVIDIA | NVENC | The NVIDIA driver, and in Docker also the NVIDIA Container Toolkit |
| Intel, including Arc | Quick Sync, on Linux also VAAPI | On Linux, access to `/dev/dri` and the `intel-media-va-driver` driver, or `i965-va-driver` for older chips. `jellyfin-ffmpeg` and the Docker image include both |
| AMD | VAAPI on Linux, AMF on Windows | On Linux, access to `/dev/dri` |
| Apple | VideoToolbox | None. Not available in Docker, so [install the server](installation/getting-started.md) directly on the Mac |
| Rockchip, like the RK3588 | RKMPP | `jellyfin-ffmpeg`, a system with the Rockchip kernel, and access to its [devices](installation/docker.md#hardware-acceleration) |
| Other GPUs | Vulkan | A driver that supports video encoding with Vulkan. Only used if nothing above works |
| Other boards | Video4Linux | Access to `/dev/video*`, and an encoder that repeats its headers |

`jellyfin-ffmpeg` is an FFmpeg build that supports more hardware steps than most others. The Docker image includes it, and you can
[download](https://github.com/jellyfin/jellyfin-ffmpeg/releases) it for other installations.

The Raspberry Pi 4 has an encoder that doesn't repeat its headers with FFmpeg, and newer models have no encoder. These boards
transcode with the CPU, so use videos that your devices can play directly.

**Settings > Transcoding** shows what your hardware supports, how busy it is, and any problems. To see which steps of a
stream use the hardware, open the stream in **Settings > Overview**.

NVIDIA cards only convert HDR with `jellyfin-ffmpeg`. With other builds, the CPU does this after the GPU has scaled the
video down.

Intel converts HDR10 to SDR with `jellyfin-ffmpeg`, and on Linux also with other builds. With OpenCL, the brightness is
closer to the CPU's result, and HLG works too, as does Dolby Vision on Linux. This requires `jellyfin-ffmpeg`, and on Linux
also `intel-opencl-icd`. For Docker, use the [image with Intel OpenCL](installation/docker.md#intel-opencl).

For AMD without Docker:

- On Linux, install the Mesa drivers for VAAPI and Vulkan. Some distributions leave out H.264 and HEVC. Fedora, for
  example, needs `mesa-va-drivers-freeworld` from RPM Fusion. Set the environment variable `AMD_DEBUG` to `noefc`,
  because some cards produce wrong colors otherwise.
- On Windows, avoid Adrenalin drivers 24.1.1 to 24.4.1, which have encoder bugs.
- `jellyfin-ffmpeg` is required to burn in subtitles with the GPU. On Windows, it's required for everything except
  scaling, encoding, and decoding codecs other than H.264.
- The Radeon RX 6400 and RX 6500 XT have no encoder.

On a Mac, regular FFmpeg builds leave HDR conversion, image subtitles, and deinterlacing to the CPU. With
`jellyfin-ffmpeg`, the GPU does these too.

See [Docker](installation/docker.md#hardware-acceleration) to give a container access to your hardware, and [Hardware
Acceleration](installation/hardware.md) for other installations and troubleshooting. To only use the CPU, set the
environment variable `HARDWARE_ENCODING` to `false`, or `hardware_encoding` under `transcoding` in the config file. If
both are set, the config file is used.

Changes in **Settings > Transcoding** apply to the next video without a restart. **Use hardware acceleration** turns
hardware acceleration on or off. The other settings are under **Advanced**:

- **Preferred graphics card** selects one of several GPUs. By default, each video goes to the GPU with the fewest active
  transcodes. If a GPU is at its limit, the next video goes to another GPU or the CPU.
- **Simultaneous transcodes per graphics card** limits how many videos each GPU transcodes at the same time. AnyStream
  also detects when a driver doesn't allow more, or when other programs use the GPU.
- **Hardware tone mapping** converts HDR to SDR with the GPU. Turn it off if the colors look wrong.
- **Hardware decoding** lists the formats that the GPU decodes. Turn off a format if it causes errors or a broken picture.
- **Intel low-power encoding** uses a different part of the chip, and some models only have this one. AnyStream detects this
  automatically. Turn it on for Jasper Lake and Elkhart Lake if videos fail. These need the HuC firmware for it.

### Hardware Support

All of this hardware encodes H.264. The table shows the first generation that supports each of the other formats.
AnyStream tests what your hardware actually supports, because this also depends on the driver and FFmpeg.

| | Decodes HEVC 10-bit | Decodes AV1 | Encodes HEVC 10-bit | Encodes AV1 |
|---|---|---|---|---|
| **NVIDIA** | GTX 950 and 960, and GTX 1000 or later | RTX 3000 | GTX 1000 | RTX 4000 |
| **Intel** | 7th generation Core, Apollo Lake | 11th generation Core, Arc | 7th generation Core, Apollo Lake | Arc, Core Ultra |
| **AMD** | RX 400, Ryzen with graphics | RX 6000 (not RX 6400 and 6500), Ryzen 6000 mobile | RX 5000, Ryzen 4000 with graphics | RX 7000, Ryzen 7000 mobile |
| **Apple** | Macs from 2017, all M chips | M3 | Macs from 2017, all M chips | No |
| **Rockchip** | RK33xx | RK3576, RK3588 | No | No |
| **Raspberry Pi** | No | No | No | No |

Steps that the hardware can do:

| | Scale | Deinterlace | HDR to SDR | Burn in subtitles |
|---|---|---|---|---|
| **NVIDIA** | Yes | Yes | With `jellyfin-ffmpeg` | Yes |
| **Intel** | Yes | Yes | HDR10, others with OpenCL and `jellyfin-ffmpeg` | Yes, on Windows with `jellyfin-ffmpeg` |
| **AMD on Linux** | Yes | Yes | With Vulkan | With Vulkan and `jellyfin-ffmpeg` |
| **AMD on Windows** | With FFmpeg 8 or `jellyfin-ffmpeg` | With `jellyfin-ffmpeg` | With `jellyfin-ffmpeg` | With `jellyfin-ffmpeg` |
| **Apple** | Yes | With `jellyfin-ffmpeg` | With `jellyfin-ffmpeg` | With `jellyfin-ffmpeg` |
| **Rockchip** | Yes | With the OpenCL driver for the Mali GPU | With the OpenCL driver for the Mali GPU | Yes |

The CPU does the missing steps after the hardware has scaled the video down. Some videos always need the CPU for certain
steps, such as rotated videos and subtitles that need black bars.

The number of simultaneous videos depends on the speed and memory of the GPU. GeForce drivers also have a limit: 3
videos before version 530, 5 from 530, 8 from 550, and 12 from 590.

### HEVC and AV1

**Settings > Transcoding > Use efficient codecs** is on by default. It lets the server use HEVC or AV1 to
save bandwidth on compatible players. Changes apply to new streams. To keep this setting off, set
`EFFICIENT_CODECS=false` or set `transcoding.efficient_codecs` to `false` in the server configuration.

With hardware acceleration available, AnyStream tests HEVC and AV1 encoding even when the setting is off.
The hardware table shows what each card can do. The server log shows its measured speed in frames per second
at 1080p. For playback, the server looks for an encoder with enough capacity for 1.5 times the requested
pixel rate, leaving room for other work. Otherwise it uses H.264. HDR10 videos stay in HDR with HEVC if the
player supports it, and keep their size unless you choose a lower quality. The CPU only encodes H.264. [Automatic
quality](#automatic-quality) and [optimized versions](#optimized-versions) always use H.264.

If the encoder fails during a video, the player shows an error. Start the video again to use H.264 if the hardware still
fails.

## Limit Transcodes

Set **Simultaneous transcodes** in **Settings > Transcoding** to the number of videos your server can transcode at the
same time. The default is **No limit**. Streams that keep the original video don't count. If the limit is
reached, new videos that need transcoding don't start, and the player says that the server is busy. Streams that are
already playing continue.

## Limit Users

Administrators can limit what users stream in **Settings > Users**:

- **Simultaneous videos**: Changing the quality or a track doesn't count as another video, but paused videos count. If a
  device loses its connection, it can take a minute until its video no longer counts.
- **Bandwidth per video**: Videos that need more are transcoded.
- **Allow transcoding**: If this is off, videos are never transcoded and only play on devices that support them. Lower
  qualities and image subtitles aren't available. Audio is still transcoded if needed, because it uses few resources.

[Profiles](3-clients-and-mobile.md#household-profiles) share the limits of the user who manages them, and their videos
count together. The limits also apply to administrators. They're checked when a video starts, so changes don't stop
videos that are already playing.

### Away from Home

Remote playback uses the upload bandwidth of your internet connection. Set **Remote bandwidth limit** in **Settings >
Network** to the most that each video may use, in Mbps. If a user also has a limit, the lower one
applies.

Videos that need more, or whose bitrate is unknown, are transcoded. The player options show the limit instead of
offering the original. Bitrates are averages, so a player loads faster at the start and during complex scenes.

Private addresses count as home. If that isn't right for you, change **Home network** in **Settings > Network**:

- If devices at home use the server's public address, add your home's public IP address. If they use IPv6, add your
  network prefix, like `2001:db8:12:3400::/56`.
- Devices connected over Tailscale count as remote. To remove the limit for them, add `100.64.0.0/10`.
- To apply the limit to everyone, remove all entries.

Behind a reverse proxy, the address comes from `X-Forwarded-For`, so [set up your
proxy](installation/configure-server.md#reverse-proxy). The limit only works reliably if the proxy sends this header.
Requests count as remote if other headers show that they came through a proxy, or if the proxy isn't trusted. If a proxy
doesn't add any of these headers, like Nginx without extra configuration, AnyStream can't detect it. Everyone then
counts as home if the proxy has a private address. In Docker, visitors can also appear with a private address of the
Docker network. The limit doesn't work for them unless a reverse proxy passes on their address.

## Optimized Versions

A slow server can transcode videos before you watch them. Playing an optimized version uses hardly more resources than playing an
original. Users who can manage libraries can create them:

- For a movie, season, show, or episode, choose **Create optimized versions** in the **More** menu of its page in any app.
- For everything you haven't watched in a library, open **Settings > Overview > Optimized versions**. Titles you add later
  aren't included.

The server creates the versions one at a time in the background, and pauses while it transcodes a stream or a [file for
a device](#transcoding-for-saved-titles). In **Settings > Overview > Optimized versions**, you can see the progress and
cancel, delete, or retry versions. In **Settings > Transcoding**, you can choose the hours when the server works on them
and how much space they can use. The default is 100 GB. If the limit is reached or the disk is almost full, versions that
don't fit wait until you delete some. Smaller ones are still created. While background work is
[paused](7-maintenance.md#pause-background-work), the server finishes the current version but doesn't start another one.

The player uses an optimized version automatically if the original would have to be transcoded and the version works
with the device, the chosen quality, and the user's limits. AnyStream always prefers the original if the device can play
it. Users who aren't allowed to transcode video can still play optimized versions. If you turn on image subtitles, the
server still has to burn them in during playback. [Automatic quality](#automatic-quality) always transcodes the
original, because an optimized version only has one quality. If the hardware can keep [HDR](#hevc-and-av1) for the
device, the original is transcoded too, because optimized versions are in SDR.

The files are in the `prepared` folder of the [data path](installation/configure-server.md#config-file), not next to
your media, and don't appear in the library. They're MP4 files with H.264 video up to 1080p and all audio tracks in
stereo. Versions that no player needs aren't created and are shown as not needed. If you replace an original, its
version is created again. If you remove it from the library, its versions are deleted.

After a restart, the server starts the current video again. On Windows, a transcode that can't be paused is stopped and
starts again later.

## Transcoding for Saved Titles

Titles that are [saved on a device](3-clients-and-mobile.md#saving-for-offline) are original files, unless the device
can't play them or the user chose a lower quality. In that case, the server first transcodes the file to MP4 with H.264
video up to 1080p and AAC audio. Users who [aren't allowed to transcode video](#limit-users) only get originals, and a
user's bitrate limit applies to the transcoded file. If there's an [optimized version](#optimized-versions) in the same
quality, the server uses it instead. Music and audiobooks aren't transcoded, so you can't save files that the device
can't play. You can't save DVDs and Blu-rays.

The server transcodes one file at a time, and only while no stream is transcoding video. The files stay in the
`downloads` folder of the [data path](installation/configure-server.md#config-file) until the device has saved
them, or for 7 days if it doesn't. Together they use up to 50 GB, which you can change with **Space for transcoded
files** in **Settings > Transcoding**. At least 2 GB of the disk stays free. After a restart, the server starts the
current file again.

## Transcode Path

The server writes temporary transcoding files to the folder set by `TRANSCODE_PATH` (default: `/tmp`). It deletes them
when a stream ends. If the server crashes, it deletes leftover files the next time it starts. Your own files in this
folder are never touched. For the best performance, use fast storage such as an SSD or tmpfs.

In Docker, you can mount a separate volume for these files:

```yaml
services:
  anystream:
    environment:
      TRANSCODE_PATH: /app/transcode
    volumes:
      - /path/to/fast-storage:/app/transcode
```

The server transcodes about two minutes ahead of the player and then pauses FFmpeg. If the player doesn't request
anything for a minute, for example because playback is paused, the server stops FFmpeg and starts it again when playback
continues.

A stream keeps up to about 1 GB of files, or more if the parts around the current position are larger. If you seek to a
part that was removed, it's transcoded again. With less than 500 MB of free space, the server only transcodes what's
needed next. Everything is deleted when you close the player.

On Windows, only `jellyfin-ffmpeg` can be paused. Other builds are stopped when they're too far ahead.

## Playback State

AnyStream saves your position so you can continue where you left off. After a break of ten minutes, videos and
audiobooks resume 5 seconds earlier, and after a day, 10 seconds earlier. Your position is saved after 60 seconds of
viewing. A title is marked as watched when you reach the credits, or 90% of the video if the server [doesn't know where
they start](#skipping-intros-and-credits). Its saved position is then removed. TV shows continue with the next episode,
and [playlists](2-library-management.md#playlists) and [collections](2-library-management.md#collections) with their
next title.

When the credits start, the video shrinks to a small player in the corner next to what's up next: the following episode
or playlist title, and everything in **Continue watching**. The next title starts 10 seconds after the video ends.
Select the small player to watch the credits in full size. The next title doesn't start automatically then. It also
doesn't start while the player is paused or in the background, unless you let phones [continue in the
background](#playing-on-phones-and-tablets). The buttons next to the playback controls skip to the previous and next
episode.

When a video ends and nothing comes next, the player closes. This also happens after the last title of a playlist, and
when you chose to watch the credits instead of starting the next title.

If at least three episodes start automatically and you don't interact with the player for two hours, it asks **Are you
still watching?** instead of starting another episode. Choose **Continue** or press play to keep watching. Every key
press, touch, or mouse movement counts, as do media keys and actions from another device. In a small window or in the
background, the video just pauses. You can turn this off for each device in **Settings > Playback**.

If a movie or episode has several [versions](2-library-management.md#versions-and-editions), every file has its own
position. Another version of the same cut continues where you last stopped, so you can start in 4K and continue in
1080p. A different edition has different timing, so it starts at its own position or from the beginning. The same
applies to files whose length differs by more than 5%, and to files with several episodes. Finishing any version marks
the title as watched.

AnyStream doesn't save anything for [extras](2-library-management.md#extras) or for what [cinema
mode](3-clients-and-mobile.md#cinema-mode) shows before a movie.

If you watch a [saved title](3-clients-and-mobile.md#saving-for-offline) offline, your progress syncs when the device
can reach the server again. The latest position is used, whichever device it comes from.

## History

AnyStream records what you've watched for at least 60 seconds, when you watched it, and for how long. Pauses and skipped
parts don't count, and a video watched at double speed counts for half the time. If you continue within 30 minutes, or
change the quality or a track, it's added to the same entry. After a longer break, it's another one.

To see your history, remove entries, or clear all of it, open **History** in the web client's menu or **Library >
History** in the apps. This doesn't change what's marked as watched or where playback continues. Entries stay when a
movie or its file is removed from the library.

Programs that you watch on [live TV channels](6-live-tv.md) from your library are added too, from the moment you tune in.
They don't mark anything as watched or change where playback continues.

**Statistics** on the same page cover everything you've watched since your first entry: how long, which movies, shows,
and genres, when you watch the most, your longest day and streak, and on which devices. Choose any period and compare it
with the one before. Select a part of a chart to see what it consists of, down to single entries. An entry counts for
the day on which it was started, in your device's time zone. Only the times of day split it by hour. A video counts
toward each of its genres. Entries you remove from your history also disappear from your statistics. Only you see music
and audiobooks in them.

- Each entry includes the device, whether it was outside your home network, and whether the video was played directly or
  transcoded. Entries from before this was recorded don't have these details.
- Titles whose watched state you [imported](8-moving-from-plex-and-jellyfin.md#import) count on the day they were
  watched, with the length of the title. They have no device.

**Administrators can see what you watch.** Users with the **Configure the server** permission can see what's playing in
**Settings > Overview**. Only administrators can see in **Settings > Statistics** what each user watched, when, on which
device, and how it was played. Entries you remove from your history also disappear from these statistics, but older
[backups](7-maintenance.md#backups) still contain them. Other users never see your history.

Your history and the administrators' statistics don't include audiobooks or music. Only you can see [what you listen
to](2-library-management.md#music_1).

If an administrator [limits what you can access](2-library-management.md#limiting-users), your history and statistics
leave out hidden titles and titles that are no longer in the library.

## Preview Thumbnails

AnyStream creates a small image for every 10 seconds of a video, which players show while you seek. It does this in the
background, newest first, after a file is added and analyzed. Depending on the processor, the server reads up to four
files at the same time. For a large existing library, this can still take days.

- Each video is read once from start to finish, which matters on slow or remote storage.
- The thumbnails of a movie need about 5 to 10 MB in the `previews` folder of the data path. They're deleted when the movie is
  removed from the library.
- The server doesn't start a new video while it's transcoding a stream, background work is
  [paused](7-maintenance.md#pause-background-work), or the disk is almost full.
- Replaced files get new thumbnails. Failed files aren't tried again until they change or you choose **Create preview
  thumbnails** in the menu of the movie or episode in the web client.

The same images are used for chapters. The page of a movie lists them under **Scenes**, where you can play from any of
them, and players list them under **Chapters** in their options. A file needs at least two chapters, and pages only show
scenes once the thumbnails exist.

To stop creating thumbnails, turn off **Preview thumbnails** in **Settings > Libraries**.
Existing thumbnails are still used.

## Skipping Intros and Credits

Players can skip intros, recaps, and credits. The skip button appears for 6 seconds when one of these parts
starts, and whenever the controls are visible until it ends. When the credits of an episode start, the player shows
what's up next instead. If you keep watching, the controls have a button for the next episode.

In **Settings > Playback**, choose for each device whether to show the button, skip intros and recaps automatically, or
do neither. The player tells you when it skips something. If you go back to watch it, it isn't skipped again. Credits
are never skipped automatically, because a scene might follow them. If nothing comes after the credits, skipping them
ends the video and closes the player.

The server detects these parts from:

1. **Chapters** with matching names, for example `Intro`, `Opening`, `Recap`, `Previously on`, `Credits`, `Ending`, or
   `Outro`. The server ignores chapters in unusual places, like an intro or recap in the second half, and recaps longer
   than five minutes.
2. **Audio**, for the intros and credits of episodes. The server looks for at least 15 seconds of music that an episode
   shares with two others in its season, so a season needs at least three episodes. If there are several matches, it
   uses the one that most episodes share, without parts right before or after it that only a few episodes have. If a few
   episodes have a longer intro, only part of it is skipped. Files of the same episode count as one. Intros can be up to
   two minutes long and must be in the first 40% and the first 10 minutes of an episode. Credits must be in the last 40%
   and the last 7 minutes.
3. **Video**, for the credits of movies: at least a minute of text on a black background in the last fifth and the last
   20 minutes. Text that's only in the lowest third is treated as subtitles.

If the server doesn't find a match, it doesn't add a marker, because a wrong one would be worse. This often happens when
the music changes with every episode, or when the credits appear over or next to a picture. If people are still speaking
when the intro music starts, the skip can cut off their words.

Audio and video are analyzed in the background, newest first, after a file is added and matched. The server only reads
the parts mentioned above, which takes a few seconds per file. This work runs next to creating preview thumbnails, which
share the same limit of up to four files, and waits while the server transcodes a stream. Replaced files are analyzed
again. To stop it after the current file, turn off **Detect intros and credits** in **Settings > Libraries**. Markers
that were already found are still used.

## Speed and Sleep Timer

Use **Speed** in the player options to play at half to double speed without changing the pitch of voices. The next
episode keeps the speed. Everything else starts at normal speed. Higher speeds also need faster transcoding. A receiver
that decodes the audio itself only plays at normal speed.

The **sleep timer** pauses the player after 15 to 60 minutes or at the end of the video, and no other episode starts. It
keeps running from one episode to the next, and ends when you close the player.

## Matching the Refresh Rate

Movies usually have 24 frames per second, which most displays can't show evenly at 60 Hz. On Android and Android TV,
**Match refresh rate** in **Settings > Playback** controls when the display switches to the video's frame rate:

- **Only when seamless** is the default. It requires Android 11 and a display that can switch without going black.
- **Always** also switches if the screen goes black for a moment, as most TVs do. The video starts once the picture is back, and
  the previous refresh rate returns when you close the player. The resolution stays the same.
- **Off** never switches.

The setting only appears if the display supports several refresh rates. Android 12 and later have a system setting for
matching the content's frame rate, which also limits what the app can do. **Always** needs the server to report the
frame rate, so it has no effect with older servers.

## Playing on Phones and Tablets

The Android and iOS apps share audio with your other apps:

- Starting a video pauses music, and starting music in another app pauses the video.
- Calls and alarms pause the video. It continues afterward if the app is still open and nothing else paused it in the
  meantime, such as the sleep timer.
- Disconnecting headphones pauses the video.
- Headphone buttons control the player, as do the lock screen and Control Center on iOS. You can also skip to the next or previous
  episode there.

The lock screen and most cars also show the album. For audiobooks, they show the chapter and the title of the book.

Choose what happens to a video when you leave the app with **When leaving the app** in **Settings > Playback**:

- **Picture-in-picture** is the default on Android 8 and later and on iPhones. Closing the window or turning off the
  screen pauses the video. On iPhones, text subtitles aren't visible in the window during direct play.
- **Keep playing audio** also works while the screen is off, with controls in the notifications and on the lock screen.
  The picture returns when you open the app again.
- **Pause** pauses the video until you start it again.

With the first two, the next episode starts automatically. If only the audio is playing, it starts immediately, because
you can't see the countdown. TVs always pause when you leave the app.

## AirPlay

Choose a TV or speaker with the AirPlay button at the top of the player in the iOS app, for videos as well as music and
audiobooks.

For videos, the TV loads the file directly from the server, so it must be able to reach the address that the app uses.

The TV also shows text subtitles, with its own style and the timing from the file. The app doesn't show them in the
meantime. The subtitles must be part of the stream, so if you turn them on during direct play, the video continues as a
direct stream from the same position. Without subtitles, the original file plays. Text subtitles aren't available with
Dolby Vision profile 5, or if the server would have to transcode the video for them but can't, for example because it
has reached its limit.

If the TV has to show text subtitles for a [saved title](3-clients-and-mobile.md#saving-for-offline), playback continues as a
stream from the server. Without a connection to the server, the saved file keeps playing, and its subtitles stay on the device.

The first time you play a file with embedded subtitles, the server has to read the whole file. Until it's done, the TV
may pause for a few seconds after you seek or turn on subtitles.

## Active Sessions

Users with the **Configure the server** permission can monitor active playback in real time in **Settings > Overview**.
**Now playing** has a card for each stream. It shows who's watching, what they're watching, how it's played, and why the
original file isn't played directly. Open a card for technical details and graphs, and to pause or stop the stream or
show a message on the device.
