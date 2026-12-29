# Content Access

Administrators can limit the libraries and the age rating that a user sees. `ContentAccess` describes these limits, and
every query that returns something of a library for a user takes it as a parameter without a default.

**Getting it**

- In an authenticated route: `contentAccess(userAccessDao)`
- With a session, for example in a websocket: `userAccessDao.findAccess(session)`
- For work of the server itself, like scans: `ContentAccess.All`

Read it for each request instead of keeping it, so that a change applies at once. Users with the permission to manage
libraries or the server get `ContentAccess.All`. For a household profile, `findAccess` combines its limits with those of
the user who manages it (`user.household_id`), while `fetchLimits` returns only its own, for changing them. After a change for that user, also call `endForbiddenSessions` for their
profiles.

**Filtering a query**

`ContentAccessConditions.kt` has one condition for each of the two tables:

- `access.allowsTitle()` for queries of `METADATA`. The rating of a show also applies to its seasons and episodes.
- `access.allowsFile()` for queries of `MEDIA_LINK`. Titles can have files in several libraries, so filter the files of
  a visible title too.

Add them to the query, not to its result, otherwise limits, totals and pages are wrong. Answer with `404` for something
that is hidden, as if it didn't exist.

An album is allowed when `allowsTitle()` is true and it has a file that `allowsFile()` allows, an artist when one of the
albums is. See `MusicDao`. An audiobook is allowed like an album, see `AudiobookDao`. The number of books in a series only
counts those that are allowed, see `BookDao`.

Podcasts have no library and no rating, but can be marked as explicit. `ContentAccess.allowsPodcast()` decides about them,
and users only see those that they have subscribed to, see `PodcastDao`.

**Rules**

- Tables with own content of users, like positions and playlists, keep it while a title is hidden. Filter it when it is
  read. The history also outlives titles; limited users don't see those that are gone, because nothing tells their
  rating or library anymore. The same applies to the problems that a user has reported, while those who manage
  libraries see all of them.
- `user_list.kind` keeps playlists of videos and of music apart. Both have their own DAO and routes, which don't find a
  playlist of the other kind, because older apps would open tracks in the video player.
- `user_list_share` lets others see a playlist, or change its titles. `UserPlaylists` checks this, and filters the titles by the
  access of whoever asks, never by that of the owner. Change a playlist inside of `PlaylistNotifier.announce`, which tells
  everybody who sees it. Users outside of the household are only found by their exact username, so that nobody can list users.
- Searching users for a household has its own rules, see [household profiles](household-profiles.md). It also finds parts
  of names, unless an administrator has chosen something else.
- `music_listen` is only for its user. No route shows it to administrators, unlike `playback_history`. The same applies to
  `scrobble` and `scrobble_account`.
- `media_request` can be about titles that the server doesn't have, so their rating comes from the metadata provider, see
  `RequestLookup`. A title above the limit gets the same answer as one that doesn't exist. The answers for the user who asked never
  tell what else is going on: releases, sites, clients, libraries, or that others asked for the same. Only `RequestToReview` does.
- Collections belong to nobody. Users only see the part that is visible to them, and not even the name of a collection
  without such a part.
- `StreamService.startPlayback` checks the access, and `endForbiddenSessions` ends what is playing after a change. The
  addresses of a stream only work as long as its session.
- Only users with the permission to manage the collection can edit titles, in `MediaEditRoutes`. A changed rating can hide a
  title from others, so the route ends what they play with `StreamService.endForbiddenSessions()`.
- Images are loaded by players and browsers that can't send a header, so `/api/image` accepts the session as a cookie as
  well. Its name ends with the port, because all servers on a host share their cookies. Without a session,
  `findCommonAccess` only allows what no limited user is barred from. Household profiles don't count there, because every
  user can limit their own. Apps that are old enough to need it don't know profiles.
- API keys see what their user can see, as `authenticate` accepts both. Use `authenticate(DEVICE_ONLY)` for routes that
  give or change access, and `authenticateChange` for a `GET` that changes something, which read only keys must not do.
  Changing a setting of the server counts as access too, as some let TVs or a network in without a login. Whatever keeps
  working without the session must also be refused when `HouseholdService.isBorrowed` is true, see
  [household profiles](household-profiles.md).
- `/api/calendar/{token}.ics` replaces the login with a secret in the address, as calendar apps can't send a header. It only
  returns upcoming episodes, with `findCurrentAccess` of its user at the time of the request.
- `/api/calendar` only has titles that are in a library, monitored, or requested by the user themselves. Whatever else the server
  knows, like a title that somebody has looked up or that another user has requested, isn't shown to anybody there.
- Webhooks get the names of all titles, also of hidden ones. Only those who may configure the server can add them.
- TVs without an app can't sign in. `/api/dlna` uses the access of the user in the settings, and only answers the home
  network.
- [Plugins](plugins.md) see everything. Only administrators can turn them on.
- `metadata.min_age` is derived from the rating and its country by `findMinimumAge`. All ages are updated at startup, so
  changing the table there is enough.

`ContentAccessIntegrationTest` calls every `GET` route as a limited user and looks for hidden ids. New routes are
included automatically. Add new kinds of content to its `addContent`.
