# API Keys and Webhooks

Other programs can use the server with an API key, and the server can tell them what happens with webhooks.

## API Keys

With a key, a script or a home automation uses the server for you, without your password.

1. In the web client, open **Settings > Account** and click **Create a key** below **API keys**.
2. Name the program that it is for. Choose whether it can only read, and when it expires.
3. Copy the key. It can't be shown again, the server only stores a hash of it.

The list shows when each key was used, and **Revoke** ends it at once. The apps show the list too, in
**Profile > Account**, once you have a key.

Send the key as a bearer token, or as the header `as-api-key` if something in front of the server uses the token itself.
This returns what is on your home screen:

```shell
curl -H "Authorization: Bearer ask_0123…" https://media.example.com/api/home
```

- A key does what its user can do, and sees the same titles. When you create it, it gets the permissions you have at
  that moment. If you lose some of them, are disabled or deleted, that applies to the key at once. It never gets more.
  The key of a profile also stops when the user who manages the profile can't watch anymore.
- A key that can only read is refused with the status 403 when it would change something, including starting a scan.
- No key can create or revoke keys, manage users, invites, profiles or devices, switch profiles, download for offline
  use, change passwords or two-step login, connect Trakt, Last.fm or ListenBrainz, approve a new device, import from another server, change the settings of
  the server, or manage backups, webhooks and plugins. That needs a signed in device.
- Keys can't be used for the WebSockets, so not to play something or to get notifications. Use webhooks for those.
  [Music apps](3-music-apps.md) are the exception, they play and download music with a key.
- [Reading apps](3-clients-and-mobile.md#reading-apps) use a key as the password of the book catalog.
- A key in the address of a request is ignored, as addresses end up in logs. Only [music apps](3-music-apps.md) need it there.
- A key never needs a code of [two-step login](3-clients-and-mobile.md#two-step-login).
- A new password doesn't end your keys, and neither does two-step login. Revoke them yourself if somebody else could know
  them.

### All Requests

The [API reference](10-api-reference.md) lists everything that can be done. Your server describes its own version of the
API at `/api/openapi.json`, which is also linked below the API keys in the settings.

### Changing Several Titles

`POST /api/media/bulk` does the same with up to 500 titles:

```shell
curl -H "Authorization: Bearer ask_0123…" -H "Content-Type: application/json" \
  -d '{"action": "WATCHED", "ids": ["69549ffac2a4b51d3e8f99e2", "6954a1f0c2a4b51d3e8f9a01"]}' \
  https://media.example.com/api/media/bulk
```

- `action` is `WATCHED`, `UNWATCHED`, `ADD_TO_WATCHLIST`, `REMOVE_FROM_WATCHLIST`, `ADD_TO_PLAYLIST`, `ADD_TO_COLLECTION`
  or `REFRESH_METADATA`. The last two need the permission to manage libraries.
- `target` is the ID of the playlist or collection. The status is 404 if there is none.
- The answer has the number of titles that are `changed`, and the IDs that were `notFound` or have `failed`. Titles are
  also not found if you can't see them, or if the action doesn't fit to them, like music in a playlist. `failed` doesn't stop
  the others.

!!! note

    The API is the one of the clients, and can change with a new version of the server.

## Webhooks

A webhook is an address that the server sends a message to when something happens. Those with the permission "Configure
the server" add them in **Settings > Integrations**.

| Event                            | Sent when                                                                                       |
|----------------------------------|-------------------------------------------------------------------------------------------------|
| `playback.started`               | Something was played for a few seconds.                                                         |
| `playback.paused`                | The user paused it. Apps from before this version don't tell, so it takes 15 seconds with them. |
| `playback.resumed`               | It continues.                                                                                   |
| `playback.stopped`               | The player was closed, or went to another title.                                                |
| `playback.watched`               | The player was closed at the credits or later, so the title is marked as watched.               |
| `titles.added`                   | Movies or episodes can be played for the first time. All titles of a scan are sent together.    |
| `user.new_device`                | A user signed in on a device or browser where they weren't signed in.                           |
| `job.failed`                     | A scan, the backup or other work of the server failed. The same task is sent again once it worked in between. |

Music and extras such as trailers are not told.

[Plugins](9-plugins.md) can get the same events without a web address.

Playing and scanning never wait for webhooks. That's why messages arrive some seconds later, and new titles up to a
minute after the scan. A scan that takes longer than 15 minutes sends several messages.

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
| `version`  | Changes when a field is removed or means something else. Ignore fields that you don't know.                  |
| `id`       | The same when a message is sent again, for example because your answer got lost.                             |
| `time`     | When the message was created.                                                                                |
| `user`     | Who plays something or signed in, with the ID and the display name.                                          |
| `playback` | The position and the length. Its `id` is the same from the start to the end.                                 |
| `title`    | What is played. `type` is `MOVIE` or `TV_EPISODE`, movies don't have the last three fields.                  |
| `titles`   | New titles, each like `title`. At most 50, `count` tells how many there are.                                 |
| `device`   | The `name` of the new device and its `client`, such as `Android` or `Web`.                                   |
| `jobs`     | What failed, with its `kind`, `name`, `library` and `problem`. At most 50, `count` tells how many there are. |

Fields without a value are left out.

!!! warning

    Webhooks get the names of users and what they play, and the names of all titles. This includes titles that some
    users aren't allowed to see. The `name` and `problem` of a job can contain paths on the server. Nothing else is
    sent, in particular no passwords, network addresses or sessions.

### Check the Signature

When you add a webhook, its secret is shown once. With it, the receiver can check that a message is from your server:

- `AnyStream-Timestamp` is the time of sending in seconds since 1970.
- `AnyStream-Signature` is `sha256=` and the HMAC-SHA256 of the timestamp, a dot and the body, in hexadecimal.

In Python:

```python
import hashlib, hmac, time

def is_valid(secret: str, headers, body: bytes) -> bool:
    timestamp = headers["AnyStream-Timestamp"]
    expected = hmac.new(secret.encode(), timestamp.encode() + b"." + body, hashlib.sha256).hexdigest()
    # Old messages could be sent again by somebody else.
    is_new = abs(time.time() - int(timestamp)) < 300
    return is_new and hmac.compare_digest("sha256=" + expected, headers["AnyStream-Signature"])
```

If you lose the secret, delete the webhook and add it again.

### When a Message Doesn't Arrive

Every status from 200 to 299 within 10 seconds is a success, and the server never reads or shows the content of the answer.
Otherwise it tries again after 5 seconds, and once more after 30 seconds. Meanwhile, later messages to the same address
wait, so they arrive in their order. Redirects are not followed, enter the final address.

**Settings > Integrations** shows the last result, and **Test** sends a message at once. A webhook is turned off when 10
messages in a row didn't arrive. **Turn on** starts it again.

What happens while the server doesn't run isn't sent later, and neither are messages that were still waiting when it
was stopped.

Addresses must start with `http://` or `https://`, and can be in your own network. That is why only those who may
configure the server can add them.
