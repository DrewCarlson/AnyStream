# App Design

The building blocks of the Compose apps in `client/ui`. Use them instead of own sizes, colors and copies. How screens adapt to
their window is described in [App Layouts](app-layouts.md).

**Theme**

| What    | Where                                                                                                              |
|---------|--------------------------------------------------------------------------------------------------------------------|
| Space   | `Space.xxs` 4, `xs` 8, `s` 12, `m` 16, `l` 24, `xl` 32, `xxl` 48                                                   |
| Margins | `screenMargin` at the start (16, 24 or 32), `screenEndMargin` at the end, which is 48 on TVs                       |
| Corners | `Corners.small` 8 (pictures, controls), `medium` 12 (cards, menus), `large` 16 (sheets, dialogs), `full`           |
| Colors  | `MaterialTheme.colorScheme`, or `colors` outside of composables                                                    |

- Surfaces: `background`, then `surfaceContainer` (sheets, menus, groups), `surfaceContainerHigh` (dialogs) and
  `surfaceContainerHighest` (cards, buttons, places of pictures). Secondary text is `onSurfaceVariant`.
- `primary` is only for the main action, progress and the selected place. Text about problems is `error`.
- Text: `headlineMedium` for the title of a page, `headlineSmall` for a section, `titleMedium` or `titleSmall` for items, `bodyMedium`
  for text and `bodySmall` for details. Small text is larger on TVs by itself.
- Icons are `Icons.Rounded`, and `Icons.Outlined` for the idle state of something that can be selected.

**Components** in `anystream.ui.components`

```kotlin
ScreenHeader(title, onBackClick: (() -> Unit)?, modifier, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {})
SectionHeader(title, modifier, linkLabel = "Show all", onClick: (() -> Unit)? = null)

RoundIconButton(icon, label, onClick, modifier, isFilled = true, isEnabled = true, isFirst = false, state: String? = null,
    badge: String? = null)
OverflowMenu(groups: List<MenuGroup>, modifier, label = "More", title: String? = null, isFilled = true, isFirst = false,
    icon = Icons.Rounded.MoreVert, state: String? = null)
ActionMenu(groups, onDismiss, title: String? = null)
MenuGroup(vararg actions: MenuAction?) // or MenuGroup(actions: List<MenuAction>, title: String? = null)
MenuAction(label, icon: ImageVector? = null, isSelected: Boolean? = null, isDestructive = false, detail: String? = null, onClick)
MenuRow(label, icon, onClick, modifier, isSelected, isDestructive, detail) // the same row for other sheets
SheetTitle(title, description: String? = null) // the start of every BottomSheet

ChoiceChip(label, isSelected, onClick, modifier, icon, trailingIcon, description)
RemovableChip(label, onRemove)

EmptyState(message, icon, modifier, actionLabel = "", onAction: (() -> Unit)? = null)
ErrorState(message, onRetry: (() -> Unit)?, modifier, onDownloadsClick: (() -> Unit)? = null) // the button "Open Saved"
StatusScreen(modifier, message, actionLabel, onRetry, onDownloadsClick) // a spinner without a message

Skeleton(modifier) { ... } // contains the following
SkeletonRow(modifier, cardWidth = windowSize.posterWidth, aspectRatio = POSTER_ASPECT_RATIO)
SkeletonGrid(modifier, aspectRatio = POSTER_ASPECT_RATIO, contentPadding, minCardWidth = windowSize.minGridPosterWidth)
SkeletonList(minColumnWidth, pictureWidth, aspectRatio)
SkeletonText(modifier, lines = 3)
SkeletonBox(modifier, shape = Corners.small)

ThinSlider(value, onValueChange, onValueChangeFinished, modifier, isEnabled = true, valueRange = 0f..1f)

PosterCover(posterIds: List<MetadataId>, modifier, emptyIcon = Icons.Rounded.VideoLibrary)
CoverCard(title, subtitle, posterIds, onClick, onClickLabel, modifier, width, isFirst = false, emptyIcon) // a playlist or collection
DeleteDialog(name, text, onDelete, onDismiss, verb = "Delete")
UpdatingBar(isUpdating, label)
```

- `OverflowMenu` and `ActionMenu` are a sheet in compact windows, otherwise a menu at the box around them. Actions that can't be
  undone belong to the last group. Empty groups and null actions are left out, and without any action there is no button.
- The link of a `SectionHeader` isn't there on TVs. The last card of the row has to lead to the full list.
- `isFirst` marks where the focus starts on a screen that is used with a remote control, there must be only one.

**Libraries** in `anystream.ui.media` and `anystream.ui.music`

- The header has the number of titles as subtitle, and `SortButton` and `FilterButton` as actions. Below it a `ChipRow` has the
  active `FilterChips`, after the chips that choose between lists like albums and artists.
- `PagedGrid` loads more while scrolling, `CoverGrid` is for lists that are complete. All grids use `gridPadding()`.
- `EmptyLibrary`, `NoMatches` and `LibraryFailure` are the states of every library.

**Settings** in `anystream.ui.settings`

```kotlin
SettingsScreen(title, onBackClick, modifier, actions) { ... } // a page with groups
SettingsGroup(title: String?, modifier, description: String? = null) { ... } // contains the following
ToggleRow(label, description: String?, isChecked, isEnabled, onCheckedChange, modifier, isFirst = false)
ChoiceRow(label, description: String?, options: List<Pair<T, String>>, selected: T, isEnabled, onSelect, modifier, isFirst = false)
NavigationRow(label, onClick, modifier, icon: ImageVector? = null, description: String? = null, value: String? = null,
    badge: String? = null, isFirst = false)
ActionRow(label, onClick, modifier, icon: ImageVector? = null)
ExpandableRow(label, isExpanded, onClick, modifier, value: String? = null, isFirst = false) // the content follows it
LoadingRows(count)
SettingsMessage(text, modifier, isError = false)
RetryMessage(text, onRetry, modifier, isFirst = false)
```

A description is only for what the label doesn't tell. What several rows have in common is the title or description of the group.

The settings themselves come from the server, see [Server Settings](server-settings.md), so a new one needs nothing
here. In `anystream.ui.settings.pages`, `SettingsPageScreen` shows a page and `SettingRowItem(row)` one setting.
`OpenRow(title, onClick)` opens something, and `WebRow(title, address)` is for what only the web client has. On a TV it
shows a QR code. What the apps draw themselves is in `SettingsSlots.kt`.

**Forms** in `anystream.ui.forms`

```kotlin
FormFrame(title, mainText, onMain, onClose, hasChanges, isBusy, modifier) { ... } // the frame of every form
FormSheet(form, modifier) // the fields that are saved together
StepsScreen(model, modifier) // a new user, webhook and so on, one step after the other
ThingListItems(model, onOpen, modifier) // users, libraries, webhooks and so on
ThingScreen(model, onBackClick, modifier) // the open one
QuestionDialog(title, text, confirm, onDismiss, onConfirm, modifier, stay = "Cancel", isDangerous = true)
FormButton(text, onClick, modifier, kind = ButtonKind.NORMAL, isBusy = false, isEnabled = true, icon)
```

- `TextInput`, `NumberInput`, `OptionList`, `CheckList`, `FolderInput`, `HoursInput`, `PinPad` and `SecretEntry` are the
  fields. They work with a remote control, too.
- `PhoneCode` shows a QR code on TVs, which opens the same page of the settings on a phone. Use it where text has to be entered.
- `FormFrame` asks before it throws away what was typed, when `hasChanges` is set.

**Home**

`HomeScreenModel.Loaded.featured` is the card at the top for web and apps: the newest of what is continued (but no audiobook), otherwise
the last added title with a backdrop, or null. On `MediaCardModel`, `titleId` has the backdrop, the logo and the page, `facts` is the
line below the title, `shortFacts` the one below a small card, and `play` is the main action.

- `HomeHero` shows it above the rows and scrolls with them. The height leaves the start of the first row in sight.
- On TVs `TelevisionHero` tells about the card with the focus instead and has no buttons, as the card itself plays or opens the title.
  It stays in place while the rows below move, which are as high as one row.
- The rows are chosen in `HomeRowItems`, a part of the settings, whose presenter works for the web client too.
