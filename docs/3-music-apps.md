# Music Apps

Besides its own apps, AnyStream works with music apps that are made for Subsonic, Navidrome or other servers with the
[OpenSubsonic](https://opensubsonic.netlify.app/) API, like Symfonium, DSub, play:Sub or Feishin. They play the tracks of
your [music libraries](2-library-management.md#music) and use your music playlists.

## Signing In

1. In the web client, open **Settings > Account** and click **Create a key** below **API keys**. Name it after the app, and
   let it change things, so that the app can report what you hear and edit playlists.
2. Add a server for Subsonic or OpenSubsonic in the app, with the address that you open in the browser, without `/rest`.
3. If the app has a field for an API key, enter the key there. Otherwise enter your user name, and the key **as the
   password**. The password of your account doesn't work.

If the app shows a message about tokens or the error 42, turn on the login with a plain password. It is often
called **legacy login** or **force plain-text password**. The server only stores a hash of each key, which isn't enough to
check the tokens that apps send otherwise.

!!! warning

    These apps send the key in the address of each request. Only use them with HTTPS outside your home, and keep in mind
    that a reverse proxy writes addresses into its log. Revoke the key in your account if somebody could have seen it.

The app sees the same music as you, with the libraries and the age limit of your account. For a
[household profile](3-clients-and-mobile.md#household-profiles), create the key while you use the profile.

## What Works

- Browsing artists, albums and genres, album lists like recently added or most played, random songs, and the search
- Similar songs, which are the same as in **Play mix**
- Covers, lyrics with their times, and the loudness of tracks (ReplayGain)
- Playing the original file and downloading it
- Converted tracks, when you choose a format or limit the bitrate in the app: MP3, AAC or Opus with up to 320 kbit/s. The
  [bandwidth limits](6-streaming.md) of the server and of your account apply too, but not to downloads.
- Music playlists: create, change and delete them. A track is in a playlist only once.
- What you hear is added to **played recently** and **played most**, as soon as the app reports it

Favorites and ratings of music, podcasts, radio stations, shares and the older way to browse by folders aren't supported.
Tracks that are played this way aren't listed under the active streams, and don't count as one of the
streams that an administrator can allow for each user.

## For Developers

The API is at `/rest`, and answers with XML or with JSON for `f=json`. Next to version 1.16.1 of Subsonic it has the
extensions `apiKeyAuthentication`, `formPost`, `songLyrics` and `transcodeOffset`. These methods are supported:

`ping`, `getLicense`, `getOpenSubsonicExtensions`, `tokenInfo`, `getUser`, `getMusicFolders`, `getGenres`, `getArtists`,
`getArtist`, `getAlbum`, `getSong`, `getAlbumList2`, `getRandomSongs`, `getSimilarSongs2`, `getStarred2` (always empty),
`search3`, `stream`, `download`, `getCoverArt`, `getLyricsBySongId`, `scrobble`, `getPlaylists`, `getPlaylist`,
`createPlaylist`, `updatePlaylist` and `deletePlaylist`.

A login with a token (`t` and `s`) is refused with the error 42, and all other methods have the status 404. A key that
can only read gets the error 50 for `scrobble` and for changes of playlists.
