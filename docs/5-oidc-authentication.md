# OIDC Authentication

AnyStream supports [OpenID Connect (OIDC)](https://openid.net/developers/how-connect-works/) for single sign-on (SSO)
authentication. This allows users to log in using an external identity provider such as
[Authentik](https://goauthentik.io/), [Keycloak](https://www.keycloak.org/),
[Authelia](https://www.authelia.com/), or any OIDC-compliant provider.

## Configuration

OIDC is configured in the [YAML config file](installation/configure-server.md#config-file) under the `oidc` section:

```yaml
oidc:
  enable: true
  provider:
    name: my-provider
    endpoint: https://auth.example.com
    client_id: anystream
    client_secret: your-client-secret
    admin_group: anystream-admin
    viewer_group: anystream-viewer
    groups_field: groups
    username_fields:
      - preferred_username
      - username
    scopes:
      - openid
      - profile
      - email
      - groups
```

### Provider Settings

| Setting           | Default                                    | Description                                                                                                                                                           |
|-------------------|--------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `name`            | (required)                                 | A name for this provider, used internally for routing.                                                                                                                |
| `endpoint`        | (required)                                 | The base URL of your OIDC provider. AnyStream uses [discovery](https://openid.net/specs/openid-connect-discovery-1_0.html) to find all other endpoints automatically. |
| `client_id`       | (required)                                 | The OAuth2 client ID registered with your provider.                                                                                                                   |
| `client_secret`   | (required)                                 | The OAuth2 client secret.                                                                                                                                             |
| `admin_group`     | `anystream-admin`                          | The group name that grants admin (Global) permissions.                                                                                                                |
| `viewer_group`    | `anystream-viewer`                         | The group name that grants viewer (ViewCollection) permissions.                                                                                                       |
| `groups_field`    | `groups`                                   | The claim field in the OIDC user info response that contains group membership.                                                                                        |
| `username_fields` | `["preferred_username", "username"]`       | A list of claim fields to try (in order) to determine the username.                                                                                                   |
| `scopes`          | `["openid", "profile", "email", "groups"]` | The OAuth2 scopes to request from the provider.                                                                                                                       |
| `link_by_username` | `false` | Link existing password accounts to the provider account with the same username. See [How It Works](#how-it-works). |

## Setting Up Your Provider

### General Steps

1. Create a new OAuth2/OIDC client application in your identity provider.
2. Set the **redirect URI** to: `https://your-anystream-url/api/users/oidc/callback`
3. Ensure the client is configured to include group membership in the user info response or ID token.
4. Create the groups referenced by `admin_group` and `viewer_group` in your provider and assign users to them.
5. Copy the client ID and secret into your AnyStream config.

### Base URL Requirement

When using OIDC, you must set `BASE_URL` in your AnyStream configuration (or ensure proper forwarded headers
are being passed) so that the callback URL is generated correctly. Include the scheme, e.g. `https://stream.example.com`.
The web client can only complete a login when it is opened from this address.

A login has to end in the browser where it started. Every login therefore continues at this address, also when an app uses
another one of the server, so it must be reachable from the devices where people sign in.

## How It Works

When OIDC is enabled, a provider-based login option appears on the AnyStream login screen alongside the
standard username/password login.

- **New users**: When a user logs in via OIDC for the first time, an AnyStream account is created automatically.
  Permissions are assigned based on the user's group membership in the identity provider.
- **Returning users**: The account is recognized by the provider's issuer and subject (`sub`), so it stays the same
  when the username changes at the provider. Group membership is checked on every login. If it changed, the
  account's permissions are updated and its other sessions are ended.
- **Existing password accounts**: Logging in is denied if an account with the same username was created with a
  password. Set `link_by_username` to `true` to link such accounts on their first OIDC login instead. Only do this if
  users cannot choose their own username at the provider, otherwise they could take over someone else's account.
  Linked accounts get the permissions of their groups when they log in with the provider, and the stored ones when they
  log in with their password. Once an administrator saved them in AnyStream, these are used for both.

AnyStream asks for no [two-step login](3-clients-and-mobile.md#two-step-login) code after a login with the provider, use
the second factor of the provider for these. Linked accounts can use it for logins with their password.

New users get their provider's username (determined by `username_fields`), which must have 4 to 64 characters.

### Protection of the Login

A login ends with an address that carries a code. The mobile apps use `anystream://auth/callback` for it, which another
app on the device could claim too. The app that starts a login therefore keeps a random secret and only sends its SHA-256
to the server, like [PKCE](https://datatracker.ietf.org/doc/html/rfc7636) does. The server exchanges the code for a session
only together with the secret, and each code can only be tried once within a minute. The web and desktop clients do the same.

Apps from before this protection can still log in, but their codes aren't protected, so update them. This doesn't weaken
newer apps: the server remembers how each login started, and never accepts a code without the secret that belongs to it.

AnyStream also uses PKCE with the method `S256` for its own requests to the provider. There is nothing to configure in
AnyStream, and you can require PKCE for the client in your provider.

## Troubleshooting

When a login fails, the app shows why. The log of the server in **Settings > Maintenance** has the details that aren't shown to users.

| Message | What to check |
|---------|---------------|
| Your identity provider isn't available | The server couldn't reach `endpoint`, or the provider refused the login. Check `endpoint`, `client_id`, `client_secret`, `scopes` and the redirect URI. |
| Your account can't use this server | The user is in neither `admin_group` nor `viewer_group`, or the provider doesn't send the groups in `groups_field`. |
| An administrator has to sign in to this server first | The first user of a new server must be in `admin_group`. |
| This server already has another account with your username | An account with a password has this username, see `link_by_username`. |
| Your username must have 4 to 64 characters | None of the `username_fields` has a name that can be used. |
| Your account is disabled | Enable it in **Settings > Users**. |
| The sign-in has expired | A login has to be finished within ten minutes, in the browser where it started. Check that `BASE_URL` is the address in the browser. |
| The sign-in was cancelled | The user cancelled at the provider, or the provider doesn't allow them to use AnyStream. |
| Couldn't open a browser to sign in | The device has no browser. Sign in with a QR code instead. |

Apps from before these messages, and logins that the server doesn't know any more, show a page in the browser instead.

## Managing Users

Accounts that only sign in with the provider get their permissions and password there, so AnyStream doesn't let you
change them. You can still disable them in Settings > Users, which signs them out and denies further logins.

For linked accounts, Settings > Users shows the permissions for the password, and tells when the groups decide
about logins with the provider. Save the permissions, also unchanged, to use them for both.

Removing a user from their groups at the provider takes effect at their next login. A former administrator also loses
their unused invites then. Disable them in AnyStream to end their sessions at once.
