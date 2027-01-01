# Clients and Mobile Applications

AnyStream makes your library available anywhere with native web and mobile apps. More devices will be supported in the future.

## Web

AnyStream includes a website where you can watch and manage your library. The server hosts it at its own address, for example
`http://localhost:8888`.

In the web client, you can:

- Browse and search your library
- Stream media, which is transcoded if necessary
- Manage libraries and start scans
- Manage users and invites (administrators)
- Monitor active streams and the server log (administrators)

### Player

The video keeps playing in a small player while you browse. Move along the seek bar to see preview thumbnails and
chapter names, if they're available. **Audio and subtitles** has its own button. **Settings** next to it has the
quality, speed, chapters, sleep timer, and a list of keyboard shortcuts. Media keys, headphones, and your system's media
controls work too.

Next to the length of the video, you can see when it will end at the current speed. The apps show this too. **Copy link to this
moment** in the settings copies a link to the title's page, where the main button plays it from that position. Only people with an
account on your server can open it.

| Key | Action |
|---|---|
| `Space` or `K` | Play or pause |
| `←` `→` | Back or forward 10 seconds |
| `J` `L` | Back or forward 30 seconds |
| `0` to `9` | Go to 0% to 90% of the video |
| `↑` `↓` | Volume |
| `M` | Mute or unmute |
| `C` | Subtitles on or off |
| `G` `H` | Text subtitles 0.1 seconds earlier or later |
| `F` | Full screen |
| `P` `N` | Previous or next episode |
| `Esc` | Close the settings, then switch to the small player |
| `?` | Show shortcuts |

If a button is focused, `Space` presses it instead. In the small player, the keys only work while it's focused.

### Reading

Open books and comics with **Read**. They continue where you stopped, even if that was on another device.

- **EPUB** books show one chapter at a time. The browser remembers your text size and colors, and you can jump to a
  chapter from the table of contents. The left and right arrow keys, `Page Up` and `Page Down`, and the space bar move by
  one page and on to the next chapter, `Home` and `End` go to the start and end of the chapter, and `+` and `-` change the
  text size. Links to websites don't work, and books can't run scripts or load anything else.
- **Comics** show one page at a time. Turn pages with the arrow keys, `Page Up` and `Page Down`, the space bar, or by
  clicking the edges of the page or swiping. **Read right to left** changes the direction for manga and is remembered for each
  comic. The mouse wheel zooms, and holding the mouse button and dragging moves the enlarged page. **Fit to width** makes tall pages
  larger. The wheel then scrolls, and zooms together with `Ctrl`.
- **PDF** files open in the browser's viewer, which doesn't tell AnyStream what page you're on. To continue there later, enter
  the page number at the top before you close the book.

`Esc` closes the book, except while you're using the browser's PDF viewer.

The apps show comics and PDF files one page at a time and remember where you stopped. Zoom by pinching or double-tapping. The
server draws the pages of PDF files, so the first look at a page can take a moment. A few PDF files made from scans contain
pictures that the server can't read. Open those in another app.

On phones, tablets and TVs, the apps also read EPUB books, with the same table of contents, text sizes, and colors. Swipe
to the left or right to move by one page. Links to websites open in the browser. The desktop app opens EPUB books in another
app, so AnyStream doesn't know where you stopped there. **Open in another app** is also in the reader's menu. The address of an
open book works without a login for a day, so don't share it.

On a TV, read with the remote:

- **Left and Right** turn the pages, and go on to the next chapter. Channel up and down work too.
- **OK** shows the table of contents, the text size and colors, and the buttons for the chapters. **Back** hides them again.
- **Back** closes the book.
- **Fit to width** makes the pages of comics and PDF files as wide as the screen. Left and Right then move down the page first.

Links inside of a book can't be opened with a remote. Some TVs don't have the system component for EPUB books, and then
say so on the page of the book.

### Reading Apps

Book and comic apps that support OPDS catalogs, such as KOReader, Moon+ Reader, Panels, and Chunky, can browse, search,
and download from your book libraries:

1. Open **Settings > Account** and create an [API key](8-api-and-webhooks.md#api-keys) for the app.
   It can be read-only.
2. Add a catalog in the app. Its address is your server's address followed by `/opds`, for example
   `https://media.example.com/opds`.
3. Enter your username, and the API key as the password. For a profile, create the key in the profile and enter the
   profile's name.

The catalog lists new books, books you've started, and the books, authors, and series of each library, with the same
access limits as everywhere else. Apps that support page streaming, like Panels and Chunky, can show comics without
downloading them first, and start where you stopped in AnyStream. AnyStream doesn't know what you read in these apps.

If your server can be reached from the internet, use HTTPS, because these apps send the key with every request. Your
account password doesn't work here.

### Installing the Web App

You can install AnyStream from your browser like an app, with its own window and icon. Use **Install** in the address
bar of Chrome or Edge, or **Add to Home Screen** in Safari's share menu. Chrome and Edge only offer this with HTTPS or
on `localhost`. Press and hold the icon, or right-click it, to open search, the calendar, or playlists directly.

With HTTPS or on `localhost`, the browser also stores the app's files, so it starts faster. If the server can't be
reached, a page tells you so and opens the app again once the server is back. The web app never stores your library,
streams, or login, so it doesn't work offline.

## Your Account

Open **Settings > Account** to:

- See the devices you're signed in on and when they were last used. An open app or browser tab counts as used. You can
  sign out a lost device, or all other devices at once. Playback stops on these devices, and they have to sign in again.
- Change your password, which signs out all other devices.
- Turn on [two-step login](#two-step-login).
- Connect [Trakt, Last.fm, or ListenBrainz](#connected-accounts).
- Create [API keys](8-api-and-webhooks.md#api-keys) for other programs, and revoke them.

Devices that signed in before the server kept track of them get their name the next time you use them.

## Two-Step Login

With two-step login, someone who knows your password still can't sign in without your phone:

1. Open **Two-step login** in **Settings > Account**, enter your password, and choose **Set up two-step login**.
2. Scan the QR code with your authenticator app, or enter the key there.
3. Enter the code shown in the app. From now on, you need a code each time you sign in with your password.
4. Save the ten recovery codes. If you don't have your phone, you can use each of them once instead of a code. They're only
   shown now. You can create new ones later, which replace the old ones.

Each code works once. After ten wrong codes, you have to wait. If a correct code doesn't work, check the time on the
server and your phone. They can differ by up to 30 seconds.

You don't need a code to sign in a device by scanning its QR code, to sign in with an
[identity provider](5-oidc-authentication.md) or [API key](8-api-and-webhooks.md#api-keys), or to switch between
[household profiles](#household-profiles). You need your password to turn two-step login off.

!!! note

    Older apps that don't support two-step login show "Wrong username or password". Update them, or sign in with a QR code.

If you lose your phone and your recovery codes, an administrator can choose **Turn off two-step login** in **Settings >
Users**. This signs you out everywhere, and you can sign in with just your password again. If you're the only
administrator, stop the server and run this in its database:

```sql
DELETE FROM user_recovery_code WHERE user_id = (SELECT id FROM user WHERE username = 'admin');
DELETE FROM user_two_step WHERE user_id = (SELECT id FROM user WHERE username = 'admin');
```

## Connected Accounts

The server can send what you watch and listen to on any of your devices to your account at:

- [Trakt](https://trakt.tv) for movies and episodes
- [Last.fm](https://www.last.fm) and [ListenBrainz](https://listenbrainz.org) for music

Open **Settings > Account** and choose **Connect** next to the service. For
ListenBrainz, enter the token from your ListenBrainz settings. For the others, open the page that's shown and allow the
connection. Trakt also asks for the code.

- Movies and episodes are sent when you finish them or mark them as watched. A track counts after half of it or four
  minutes. What you watched before connecting, or imported from another server, isn't sent.
- If the service or your internet connection is down, the server saves everything and tries again later.
- If you mark a title as unwatched before it was sent, it isn't sent. AnyStream never deletes anything from the service.
- Each household profile connects its own accounts. Its activity isn't sent to the accounts of other profiles.
- **Disconnect** also discards anything that hasn't been sent yet. You can also revoke AnyStream's access in the settings of the
  service.
- If you reconnect with another account, anything that hasn't been sent yet is discarded. The same goes for music when you
  clear your listening history.

Last.fm and Trakt are only available after an administrator enters their keys in **Settings > Integrations**:

- Last.fm: [Create an API account](https://www.last.fm/api/account/create) and copy the API key and the shared secret.
  You can leave the callback address empty.
- Trakt: [Create an application](https://trakt.tv/oauth/applications/new) with the redirect URI
  `urn:ietf:wg:oauth:2.0:oob`, and copy the client ID and the client secret.

These keys and your accounts' credentials are never shown again, not even to administrators.

## Managing the Server

**Settings** has the same pages in the web client and the apps. Below your own settings, the **Server** section has
those that apply to everyone. You only see the parts you have permission for. Only
[importing from another server](8-moving-from-plex-and-jellyfin.md) or [from Radarr and Sonarr](8-moving-from-radarr.md) and turning on
[automatic downloads](4-automatic-downloads.md) require the web client.

Use the search at the top to find a page, a setting, or for example a user or a library. While you use it, you can also list
only the settings that were changed. Rarely needed settings are under **Advanced** at the end of a page.

**Settings > Overview** shows what the server is doing. **Server** in the menu of the web client opens it too, as it
does in the menu on tablets, TVs, and in the desktop app. On phones, it's at the top of the settings. At the top of the
page, you see what needs your attention, such as failed checks or new problem reports.

- **Now playing** shows who's playing what, and whether it's being transcoded. Choose a stream for its technical details and
  graphs of the last 10 minutes. You can pause and continue it, show a message on the device, or stop it, but the user
  can start it again. Pausing and messages only work in apps that are connected to the server. If users are watching
  together, everybody is paused.
- **Activity** shows what the server is working on, what's waiting and why, and the last 200 tasks it finished in the
  last 30 days. Choose a task to see its current files, cancel it, or try it again right away. You can pause background work
  from the menu for an hour, until tomorrow, or until you resume it. Scans continue while it's paused. Files that need attention
  are listed by show or folder: choose or keep a match, or try them again. While the server is working, the menu shows it too.
  Users who only manage libraries see scans, metadata, and these files, but not finished work, and can't pause anything.
  **Scheduled tasks** on the same page run automatically. Choose **Run now** to start one yourself.
- **Files** lists the [files that need attention](2-library-management.md#files-that-need-attention). In the web client,
  it also has all other files and folders of your libraries. On a TV, you can only see what needs attention.
- **Storage** shows [what's using space](2-library-management.md#storage), and lets you remove titles, versions, and
  files created by the server.
- **Optimized versions** lists the [versions the server has created](6-streaming.md#optimized-versions).
- **Problem reports** lists problems that users have reported. You can answer and close them.
- **Health and log** shows [whether everything works](7-maintenance.md#health), and the log.

The other pages of the section have the settings themselves, for example **Libraries**, **Transcoding**, **Users**, and
**Backups and import**.

## Household Profiles

People who share one device, like a family with a TV, can each have a profile with their own history,
positions, watchlist, playlists, ratings, and limits. To switch between them, open **Settings** and choose **Switch** next
to your name. Everyone in the household can do this.

After switching, the app opens the home screen of the new profile. In the web client, all browser tabs switch too.

**When you open the app**

With several profiles, the app asks "Who's watching?" each time you open it after it was closed. Profiles with a PIN need
it then. Without a PIN, one press is enough. Links you opened wait until then, and open if the profile can see the title.

If you have a PIN but no other profiles, only your PIN is asked. To turn this off on a device, open **Settings > Profiles**
and turn off **Ask for PIN at start**.

- You aren't asked when you return to the app while it's still open, or right after you signed in. In the web client,
  you're asked once after you opened the browser, not again for each tab. Browsers that restore your last session may not ask.
- Until you enter your PIN, nothing can be played, including with headphones, in the car, or from another device.
- Without a connection to your server, the PIN works on devices where you entered it before, so you can watch what you saved.
  After five wrong PINs, you have to wait, and after 20 you need the connection. This doesn't work in the web client.
- If you forgot your PIN, choose **Sign out** and sign in with your password. This also deletes what you saved on the device.

**Managing profiles**

Choose **Add profile** in **Settings > Profiles**, and then who it's for:

- **Someone without an account** creates a profile without a password, which you manage.
- **Someone with an account** asks a person who has their own account to join, see below.
- **Someone who signs in here** adds such a person right away, with their password on your device.

If you don't have a PIN yet, you choose one for yourself first. You need it to switch back to your profile, so you can
change it but not remove it while there are other profiles. There can be up to ten besides your own.

You can change the profiles you manage at any time:

- Give each profile a name and a color, and choose what it can see. A profile never sees more than you do. With an age limit,
  music is hidden unless you turn on **Show unrated titles**, because it has no ratings.
- Set a PIN of 4 to 8 digits. Others need it to switch to that profile. After ten wrong
  PINs, they have to wait. You can change or remove the PINs of these profiles, so you can always help someone who forgot theirs.
- Delete a profile along with everything it has watched.
- Use **Viewing time** to choose how long and when a profile can watch on each day of the week.

**Adding existing accounts**

People with their own account can be part of your household too. Nobody can be added without them, not even by an
administrator. There are two ways:

- Choose **Add profile > Someone with an account**, enter their username, and choose **Ask to join**. They get a message in
  the app and can join, decline, or block you under **Settings > Profiles**. In the Android app, they also get a
  notification.
- Choose **Add profile > Someone who signs in here**, and let the other person enter their username and password, and their
  code if they use two-step login.

A request waits for 14 days, and you can withdraw it until then from its menu in **Settings > Profiles**. After somebody declines, you
can ask them again after a week. You can have five open requests, and send ten a day.

What applies to added accounts:

- The account then appears under "Who's watching?" on devices where you signed in. It keeps its own password, history,
  and limits. You can't change them.
- The account needs a PIN, which others enter to switch to it. If it doesn't have one, the other person chooses it in the
  same step. They can change it at any time, but only remove it after leaving the household.
- After switching to the account with its PIN, it can only watch, even if it belongs to an administrator. To manage the
  server, create API keys or a calendar link, or connect Trakt, Last.fm, or ListenBrainz, sign in with its password.
- On devices where the other person signs in, they only see their own profile.
- An account can only be in one household, and can't have profiles of its own. Leave the household or delete the profiles
  first to join another one.
- Joining and leaving never changes what the account has watched, rated, or saved.
- To end it, open the account in **Settings > Profiles** and choose **Remove from this household**. The other person can
  choose **Leave this household** in the same place. The account isn't deleted. Only devices of the household that are
  using it are signed out.
- Accounts that only sign in with an identity provider have no password here, so they can only be asked to join.

**Who can find you**

Others see your name, username, and color when they search for you, and nothing else. If you don't want to be found, turn off
**Settings > Account > Privacy > Others can find me**. Users you have blocked are listed on the same page, where you can
unblock them. They aren't told.

Under **Settings > Users > Finding users**, administrators choose whether users are found by part of their name, which is
the default, by their full username, or not at all.

**Viewing time**

Open a managed profile in **Settings > Profiles** and choose **Viewing time**. For each day of the week, choose how much
the profile can watch and between which hours. Days start at midnight in the time zone shown there, which is that of the
device where you first saved the limits.

- Movies, episodes, and extras count while they're playing on any device. Pauses don't count. If two devices play at the
  same time, the time is only counted once. Music and audiobooks are always allowed.
- The player shows a message when 5 minutes are left, and again for the last minute. Then it stops and saves the position.
- You can add 15 or 30 minutes for today at any time, even after the time is up or outside the allowed hours.
- Saved titles play without the server, so it can't stop them. Their time is counted once the device is connected again.

Managed profiles can only watch. They can't change other profiles or the server.

!!! important

    If a device is stuck in a profile because you never set a PIN, sign out there and sign in with your password. The
    next time you switch, you're asked for a PIN first.

Your list of devices also includes devices that use another profile of your household. If you sign them out, change your password, or
sign out all other devices, the profiles on them are signed out too.

Administrators see profiles below the user who manages them, and can limit, disable, and delete them.

## Finding Your Server

When you sign in or create an account, the Android, Android TV, iOS, and desktop apps list the servers on your network
below the address field. Choose one to connect to it. If a server has several addresses, the app uses the first one that
responds and shows it in the field.

- Any device on your network can pretend to be an AnyStream server. Check the address below the name before you enter
  your password, especially on shared networks.
- iOS asks for access to your local network the first time. Without it, the app can't list servers or connect to local
  addresses. You can change this in the iOS settings under **Privacy & Security > Local Network**.
- If your server isn't listed, see [Configure Server](installation/configure-server.md#finding-the-server-in-the-local-network).

## Links to Titles

**Share** in the **More** menu of a movie, show, season, or episode creates a link like
`https://media.example.com/media/…`. In the desktop app, and in browsers without a share menu, the link is copied. This
isn't available on TVs.

- The link contains the server address you're using. People outside your network can only open it if that address works
  there.
- It opens the web client. People who aren't signed in see the title after they sign in, if they have access to it.
- On phones and tablets, the web client also has **Open in the app** on the page and below the login.

The Android and iOS apps open links like `anystream://open/media/{id}?server={address}`. The `server` part is optional.
Because anyone can create links like this, they never play, change, or sign in to anything:

- `anystream://open/play/{id}` also only shows the title, unless it comes from your TV's launcher or the widget.
- If you're signed out, the title opens after you sign in.
- If the link is for a different server, the app asks before it connects. Choose **Open here** if it's another address of the same
  server, or **Sign out and switch** to sign in to the other server. Only sign in to servers you trust.

## Android

The Android app provides a native experience on phones, tablets, and Google TV devices. **Back** on the home screen asks before
it closes the app. Music, audiobooks, and downloads continue then.

### Google TV

Start the app from the app row on your TV, and use the arrow keys and **OK** on your remote. The selected title is
slightly larger and has a border. Hold **OK** on a title for more options, such as marking it as watched. **Right**
moves to the buttons of an episode or search result, and **Left** moves back. Text fields only open the keyboard when
you press **OK**. The play key plays the selected title without opening it. If music is playing, the play/pause key
pauses the music first.

When you go back, the title you came from is still selected, even if watching it moved it to the start of its row.

#### Continue Watching from the Launcher

Your TV's row for what to watch next (**Continue watching** or **Play Next**) shows titles you've started and the next
episodes of your shows, like the home screen in the app. Select one to continue where you left off. The row updates
whenever you open or leave the app, so something you watched on another device appears after you next open the app.

If you remove a title from the row, it only returns after you watch it again. The row belongs to the signed-in user, but
everyone who uses the TV can see it. It's cleared when you sign out or switch profiles, and titles you removed can then
return. This requires Android 8 or later, and not every TV has this row.

Once you have something to continue, AnyStream also adds a channel called **Continue watching** with the same titles in
the same order. It's also cleared when you sign out or switch profiles. You can move or hide it in your home screen's
settings. The row and the channel are independent, so removing a title from one doesn't affect the other.

### Android Auto

In your car, you'll find **AnyStream** with your other music apps. Sign in on your phone first. You can access your
playlists, albums, artists, and audiobooks if you have libraries for them, and search by voice. If the app asks for a PIN
when you open it, enter it on your phone before you drive.

- When you play a track, the rest of its album or playlist follows. Use **Shuffle** at the top of the list to shuffle it.
- Books you've started are listed first and continue where you stopped. The buttons next to play skip 30 seconds.
- Your car and phone share the same queue, shuffle and repeat settings, and position.
- If Android Auto doesn't list the app, turn it on in **Customize launcher** in the Android Auto settings. For apps not
  installed from the store, you also need to turn on **Unknown sources** in the developer settings.

Only Android Auto, Google Assistant, system apps, and apps with access to your notifications can open your library. Other apps are
blocked.

### Widget and Shortcuts

- Add the **Continue watching** widget to your home screen to continue a movie or episode with one tap. Make it taller
  to see up to five titles. It updates when you leave the app and about every two hours. It belongs to the signed-in
  user, and is cleared when you sign out or switch profiles.
- Press and hold the app icon for **Continue watching**, which plays what you watched last, **Search**, and **Saved**.

TVs don't have these, but show the same titles in [their launcher](#continue-watching-from-the-launcher).

### Saving for Offline

On phones and tablets, you can save movies, episodes, music, and audiobooks on the device to play them offline. Open a title and
choose **Save to this device** on its page. The button then shows the progress and leads to **Library > Saved**, where you can
play and remove what you saved. If the server can't be reached, **Open Saved** on the home screen takes you there too.

- You get the original file with all of its audio tracks and text subtitles. Image subtitles require the server, as do
  [DVDs and Blu-rays](2-library-management.md#dvds-and-blu-rays), which can't be saved.
- To save space, choose a lower **Quality** in **Settings > Saved on this device**. The server then [transcodes the file
  first](6-streaming.md#transcoding-for-saved-titles), as it does for files your device can't play. This can take as long as the
  video itself. The transfer starts when the file is ready, or the next time you open the app.
- **Keep episodes on this device** in a show's **More** menu always keeps the next 1, 3, 5, or 10 episodes on the device.
  Episodes you've watched are removed and replaced by the next ones. Episodes you save yourself are kept. Episodes you
  remove aren't saved again, unless you turn this off and on. Android checks for new episodes about every 6 hours. On iPhones
  and iPads, this happens when you open the app. You can change this in **Settings > Saved on this device**.
- Save albums, music playlists, and audiobooks as a whole on their page. A file that's part of several of them is only stored
  once. If you change a playlist, the device updates it the next time you open the app. Files your device can't play aren't
  saved, because audio isn't transcoded for this.
- Audiobooks continue where you stopped on any device. When you're offline, the player saves your position and sends it
  later. It uses the last speed known to the server. Saved music that you play isn't included in your statistics.
- Titles wait for Wi-Fi unless you turn on **Save over mobile data** in **Settings > Saved on this device**. They're
  saved one at a time in the background, and resume where they stopped. The system can stop this if you close the app
  from the list of recent apps. It continues when you open the app again.
- At least 500 MB of storage stays free. A title that doesn't fit isn't saved.
- What you watch offline syncs when the server can be reached again, including your position, watched state, and history. If you
  continued on another device in the meantime, the newer position is kept.
- What you save belongs to the signed-in user. Other users of the device can't see it. Signing out deletes it, even if
  you sign out to follow a link to another server.
- The app checks the saved titles with the server whenever you open it. It deletes those you no longer have access to, and
  tells you if the server has a newer file. Titles that were removed from the server are kept.
- If you save a newer file, you can play the old one until the new one is complete. If there isn't enough storage for both, the
  old one is deleted first.

You can't save titles on TVs and in the desktop app. What the *server* downloads is something else, see
[Importing Downloads](4-importing-downloads.md).

### Device Pairing

Pairing lets you sign in on devices where typing is inconvenient, such as a TV:

1. Open the AnyStream app on the device you want to pair. A QR code appears next to the form. On phones and in small
   windows, choose **Sign in with a QR code** first.
2. Scan the code with the camera of a phone where you're already signed in. It opens a page of your server, where you
   choose **Open in AnyStream**. You can also open **Settings > Account** in the app, choose **Pair a device**, and scan
   the code there.
3. Your phone shows the name of the device and asks whether to sign it in. Choose **Sign in**, or **Don't sign in** if you
   don't know the device.
4. The new device signs in with the permissions of your phone.

Without the app on your phone, the page of your server can also sign in the device if you're signed in to that browser.

The name comes from the device itself, so only sign in devices in front of you. Whoever has the device can use your
account. You also see a warning if the device is certainly in another network than your phone. Behind some proxies and in
containers, the server can't tell.

You don't have to enter the server's address if both devices are on the same network:

- The devices connect to each other directly. Your phone only sends the server's address, never your password or anything
  else that could be used to sign in.
- The new device uses the same address as your phone, so it has to be able to reach the server there.
- Not every camera opens these codes. If yours only shows text, scan the code in the app.
- If your phone can't reach the device, for example because of a guest network, a VPN, or a firewall, enter the server's
  address on the device. The code then comes from the server, and works from any network.

In browsers, the code always comes from the server. If you open the server as `localhost`, phones can't open its address,
so scan the code in the app.

Codes expire after a short time. Select **New code** if yours has expired, or **Try again** if it couldn't be loaded,
for example because a proxy in front of the server doesn't forward WebSockets.

## Desktop

An experimental native desktop app is available for macOS, Windows, and Linux.

You can use all screens with the keyboard. The arrow keys or **Tab** move the selection, **Enter** opens it, and holding
**Enter** on a title shows more options.

## Player Controls

The Android, iOS, and desktop apps share the same player, which supports touch, mouse, keyboard, and remote control:

| Key                          | Action                                                                                |
|------------------------------|---------------------------------------------------------------------------------------|
| **OK**, **Enter**, **Space** | Play and pause, or press the selected button                                          |
| **Left**, **Right**          | Seek 10 seconds, faster while held, or select another button                          |
| **Up**, **Down**, **Tab**    | Show the controls and select a button or the seek bar                                 |
| **Back**, **Esc**            | Close the options, then full screen, then the controls, then the player               |
| **F**                        | Full screen in the desktop app                                                        |
| Media keys                   | Play, pause, seek, stop, and switch to the previous or next episode                   |
| Captions, audio, menu        | Open the playback options                                                             |

After you seek with the keys, the video continues at the new position after a moment. Press **OK** to go there right
away. While you seek, the player shows the time and chapter, and a preview thumbnail if the server has created them.
Lines on the seek bar mark the chapters. **Chapters** in the playback options lists them with their thumbnails so you
can jump to one.

Double-tap the left or right side of the video to seek 10 seconds, and keep tapping to seek further. With a mouse,
double-click or use the button at the bottom right for full screen.

If the server [knows where they are](6-streaming.md#skipping-intros-and-credits), a button lets you skip the intro,
recap, or credits. On a TV, it's selected when it appears, so you only need to press **OK**. Later it's
above the seek bar whenever the controls are visible. In **Settings > Playback**,
you can choose to skip intros and recaps automatically, or turn the button off. While a screen reader is on, the
controls stay visible.

### Quality on Mobile Data

To use less data away from Wi-Fi and still get the original at home, set **Maximum quality on mobile data** in
**Settings > Playback** on a phone or tablet. See [Quality](6-streaming.md#quality).

## Theme Music

Movie and show pages can quietly play their music if the library [has some](2-library-management.md#theme-music). Turn
it on for each device in **Settings > Playback**. The music plays once and continues while you browse the seasons and
episodes of the same show. It stops when you leave, play something, or switch to another app or tab.

It doesn't play while you're listening to music in AnyStream or another app, or on a muted iPhone. It also isn't loaded
when your device is saving data: **Data Saver** on Android, **Low Data Mode** on iOS, or the data-saving setting of your
browser. Browsers only allow sound after you've clicked something.

## Cinema Mode

Start movies like in a theater, with up to three trailers for other movies in your library. Turn it on in **Settings >
Playback**. It applies to all your devices, but not to other users.

- The trailers are [files next to your movies](2-library-management.md#extras). They're chosen at random from movies you
  have access to and haven't started or watched. Before a movie with an age rating, you won't see trailers with a higher
  one.
- **Skip** goes to the next trailer, and **Skip all** goes to the movie. Trailers don't appear in your history.
- Trailers don't play before episodes, saved titles, or movies you're resuming, or when you're watching together.

Administrators can also play a video of their own right before the movie. Put one or more videos in a folder the server
can read, and choose it as **Pre-roll folder** in **Settings > Libraries**. One of them
is chosen at random. Use a folder outside your libraries. Only users with cinema mode turned on see these videos.

## Controlling Other Devices

Use the devices button in the web client, in the player, or on a title's page in the apps to see your other open apps and browser
tabs. The button only appears if the server supports it.

- **Control** lets you play, pause, seek, and stop, and change the audio track, subtitles, and volume. Apps can't change
  the volume of iPhones, iPads, and TVs with a fixed volume.
- **Play on** continues the title on the other device, for example on your TV. AnyStream has to be open there.
- Devices with older apps are listed too, but you can only stop them.

You only see and control devices where you're signed in with the same profile. Music and audiobooks aren't listed.

## Watching Together

Users of the same server can watch a title in sync, each with their own quality, audio track, and subtitles:

1. Open the devices button on the title's page or in the player, and choose **Start a group**.
2. Invite others right there, or later with the same button. A few people who are online are suggested, starting with those you
   watched together with since the server started. Everyone else who is online can be found by name, and you can share an invite
   link. Only users with access to the title can join, and they always decide for themselves whether to join.

Everyone in the group can pause, seek, and choose another title for the whole group. If someone's player has to load,
the others wait up to 30 seconds and then continue without it. Players speed up or slow down slightly to stay in sync,
so you can't change the speed.

- You leave the group when you close the player or when your sleep timer ends. The group continues until the last person leaves,
  no matter who started it.
- If you lose your connection, you have 30 seconds to return. Your player continues in the meantime.
- Users without access to the next title leave the group when it starts.
- Groups aren't saved, so they end if the server restarts.

If there's a proxy in front of the server, it has to forward WebSockets for both features.

## iPhone and iPad

The iOS app runs on both. For now, you have to build it with Xcode. On an iPad, it supports all orientations and works
next to other apps. Its tabs, posters, and columns adapt to the window size.

## Apple TV

**Coming soon**

## DLNA

Older TVs, receivers, and players that support DLNA can browse and play your movies and shows without an AnyStream app.
This is off by default. For **DLNA server** in **Settings > Network**, choose the user whose libraries and limits apply.
Within a few seconds, the server appears as **AnyStream** in the TV's list of sources or media servers.

- **There's no login.** Everyone on your home network can see and play what the chosen user can. Create a separate user with an
  [age limit and libraries](2-library-management.md#limiting-users) that suit the whole family. The user's
  [streaming limits](6-streaming.md#limit-users) apply too, and each TV counts as one stream.
- Only devices in the **Home network** in **Settings > Network** get access, and they can't change anything.
  Leave DLNA off if the server's port is open to the internet and visitors appear with a private address, which can
  happen [in Docker or behind a proxy](6-streaming.md#away-from-home).
- TVs can choose between the original file and a version that's transcoded to H.264 up to 1080p. AnyStream doesn't know what a TV
  supports, so the version that works on most TVs is listed first. Some TVs let you choose, and others always use the first.
- You can seek in original files. With transcoded ones, it depends on the TV.
- Subtitle files next to the video and downloaded subtitles are provided as SRT in the user's preferred language. Not all TVs show
  them. Embedded subtitles are up to the TV.
- Music isn't available, and [DVDs and Blu-rays](2-library-management.md#dvds-and-blu-rays) are always transcoded.
- TVs don't report what was watched, so AnyStream doesn't save it.
- The TV has to reach the server at its local network address without HTTPS. It finds the server with UDP port 1900. In
  Docker, this requires the [host network](installation/docker.md#dlna).

## Chromecast

You can play videos on TVs with Google Cast or a Chromecast from Chrome, and from the Android app on phones and tablets.
Choose **Play on a TV** in the player. The button appears as soon as a TV is found.

- In Chrome, turn on **Google Cast** in **Settings > Playback** first. It's off by default because it loads a script from
  Google when you play something.
- The TV has to reach the server at the address that you use, so it doesn't work with `localhost`.
- From the Android app, Chromecast Ultra and Google TV Streamer can get HEVC video unchanged, up to 4K and with HDR. All others,
  and everything from Chrome, get H.264 up to 1080p.
- Audio is always stereo.
