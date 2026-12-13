# Configure Server

_Is your server running? See [Installation > Getting Started](getting-started.md) first._

When the server has started without errors, the web client will be available
at [localhost:8888](http://localhost:8888) or whatever port you've specified.

## Create an Admin User

After starting a new AnyStream instance, the first user signup does not require an invitation code and will be granted
global permissions.

!!! danger

    It is important to register an admin user immediately after starting AnyStream for the first time.
    If left incomplete, unauthorized users may be able to modify system files via AnyStream.

## Config File

AnyStream supports configuration through a YAML config file in addition to environment variables.
The config file path is set with the `CONFIG_PATH` environment variable.

Supported file extensions: `.yml` or `.yaml`.

If the specified config file does not exist, AnyStream will create one with default values on startup.

!!! example "Example YAML config (`anystream.yml`)"

    ```yaml
    port: 8888
    host: 0.0.0.0
    base_url: https://stream.example.com
    database_url: /path/to/anystream/data/anystream.db

    web:
      enable: true
      path: /path/to/web/client

    paths:
      data_path: /path/to/anystream/data
      transcode_path: /tmp
      ffmpeg_path: /usr/bin

    qbittorrent:
      url: http://localhost:9090
      user: admin
      password: adminadmin

    libraries:
      tv:
        directories:
          - /media/TV
      movies:
        directories:
          - /media/Movies
      music:
        directories:
          - /media/Music
      audiobooks:
        directories:
          - /media/Audiobooks
      books:
        directories:
          - /media/Books

    oidc:
      enable: false
      provider:
        name: my-provider
        endpoint: https://auth.example.com
        client_id: anystream
        client_secret: your-secret
    ```

Values set in the YAML file take precedence over environment variables. Environment variables only act as
defaults when the matching field is **absent** from the config file. The mapping between environment variables
and YAML keys is:

| Environment variable | YAML key             |
|----------------------|----------------------|
| `PORT`               | `port`               |
| `HOST`               | `host`               |
| `BASE_URL`           | `base_url`           |
| `DATABASE_URL`       | `database_url`       |
| `WEB_PATH`           | `web.path`           |
| `DATA_PATH`          | `paths.data_path`    |
| `TRANSCODE_PATH`     | `paths.transcode_path` |
| `FFMPEG_PATH`        | `paths.ffmpeg_path`  |
| `HARDWARE_ENCODING`  | `transcoding.hardware_encoding` |
| `EFFICIENT_CODECS`   | `transcoding.efficient_codecs` |
| `TRUSTED_PROXIES`    | `network.trusted_proxies` |
| `QBT_URL`            | `qbittorrent.url`    |
| `QBT_USER`           | `qbittorrent.user`   |
| `QBT_PASSWORD`       | `qbittorrent.password` |

The variables for qBittorrent only count together, when the file has no `qbittorrent` section.

The files that older versions created contain `base_url`, `web`, `paths`, `database_url` and `qbittorrent`, some also `port`
and `host`. Remove what you want to set with environment variables.

## Importing Media

Importing your media files starts by adding a directory to a Library.

Before adding a library directory, ensure your media files follow the guidelines in
[File and Directory Naming](../2-library-management.md#file-and-directory-naming).

1. Navigate to Settings > Libraries
2. Click the pencil ("Manage folders") next to the desired library
3. Click "Add folder"
4. Select or type the folder path and click "Add this folder". With Docker this is the path inside the container, such as
   `/app/media/Movies`.

That's it! All the media files will be scanned and metadata will be downloaded.
You can navigate to the home page to see your library populate in real time.

### Pre-configuring Library Directories

Library directories can also be set in the config file, which is useful for Docker deployments
where the media paths are known ahead of time. See the `libraries` section in the config file example above.

Directories configured this way are added on startup when their library doesn't contain them yet. One that you remove in
the web client is added again with the next start, until you remove it from the file too.

## Inviting Users

Create a link that allows a single person to create an account with the permissions you choose:

1. Navigate to Settings > Account & users.
2. Select the permissions of the new user under "Invites", then click "Create invite".
3. Click "Copy link" and send the link to the person. It can be used once and expires after 7 days.

Invites that were created before they had an expiry stay valid until they are used or deleted. The update deletes those
for new administrators when AnyStream doesn't have their creator as an administrator any more, or only knew it from the
groups of an OIDC provider.

The available permissions are:

| Permission           | Description                                                                                   |
|----------------------|-----------------------------------------------------------------------------------------------|
| Administrator        | Everything below, manage users, and create and restore backups.                               |
| Watch                | Browse and stream media from the library.                                                     |
| Manage libraries     | Add, remove, and scan library directories.                                                    |
| Manage downloads     | View, add, pause, resume, and delete torrents in qBittorrent.                                 |
| Configure the server | Access admin settings, view active sessions, statistics of all users, health, tasks and logs. |

## Managing Users

Administrators find all users with their last login in Settings > Account & users. Open a user to:

- **Change the permissions.**
- **Set a new password**, for users who forgot theirs.
- **Disable** the user, who keeps their history but can't sign in until you enable them again.
- **Delete** the user with everything they have watched.

Each of these changes signs the user out on all devices and stops what they are playing. The unused invites of an
administrator are deleted when you disable them or take the administrator permission away.

You can also limit what a user [sees](../2-library-management.md#limiting-users) and [streams](../6-streaming.md#limit-users),
without signing them out.

You can't do this to your own account, so you don't lock yourself out by accident. The last administrator who can sign in
always stays one: if you are the only administrator and forget your password, nobody can reset it for you. Consider a
second administrator account.

For users who sign in with a provider, see [OIDC Authentication](../5-oidc-authentication.md#managing-users).

## Protection Against Guessed Passwords

Wrong passwords are counted for the address they come from:

| Limit for                                                               | Wrong passwords | Then another one every |
|-------------------------------------------------------------------------|-----------------|------------------------|
| One user from one address                                               | 10              | minute                 |
| All users together from one public address                              | 50              | 10 seconds             |
| One user through one [proxy](#reverse-proxy), without `TRUSTED_PROXIES` | 50              | 20 seconds             |

The right password resets the first limit, but it has to wait too once a limit is reached. IPv6 addresses with the same
first 64 bits count as one. Private and loopback addresses (`127.0.0.0/8`, `10.0.0.0/8`, `172.16.0.0/12`,
`192.168.0.0/16`, `::1` and `fc00::/7`) and those of trusted proxies have no limit for all users together, because
everyone can appear with the same one. Changing your own password has its own limit of 10 wrong passwords, and so have
the codes of [two-step login](../3-clients-and-mobile.md#two-step-login) for each user. The
counts start again when the server restarts.

Without `TRUSTED_PROXIES` or `network.trusted_proxies`, every computer with a private address is believed to be a proxy
and can invent the addresses it sends. The last limit is for that. It counts for each computer that sends addresses, by
its whole IPv6 address, and no longer applies once you list your proxies.

This can't prevent everything:

- Someone who shares your address and knows your username can keep you from signing in, by entering wrong passwords for
  it. Everyone shares one when your proxy doesn't send `X-Forwarded-For`, or when visitors appear with the address of
  Docker. Devices that are already signed in aren't affected.
- Behind a proxy with a public or Tailscale address that you didn't list, all visitors also share the limit for all users
  together.
- Someone with many addresses gets 10 attempts with each of them.
- Without `TRUSTED_PROXIES`, someone with five addresses can keep a user from signing in through your proxy, whatever
  address the user has. A computer at home with a private IPv6 address can change it and guess without a limit.
- With `TRUSTED_PROXIES`, the computers you list can invent addresses and guess without a limit, so only list your
  proxies and not the whole network.
- From a private address, one password can be tried for any number of users.

So set `TRUSTED_PROXIES` when the server can be reached from the internet, and use long passwords that you don't use
anywhere else.

## Finding the Server in the Local Network

The server announces itself with mDNS (DNS-SD, the service type is `_anystream._tcp`), so the Android, Android TV, iOS and
desktop apps [list it](../3-clients-and-mobile.md#finding-your-server) and nobody has to type its address.

In the system settings (`/admin/settings` in the web client) under **network** you can change **Name in the local
network**, or turn **Announce in the local network** off. Both take effect after a few seconds.

Everyone in the network can read the announcement. It contains the name, the port, the version of the server, a random
number that changes with every start, and `BASE_URL` if you have set it. The apps try the `BASE_URL` first and then the
local addresses.

When the apps don't find the server:

- The app and the server have to be in the same network. Guest networks, VLANs and some mesh routers separate devices, and
  a VPN on the phone can hide the local network.
- A firewall on the computer of the server has to allow UDP port 5353 beside the port of the server.
- In Docker the server needs the [network of the host](docker.md#finding-the-server).
- A server with `HOST` set to one address is only announced there, and not at all with `127.0.0.1`.
- The log of the server says at which addresses it is announced.

Typing the address always works.

## Reverse Proxy

When running AnyStream behind a reverse proxy (e.g. Nginx, Caddy, Traefik), set the `BASE_URL` environment variable
or config option to your public URL so that redirects and OIDC callbacks work correctly. If it isn't set, AnyStream uses
the `X-Forwarded-Proto`, `X-Forwarded-Host` and `X-Forwarded-Port` headers of the proxy.

Let the proxy send `X-Forwarded-For` too. Otherwise all visitors share the address of the proxy, and anyone who knows
your username can keep you from signing in by entering wrong passwords for it. Caddy and Traefik do this by default,
Nginx needs:

```nginx
proxy_set_header Host $host;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;

proxy_http_version 1.1;
proxy_set_header Upgrade $http_upgrade;
proxy_set_header Connection $connection_upgrade;
proxy_read_timeout 1h;
client_max_body_size 25m;
```

and in the `http` block:

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    '' close;
}
```

Every proxy has to forward WebSockets, or nothing can be played and pairing codes don't appear. Caddy and Traefik do. The
body size allows [your own pictures](../2-library-management.md#editing-titles) with up to 20 MB.

`$remote_addr` replaces an address that the visitor sent. Use `$proxy_add_x_forwarded_for` instead only when there is another proxy
in front of Nginx.

These headers are only believed when they come from a trusted proxy. By default these are all private addresses, which
covers a proxy on the same computer, in a container or in your home network. Earlier versions believed every address.
When the headers of another address are ignored, the server logs a warning with this address. The standard `Forwarded`
header is not supported.

The address also decides whether somebody is [at home](../6-streaming.md#outside-the-home) and may use more bandwidth.

Set `TRUSTED_PROXIES` to a comma separated list of addresses and networks when:

- your proxy has a public address,
- your proxy reaches the server over Tailscale or another network that uses `100.64.0.0/10`, preferably with only the
  address of the proxy, or
- you want to trust nobody else in your network, for example `172.18.0.2` or `10.0.0.0/24`.

Set it to `127.0.0.1` when there is no proxy but the server can be reached from the internet. This matters most with
Docker, where visitors can appear with a private address and could otherwise invent their address. They still
[share the limit](#protection-against-guessed-passwords) for wrong passwords of each user then.

In the config file it is a list:

```yaml
network:
  trusted_proxies:
    - 172.18.0.2
```
