# Configure Server

_Is your server running? See [Installation > Getting Started](getting-started.md) first._

Once the server has started without errors, the web client is available at [localhost:8888](http://localhost:8888), or at the
port you've chosen.

## Create an Admin User

The first user who signs up on a new server doesn't need an invite and gets all permissions.

!!! danger

    Create your administrator account immediately after you start AnyStream for the first time.
    Until then, anyone who can reach the server can take it over and access its files.

## Config File

You can configure AnyStream with a YAML file in addition to environment variables.
Set its path with the `CONFIG_PATH` environment variable.

Supported file extensions: `.yml` or `.yaml`.

If the file doesn't exist, AnyStream creates one with default values when it starts.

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

Values in the YAML file override environment variables. An environment variable is only used if its field is **missing** from
the config file. Environment variables correspond to these YAML keys:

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

The qBittorrent variables only work together, and only if the file has no `qbittorrent` section. AnyStream copies them to its
settings once. After that, change them under **Settings > Downloads**. See
[Connecting qBittorrent](../4-connecting-qbittorrent.md).

Files created by older versions contain `base_url`, `web`, `paths`, `database_url`, and `qbittorrent`, and some also
`port` and `host`. Remove anything you want to set with environment variables.

## Importing Media

To import your media, add a folder to a library.

Before you start, make sure your files follow the guidelines in
[File and Directory Naming](../2-library-management.md#file-and-directory-naming).

1. Open **Settings > Libraries**.
2. Open the library.
3. Choose **Add folder**.
4. Select or enter the folder path and choose **Use this folder**. With Docker, this is the path inside the container, such as
   `/app/media/Movies`.

AnyStream then scans your files and downloads their metadata. Titles appear on the home screen as they're added.

### Pre-configuring Library Directories

You can also set library folders in the config file, which is useful for Docker deployments where you know the paths in
advance. See the `libraries` section in the example above.

These folders are added when the server starts if their library doesn't contain them yet. If you remove one in the settings,
it stays removed, even if it's still in the file. To use it again, add it in **Settings > Libraries**.

## Inviting Users

Create a link that lets others create an account with the permissions you choose:

1. Open **Settings > Users** and choose **Invite someone**.
2. Choose the permissions, libraries, and age limit.
3. Choose for how many accounts the link can be used and when it expires, then choose **Create invite**. By default, it
   works once and expires after 7 days. A name helps you to tell several invites apart.
4. Copy or share the link.

An invite can be for several accounts or without a limit, and never expire. Everyone who has such a link can create an
account, so only share it with people you trust. Invites that allow more than **Watch** are always for one account and
expire after at most 30 days.

Open an invite in the list to see its link and who joined with it, or to end it. Accounts that were created with it stay.
Used and expired invites are under **Past invites**.

Invites created before expiration was added stay valid until they're used or deleted. The update deletes invites for new
administrators if their creator is no longer an administrator, or was only one through the groups of an OIDC provider.

These permissions are available:

| Permission           | Description                                                                                   |
|----------------------|-----------------------------------------------------------------------------------------------|
| Administrator        | Everything below, manage users, see their statistics, and create and restore backups.         |
| Watch                | Browse and stream media from the library, and [request titles](../4-requests.md).             |
| Manage libraries     | Add, remove, and scan library folders.                                                        |
| Manage downloads     | View, add, pause, resume, and remove downloads in qBittorrent and SABnzbd, including their files, and approve requests. |
| Configure the server | Access server settings and download clients, active streams, health, tasks, and logs. |

## Managing Users

Administrators can see all users and when they last signed in under **Settings > Users**. Open a user to:

- **Change their permissions.**
- **Set a new password** if they forgot theirs.
- **Disable** them. They keep their history, but can't sign in until you enable them again.
- **Delete** them along with everything they've watched.

Each of these changes signs the user out on all devices and stops playback. If you disable an administrator or remove their
administrator permission, their invites are deleted.

You can also limit what a user [has access to](../2-library-management.md#limiting-users) and
[streams](../6-streaming.md#limit-users) without signing them out.

You can't make these changes to your own account, so you don't lock yourself out by accident. There's always at least
one administrator who can sign in. If you're the only administrator and forget your password, other users can't reset it
for you, so consider creating a second administrator account.

For users who sign in with a provider, see [OIDC Authentication](../5-oidc-authentication.md#managing-users).

## Protection Against Guessed Passwords

AnyStream counts wrong passwords for the address they come from:

| Limit for                                                               | Wrong passwords | Then one more every    |
|-------------------------------------------------------------------------|-----------------|------------------------|
| One user from one address                                               | 10              | minute                 |
| All users together from one public address                              | 50              | 10 seconds             |
| One user through one [proxy](#reverse-proxy), without `TRUSTED_PROXIES` | 50              | 20 seconds             |

The correct password resets the first limit, but once a limit is reached, it has to wait too. IPv6 addresses with the same
first 64 bits count as one. Private and loopback addresses (`127.0.0.0/8`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`,
`::1`, and `fc00::/7`) and those of trusted proxies have no limit for all users together, because all visitors can appear
with the same one. Changing your own password has a separate limit of 10 wrong passwords, as do the
[two-step login](../3-clients-and-mobile.md#two-step-login) codes of each user. Restarting the server resets the counts.

Without `TRUSTED_PROXIES` or `network.trusted_proxies`, AnyStream trusts every computer with a private address as a
proxy, so these computers can fake the addresses they send. The last limit protects against that. It applies to each
computer that sends addresses, by its full IPv6 address, and no longer applies once you list your proxies.

This can't prevent everything:

- Someone who shares your address and knows your username can keep you from signing in by entering wrong passwords for
  it. Everyone shares an address if your proxy doesn't send `X-Forwarded-For`, or if visitors appear with Docker's
  address. Devices that are already signed in aren't affected.
- If your proxy has a public or Tailscale address that you didn't list, all visitors also share the limit for all users
  together.
- Someone with many addresses gets 10 attempts with each of them.
- Without `TRUSTED_PROXIES`, someone with five addresses can keep a user from signing in through your proxy, regardless
  of the user's address. A computer at home with a private IPv6 address can change it and guess without a limit.
- With `TRUSTED_PROXIES`, the computers you list can fake addresses and guess without a limit, so only list your proxies and not
  the entire network.
- From a private address, someone can try one password for any number of users.

If your server can be reached from the internet, set `TRUSTED_PROXIES`, and use long passwords that you don't use anywhere else.

## Finding the Server in the Local Network

The server announces itself with mDNS (DNS-SD with the service type `_anystream._tcp`), so the Android, Android TV, iOS,
and desktop apps can [list it](../3-clients-and-mobile.md#finding-your-server) and you don't have to enter its address.

In **Settings > Network**, you can change the **Server name** or turn off **Local network
discovery**. Changes take effect after a few seconds.

Everyone on the network can read the announcement. It contains the server's name, port, and version, a random number that changes
each time the server starts, and `BASE_URL` if you've set it. The apps try `BASE_URL` first and then the local addresses.

If the apps don't find the server:

- Make sure the app and the server are on the same network. Guest networks, VLANs, and some mesh routers separate
  devices, and a VPN on your phone can hide the local network.
- Allow UDP port 5353 in the server's firewall, in addition to the server's port.
- With Docker, use the [host network](docker.md#finding-the-server).
- If `HOST` is set to a specific address, the server is only announced there. With `127.0.0.1`, it isn't announced at all.
- Check the server log, which lists the addresses where the server is announced.

You can always enter the address manually.

## Reverse Proxy

If you run AnyStream behind a reverse proxy (e.g. Nginx, Caddy, Traefik), set the `BASE_URL` environment variable or
config option to your public URL so that redirects and OIDC callbacks work correctly. If it isn't set, AnyStream uses
the proxy's `X-Forwarded-Proto`, `X-Forwarded-Host`, and `X-Forwarded-Port` headers.

The proxy should also send `X-Forwarded-For`. Otherwise, all visitors share the proxy's address, and anyone who knows
your username can keep you from signing in by entering wrong passwords for it. Caddy and Traefik do this by default.
Nginx needs:

```nginx
proxy_set_header Host $host;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;

proxy_http_version 1.1;
proxy_set_header Upgrade $http_upgrade;
proxy_set_header Connection $connection_upgrade;
proxy_read_timeout 1h;
client_max_body_size 45m;
```

and in the `http` block:

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    '' close;
}
```

Every proxy has to forward WebSockets. Otherwise, media doesn't play and pairing codes don't appear. Caddy and Traefik do this by
default. The body size allows you to upload [your own artwork](../2-library-management.md#editing-titles) up to 20 MB, and
NZB files up to 32 MB.

`$remote_addr` replaces any address sent by the visitor. Only use `$proxy_add_x_forwarded_for` instead if there's
another proxy in front of Nginx.

AnyStream only accepts these headers from trusted proxies. By default, these are all private addresses, which covers a
proxy on the same computer, in a container, or in your home network. Earlier versions trusted every address. If the
server ignores headers from an address, it logs a warning with that address. The standard `Forwarded` header isn't
supported.

The address also determines whether a user is [at home](../6-streaming.md#away-from-home) and can use more bandwidth.

Set `TRUSTED_PROXIES` to a comma-separated list of addresses and networks if:

- your proxy has a public address.
- your proxy reaches the server over Tailscale or another network that uses `100.64.0.0/10`. Preferably, only list the proxy's
  address.
- you don't want to trust other devices in your network. For example, use `172.18.0.2` or `10.0.0.0/24`.

If the server can be reached from the internet without a proxy, set it to `127.0.0.1`. This matters most with Docker,
where visitors can appear with a private address and could otherwise fake their address. They still [share the
limit](#protection-against-guessed-passwords) for wrong passwords of each user.

In the config file, it's a list:

```yaml
network:
  trusted_proxies:
    - 172.18.0.2
```
