# Server Settings

Everything about a setting of the server is declared once in `ServerSettings`: its key, name, help, type, unit, limits,
default, and how it is stored. The API, the checks, the code that reads it, and older apps all use this declaration.

## Add a setting

1. Declare it in `ServerSettings` in `server/db-models`. It needs no migration, the server creates the row when it starts.
2. Add it to a group in `SettingsLayout` in `server/application`. A test fails when it is missing there.
3. Read it with `SettingsDao.get(ServerSettings.Name)`. That is the default when the stored text can't be read.

- **Keys** never change, as they are in the databases of users.
- **Units** belong to the field, not to its name. Clients get seconds, GB or Mbps, whatever is stored.
- **A value with a meaning gets a name**, for example `No limit` for 0. It is allowed outside of the limits, too.
- **Restart**: set `needsRestart` when the value is only read at the start. Better apply it at once.
- What depends on the present state of the server, like the list of graphics cards, is in `SettingFacts`.

The pages, groups and their order are only in `SettingsLayout`. Those of the users themselves are in
`PersonalSettingPages`, as clients also need them without a server. A group has fields or the name of a screen that
clients draw themselves. Keep the ids when something is moved or renamed.

A group can also have:

- **`permissions`**: one of them is enough to see it. A page without a visible group isn't sent at all.
- **`isAdvanced`**: clients show it under "Advanced" at the end of the page.
- **`shownIf`**: it depends on the value of another setting.
- **`saveTogether`**: its fields are one form, for example the login of a service. `testAction` is the test for it.

## API

| Request | |
|---|---|
| `GET /api/settings/pages` | Pages, texts and limits. It has an ETag, clients can keep it. |
| `GET /api/settings/values` | Values of what the user may see. Clients shouldn't store them. |
| `PUT /api/settings/values` | Saves all changes or none. 422 says what is wrong, 409 that somebody else changed it. |
| `POST /api/settings/actions/{id}` | Tests a form with values that don't have to be saved. |

Secrets are never sent, only whether there is one. Connections to `/api/ws/notifications?settings=1` get
`settings.changed` after each change.

`GET /api/settings`, `PUT /api/settings/{key}` and `POST /api/settings/{key}/reset` are for older apps. They use the text
that is stored. Recorded answers in `old-settings.txt` make sure that they stay the same.

## Clients

`client.settings.state` has the pages, which are kept on the device, and the values, which are only in memory. It loads
them again after changes, also those of others. `SettingsPresenter` in `client/presentation` makes rows of them for all
clients: with conditions, choices, checks, texts, search, saving and undo. The screens only draw its `SettingsModel`.

- **Numbers** are written and read with the separators of the device, see `NumberStyle`. A point and a comma both work.
- **Screens** and settings of the device are given to the presenter as `SettingSlots`. Settings of the device can be
  described with the same `SettingField`, and get the same rows and search. The server never receives them.
- **Newer servers** can have types, screens and units that a client doesn't know. It shows the text of the value, or a link
  to the web client.
- **Forms of clients**, for example for a user, use `SettingFormPresenter` with a list of `FormField`. This is a
  `SettingField` with what only a client knows, like the keyboard and a check. They get the same rows, checks and
  errors, and are saved and tested as a whole.
- **Secrets**: what somebody enters is only in the presenter until it is saved.

`AllSettingsPresenter` puts everything together that a client adds. There may only be one, as it keeps the search and
what is typed while any page is open. `SettingsPlatform` says what the device can do, for example whether the display
can change its refresh rate.

### Lists

What users have several of, like libraries, users, webhooks and backups, is a `ThingKind`. It has its path in addresses,
its page and the name of its screen on that page. A `ThingsPresenter` makes a `ThingsModel` for each kind: the list, the
open one, the steps for a new one, and questions like "Delete …?".

With `isOneForm`, as on the web, all fields of a thing are one form, and a new one has a single step. The apps get rows that
each open a few fields, and one step after the other. Add a kind to `ThingKind`, write its presenter in
`settings/things`, bind it with `@ThingKindKey`, and give it an icon in the `SettingIcons.kt` of web and apps. The screens don't
need any other changes.

### Overview

The pages below **Overview**, like Activity, Files and Storage, are in `OverviewPage`, with their titles and paths. They
show what the server does and aren't described by the server.
