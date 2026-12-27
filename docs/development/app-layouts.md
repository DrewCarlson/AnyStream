# App Layouts

The Android, iOS and desktop apps share their screens in `client/ui`. The same screen runs on a phone, a tablet, a TV and in
a window of any size.

**Window size**

`WindowSize` in `util/WindowSize.kt` is the only place that compares the width and height of the window. Screens read
`windowSize` and don't measure themselves:

| Size       | Width                  | Typical device                                       |
|------------|------------------------|------------------------------------------------------|
| `COMPACT`  | below 600 dp           | Phones, small phones in landscape                    |
| `MEDIUM`   | from 600 dp            | Tablets in portrait, phones in landscape, TVs        |
| `EXPANDED` | from 840 dp            | Unfolded phones, large tablets in portrait           |
| `LARGE`    | from 1080 dp           | Tablets in landscape, desktop                        |

- Windows below 600 dp of height are never larger than `MEDIUM`, because a row of large posters would fill them. This is
  also why TVs, which have 960 x 540 dp, keep their layout. Below 480 dp of height `MEDIUM` starts at 800 dp.
- The width of cards belongs to the size (`posterWidth`, `stillWidth`, `minGridPosterWidth`). `PosterCard` uses it by
  default.
- `hasSideTabs`, `hasWideDetails` and `isShortWindow` answer the questions that aren't about the size of cards. The page of
  a title puts its text beside the poster from 720 dp on.
- Screens start at `screenMargin` and end at `screenEndMargin`, see [App Design](app-design.md) for this and all other sizes.
- `hasSideTabs` puts the tabs at the side, otherwise they are at the bottom. With `hasListBeside` there is also room for
  the list of the settings beside the open page, and for Downloads and Server in the tabs. Otherwise the list is a
  screen of its own, which has both at the top.
- Lists of settings are at most 720 dp wide. `listWidth()` belongs inside of what scrolls, so that the margins scroll too.
- The size changes while the app runs, when a window is resized, a phone is unfolded or an iPad shows two apps. Don't
  keep it, and don't lose what the user typed.

**Accessibility**

- Every screen has a `heading()`, and everything that can be pressed has a name and a role.
- Touch areas are at least 48 dp. `clickable` extends smaller ones by itself if nothing else is in the way.
- `BackButton` is read first, also where it is drawn on top of the content.
- Nothing may change by itself while `isScreenReaderOn()`.

Add new screens to `AccessibilityTest`, which checks names, headings and touch areas on a phone and a tablet.
`WindowSizeTest` shows how to open a screen in a window of any size, and `TelevisionTest` how to use it with a remote
control.

**iPad**

`client/ios/project.yml` is the source of the Xcode project and of `Info.plist`; run `xcodegen` in `client/ios` after a
change. System sheets like the one for sharing are popovers on an iPad and crash without a `sourceView`.
