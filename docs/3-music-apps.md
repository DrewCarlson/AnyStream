# Music Apps

You can use AnyStream with music apps that support the [OpenSubsonic](https://opensubsonic.netlify.app/) API, like Symfonium,
DSub, play:Sub, or Feishin. They play the tracks in your [music libraries](2-library-management.md#music) and use your music
playlists.

## Sign In

1. In the web client, open **Settings > Account** and click **Create a key** under **API keys**. Name it after the app.
   Don't make it read-only, so the app can report what you play and edit playlists.
2. Add a Subsonic or OpenSubsonic server in the app. Use the address you open in the browser, without `/rest`.
3. If the app has an API key field, enter the key there. Otherwise, enter your username, and the key **as the password**. Your
   account password doesn't work.

If the app shows a message about tokens or error 42, turn on plain password login in the app. It's often called **legacy
login** or **force plain-text password**. The server only stores a hash of each key, so it can't verify the tokens these
apps normally send.

!!! warning

    These apps send the key in the address of every request. Outside your home, only use them with HTTPS. Keep in mind that a
    reverse proxy writes addresses to its log. If someone else might have seen the key, revoke it in your account.

The app has the same access to music as you, including your libraries and age limit. To use a
[household profile](3-clients-and-mobile.md#household-profiles), create the key while the profile is active.

## Supported Features

- Browsing artists, albums, and genres, album lists like recently added and most played, random songs, and search
- Similar songs, which match **Play mix**
- Covers, synced lyrics, and track loudness (ReplayGain)
- Playing and downloading the original file
- Transcoded tracks if you choose a format or limit the bitrate in the app: MP3, AAC, or Opus at up to 320 kbit/s. The
  [bandwidth limits](6-streaming.md) of the server and your account apply too, but not to downloads.
- Creating, editing, and deleting music playlists. A track can only be in a playlist once.
- What you play counts toward **played recently** and **played most** once the app reports it

Favorites and ratings for music, podcasts, radio stations, shares, and browsing by folder aren't supported. Tracks played
in these apps don't appear in the active streams, and don't count toward a user's stream limit.

## For Developers

The API is at `/rest` and responds with XML, or with JSON for `f=json`. It supports Subsonic version 1.16.1 and the extensions
`apiKeyAuthentication`, `formPost`, `songLyrics`, and `transcodeOffset`. These methods are supported:

`ping`, `getLicense`, `getOpenSubsonicExtensions`, `tokenInfo`, `getUser`, `getMusicFolders`, `getGenres`, `getArtists`,
`getArtist`, `getAlbum`, `getSong`, `getAlbumList2`, `getRandomSongs`, `getSimilarSongs2`, `getStarred2` (always empty),
`search3`, `stream`, `download`, `getCoverArt`, `getLyricsBySongId`, `scrobble`, `getPlaylists`, `getPlaylist`,
`createPlaylist`, `updatePlaylist`, and `deletePlaylist`.

A login with a token (`t` and `s`) fails with error 42. All other methods return status 404. A read-only key gets error 50 for
`scrobble` and for playlist changes.
