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
The web client can only complete a login if you open it from this address.

A login must end in the browser where it started, so every login continues at this address, even if an app uses another
address of the server. Make sure the devices where people sign in can reach it.

## How It Works

When OIDC is enabled, a provider-based login option appears on the AnyStream login screen alongside the
standard username/password login.

- **New users**: When a user logs in via OIDC for the first time, an AnyStream account is created automatically.
  Permissions are assigned based on the user's group membership in the identity provider.
- **Returning users**: The account is recognized by the provider's issuer and subject (`sub`), so it stays the same
  if the username changes at the provider. Group membership is checked on every login. If it changed, the
  account's permissions are updated and its other sessions are ended.
- **Existing password accounts**: Logging in is denied if an account with the same username was created with a
  password. Set `link_by_username` to `true` to link such accounts on their first OIDC login instead. Only do this if
  users cannot choose their own username at the provider, otherwise they could take over someone else's account.
  Linked accounts use the permissions of their groups when they log in with the provider, and their stored permissions when
  they log in with their password. If an administrator saves permissions in AnyStream, those are used for both. To keep the
  ones that are shown, choose **Always use these permissions** on the page of the user.

AnyStream doesn't ask for a [two-step login](3-clients-and-mobile.md#two-step-login) code after a login with the provider. Use
your provider's second factor instead. Linked accounts can use two-step login when they sign in with their password.

New users get their provider's username (determined by `username_fields`), which must have 4 to 64 characters.

### Login Security

A login ends with an address that contains a code. The mobile apps use `anystream://auth/callback`, which another app on the
device could also claim. To prevent misuse, the app that starts a login keeps a random secret and only sends its SHA-256 hash to
the server, like [PKCE](https://datatracker.ietf.org/doc/html/rfc7636) does. The server only exchanges the code for a session
if it gets the secret too, and each code works once within a minute. The web and desktop clients do the same.

Older apps without this protection can still log in, but their codes aren't protected, so update them. This doesn't affect
newer apps. The server remembers how each login started, and never accepts a code without its secret.

AnyStream also uses PKCE with the `S256` method for its own requests to the provider. You don't need to configure anything in
AnyStream, and you can require PKCE for the client in your provider.

## Troubleshooting

If a login fails, the app shows the reason. The server log in **Settings > Overview > Health and log** has more details.

| Message | What to check |
|---------|---------------|
| Your identity provider isn't available | The server couldn't reach `endpoint`, or the provider refused the login. Check `endpoint`, `client_id`, `client_secret`, `scopes` and the redirect URI. |
| Your account can't use this server | The user isn't in `admin_group` or `viewer_group`, or the provider doesn't send the groups in `groups_field`. |
| An administrator needs to sign in to this server first | The first user of a new server must be in `admin_group`. |
| This server already has another account with your username | A password account already has this username. See `link_by_username`. |
| Your username must be 4 to 64 characters long | None of the `username_fields` contains a valid username. |
| Your account is disabled | Enable it in **Settings > Users**. |
| Your sign-in expired | You have to finish a login within ten minutes, in the browser where it started. Check that `BASE_URL` is the address in the browser. |
| Sign-in was canceled | The user canceled at the provider, or the provider doesn't allow them to use AnyStream. |
| Couldn't open a browser to sign in | The device has no browser. Sign in with a QR code instead. |

Older apps and expired logins show a page in the browser instead.

## Managing Users

The provider manages the permissions and passwords of accounts that only sign in there, so you can't change them in
AnyStream. You can still disable these accounts in **Settings > Users**, which signs them out and blocks new logins.

For linked accounts, **Settings > Users** shows the permissions used for password logins, and notes if groups determine the
permissions for provider logins. To use the same permissions for both, save them, even without changes.

If you remove a user from a group at the provider, the change takes effect the next time they log in there. Former
administrators also lose their invites then. To end a user's sessions right away, disable the account in AnyStream.

Linked accounts keep the permissions they have in AnyStream, even without a group at the provider. They can still log in with
their password, and administrators in AnyStream keep their sessions and invites. To remove their access, disable the account
or change its permissions in **Settings > Users**.
