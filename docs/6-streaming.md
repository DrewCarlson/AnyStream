# Streaming and Transcoding

AnyStream plays the original file whenever your device can. Everything else is delivered with
[HLS (HTTP Live Streaming)](https://en.wikipedia.org/wiki/HTTP_Live_Streaming), and only the parts your device
can't play are transcoded.

## How It Works

When you start playing media, the player tells the server exactly what it can play: combinations of container,
codec, profile, level, resolution, frame rate, HDR format and audio channels. The server compares this with the
file and uses the first method that fits:

1. **Direct Play** -- The original file is sent unchanged, in full quality. This uses almost no server resources.
2. **Direct Stream** -- The video and audio are kept but repackaged as HLS, for example because a browser can't
   open the file's container.
3. **Partial Transcode** -- Either the video or the audio is transcoded, the other one is kept.
4. **Full Transcode** -- Both are transcoded, to H.264 video and stereo AAC audio.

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

## Quality

Media plays in its original quality unless you choose less in the options of the player. The choice is a maximum:
smaller files still play unchanged, and nothing is made larger. It is remembered on the device you chose it on, so
your phone can use less than your TV. In the web app it can also be set in **Settings > Playback**.

A lower quality is always transcoded, which needs more from the server than the original. HDR video that has to be
converted for a device is delivered in 1080p, unless you choose 4K.

## Audio and Subtitles

Choose another audio track or subtitles with the subtitle button in the player. Your choice is remembered for the
movie or the whole show. For everything else, set your languages in **Settings > Playback** of the web app: which
audio you prefer, and whether subtitles are shown never, only for foreign parts, when the audio is in another
language, or always.

These subtitles can be shown:

- **Embedded** text subtitles, such as SubRip, ASS and the text format of MP4 files.
- **Files** next to the video or in a `Subs` or `Subtitles` folder there, such as `Movie.en.srt`, `Movie.en.forced.srt` or
  `Subs/English.srt`. SRT, ASS, SSA and WebVTT files are supported.

ASS subtitles are shown with simplified styles. Text subtitles are not visible in picture-in-picture or with AirPlay.

Embedded text subtitles are extracted when they are first needed and kept in the `subtitles` folder of the data path.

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

Configure the FFmpeg location with the `FFMPEG_PATH` environment variable or the `app.ffmpeg_path` config option
if AnyStream cannot find it automatically.

## Hardware Encoding

Video is encoded by the graphics hardware when FFmpeg and the server support it, which is much faster than the
processor. AnyStream tests what works when it starts and lists it in the log as `Available video encoders`. When the
hardware fails or is busy, the processor takes over.

| Hardware | Encoder | Requirements |
|---|---|---|
| NVIDIA | NVENC | The NVIDIA driver, in Docker also the NVIDIA Container Toolkit |
| Intel | Quick Sync or VAAPI | Access to `/dev/dri` |
| AMD | VAAPI on Linux, AMF on Windows | On Linux access to `/dev/dri` |
| Apple | VideoToolbox | None, not available in Docker |

When something in the table doesn't work, the log tells why at the start.

See [Docker](installation/docker.md#hardware-encoding) for how to give a container access. Set the environment variable
`HARDWARE_ENCODING` to `false` to only use the processor, or `hardware_encoding` below `transcoding` in the
configuration file, which wins when both are set.

## Transcode Path

Temporary transcode output files are written to the directory specified by `TRANSCODE_PATH` (default: `/tmp`).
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

## Playback State

AnyStream tracks your playback position so you can resume where you left off. Playback state is saved after
60 seconds of viewing. When you finish watching (90% or more of the media), the playback state is cleared
and the media is marked as watched. TV shows then continue with the next episode.

Near the end of an episode the player offers the next one that has a file, and starts it 10 seconds after the end
unless you dismiss it. Nothing starts by itself while the player is paused or in the background. The buttons next to
the playback controls skip to the previous and next episode.

## Active Sessions

Administrators with the **Configure System** permission can monitor all active playback sessions in real time
from the admin panel, including which users are watching, what they are watching, which method is used and why the
original file isn't played.
