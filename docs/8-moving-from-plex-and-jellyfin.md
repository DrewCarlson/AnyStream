# Moving from Plex or Jellyfin

AnyStream can import watch history and more from a Plex or Jellyfin server, so your users don't have to start over:

|                               | Plex: owner              | Plex: other users | Jellyfin                       |
|-------------------------------|--------------------------|-------------------|--------------------------------|
| Watched titles with dates     | Yes                      | Yes               | Yes                            |
| Positions in movies and episodes | Yes                   | No                | Yes                            |
| Movie ratings                 | Yes                      | No                | For watched movies             |
| Watchlist                     | No                       | No                | From favorite movies and shows |
| Movie and episode playlists   | Yes, except smart ones   | No                | Yes                            |

A Plex server only shares the owner's positions, ratings, and playlists. The Plex watchlist is stored on the Plex website, not on
the server.

## Before You Start

1. Add your files to AnyStream and wait until your libraries are scanned. Only titles in AnyStream can be imported. Both
   servers can use the same files, because AnyStream doesn't change them.
2. Create the users, or let them sign up.
3. Get access to the other server. It has to be running during the import.
    - **Plex**: the owner's token. Plex explains how to find it in its article about the authentication token.
    - **Jellyfin**: an API key, which you create in the dashboard under API Keys.

The token gives full access to the other server. AnyStream only uses it for the import and doesn't store it. It's only sent to the
address you enter. Use an address in your own network or one with `https` if you can.

## Import

Only administrators with all permissions can import, and only in the web client:

1. Open **Settings > Backups and import**. Under **Import**, choose the type of server, and enter its address and token.
   Redirects aren't followed, so enter the final address.
2. Match the users of the other server to AnyStream users. Users with the same name are already matched. If several have it,
   choose the right one yourself.
3. Choose **Preview** to see what will be imported and which titles are missing from AnyStream. This doesn't change anything.
4. Choose **Import**. The import continues if you close the page. If you cancel it, everything imported so far stays.

You can import as often as you like, for example after adding more files:

- Nothing is imported twice. Changes that users made in AnyStream since the last import are kept. For example, a title they
  removed from their watchlist doesn't come back.
- If a title was watched on both servers, the more recent one is used.
- Ratings made in AnyStream are kept. Half stars are rounded.

## How Titles Are Matched

A movie or show matches if both servers have the same TMDB or IMDb ID for it. Otherwise, AnyStream compares file names. The
file name must contain the title, or the folders must have the same names too. If the servers have different IDs for a title, only
the folders count, because "Dune.mkv" could be more than one movie. Episodes are matched by season and episode number.

AnyStream never guesses. Everything else is listed as not found. Usually, these titles aren't in an AnyStream library,
or AnyStream matched them to a different title. Fix the match and import again.

Users still only see titles they have access to in AnyStream. Imported data for other titles appears when they get access.
