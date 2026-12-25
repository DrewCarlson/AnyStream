# Clients and Mobile Applications

AnyStream makes your library accessible from anywhere with native web and mobile applications.
More devices will be supported in the future.

## Web

AnyStream provides a built-in website to view and manage your library.
The web client is served automatically by the AnyStream server and is accessible at your server's URL
(e.g. `http://localhost:8888`).

The web client supports:

- Browsing your movie and TV show libraries
- Searching your collection
- Streaming media with adaptive transcoding
- Managing library directories and scanning
- User and invitation management (admin)
- Monitoring active playback sessions and server logs (admin)

### Player

The video keeps playing in a small player while you browse. Move along the seek bar to see pictures of the video and
the names of its chapters, if the server has them. **Audio and subtitles** has its own button, and **Settings** next to it
has the quality, the speed, the chapters, the sleep timer and a list of the keyboard shortcuts. Media keys, headphones and the media controls of your system work too.

Next to the length of the video you see when it ends at the present speed, also in the apps. **Copy link to this moment** in
the settings copies a link to the page of the title, where the main button then plays it from there. Only people with an
account on your server can open it.

| Key | Action |
|---|---|
| `Space` or `K` | Play or pause |
| `←` `→` | Back or forward 10 seconds |
| `J` `L` | Back or forward 30 seconds |
| `0` to `9` | Go to 0 % to 90 % of the video |
| `↑` `↓` | Volume |
| `M` | Sound on or off |
| `C` | Subtitles on or off |
| `G` `H` | Text subtitles 0.1 seconds earlier or later |
| `F` | Full screen |
| `P` `N` | Previous or next episode |
| `Esc` | Close the settings, then switch to the small player |
| `?` | Show these shortcuts |

`Space` presses a button instead when one has the focus. In the small player the keys only work while it has the focus.

### Reading

Books and comics open with **Read** and continue where you stopped, also when that was on another device.

- **EPUB** books show one chapter after the other. The size of the text and the colors are remembered by the browser, and
  the contents lead to a chapter. Links to websites don't work, and nothing in a book can run or load anything else.
- **Comics** show one page at a time. Turn them with the arrow keys, `Page Up` and `Page Down`, the space bar, or at the
  edges of the page. **Read right to left** changes the direction for manga, which is remembered for each comic, and
  **Fit to the width** makes tall pages larger.
- **PDF** files use the viewer of the browser. It doesn't tell AnyStream which page it shows, so enter the page at the top
  before you close the book to continue there.

The apps have the same reader for comics, where two fingers or a double tap zoom in. On phones and tablets they also read
EPUB files, with the same contents, text size and colors. There, a link to a website opens in the browser when you press
it. PDF files, and EPUB files on a TV or in the desktop app, open in the browser or another app, which doesn't tell where
you stopped. **Open in another app** is also in the menu of the EPUB reader. The address of an open book works without a
login for a day, so don't share it.

### Reading apps

Apps for books and comics that know OPDS catalogs, such as KOReader, Moon+ Reader, Panels and Chunky, can browse, search
and download what is in your book libraries:

1. In the web client, open **Settings > Account** and create an [API key](8-api-and-webhooks.md#api-keys) for the app. It
   can be one that only reads.
2. Add a catalog in the app with the address of your server and `/opds`, for example `https://media.example.com/opds`.
3. Enter your user name, and the API key as the password. For a profile, create the key in the profile and enter its name.

The catalog has the new books, those that you have begun, and the books, authors and series of each library, with the same
limits as everywhere else. Apps that support page streaming, like Panels and Chunky, show the pages of a comic without
downloading it first, and start where you stopped in AnyStream. What you read in these apps isn't told to AnyStream.

Use HTTPS when the server can be reached from the internet, because these apps send the key with every request. Your own
password never works here.

### Installing the web app

Browsers can install AnyStream like an app, with its own window and icon: use **Install** in the address bar of Chrome or
Edge, or **Add to Home Screen** in the share menu of Safari. Chrome and Edge only offer it with HTTPS or on `localhost`.
Press and hold its icon, or right-click it, to go straight to the search, new episodes or playlists.

With HTTPS or on `localhost`, the browser also keeps the files of the app, so it starts faster, and a page tells when the
server can't be reached and opens the app again as soon as it can. Your library, streams and login are never stored by it,
so the web app doesn't work offline.

## Your Account

Open **Settings > Account** in the web client, or **Profile > Account** in the apps, to:

- See the devices you are signed in with, and when they were used. An open app or browser tab counts as used.
  Sign out a lost device, or all others at once. It stops playing and has to sign in again.
- Change your password, which signs out all other devices.
- Ask for a code after your password, see [Two-Step Login](#two-step-login).
- Connect [Trakt, Last.fm or ListenBrainz](#connected-accounts).
- Create [API keys](8-api-and-webhooks.md#api-keys) for other programs in the web client, and revoke them everywhere.

Devices that signed in before the server remembered them get their name the next time they are used.

## Two-Step Login

With two-step login, somebody who knows your password still can't sign in without your phone:

1. Choose **Set up** under **Two-step login** in your account, and enter your password.
2. Scan the QR code with an authenticator app like the one you use for other websites, or enter the key there.
3. Enter the code that the app shows. From now on each login with your password needs one, on every device.
4. Write down the ten recovery codes. Each replaces a code once when you don't have your phone, and they are only shown
   this time. You can create new ones, which replace the old ones.

Each code works once, and after ten wrong ones you have to wait. When a correct code is refused, check that the server and
your phone have the right time. They can differ by 30 seconds.

Devices that you sign in by scanning their QR code need no code, neither do logins with an
[identity provider](5-oidc-authentication.md), [API keys](8-api-and-webhooks.md#api-keys) and switching between
[household profiles](#household-profiles). Turning two-step login off needs your password.

!!! note

    Apps from before two-step login can't ask for the code and show "Wrong username or password". Update them, or sign
    them in with their QR code.

If you lose your phone and the recovery codes, an administrator can choose **Remove two-step login** in **Settings >
Users**. This signs you out everywhere, and your password is enough again. When this happens to the only
administrator, stop the server and run this in its database:

```sql
DELETE FROM user_recovery_code WHERE user_id = (SELECT id FROM user WHERE username = 'admin');
DELETE FROM user_two_step WHERE user_id = (SELECT id FROM user WHERE username = 'admin');
```

## Connected Accounts

The server can send what you finish or listen to from any of your devices to your account at

- [Trakt](https://trakt.tv), for movies and episodes,
- [Last.fm](https://www.last.fm) and [ListenBrainz](https://listenbrainz.org), for music.

Open **Settings > Account** in the web client, or **Profile > Account** in the apps, and choose **Connect**. ListenBrainz asks
for the token from your settings there. For the others, open the page that is shown and allow the connection. Trakt also
asks for the code.

- Movies and episodes are sent when you have watched them to the end, or when you mark them as watched. A track counts
  after half of it or four minutes. What you have watched before, or import from another server, isn't sent.
- When the service or your internet connection doesn't work, the server keeps everything and tries again later.
- If you remove the mark of a title before it was sent, it isn't sent. Nothing is ever deleted at the service.
- Each profile of a household connects its own accounts. Nothing is sent for the others.
- **Disconnect** also forgets what wasn't sent yet. You can remove the permission of AnyStream in the settings of the
  service as well.

Last.fm and Trakt are only offered when an administrator has entered keys for them in **Settings > Integrations**:

- Last.fm: [create an API account](https://www.last.fm/api/account/create) and copy the API key and the shared secret. The
  callback address can stay empty.
- Trakt: [create an application](https://trakt.tv/oauth/applications/new) with the redirect URI
  `urn:ietf:wg:oauth:2.0:oob`, and copy the client ID and the client secret.

The keys and your accounts are never shown again, not even to administrators.

## Managing the Server in the Apps

Administrators find what they need on the go under **Profile > Server** in the apps. Each part is only there with the
permission for it:

- **Playing now** shows who plays what and whether it is converted, and stops it. The user can start it again.
- **Conversion** shows what is converted at the moment, and what the graphics hardware does.
- **Libraries** starts a scan, and shows what the last ones have found.
- **Storage** shows [what takes space](2-library-management.md#storage), and removes titles, versions and what the server
  made itself.
- **Reported problems** are what users have reported. Answer and close them.
- **Background tasks** run by themselves, or when you choose **Run now**.
- **Users** lists everybody, and creates invites. Choose an age limit and the libraries for the invited person, then share
  the link or tell them the code.

Everything else, like permissions and settings, is in the web client.

## Household Profiles

People who share an account on one device, like a family with a TV, can each have a profile with their own history,
positions, watchlist, playlists, ratings and limits. Profiles have no password. Everyone in the household can switch
between them:

- in the apps with **Profile > Switch profile**
- in the web client with **Switch profile** in the menu of the user, or in **Settings > Profiles**

The app starts at the home screen of the next person, nothing of the one before stays open. In the web client all tabs of
the browser change with it.

**Managing profiles**

The user who signs in with a password manages the profiles, up to ten, in the web client under **Settings >
Profiles**:

- Give each a name and a color, and choose what it can see. A profile never sees more than you do yourself.
  With an age limit, music is hidden unless you turn on **Show titles without a known rating**, because it has no ratings.
- Set a PIN of 4 to 8 digits for a profile or for yourself. Others need it to switch to that person. After ten wrong
  PINs they have to wait. You can always change or remove a PIN, so nobody is locked out.
- Delete a profile with everything it has watched.
- Choose with **Viewing time** how long and when it can watch on each day of the week, see below.

**Viewing time**

Open **Viewing time** next to a managed profile under **Settings > Profiles** in the web client, or in the apps under
**Profile > Switch profile**. For each day of the week you choose how much can be watched and between which hours. Days
start at midnight in the time zone that is shown there, which is the one of the device where you first saved it.

- Movies, episodes and their extras count while they play, on all devices together. Pauses don't. Two devices that play at
  the same time use the time once. Music and audiobooks can always be played.
- The player tells when 5 minutes are left and again for the last one. After that it stops and the position is kept.
- You can add 15 or 30 minutes for today at any time, also when the time is over or outside of the usual hours.
- Downloads can be played without the server, so it can't stop them. Their time counts as soon as the device is connected
  again.

Set a PIN for yourself as well, otherwise a child can simply switch to you.

Managed profiles can only watch. They can't change other profiles or the server.

!!! important

    If you can manage the server or its libraries, set a PIN for yourself. Without one, nobody can switch back to you
    from another profile, and you have to sign out and sign in with your password.

Your list of devices also shows those that use one of your profiles. When you sign them out, change your password or sign
out all other devices, the profiles there are signed out as well.

Administrators see profiles below the user who manages them. They can limit, disable and delete them.

## Finding Your Server

The Android, Android TV, iOS and desktop apps list the servers in your network below the field for the address, when you
sign in or create an account. Choose one and the app connects to it. If it has several addresses, the app uses the first
one that answers and shows it in the field.

- Any device in the network can call itself an AnyStream server. Check the address below the name before you enter your
  password, especially in networks that others use too.
- iOS asks for access to the local network the first time. Without it nothing is listed, and local addresses don't work.
  Change it in the iOS settings under **Privacy & Security > Local Network**.
- [Configure Server](installation/configure-server.md#finding-the-server-in-the-local-network) tells what to check when
  your server is missing.

## Links to Titles

**Share** in the **More** menu of a movie, show, season or episode gives you a link like `https://media.example.com/media/…`. In
the desktop app, and in browsers without a share menu, it is copied. TVs have no such action.

- The link contains the address of the server that you use yourself. Someone outside of your network can only open it
  when you use an address that works there.
- It opens the web client. Those who aren't signed in reach the title after signing in, and only see it when they are
  allowed to.
- On phones and tablets, the web client has **Open in the app** beside it, and below the login.

The Android and iOS apps open links like `anystream://open/media/{id}?server={address}`, where `server` is optional.
Because anyone can write such links, they never play, change or sign in to anything:

- `anystream://open/play/{id}` also only shows the title, unless it comes from the launcher of your TV or the widget.
- When you are signed out, the title opens after you sign in.
- For another server than the one you use, the app asks before it contacts it. **Open here** is for another address of
  the same server, **Sign out and switch** leads to the login of the other one. Only sign in to servers that you know.

## Android

An Android client is available that provides a native experience for phones, tablets, and Google TV devices.

### Google TV

The app starts from the row of apps on your TV and is used with the arrows and **OK** of the remote control. The selected
title is slightly larger and has a border. Hold **OK** on a title for more options, such as marking it as watched.
**Right** leads to the buttons of an episode or a search result, and **Left** back to it. Text fields only open the
keyboard when you press **OK**. The play key plays the selected title without opening it.
While music plays, the key for play and pause pauses the music first.

When you go back, the title you came from is still selected, also when it has moved to the start of its row because you
have watched it.

#### Continue watching from the launcher

The row of your TV for what to watch next (**Continue watching** or **Play Next**) shows what you have started
and the next episodes of your shows, like the home screen. Selecting one plays it from where you left off. The row is updated whenever you open
or leave the app, so something watched on another device appears after the next start.

A title that you remove from the row only returns after you have watched it again. The row belongs to the user who is
signed in, everyone who uses the TV can see it, and signing out or switching to another profile empties it. What you had
removed can then return. It needs Android 8 or newer, and not every TV has such a row.

AnyStream also adds a channel called **Continue watching** with the same titles in the same order, once there is
something to continue. Signing out or switching to another profile empties it, too. You can move or hide it in the
settings of your home screen. What you remove from the row stays in the channel, and the other way round.

### Android Auto

In a car, **AnyStream** is among the apps for music. Sign in on your phone first. You find your playlists, albums, artists and
audiobooks there, as far as you have libraries for them, and can search by voice.

- A track goes on with the rest of its album or playlist, **Shuffle** at the top of the list mixes it.
- Books that you have started come first and go on where you stopped. The buttons beside play skip 30 seconds.
- It is the same player as on the phone: the queue, shuffle, repeat and your position are the same in both.
- When Android Auto doesn't list the app, allow it under **Customize launcher** in the settings of Android Auto. Apps that
  weren't installed from the store also need **Unknown sources** in its developer settings.

Only Android Auto, the Google Assistant and apps that you gave access to your notifications or that belong to the system can
open your library. Other apps are refused.

### Widget and Shortcuts

- Add the widget **Continue watching** to your home screen to go on with a movie or episode in one tap. Make it higher to see up to
  five of them. It is updated when you leave the app and about every two hours. It belongs to the user who is signed in, and is
  emptied after signing out or switching to another profile.
- Hold the icon of the app for **Continue watching**, which plays what you watched last, **Search** and **Downloads**.

TVs have neither, they show the same titles in [their launcher](#continue-watching-from-the-launcher).

### Downloads

Phones and tablets can keep movies, episodes, music and audiobooks to play them without a connection. Open a title and choose
**Download** in the **More** menu. The page then shows how far it is, and leads to **Profile > Downloads**, where you play and delete what
is on the device. When the server can't be reached, **Open downloads** on the home screen leads there as well.

- You get the original file with all of its audio tracks and text subtitles. Subtitles that are pictures need the server.
  So do [DVDs and Blu-rays](2-library-management.md#dvds-and-blu-rays), which can't be downloaded.
- Choose a smaller **Quality** in **Profile > Downloads** to save space. The server then
  [converts the file first](6-streaming.md#converted-downloads), as it does with files that the device can't play. That can
  take as long as the video. The transfer starts when the file is ready, or the next time that you open the app.
- **Keep episodes on this device** in the **More** menu of a show always has the next 1, 3, 5 or 10 episodes on the device. Those that you have
  watched are deleted and replaced by the following ones. Episodes that you download yourself stay. Android looks for new
  ones about every 6 hours, on iPhones and iPads it happens when you open the app. Change it in **Profile > Downloads**.
- Albums, music playlists and audiobooks are downloaded as a whole, from the menu on their page. A file that several of them
  have is only there once. When you change a playlist, its download follows the next time that you open the app. Files that
  the device can't play stay on the server, as sound isn't converted for downloads.
- An audiobook continues where you stopped, on this or another device. Without a connection the player keeps your position
  and sends it later. The speed is the one that the server had last. Music that you play from a download isn't in your statistics.
- Downloads wait for Wi-Fi, unless you turn on **Download over mobile data**. They continue in the background and where
  they stopped, one after the other. The system can end them when you close the app from the list of recent apps, they
  continue when you open it again.
- At least 500 MB of the device stay free. A download that doesn't fit doesn't start.
- What you watch without a connection reaches the server once there is one again: your position, what you have watched and
  your history. When you continued on another device in the meantime, the newer position stays.
- Downloads belong to the user who is signed in. Other users of the device don't see them, and signing out deletes them,
  also when you do it to follow a link to another server.
- The app asks the server about its downloads whenever it is opened. It deletes titles that you may no longer see, and
  tells you when the server has a newer file. Downloads of titles that were removed from the server stay.

TVs and the desktop app can't download.

### Device Pairing

AnyStream supports device pairing to simplify signing in on devices where typing credentials is inconvenient
(such as a TV). To pair a device:

1. Open the AnyStream app on the device you want to pair and enter the address of your server.
2. A pairing QR code appears beside the form. On phones and in small windows, choose **Sign in with a QR code** first.
3. On a phone where you are already signed in, open **Profile**, choose **Pair a device** and scan the code.
4. The new device will be signed in automatically, with the permissions of the device that approved it.

Codes are only valid for a short time. Select **New code** when yours has expired, or **Try again** when none could be loaded,
for example because a proxy in front of the server doesn't forward WebSockets.

## Desktop

An experimental desktop client is available for macOS, Windows, and Linux using a native UI.

All screens can be used with the keyboard: the arrows or **Tab** move the selection, **Enter** opens it, and holding
**Enter** on a title shows more options.

## Player Controls

The Android, iOS and desktop apps share one player, which works with a finger, a mouse, a keyboard and a remote control:

| Key                          | What it does                                                                          |
|------------------------------|---------------------------------------------------------------------------------------|
| **OK**, **Enter**, **Space** | Play and pause, or press the selected button                                          |
| **Left**, **Right**          | Seek by 10 seconds, faster while held, or select another button                       |
| **Up**, **Down**, **Tab**    | Show the controls and select a button or the seek bar                                 |
| **Back**, **Esc**            | Close the options, then the full screen, then the controls, then the player           |
| **F**                        | Full screen in the desktop app                                                        |
| Media keys                   | Play, pause, seek, stop, and switch to the previous or next episode                   |
| Captions, audio, menu        | Open the playback options                                                             |

The video continues at the new position shortly after the last key, press **OK** to go there at once. While you seek,
the player shows the time and the chapter, with a picture if the server has created them. Lines on the seek bar mark
the chapters. **Chapters** in the playback options lists them with their pictures to continue at one of them.

Tap twice on the left or right side of the picture to seek by 10 seconds, and go on tapping to seek further. With a mouse, a
double click or the button at the top fills the screen.

A button skips the intro, the recap or the credits when the server [knows where they are](6-streaming.md#skipping-intros-and-credits).
On a TV it is selected when it appears, so **OK** is enough. In **Settings > Playback** you can choose to skip intros and
recaps automatically, or to turn the button off. While a screen reader is on, the controls stay visible.

### Quality on Mobile Data

Set **Maximum quality on mobile data** in **Profile > Playback** on a phone or tablet to use less data on the way and
still get the original at home. See [Quality](6-streaming.md#quality).

## Theme Music

The pages of movies and shows can quietly play their music, if the library [has some](2-library-management.md#theme-music).
Turn it on for each device in **Settings > Playback** of the web client or **Profile > Playback** of the apps. It plays
once, continues while you go on to a season or an episode of the same show, and stops when you leave, play something or
switch to another app or tab.

It stays silent while you use the music player of AnyStream, while other apps play music, and on iPhones that are muted.
Nothing is loaded when the device saves data: **Data Saver** in mobile networks on Android, **Low Data Mode** on
iOS, and the setting of browsers that have one. Browsers only allow sound after you have clicked something.

## Cinema Mode

Movies can start like in the cinema, with up to three trailers of other movies in your library. Turn it on in
**Settings > Playback** of the web client or **Profile > Playback** of the apps. It applies to all your devices, but not
to other users.

- The trailers are [files next to your movies](2-library-management.md#extras). They are chosen at random from movies that
  you may see and have neither watched nor started. A movie with an age rating has no trailers with a higher one.
- **Skip** goes on to the next one, **Skip all** to the movie. Nothing about them is stored, so they aren't in your
  history.
- Nothing plays before episodes, before a movie that continues where you stopped, before downloads and while you are
  watching together.

Administrators can show a video of their own right before the movie. Put one or more into a folder that the server can
read, and enter it as **Folder with videos before a movie** in **Settings > Maintenance > All server settings**. One of
them is chosen at random. The folder should be outside of your libraries, and only users with cinema mode see its videos.

## Controlling Other Devices

Open the devices button in the web client, on the page of a title in the apps or in a player to see your other apps and
browser tabs that are open now. It is only shown when the server supports it.

- **Control** plays, pauses, seeks and stops what runs there, and changes the audio track, the subtitles and the volume.
  iPhones and iPads, and TVs with a fixed volume, don't let an app change the volume.
- **Play on** continues the title on the other device, for example on your TV. AnyStream has to be open there.
- Players of older apps are listed as well, but can only be stopped.

You only see and control the devices where you are signed in yourself, with the same profile. Music and audiobooks
aren't listed.

## Watching Together

Several users of the same server can watch a title at the same moment, each with their own quality, audio track and
subtitles:

1. Open the devices button on the page of the title or in the player, and choose **Start a group**.
2. Open it again to invite somebody who is online, or to share an invitation as a link. Only users who may see the title
   can join, and joining is always up to them.

Everybody can pause, seek and choose another title, for the whole group. When a player has to load, the others wait up to
30 seconds for it, then go on without it. Small differences are made up for by playing slightly faster or slower, so the
speed can't be changed.

- Closing the player leaves the group, and so does the sleep timer. The group goes on until the last one leaves, no matter
  who started it.
- After a lost connection you have 30 seconds to return, meanwhile your player goes on.
- Those who may not see the next title leave the group when it starts.
- Groups aren't stored, they end when the server restarts.

Both features need a proxy in front of the server to forward WebSockets.

## iPhone and iPad

The iOS app runs on both. For now it has to be built with Xcode. On an iPad it can be used in all
orientations and beside other apps. The tabs, the size of the posters and the columns follow the size of its window.

## Apple TV

**Coming soon**

## TVs Without an App

Older TVs, receivers and players that support DLNA can browse the movies and shows of AnyStream and play them. It is off
by default. In **Settings > Integrations**, enter a username at **User for TVs without an app** first, then turn on
**Play on TVs without an app**. The server appears as **AnyStream** in the list of sources or media servers of the TV
within a few seconds.

- **Nobody has to sign in.** Everyone in the home network can see and play what the chosen user can. Create a user for it
  with an [age limit and libraries](2-library-management.md) that suit the whole family. Its
  [stream limits](6-streaming.md#limit-users) apply as well, and each TV counts as one stream.
- Only devices in the **Home network** of **Settings > Network and access** are answered, and nothing can be changed. Leave it
  off when the port of the server is open to the internet and visitors appear with a private address, which can happen
  [in Docker or behind a proxy](6-streaming.md#outside-the-home).
- TVs get the original file, or a converted one with H.264 up to 1080p. AnyStream doesn't know what a TV can play, so the
  one that most can play is first in the list. Some TVs let you choose, others always take the first.
- Seeking works in original files. In converted ones it depends on the TV.
- Subtitle files next to the video and those from online providers are offered as SRT, in the language that the user
  prefers. Not all TVs show them, and subtitles inside of the video are left to the TV.
- Music isn't offered, and [DVDs and Blu-rays](2-library-management.md#dvds-and-blu-rays) only converted.
- TVs don't tell what was watched, so it isn't remembered.
- The TV has to reach the server with its address in the network, without HTTPS. It finds the server with UDP port 1900.
  In Docker, that needs the [network of the host](installation/docker.md#tvs-without-an-app).

## Chromecast

**Coming Soon**
