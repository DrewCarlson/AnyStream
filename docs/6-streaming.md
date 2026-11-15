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

- Direct Play and Direct Stream use the full bitrate of the file. Your connection has to be fast enough for it,
  a lower quality can't be chosen yet.
- HDR video is sent unchanged to devices that can play it, also when their screen is not an HDR screen.
- The default audio track of a file is played. If a player can't select that track itself, Direct Stream is used.
- Everyone who may watch a file can also download it while they are playing it.
- Reverse proxies have to forward the `Range` header and WebSocket connections. Most do so by default or have a
  setting for WebSockets.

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

## Active Sessions

Administrators with the **Configure System** permission can monitor all active playback sessions in real time
from the admin panel, including which users are watching, what they are watching, which method is used and why the
original file isn't played.
