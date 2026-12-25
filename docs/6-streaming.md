# Streaming and Transcoding

AnyStream plays the original file whenever your device can. Everything else is delivered with
[HLS (HTTP Live Streaming)](https://en.wikipedia.org/wiki/HTTP_Live_Streaming), or
[MPEG-DASH](#hls-and-dash), and only the parts your device can't play are transcoded.

## How It Works

When you start playing media, the player tells the server exactly what it can play: combinations of container,
codec, profile, level, resolution, frame rate, HDR format and audio channels. The server compares this with the
file and uses the first method that fits:

1. **Direct Play** -- The original file is sent unchanged, in full quality. This uses almost no server resources.
2. **Direct Stream** -- The video and audio are kept but repackaged as a stream, for example because a browser can't
   open the file's container.
3. **Partial Transcode** -- Either the video or the audio is transcoded, the other one is kept.
4. **Full Transcode** -- Both are transcoded, to H.264 video (or [HEVC and AV1](#hevc-and-av1)) and AAC audio in [stereo or 5.1](#surround-sound).

Players sometimes report a format they can't play after all. When a player shows no picture, has no sound or
reports an error, it continues with the next method at the same position.

Every player has its own stream. Watching the same media on two devices works, and the position that was
reported last is the one that is remembered.

### Good to Know

- Direct Play and Direct Stream use the full bitrate of the file. Choose a lower [quality](#quality) when your
  connection isn't fast enough for it.
- HDR video is sent unchanged to devices that can play it, also when their screen is not an HDR screen. For all
  others it is converted to normal colors.
- If a player can't select the chosen audio track itself, Direct Stream is used.
- Everyone who may watch a file can also download it while they are playing it.
- Reverse proxies have to forward the `Range` header and WebSocket connections. Most do so by default or have a
  setting for WebSockets.

### HLS and DASH

Streams are HLS unless DASH keeps more of the original. This is decided for every file, there is nothing to set up:

- **Chrome, Edge and Firefox** get HEVC, VP9 and AV1 video and Opus audio unchanged with DASH, as far as the browser can
  play them. In HLS such video has to be transcoded.
- **Android phones and TVs** get VP9 and AV1 video unchanged when only the audio has to be transcoded, for example DTS or
  in [night mode](#night-mode).
- **iPhone, iPad, Safari and AirPlay** only play HLS. The desktop app and [DLNA](3-clients-and-mobile.md) devices use it too.

When a player can't play the DASH stream after all, it continues with HLS at the same position. Music is always HLS.

Other clients of the API can ask for either format, see [DASH](development/dash.md).

### DVDs and Blu-rays

The [folders of discs](2-library-management.md#dvds-and-blu-rays) play like files, but never directly: the server puts the
parts of the film together and always converts the video. Users who may not have videos converted can only play a
[prepared version](#prepare-versions). This needs FFmpeg 5 or later with the `concat` and `subfile` protocols, which usual
builds have. The page of the file and the player say so when yours doesn't, and also when a disc is encrypted or
incomplete.

## Quality

Media plays in its original quality unless you choose less in the options of the player. The choice is a maximum:
smaller files still play unchanged, and nothing is made larger. It is remembered on the device you chose it on, so
your phone can use less than your TV. It can also be set in **Settings > Playback** of the web app and in
**Profile > Playback** of the other apps.

Phones and tablets can use less on the way. Choose **Maximum quality on mobile data** in **Profile > Playback**, for
example 720p at 3 Mbps. It also counts for hotspots and Wi-Fi networks that are marked as metered, and is the same as on
Wi-Fi until you change it. What you choose in the player is only remembered for the kind of network that you are on. A
video that is already playing keeps its quality when the network changes, the next one starts with the other.

A lower quality is always transcoded, which needs more from the server than the original. HDR video that has to be
converted to normal colors for a device is delivered in 1080p, unless you choose 4K.

### Automatic Quality

Choose **Automatic** in the options of the player when your connection changes, for example on the way. The player then
goes down to as little as 360p while the connection is slow, and up again when it is faster. The options show which
quality is playing right now. It is off until you choose it, and remembered on the device like every other quality.

- The quality that you chose before stays the maximum. Without one it is 1080p at 8 Mbps.
- The video is always transcoded, even if your connection is fast enough for the original. So **Original** is the better
  choice at home.
- The server converts only the quality that is playing. A change takes it a moment, which the player usually bridges
  with what it has already loaded.
- It stays within the [bandwidth that you may use](#limit-users).
- It isn't offered when the file, your maximum or that bandwidth is too small for more than one quality, or when your
  account can't convert videos.

## Music and Audiobooks

Music and audiobooks play unchanged when the device supports the format of the file, such as MP3, FLAC or AAC. Everything
else is transcoded to AAC, for example WMA, or ALAC in most browsers.

Choose under **Settings > Playback** or **Profile > Playback** how your music sounds, on all of your devices:

- **Same loudness** plays every track or every album equally loud, or leaves them as they are. With albums, quiet tracks
  stay quieter than the others of their album. Tracks are only made quieter and never louder, so nothing is distorted,
  but very quiet recordings stay a bit quieter than the rest. A new track plays as it is until the server knows
  [how loud it is](2-library-management.md#music).
- **Crossfade** mixes the end of a track with the start of the next one, for 2 to 12 seconds. Tracks of the same album are
  never mixed, unless they are shuffled.

The next track is loaded 30 seconds before it starts, so tracks follow each other without a gap:

| App         | Same loudness | Without a gap | Crossfade |
|-------------|---------------|---------------|-----------|
| Android     | Yes           | Yes           | Yes       |
| iOS         | Yes           | Yes           | Yes       |
| Web         | Yes           | Nearly        | Yes       |
| Desktop     | Yes           | No            | No        |

Browsers have no exact way to start one file after another, so a very short gap can be heard. Some only let you start
music yourself, then the next track is loaded after the end of the current one. Browsers on iPhones and iPads can't change
the volume, so loudness and crossfade do nothing there. Files whose format adds silence at their start and end, like some
MP3 files, can have a gap everywhere. While two tracks are loaded, they count as one stream for the
[limit of a user](#limit-users).

## Audio and Subtitles

Choose another audio track or subtitles in the options of the player. Your choice is remembered for the movie or the
whole show, the player says so there. For everything else, set your languages under **Playback** and **Subtitles** in the settings of
the web app or in the profile of the other apps: which audio you prefer, and whether subtitles are shown never, only for
foreign parts, when the audio is in another language, or always.

These subtitles can be shown:

- **Embedded** text subtitles, such as SubRip, ASS and the text format of MP4 files.
- **Files** next to the video or in a `Subs` or `Subtitles` folder there, such as `Movie.en.srt`, `Movie.en.forced.srt` or
  `Subs/English.srt`. SRT, ASS, SSA and WebVTT files are supported.

Choose the **size**, **color**, **background** and **position** of text subtitles in **Settings > Subtitles** of the web app
or **Profile > Subtitles** of the other apps, for each device. On Android they can also follow the captioning settings of
the system, except for the position. Image subtitles always look the way they were made.

When text subtitles are too early or too late, move them with **Subtitle timing** in the options of the player, by up to a
minute. The device remembers it for the file. The desktop app can also move the sound, the players of Android, iOS and
browsers have no way to do that.

ASS subtitles are shown with simplified styles. Text subtitles are not visible in the picture-in-picture of browsers.

Embedded text subtitles are extracted when they are first needed and kept in the `subtitles` folder of the data path.

### Find Subtitles Online

With an API key of [OpenSubtitles.com](https://www.opensubtitles.com/en/consumers), missing subtitles can be found without
leaving AnyStream. An administrator creates the key there and enters it in the web client under
**Settings > Integrations**. The user name and the password of an account are optional, they allow more downloads per day.

Everyone who can manage libraries then finds **Find subtitles…** in the options of the player and **Find subtitles** in
the menu of a movie or an episode. The best results come first: those made for exactly this file, then those whose release name
has the most in common with the file. What you download is shown at once in the running player and is available to everyone who
can watch the file. It can be removed in the menu of the title.

To find subtitles for new files automatically, enter the languages in **Languages to download automatically**, for example
`en, de`. Every hour, videos that were added in the last 7 days and have no subtitles in these languages are looked up. It is
turned off while the field is empty. When the daily limit is reached, the server continues the next day.

OpenSubtitles.com gets the title or its ids, the season and episode, the language and a checksum of the file. Nothing is sent
without a key. [Plugins](9-plugins.md) can find subtitles as well, and get the same. Downloaded subtitles are kept in the `downloaded-subtitles` folder of the data path, your media folders are not changed.

### Image Subtitles

The subtitles of Blu-rays (PGS), DVDs (VobSub) and TV recordings (DVB) are pictures. They work when they are inside the
video file, but not as separate `.sup`, `.idx` or `.sub` files.

The server draws them into the video, which has a cost:

- The video is always transcoded, even if your device could play the original. This needs as much from the server as any
  other video transcode, and HDR is converted to normal colors. The audio is kept if possible.
- The file is read twice at the same time, which matters when it is on slow or remote storage.
- Turning them on or off, or switching to another one, restarts the stream at the same position.
- Black bars that were cut off are added back, as subtitles can be inside of them.
- After skipping into the middle of a subtitle that is shown for more than 30 seconds, it can be missing.

Because of this, text subtitles in any of your languages are preferred. Without them, image subtitles are used by
themselves when your settings ask for full subtitles. Those for foreign parts are only used when the video is
transcoded anyway. One that you choose yourself is remembered like all others, but other episodes use text if they have
it in the same language.

## Surround Sound

Audio that your device can't play, such as DTS or TrueHD on most devices, is transcoded:

- **To 5.1** when your device tells that it can be heard: Android devices that are connected to a receiver by HDMI or
  USB, iOS devices and browsers with surround speakers, and headphones with spatial audio in the Android and iOS apps.
- **To stereo** everywhere else. Speech is louder than in usual stereo mixes, compared to music and effects.

With a [quality](#quality) below 3 Mbps audio is always transcoded to stereo. A television that forwards the sound to a
receiver over ARC usually only accepts stereo from apps, unless it can play the original audio. The same goes for a
television that accepts surround sound only as Dolby Digital: transcoded audio is stereo there. What is connected is
checked when playback starts, so start again after you connected something else.

### Night Mode

Turn on **Night mode** in the options of the player to watch at a low volume: quiet speech gets louder and loud effects
get quieter. It is remembered on the device until you turn it off.

The audio is always transcoded then, while the video is kept if possible. Formats that can't be repackaged, such as VP9
and AV1, are transcoded too.

## Supported Codecs

What is played without transcoding depends on your device:

| | Direct Play | Direct Stream |
|---|---|---|
| **Containers** | MP4, MOV, MKV, WebM and AVI, if the player supports them | MP4, MOV and MKV |
| **Video** | Whatever the player supports, such as H.264, HEVC, VP9 and AV1 | H.264 and HEVC |
| **Audio** | Whatever the player supports, such as AAC, MP3, Opus, FLAC, AC-3 and E-AC-3 | AAC, AC-3 and E-AC-3 |

The desktop app plays almost any file directly. Phones and browsers support fewer formats, and MKV files are
always repackaged for iOS and Safari. Video that fits neither column is transcoded, and so is video with very few
keyframes when it can't be played directly.

## FFmpeg Requirement

All transcoding is performed by [FFmpeg](https://ffmpeg.org/), which must be installed on the server.
The Docker image includes FFmpeg pre-installed. For manual installations, see the
[FFmpeg requirements](installation/getting-started.md#ffmpeg) in the Getting Started guide.

Configure the FFmpeg location with the `FFMPEG_PATH` environment variable or the `paths.ffmpeg_path` config option
if AnyStream cannot find it automatically.

## Hardware Encoding

Video is encoded by the graphics hardware when FFmpeg and the server support it, which is much faster than the
processor. Where that works, it also decodes, deinterlaces and scales the video, converts HDR to SDR and draws the
subtitles. AnyStream tests all of it when it starts and lists what works in the log. This takes up to a minute the first
time, and is repeated when FFmpeg, the driver or the hardware changes. With AMD and Intel on Windows, on small boards, with
Vulkan, and when `nvidia-smi` is missing, AnyStream can't notice that and tests at every start.

When something fails in the middle of a video, it goes on with less help of the hardware, in the end with the processor
alone. What failed isn't tried again for an hour with this file, and with similar ones after it failed for two of them.

| Hardware | Encoder | Requirements |
|---|---|---|
| NVIDIA | NVENC | The NVIDIA driver, in Docker also the NVIDIA Container Toolkit |
| Intel, also Arc | Quick Sync, on Linux also VAAPI | On Linux access to `/dev/dri` and the driver `intel-media-va-driver`, older chips `i965-va-driver`. The FFmpeg of Jellyfin and the Docker image contain both |
| AMD | VAAPI on Linux, AMF on Windows | On Linux access to `/dev/dri` |
| Apple | VideoToolbox | None, not available in Docker, so [install the server](installation/getting-started.md) on the Mac |
| Rockchip, like the RK3588 | RKMPP | The FFmpeg of Jellyfin, a system with the kernel of Rockchip, and access to its [devices](installation/docker.md#graphics-hardware) |
| Other graphics cards | Vulkan | A driver that encodes video with Vulkan, only used when nothing above works |
| Other boards | Video4Linux | Access to `/dev/video*`, and an encoder that repeats its headers |

The Raspberry Pi 4 has an encoder that doesn't repeat its headers with FFmpeg, and newer models have none. They convert with
the processor, so prefer videos that your devices play without converting them.

**Settings > Conversion** shows what the hardware of your server does, how busy it is and what went wrong. The dashboard shows
for every stream which steps are done by the hardware.

NVIDIA cards only convert HDR with the FFmpeg of Jellyfin, which the Docker image contains. With others, the processor
does that part after the card made the video smaller.

Intel converts HDR10 to SDR with the FFmpeg of Jellyfin, on Linux also with others. With OpenCL the brightness is closer to
the one of the processor, HLG works too, and on Linux also Dolby Vision. That needs the FFmpeg of Jellyfin, and
`intel-opencl-icd` on Linux.

For AMD without Docker:

- On Linux, install the Mesa drivers for VAAPI and Vulkan. Some distributions leave H.264 and HEVC out of them, for example
  Fedora needs `mesa-va-drivers-freeworld` from RPM Fusion. Set the environment variable `AMD_DEBUG` to `noefc`, as some cards
  convert colors wrong otherwise.
- On Windows, use a driver that isn't one of Adrenalin 24.1.1 to 24.4.1, whose encoders have faults.
- The [FFmpeg of Jellyfin](https://github.com/jellyfin/jellyfin-ffmpeg/releases) does more than others. It is needed to draw
  subtitles with the hardware, and on Windows for everything but scaling, encoding and decoding other codecs than H.264.
- The Radeon RX 6400 and RX 6500 XT have no encoder.

On a Mac, the regular FFmpeg leaves converting HDR, drawing image subtitles and deinterlacing to the processor. The
[FFmpeg of Jellyfin](https://github.com/jellyfin/jellyfin-ffmpeg/releases) also does these on the graphics hardware.

See [Docker](installation/docker.md#graphics-hardware) for how to give a container access, and
[Graphics Hardware](installation/hardware.md) for other installations and for finding faults. Set the environment variable
`HARDWARE_ENCODING` to `false` to only use the processor, or `hardware_encoding` below `transcoding` in the
configuration file, which wins when both are set.

The settings in **Settings > Conversion** apply to the next video, without a restart:

- **Use the graphics hardware** turns it off as long as you like.
- **Use first** chooses one of several graphics cards. Without it, each video goes to the card that converts the fewest at
  the time. A card that has too many passes the next one on to another card or the processor.
- **Videos at once on each graphics card.** AnyStream also notices when a driver allows no more, or when other programs use it.
- **Convert HDR with the hardware.** Turn it off when the colors look wrong.
- **Formats that the hardware decodes.** Turn off one that causes errors or a broken picture.
- **Low power mode of Intel** is another part of the chip. Some models only have this one.
  AnyStream finds out by itself. Turn it on for Jasper Lake and Elkhart Lake when videos fail, they need the firmware HuC for it.

### Which Hardware Can Do What

All of these convert to H.264. The columns show from which generation on the other formats work. AnyStream tests what your
hardware really does, as this also depends on the driver and on FFmpeg.

| | Decodes HEVC, 10 bit | Decodes AV1 | Encodes HEVC, 10 bit | Encodes AV1 |
|---|---|---|---|---|
| **NVIDIA** | GTX 950 and 960, all from GTX 1000 on | RTX 3000 | GTX 1000 | RTX 4000 |
| **Intel** | 7th generation Core, Apollo Lake | 11th generation Core, Arc | 7th generation Core, Apollo Lake | Arc, Core Ultra |
| **AMD** | RX 400, Ryzen with graphics | RX 6000 (not RX 6400 and 6500), Ryzen 6000 mobile | RX 5000, Ryzen 4000 with graphics | RX 7000, Ryzen 7000 mobile |
| **Apple** | Macs from 2017, all M chips | M3 | Macs from 2017, all M chips | No |
| **Rockchip** | RK33xx | RK3576, RK3588 | No | No |
| **Raspberry Pi** | No | No | No | No |

Which steps the hardware takes over:

| | Scale | Deinterlace | HDR to SDR | Draw subtitles |
|---|---|---|---|---|
| **NVIDIA** | Yes | Yes | With the FFmpeg of Jellyfin | Yes |
| **Intel** | Yes | Yes | HDR10, others with OpenCL and the FFmpeg of Jellyfin | Yes, on Windows with the FFmpeg of Jellyfin |
| **AMD on Linux** | Yes | Yes | With Vulkan | With Vulkan and the FFmpeg of Jellyfin |
| **AMD on Windows** | With FFmpeg 8 or the one of Jellyfin | With the FFmpeg of Jellyfin | With the FFmpeg of Jellyfin | With the FFmpeg of Jellyfin |
| **Apple** | Yes | With the FFmpeg of Jellyfin | With the FFmpeg of Jellyfin | With the FFmpeg of Jellyfin |
| **Rockchip** | Yes | With the OpenCL driver of the Mali card | With the OpenCL driver of the Mali card | Yes |

What is missing is done by the processor, after the hardware made the pictures smaller. The hardware may not do a step for every
video: subtitles that need black bars and rotated videos also need the processor.

How many videos are possible at once depends on the speed and memory of the card. On GeForce cards the driver also has a
limit: 3 videos before version 530, 5 from 530, 8 from 550 and 12 from 590 on.

### HEVC and AV1

Converted videos are H.264, which every device plays. Newer hardware can also encode to HEVC or AV1, which look the same
with less bandwidth. Set the environment variable `EFFICIENT_CODECS` to `true`, or `efficient_codecs` below
`transcoding` in the configuration file, to use them. This is off by default because it hasn't been measured on much
hardware yet.

AnyStream then tests the encoders at the start and lists them with their speed in the log as
`Available encoders for efficient codecs`. A video is only encoded with them when the player supports the codec and the
hardware is fast enough for its size, everything else is still converted to H.264. HDR10 videos stay HDR in HEVC when the
player supports it, and then also keep their size unless you choose a lower quality. The processor never encodes to these
codecs, and [automatic quality](#automatic-quality) and [prepared versions](#prepare-versions) always use H.264.

When the encoder stops working in the middle of a video, the player shows an error. Starting the video again uses H.264
if the hardware still fails.

## Limit Transcodes

Set **Videos converted at once** in **Settings > Conversion** to the number of videos your server can transcode at the
same time. The default of 0 means no limit. Streams that keep the original video don't count. When the limit is reached,
the player tells that the server is busy and doesn't start; streams that are already playing continue.

## Limit Users

Administrators limit what a user can stream in the web client under **Settings > Users**:

- **Videos at a time.** Changing the quality or a track goes on with the same video and doesn't count again, a paused
  video does. When a device lost its connection, it can take a minute until its video no longer counts.
- **Bandwidth of each video**, at home and everywhere else.
- **Convert videos.** Without it, videos are never encoded, so they only play on devices that support them. Lower
  qualities and image subtitles can't be chosen then. Audio is still converted when a device needs it, which is little
  work.

[Profiles](3-clients-and-mobile.md#household-profiles) share the limits of the user who manages them, their videos count
together. The limits also apply to administrators. They are checked when a video starts, so a change doesn't stop what is
playing.

### Outside the Home

A viewer somewhere else uses the upload of your internet connection. Set **Bandwidth outside the home** in
**Settings > Network and access** to the most Mbps that each video may use then, 0 means no limit. When a user has a limit too, the lower one
applies.

A video that needs more, or whose bandwidth isn't known, is transcoded. The options of the player tell the limit instead
of offering the original. Bandwidths are averages, a player loads faster at the start and in busy scenes.

Private addresses are at home. Change **Home network** in **Settings > Network and access** when that isn't right:

- Add the public address of your home when devices at home open the server with its public name, and your network prefix
  when they use IPv6, like `2001:db8:12:3400::/56`.
- Devices that are connected over Tailscale count as outside. Add `100.64.0.0/10` to have no limit for them.
- Leave it empty when the limit is for everyone.

Behind a reverse proxy the address comes from `X-Forwarded-For`, so [set it up](installation/configure-server.md#reverse-proxy).
The limit only works reliably when the proxy sends this header. Requests count as outside when other headers show that they
came through a proxy, or when the proxy isn't trusted. When a proxy adds no such headers, like Nginx without extra
settings, AnyStream can't notice it, and everyone counts as at home if the address of the proxy is private. In Docker,
visitors can also appear with the private address of the Docker network. The limit doesn't work for them then, unless a
reverse proxy tells their address.

## Prepare Versions

A slow server can convert videos before somebody plays them. Playing them then needs hardly more than an original that
isn't converted. Users who manage the library order these versions:

- for a movie, a season, a show or an episode with "Prepare versions" in the More menu of its page, in all apps,
- for everything you haven't watched of a library in **Settings > Conversion** of the web app. Titles that are added
  later aren't included.

The versions are converted one after the other in the background, and pause while the server converts a video that
somebody watches or [downloads](#converted-downloads). In **Settings > Conversion** you see the progress, and
cancel, delete or repeat them. There you also choose the hours in which the server works on them, and the space they may
use, which is 100 GB unless you change it.
When it is used up, or the disk has hardly any space left, nothing more is converted until you delete some.

The player uses a prepared version by itself when it would otherwise have to convert the video, and the version fits the
device, the chosen quality and the limits of the user. Originals that a device can play are always preferred. Users who may
not convert videos can play prepared ones. Selected image subtitles still have to be drawn into the picture while playing,
and [automatic quality](#automatic-quality) always converts the original, as a prepared version has only one quality.
When the hardware can keep [HDR](#hevc-and-av1) for the device, the original is converted too, as prepared versions have
normal colors.

The files are stored in the folder `prepared` of the [data path](installation/configure-server.md#config-file), not next to
your media, and don't appear in the library. They are MP4 files with H.264 video up to 1080p and all audio tracks in stereo.
Versions that no player needs aren't created and are shown as not needed. When an original is replaced, its version is
converted again. When it is removed from the library, its versions are deleted.

After a restart, the server starts again with the video that it was converting. On Windows, a conversion that can't be
paused is stopped and starts again later.

## Converted Downloads

[Downloads](3-clients-and-mobile.md#downloads) are original files, unless the device can't play them or a user wants less
quality. The server then converts the file to an MP4 with H.264 video up to 1080p and AAC audio before the device gets it.
Users who [may not convert video](#limit-users) only get originals, and the bitrate limit of a user applies to the
converted file. A [prepared version](#prepare-versions) in the same quality is used instead of converting the video again.
Music and audiobooks aren't converted, so files that the device can't play can't be downloaded.
DVDs and Blu-rays can't be downloaded.

One file is converted at a time, and only while nobody watches a video that is converted. The files are stored in the folder
`downloads` of the [data path](installation/configure-server.md#config-file) until the device has them, or for 7 days when it
doesn't ask for them. All together use up to 50 GB, which **Space for converted downloads** in **Settings > Conversion** changes, and
2 GB of the disk stay free. After a restart, the server starts again with the file that it was converting.

## Transcode Path

Temporary transcode output files are written to the directory specified by `TRANSCODE_PATH` (default: `/tmp`).
They are deleted when a stream ends, and those that a crash left behind when the server starts. Your own files in this
directory are never touched.
For best performance, use a fast storage device (such as an SSD or tmpfs) for this directory.

In Docker, you can mount a dedicated volume for transcode output:

```yaml
services:
  anystream:
    environment:
      TRANSCODE_PATH: /app/transcode
    volumes:
      - /path/to/fast-storage:/app/transcode
```

The server prepares about two minutes ahead of the player and then pauses FFmpeg. When nothing was requested for a minute,
because playback is paused for example, FFmpeg is stopped and starts again when the player continues.

A stream keeps up to about 1 GB of files, more only when the parts around the current position are larger than that. Seeking
to a part that was removed converts it again. With less than 500 MB of free space, only what is needed next is prepared.
Everything is deleted when the player is closed.

On Windows, only the FFmpeg builds of Jellyfin can be paused. Others are stopped when they are too far ahead.

## Playback State

AnyStream tracks your playback position so you can resume where you left off. After a break of ten minutes, videos and
audiobooks continue 5 seconds earlier, and 10 seconds earlier after a day. Playback state is saved after
60 seconds of viewing. When you finish watching (when the credits start, or at 90% of the media when the server
[doesn't know where they are](#skipping-intros-and-credits)), the playback state is cleared
and the media is marked as watched. TV shows then continue with the next episode,
and [playlists](2-library-management.md#playlists) and [collections](2-library-management.md#collections) with their next
title.

From there on the video goes on in a small player in the corner, next to what is up next: the following episode or title
of the playlist, and everything under "Continue watching". The next one starts 10 seconds after the end. Select the small
player to watch the rest in full size, then nothing starts by itself. Nothing starts by itself while the player is paused or in the background, except when you let phones
[continue in the background](#playing-on-phones-and-tablets). The buttons next to the playback controls skip to the
previous and next episode.

After at least three episodes that started by themselves and two hours without any input, the player asks **Are you still
watching?** at the end instead of starting another one. Choose **Continue** or press play to go on. Every key, touch or
movement of the mouse counts as input, and so do media keys and what you do from another device. In a small window or in the
background the video only pauses. Turn this off for each device in **Settings > Playback** of the web client, or in
**Profile > Playback** of the apps.

When a movie or episode has several [versions](2-library-management.md#versions-and-editions), every file has its own
position. Another version of the same cut continues where you stopped last, for example in 1080p what you started in 4K.
Another edition is cut differently and starts at its own position or at the beginning. The same applies to files whose
length differs by more than 5%, and to files with several episodes. Finishing any version marks the title as watched.

Nothing is stored about playing [extras](2-library-management.md#extras) and what [cinema mode](3-clients-and-mobile.md#cinema-mode)
shows before a movie.

What you watch in a [download](3-clients-and-mobile.md#downloads) without a connection counts the same once the device
reaches the server again. The latest position wins, whichever device it comes from.

## History

AnyStream remembers what you watched for at least 60 seconds, when that was and for how long. Pauses and what you
skipped don't count, and a video that you watch at twice the speed takes half as long. Continuing within 30 minutes,
or changing the quality or a track, adds to the same entry.

Open **Settings > History** in the web client, or **Profile > History** in the apps, to see your history and to remove
single entries or everything. What you have watched stays marked as watched, and playback continues where you left off.
Entries stay when a movie or its file is removed from the library.

**Statistics** above your history sum it up for the last 30 days or for a year: how long you watched, the movies and
episodes that you finished, your top shows, movies and genres, your longest day and streak, and when you watch the most.
A video counts for the day on which you started it, in the time zone of your device, and for each of its genres. What you
remove from your history is gone from your statistics too. Nobody else can open this page.

**Administrators can see what you watch.** Everyone with the **Configure the server** permission sees under
**Settings > Dashboard** what is playing right now, and under **Settings > Activity and history** how much and when every
user watched, and the titles that were watched the most. What you remove from your history also disappears from these statistics, but
[backups](7-maintenance.md#backups) from before still contain it. Other users never see your history.

Music isn't part of it: what you [listen to](2-library-management.md#music_1) is only shown to yourself.

When an administrator [limits what you see](2-library-management.md#limiting-users), your history and your statistics
leave out titles that are hidden, or that are gone from the library.

## Pictures While Seeking

AnyStream creates a small picture for every 10 seconds of a video, which players show while you seek. This happens by
itself in the background, one video after the other and the newest first, as soon as a file was added and analyzed.
A library that existed before can take days.

- Every video is read once completely, which matters when it is on slow or remote storage.
- The pictures of a film need about 5 to 10 MB in the `previews` folder of the data path. They are deleted when the
  film is removed from the library.
- No new video is started while the server transcodes video for a player.
- Replaced files get new pictures. Files that failed are not tried again until they change or you choose
  **Create preview images** in the menu of the movie or episode in the web app.

The same pictures show the chapters of a film: its page has them under **Scenes**, where each one plays from there, and the
players list them under **Chapters** in their options. A file needs at least two chapters, and pages show scenes only once
its pictures exist.

Turn off **Pictures for seeking** in **Settings > Maintenance > All server settings** to stop creating them, existing ones are still used.

## Skipping Intros and Credits

Players offer to skip intros, recaps and credits. The button appears for the first 10 seconds of such a part, and
whenever the controls are visible. When the credits of an episode start, the player shows what is up next instead.

In **Settings > Playback** you choose for each device whether the button is shown, intros and recaps are skipped
automatically, or neither. The player tells when it has skipped something. Go back to watch it after all, it isn't skipped
a second time. Credits are never skipped automatically, as a scene can follow them.

The server knows these parts from:

1. **Chapters** that are named like that, for example `Intro`, `Opening`, `Recap`, `Previously on`, `Credits`, `Ending` or
   `Outro`. Chapters at unusual positions are ignored, like an intro or recap in the second half, and recaps of more than
   five minutes.
2. **Sound**, for the intros and credits of episodes. The server looks for music of at least 15 seconds that an episode
   has in common with two others of its season, so a season needs at least three episodes. When there are several, the one
   that most episodes have is used, without what only a few of them have right before or after it. So a longer version of
   the intro in a few episodes is skipped only in part. Files with the same episode count as one. Intros can be up to two
   minutes long and have to be in the first 40 % and the first 10 minutes of an episode, credits in the last 40 % and the
   last 7 minutes.
3. **Pictures**, for the credits of films: at least a minute of text on a black background in the last fifth and the last
   20 minutes. Text that is only in the lowest third is taken for subtitles.

Episodes and films without a match have no markers, as a wrong one would be worse. This is often the case when the music
changes with every episode, or the credits are shown over or next to a picture. When people still speak while the music of an
intro begins, their words can be skipped with it.

Sound and pictures are analyzed by themselves in the background, one file after the other and the newest first, as soon as
a file was added and matched. This reads only the parts mentioned above and takes a few seconds for each file. It takes turns
with the pictures for seeking and waits while the server transcodes video for a player. Replaced files are analyzed again.
Turn off **Find intros and credits** in **Settings > Maintenance > All server settings** to stop it after the current file, what was already found is
still used.

## Speed and Sleep Timer

The options of the player have a **speed** from half to double, which keeps the pitch of voices. It is kept for the
next episode, everything else starts at the normal speed. Transcoding has to be faster for a higher speed, too. A receiver
that decodes the sound itself only plays at the normal speed.

The **sleep timer** pauses the player after 15 to 60 minutes or at the end of the video, and no other episode starts then.
It keeps running when one episode follows the other, and is gone when you close the player.

## Matching the Refresh Rate

Movies usually have 24 pictures per second, which most displays can't show evenly at 60 Hz. On Android and Android TV,
choose under **Profile > Playback > Match the refresh rate** when the display switches to the frame rate of the video:

- **Only without interruption** is the default. It needs Android 11, and a display that can switch without turning black.
- **Always** also switches when the screen turns black for a moment, as most TVs do. The video starts once the picture is
  back, and the previous refresh rate returns when the player is closed. The resolution stays the same.
- **Off** never switches.

The setting only appears when the display has several refresh rates. Since Android 12 the system has its own setting for
matching the frame rate of content, and the app doesn't do more than it allows. The server has to know the frame rate for
**Always**, so it does nothing with an older server.

## Playing on Phones and Tablets

The Android and iOS apps share the sound with your other apps:

- Starting a video pauses music, and starting music in another app pauses the video.
- Calls and alarms pause the video. It continues afterwards if the app is still open, unless it was
  paused in the meantime, for example by the sleep timer.
- Disconnecting headphones pauses the video.
- The buttons of headphones control the player, and so do the lock screen and the Control Center on iOS. Skipping to
  the next or previous episode works there too.

Choose what happens to a playing video when you leave the app in **Profile > Playback > When leaving the app**:

- **Continue in a small window** is the default on Android 8 and newer and on iPhones. Closing the window or turning off
  the screen pauses the video. On iPhones, text subtitles are not visible in the window while the original file is played.
- **Continue with sound only** also works while the screen is off, with controls in the notifications and on the lock
  screen. The picture returns when you open the app again.
- **Pause** keeps it paused until you start it again.

With the first two the next episode starts as well. With the sound only it starts at once, as nobody could dismiss it.
TVs always pause when you leave the app.

## AirPlay

Choose a TV with the AirPlay button at the top of the player in the iOS app. The TV loads the video from the server
itself, so it has to reach the address that the app is connected to.

The TV also shows text subtitles, in the style that is set on it and with the timing of the file. The app doesn't draw
them meanwhile. They have to be
part of the stream, so a file that was played directly continues as Direct Stream at the same position when you turn on
subtitles. Without subtitles the original file is played. Text subtitles are not visible with profile 5 of Dolby Vision,
and when the video would have to be converted for them but the server can't do that, for example because of its limit.

A [download](3-clients-and-mobile.md#downloads) continues as a stream of the server when the TV has to show text
subtitles. Without a connection to the server the download goes on, and its subtitles stay on the device.

When a file with embedded subtitles is played for the first time, the server has to read it completely. Until it has done
so, the TV can stop for some seconds after seeking or turning on subtitles.

## Active Sessions

Administrators with the **Configure the server** permission can monitor all active playback sessions in real time
in **Settings > Dashboard**, including which users are watching, what they are watching, which method is used and why the
original file isn't played.
