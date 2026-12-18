# Moving from Plex or Jellyfin

AnyStream can take over what everybody did on a Plex or Jellyfin server, so that nobody starts from zero:

|                                       | Plex: the owner     | Plex: other users | Jellyfin                        |
|---------------------------------------|---------------------|-------------------|---------------------------------|
| What was watched, and when            | yes                 | yes               | yes                             |
| Positions in movies and episodes      | yes                 | no                | yes                             |
| Ratings of movies                     | yes                 | no                | of movies that were watched     |
| Watchlist                             | no                  | no                | from favorite movies and shows  |
| Playlists with movies and episodes    | yes, no smart ones  | no                | yes                             |

A Plex server only tells the owner's positions, ratings and playlists. The Plex watchlist isn't on the server, but on the
website of Plex.

## Before You Start

1. Add your files to AnyStream and wait until the libraries are scanned. Only titles that AnyStream knows can be
   imported. The files of both servers can be the same ones, AnyStream doesn't change them.
2. Create the users, or let them sign up.
3. Get access to the other server, which has to run during the import:
    - **Plex**: the token of the owner. Plex explains how to find it in its article about the authentication token.
    - **Jellyfin**: an API key, created in the dashboard under API Keys.

The token can do everything on the other server. AnyStream uses it only for the import and doesn't store it. It is sent
only to the address that you enter. Prefer an address in your own network, or one with `https`.

## Import

Only administrators with all permissions can import, on the website:

1. Open Settings > Integrations > Import from Plex or Jellyfin, choose the kind of server, and enter its address and the token. Redirects are not followed,
   so enter the final address.
2. Assign the users of the other server to users of AnyStream. Those with the same name are assigned already.
3. Choose **Preview** to see what would be imported and which titles AnyStream doesn't have. Nothing is changed.
4. Choose **Import**. It continues when you close the page. When you cancel it, what was imported until then stays.

You can import as often as you like, for example after you added more files:

- Nothing is imported twice. What somebody changed in AnyStream since the last import, like a title that they
  removed from their watchlist, doesn't come back.
- When a title was watched in both, the newer one wins.
- A rating that somebody gave in AnyStream stays. Half stars are rounded.

## How Titles Are Found

A movie or show is the same one when both servers know it by the same TMDB or IMDb id. Otherwise a file with the same
name decides, if its name contains the title or if its folders have the same names, too. When both servers know
different ids for it, only the same folders count, as "Dune.mkv" can be more than one movie. Episodes are found by
the number of their season and their own number.

AnyStream never guesses. Everything else is listed as not found, and most of the time it is a title that isn't in
a library of AnyStream, or one that AnyStream has under another name. Correct it there and import again.

Everybody still sees only what they may see in AnyStream. What was imported for other titles shows up when they are
allowed to see them.
