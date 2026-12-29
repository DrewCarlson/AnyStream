# Web Design

The web client has one scale for space, corners, text, surfaces, colors and motion, and one component for everything that
appears on more than one page. Use them instead of new values and markup.

## Tokens

The tokens are CSS variables in `client/web/src/jsMain/resources/scss/_tokens.scss`.

| Token                                                           | Use                                                       |
|-----------------------------------------------------------------|-----------------------------------------------------------|
| `--as-space-4`, `8`, `12`, `16`, `24`, `32`, `48`               | Padding, margins and gaps                                 |
| `--as-page-margin`                                              | Left and right of a page: 40, 24 and 16 px on phones      |
| `--as-card-inset`                                               | Padding of cards. Rows of them start at the margin minus this |
| `--as-radius-small`, `medium`, `large`, `full`                  | Controls and posters, menus, dialogs, chips               |
| `--as-text-title`, `section`, `item`, `detail`, `smallest`      | Sizes of text, nothing is smaller than `smallest` (12 px) |
| `--as-color-text`, `text-secondary`, `text-disabled`            | Colors of text                                            |
| `--as-color-accent`, `accent-quiet`                             | The primary action, progress and the selected place       |
| `--as-color-danger`, `--as-color-focus`                         | What deletes, the outline of the focus                    |
| `--as-surface`, `surface-hover`, `surface-active`               | Lighter than what is behind them                          |
| `--as-surface-solid`, `--as-border`, `--as-shadow`              | Menus and dialogs that cover content                      |
| `--as-control-size`                                             | Buttons and fields: 40 px, 44 px on touch screens         |
| `--as-motion-fast`, `--as-motion-slow`                          | Duration and easing of a transition                       |
| `--as-topbar-height`                                            | The bar above every page, set in `_shell.scss`            |

Only animate `opacity`, `transform` and colors. `_tokens.scss` turns every animation off for people who want reduced motion,
so a component doesn't need a rule for it.

## Components

Their styles are in `_components.scss`. The composables are in `anystream.components`, and those of settings in
`anystream.screens.settings`.

**Headers**

```kotlin
PageHeader(title: String, count: String? = null, hasBackButton: Boolean = false, actions: (@Composable () -> Unit)? = null)
SectionHeader(title: String, url: String? = null, titleId: String? = null, trailing: @Composable () -> Unit = {})
MediaShelf(title, items, key, url: String? = null) { item -> … }
```

`PageHeader` brings its own margins and is the only `h1` of a page. A section with a `url` shows a chevron on hover and
focus and leads to the full list. `goBack(router)` is what the back button does.

Every page has a heading, if possible while it still loads. It is the title of the browser tab, unless something plays,
and gets the focus when the page is opened, so that screen readers say where you are. That is done once for all pages in
`PageNavigation.kt`, where the "Skip to content" link is too. A field with `autoFocus()` keeps the focus. Media that
plays sets `BrowserTitle.playing`, nothing else changes the title of the document.

**Buttons and menus**

```kotlin
IconButton(icon, label, isActive = false, isEnabled = true, tooltipPlacement = "top", attrs = {}) { event -> … }
OverflowMenu(groups: List<List<ContextMenuItem>>, label = "More", icon = "bi-three-dots")
ContextMenuItem.action(label, icon, shortcut, danger, disabled, onClick)
ContextMenuItem.link(label, url, icon, opensNewTab = true)
```

- The label of an icon button is its tooltip and its name. It says what happens next ("Remove from watchlist"), and the
  filled icon shows the state.
- `OverflowMenu` separates the groups, leaves empty ones out and shows nothing without entries. Its last group is for what
  deletes and for administrators.
- A page has one `as-btn-primary` and otherwise `as-btn-secondary`, or `as-btn-ghost` where there is little room.
- Other elements get a tooltip with `tooltip(label, placement)` in their attributes. It sets the
  `aria-label` and needs the `ref` of the element.

**Chips**

```kotlin
Chips("Active filters") {
    RemovableChip(label: String, removeLabel: String = "Remove $label", onRemove: () -> Unit)
}
Chips("Decade") {
    ChoiceChip(label: String, isSelected: Boolean, onClick: () -> Unit)
}
```

`as-chip-action` is a quiet button after the chips for something that concerns all of them, like "Clear all".

**Views of a page**

```kotlin
SegmentedControl(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit)
```

For two to four ways to show the same content, like the week and the month of the calendar. It belongs into the actions of
a `PageHeader`.

**Libraries**

```kotlin
LibraryToolbar(mediaKind, query, filters, onChange, resultLabel: String? = null)
ActiveFilters(mediaKind, query, filters, onChange, actions: @Composable () -> Unit = {})
LibraryControls(mediaKind, query, filters, onChange)
```

The toolbar has the order and one button that opens all filters, at the side of the window or at the bottom of a phone. It
belongs into the actions of a `PageHeader`, the active filters below it. `LibraryControls` is both together.
Other pages with filters use `FilterButton(count) { onClose -> … }` with a `FilterPanel` in it, where each group has an `h3`
and its `Chips`.

**Pages with a list**

```kotlin
ListPage(title, count: String? = null, hasBackButton = false, actions = null) { … }
ListPageError(title, message, hasBackButton = false, onRetry)
ListHeader(title, details, posterIds, icon, description: String? = null) { actions() }
ListRowsSkeleton(hasPicture = true)
```

For playlists, collections, new episodes and problem reports, in `anystream.screens`. Rows have the class `as-list-row` with
`as-list-picture`, `as-list-text` and `as-list-row-actions` in it.

**Cards and covers**

```kotlin
CoverCard(title: String, url: String, subtitle: String, posterIds: List<MetadataId>, icon: String)
PosterCover(posterIds: List<MetadataId>, icon: String)
```

`PosterCover` fills the square around it with up to four posters, or shows the icon. `CoverCard` is for playlists and
collections and belongs into an `as-poster-grid` or a `MediaShelf`, `PosterCard` is for titles.

**Dialogs**

```kotlin
Dialog(title: String, onClose: () -> Unit) { … }
DialogError(message: String)
```

Fields are a label with `as-dialog-field` around a `form-control` or `form-select`, choices are buttons with
`as-playlist-choice`. The buttons are in `as-dialog-actions` at the end, first "Cancel" or "Close", then the primary one.
They stay in sight when the content scrolls.

**Menu**

`MenuPane` has the main menu and the menu of the settings, which slides in when the settings are open. From 992 px on
(`WIDE_MENU`), the menu is beside the page. In narrower windows a button at the top opens the main menu, and the list of
settings is a page. The web client has no bar at the bottom.

**Settings**

The pages, texts and limits come from the server, see [Server Settings](server-settings.md). `SettingsScreen` shows each
of them with the same components from `anystream.components.settings`, so a new setting needs nothing here.

```kotlin
SettingsPageView(page, model, place) { slot -> … }     // a page, place is the setting to scroll to
SettingRowView(row, isInForm = false, onOpen)          // one setting with its control
FormDialog(title, form, onClose, actions)              // fields that are saved together
ValueDialog(row, onClose)                              // one value that needs more room
ThingList(model, onOpen)                               // users, libraries, webhooks …
ThingDialog(model, onClose)                            // the open one, a new one and its questions
FolderBrowser(state)                                   // a folder of the server
```

What only the web client can draw, like the rows of the home screen, is in `SettingsSlot(name)`. For these parts,
`anystream.screens.settings` has:

```kotlin
SettingsGroup(title: String, hint: String? = null) { … }
SettingRow(label: String, hint: String? = null, isField: Boolean = true) { control() }
SettingsToggleRow(label, description: String? = null, checked, isEnabled = true, onCheckedChange)
SelectRow(label, description: String?, options, selected, isEnabled, onSelect)
```

A group says once what its rows have in common ("On this device"). A row is the label of its control, so pressing the text
works too. Set `isField = false` for buttons, links and more than one control. `SettingsHeading(title, note, actions)` is the
heading of a page, and `OverviewPageFrame(page, note, actions)` also has the way back to the overview.

Addresses are only made in `Addresses.kt`, for example with `settingsAddress(page, place)`, `thingAddress(kind, id)`,
`overviewAddress(page)` and `filesAddress(query)`. When one changes, add the old one to `OldAddresses.kt`, which
redirects it, and to `AddressesTest`.

**Activity**

```kotlin
ActivityMenuRow(snapshot: ActivitySnapshot, isExpanded: Boolean)
ActivityPanel(snapshot: ActivitySnapshot) { givesFocusBack -> … }
ActivityCard()
ActivityTaskList(tasks: List<ActivityTask>, label: String)
```

`ActivityCard` is part of the overview. The row at the bottom of the menu is the only place outside of the settings that
shows what the server does. It has the same height whatever it says, and is only there while something runs or waits, or
until the page was opened after new problems. `rememberActivitySnapshot()` has the current state, which the server keeps
steady, so components only draw it.

- Everything that starts or shows work of the server leads to `ACTIVITY_PAGE`, which is `/settings/overview/activity`.
- Numbers that change by themselves are never part of the name of a button or in a live region, as screen readers would
  read each change.

**States**

```kotlin
EmptyState(icon: String, title: String, body: String? = null, action: EmptyAction? = null)
ErrorState(title: String, body: String? = "Check your connection and try again.", onRetry: (() -> Unit)?)
ErrorBar(message: String, onRetry: () -> Unit)
```

`ErrorBar` is for a list of which a part is missing. Only offer an action that the user has the permission for.

```kotlin
MediaShelfSkeleton(isWide = false, isSquare = false)
PosterGridSkeleton(count = 12, isWide = false, isSquare = false)
PosterCardSkeleton(isWide = false, isSquare = false)
TextSkeleton(lines = 3)
```

Skeletons have the size of what replaces them and are hidden from screen readers. Put them into an element with
`role="status"` and an `aria-label` such as "Loading".

## Installed App and Service Worker

`manifest.json`, `service-worker.js` and `offline.html` are in `client/web/src/jsMain/resources/public`.

- The build writes the names of its files and a version made from them into the service worker, see `vite.config.mjs`. Those
  names change with their content, so the service worker never has to ask whether they are still right.
- Pages always come from the server, so a reload shows a new version at once. The new service worker waits until every tab of
  the old version is closed, then it deletes the files of that version.
- `/api/` and everything that isn't a file of the build is left to the browser and never stored.
- The server sends `no-cache` for pages, the manifest and the service worker, a year for `/assets/` and a day for `/images/`.
- The development server has no service worker. To try it, build the client and open it from the server on `localhost`.
