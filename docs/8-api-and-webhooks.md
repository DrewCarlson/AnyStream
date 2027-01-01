# API Keys and Webhooks

Other programs can use your server with an API key. With webhooks, your server can notify other programs when something happens.

## API Keys

An API key lets a script or home automation system use the server on your behalf, without your password.

1. Open **Settings > Account** and choose **Create API key**.
2. Name the key after the program that will use it. Choose whether it's read-only and when it expires.
3. Copy the key. You can't see it again, because the server only stores a hash of it.

The list shows when each key was last used. **Revoke API key** in its menu disables a key immediately.

Send the key as a bearer token, or in the `as-api-key` header if a proxy in front of the server uses the bearer token itself.
This request returns your home screen:

```shell
curl -H "Authorization: Bearer ask_0123…" https://media.example.com/api/home
```

- A key has the same access as its user. It gets the permissions you have when you create it, and never gains more. If you lose
  permissions, or your account is disabled or deleted, the key is affected immediately. The key of a managed profile also stops
  working if the user who manages the profile can no longer watch.
- You can't create a key after switching to an [added account](3-clients-and-mobile.md#household-profiles) with its PIN.
- A read-only key gets status 403 for any request that would change something, including starting a scan.
- API keys can't create or revoke keys, manage users, invites, profiles, or devices, switch profiles, save titles for
  offline use, change passwords or two-step login, connect Trakt, Last.fm, or ListenBrainz, approve a new device, import
  from another server, change server settings, or manage backups, webhooks, and plugins. These actions require a
  signed-in device.
- API keys don't work with WebSockets, so they can't be used to play media or receive live notifications. Use webhooks for
  notifications. [Music apps](3-music-apps.md) are the exception. They can play and download music with a key.
- [Reading apps](3-clients-and-mobile.md#reading-apps) use a key as the password for the book catalog.
- A key in the address of a request is ignored, because addresses end up in logs. Only [music apps](3-music-apps.md) can send it
  that way.
- A key never needs a [two-step login](3-clients-and-mobile.md#two-step-login) code.
- Changing your password or turning on two-step login doesn't revoke your keys. Revoke them yourself if someone else might
  know them.

### All Requests

The [API reference](10-api-reference.md) lists all requests. Your server describes its own version of the API at
`/api/openapi.json`. The web client links to it in **Settings > Account**, below your API keys.

### Changing Multiple Titles

`POST /api/media/bulk` applies an action to up to 500 titles:

```shell
curl -H "Authorization: Bearer ask_0123…" -H "Content-Type: application/json" \
  -d '{"action": "WATCHED", "ids": ["69549ffac2a4b51d3e8f99e2", "6954a1f0c2a4b51d3e8f9a01"]}' \
  https://media.example.com/api/media/bulk
```

- `action` is `WATCHED`, `UNWATCHED`, `ADD_TO_WATCHLIST`, `REMOVE_FROM_WATCHLIST`, `ADD_TO_PLAYLIST`, `ADD_TO_COLLECTION`
  or `REFRESH_METADATA`. The last two require the permission to manage libraries.
- `target` is the ID of the playlist or collection. The status is 404 if it doesn't exist.
- The response contains the number of `changed` titles, and the IDs that were `notFound` or `failed`. Titles are also not found if
  you can't see them or if the action doesn't apply to them, like music in a video playlist. The action continues if some titles
  fail.

!!! note

    The AnyStream apps use the same API. It can change between server versions.

## Webhooks

A webhook is an address the server sends a message to when something happens. Users with the "Configure the server" permission
can add webhooks in **Settings > Integrations**.

| Event                 | Sent when                                                                                                       |
|-----------------------|-----------------------------------------------------------------------------------------------------------------|
| `playback.started`    | A title has been playing for a few seconds.                                                                     |
| `playback.paused`     | The user pauses. With older apps, this takes 15 seconds.                                                        |
| `playback.resumed`    | Playback continues.                                                                                             |
| `playback.stopped`    | The user closes the player or plays another title.                                                              |
| `playback.watched`    | The user closes the player during the credits or later, so the title is marked as watched.                      |
| `titles.added`        | Movies or episodes become available for the first time. All titles from a scan are sent together.               |
| `user.new_device`     | A user signs in on a new device or browser.                                                                     |
| `job.failed`          | A scan, backup, or other job fails. A repeated failure of the same task is only sent after the task has succeeded in between. |
| `download.started`    | A download is added.                                                                                            |
| `download.imported`   | The files of a download are in the library.                                                                     |
| `download.needs_attention` | A download can't continue without someone's help.                                                          |
| `download.failed`     | A download fails for good.                                                                                      |
| `releases.suggested`  | Releases were found for wanted movies and wait for someone to choose. Sent once a day at most.                   |
| `request.created`     | A user requests a title that someone has to approve. The title can be one that isn't in the library yet.         |

Webhooks aren't sent for music or for extras such as trailers. Programs on live TV channels from your library send the same
events, except `playback.watched`, because they aren't marked as watched.

[Plugins](9-plugins.md) can receive the same events without a web address.

Playback and scans never wait for webhooks, so messages arrive a few seconds later. New titles arrive up to a minute after the
scan. A scan that takes longer than 15 minutes sends several messages.

### Messages

The server sends a `POST` with JSON like this:

```json
{
  "event": "playback.started",
  "version": 1,
  "id": "6954a1f0c2a4b51d3e8f9a01",
  "time": "2026-01-01T20:15:03.120Z",
  "user": { "id": "6954a0b1c2a4b51d3e8f99f0", "name": "Lea" },
  "playback": { "id": "6954a1edc2a4b51d3e8f99ff", "positionSeconds": 4, "runtimeSeconds": 2520 },
  "title": {
    "id": "69549ffac2a4b51d3e8f99e2",
    "type": "TV_EPISODE",
    "name": "Pilot",
    "show": "The Show",
    "season": 1,
    "episode": 1
  }
}
```

| Field      | Content                                                                                                      |
|------------|--------------------------------------------------------------------------------------------------------------|
| `event`    | One of the events above, or `test`.                                                                          |
| `version`  | Changes when a field is removed or its meaning changes. Ignore unknown fields.                               |
| `id`       | Stays the same if a message is sent again, for example because your response got lost.                       |
| `time`     | When the message was created.                                                                                |
| `user`     | The ID and display name of the user who played something or signed in.                                       |
| `playback` | The position and duration. The `id` stays the same from start to finish.                                     |
| `title`    | The title being played. `type` is `MOVIE` or `TV_EPISODE`. For downloads, it can also be `TV_SHOW`. Movies don't have the last three fields. |
| `titles`   | New titles, each like `title`. Contains up to 50 titles, and `count` is the total.                           |
| `device`   | The `name` of the new device and its `client`, such as `Android` or `Web`.                                   |
| `jobs`     | Failed jobs with their `kind`, `name`, `library`, and `problem`. Contains up to 50 jobs, and `count` is the total. |
| `download` | The `id` and `name` of a download, its `library`, and the `reason` if it failed or needs attention, such as `NO_VIDEO`. The movie or show is in `title`. |

Fields without a value are left out.

!!! warning

    Webhooks receive the names of users, what they play, and the names of all titles, including titles that some users can't
    access. The `name` and `problem` of a job can contain paths on the server. The `name` of a
    download is the name of its release. Nothing else is sent. Messages never contain passwords, network addresses, links of
    downloads, or sessions.

### Check the Signature

When you add a webhook, its secret is shown once. The receiver can use it to verify that a message is from your server:

- `AnyStream-Timestamp` is the time the message was sent, in seconds since 1970.
- `AnyStream-Signature` is `sha256=` followed by the HMAC-SHA256 of the timestamp, a dot, and the body, in hexadecimal.

In Python:

```python
import hashlib, hmac, time

def is_valid(secret: str, headers, body: bytes) -> bool:
    timestamp = headers["AnyStream-Timestamp"]
    expected = hmac.new(secret.encode(), timestamp.encode() + b"." + body, hashlib.sha256).hexdigest()
    # Reject old messages that someone else could be replaying.
    is_new = abs(time.time() - int(timestamp)) < 300
    return is_new and hmac.compare_digest("sha256=" + expected, headers["AnyStream-Signature"])
```

If you lose the secret, delete the webhook and add it again.

### If a Message Doesn't Arrive

Any status from 200 to 299 within 10 seconds counts as a success. The server never reads or shows the content of the response.
If delivery fails, the server tries again after 5 seconds and once more after 30 seconds. Later messages to the same address wait,
so they arrive in order. Redirects aren't followed, so enter the final address.

**Settings > Integrations** shows the last result, and **Send a test** sends a message right away. The server turns a
webhook off after 10 undelivered messages in a row. **Turn on** starts it again.

Events that happen while the server is stopped aren't sent later. Messages that are still waiting when the server stops are lost.

Addresses must start with `http://` or `https://`, and can be in your own network. That's why only users who can configure the
server can add webhooks.
