# Household Profiles

A profile is a row in `user` with `household_id`, the id of the user who manages it, and `AuthSource.MANAGED`. It has no
password and only `ViewCollection`. Its username is its id, which is longer than a login accepts. Everything that belongs
to a user therefore works for profiles without a change, and deleting the user who manages them deletes them too.

An account that was added has `joined_household_id` instead. It isn't managed: `household_id` stays null, so its
permissions, limits, API keys and viewing time are its own, and nothing that belongs to managed profiles applies to it. Use
`isMember` for everybody in a household, and `isInHousehold` for the user and the profiles they manage. When the household
is deleted, the account only leaves it.

A PIN only lets others watch as the account: its session gets no more permissions than a profile, because managing the
server needs the password. Such a session is borrowed, see `HouseholdService.isBorrowed`. It can't create API keys, calendar
links or connections to other services, which would still work after the account has left. Check this in every route that
gives lasting access. It can't change the PIN, sign out other devices or take the account out of the household either. Leaving raises `login_version`, so that a switch at the same moment is refused.

`POST /api/household/accounts` checks the password and code with `UserService.checkLogin`, so its attempts count like
those of a login. Every account needs a PIN, which is asked before a code is used up.

**Requests to join**

Users can also ask others to join, see `HouseholdRequestService`. A row in `household_request` is open until the asked user
answers, it is withdrawn, or it is older than 14 days. Only the asked user can accept it, and `HouseholdRequestDao.accept` checks everything
again in the transaction that adds the account. The password way and a request share `addToHousehold`, which ends the other open
requests. Only `user.joined_household_id` and a missing PIN change, so the account keeps everything of its own.

- Only users who have signed in by themselves can use the routes: no profiles, no added accounts on a device of the
  household, and no API keys.
- Nobody may learn why somebody isn't found or doesn't answer. Unknown, disabled, hidden, and blocking users all
  give the same answer, and a request that was blocked still looks as if it's waiting. Keep this in mind for new answers.
- A search returns only the ID, username, display name, and color. It is limited by `LoginThrottle.startUserSearch`, and
  `ServerSettings.FindUsers` turns it off or asks for the full username.
- `Notification.HouseholdRequestsChanged` only tells that something is new, and only goes to clients that connect with
  `household=1`. The client then loads the requests, and `ShownNews` remembers which it has shown.

**Switching**

`POST /api/household/switch` ends the session of the request and creates another one in the same transaction, so a token
can only be replaced once. The next token is in the body, as the session header of the answer still has the one before.

The session of a profile keeps the permissions with which the user signed in (`UserSession.ownerPermissions`). Switching
back returns these, never more. `UserSession.ownerId` tells who that was. An added account only gets to the household in a
session that has it, not where it signed in itself. Ending the sessions of a user, for example after a new password, also
ends those of everybody else on their devices: use `isSessionOf` in such queries.

Users need a PIN before they create a profile or switch, otherwise they couldn't get back. The requests answer with 412
without one. `ownerPin` sets it together with the new profile. A PIN that others need can't be removed.

**Clients**

Nothing of the user before may be shown to or sent for the next one:

- `SessionManager` stores the token, user and permissions as one value, and `replace` changes them in one step. An answer
  to a request with an older token doesn't change the session.
- The old token is already unknown to the server before the next one arrives. `SessionManager.replacing` keeps other
  requests, also those of other tabs, from signing the user out during that time.
- Key everything that is remembered outside of a screen by the id of the user, not by whether somebody is signed in. Store
  the id beside what is cached on the device, like the libraries and the launcher row of Android TV.
- The web client loads the page again, also in the other tabs.

**Older apps**

They decode `AuthSource` strictly, so `MANAGED` is never sent. `GET /api/users/admin` has `INTERNAL` and `managedBy`.

**Viewing time**

`viewing_limit` has the limits of a managed profile as JSON, `viewing_time` what it watched on each day in the time zone of
the limits, and what was added for that day. It is apart from the history, which users can delete. What was played offline
is the only part that is read from the history.

- `ViewingTimes` answers what is left today. `StreamServiceQueries.fetchLimits` asks it before every stream, so TVs with
  DLNA are limited, too.
- `ViewingTimeMonitor` looks at all players every 5 seconds, adds the time once for each profile where at least one plays,
  and ends their sessions with a message that the players show.
- The socket of a player gets `viewingMinutesLeft` when it changes. Older clients ignore it.
- `GET` and `PUT /api/household/profiles/{userId}/viewing-time` read and change the limits, `POST .../viewing-time/extra`
  adds time for today. Only the user who manages the profile can use them.
