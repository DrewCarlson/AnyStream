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
the names of its chapters, if the server has them. Media keys, headphones and the media controls of your system work too.

| Key | Action |
|---|---|
| `Space` or `K` | Play or pause |
| `←` `→` | Back or forward 10 seconds |
| `J` `L` | Back or forward 30 seconds |
| `0` to `9` | Go to 0 % to 90 % of the video |
| `↑` `↓` | Volume |
| `M` | Sound on or off |
| `C` | Subtitles on or off |
| `F` | Fullscreen |
| `P` `N` | Previous or next episode |
| `Esc` | Close the options, then switch to the small player |

`Space` presses a button instead when one has the focus. In the small player the keys only work while it has the focus.

### Installing the web app

Browsers can install AnyStream like an app, with its own window and icon: use **Install** in the address bar of Chrome or
Edge, or **Add to Home Screen** in the share menu of Safari. Chrome and Edge only offer it with HTTPS or on `localhost`.

## Your Account

Open **Settings > Account & users** in the web client, or **Profile > Account** in the apps, to:

- See the devices you are signed in with, and when they were used. An open app or browser tab counts as used.
  Sign out a lost device, or all others at once. It stops playing and has to sign in again.
- Change your password, which signs out all other devices.

Devices that signed in before the server remembered them get their name the next time they are used.

## Links to Titles

**Share** on the page of a movie, show, season or episode gives you a link like `https://media.example.com/media/…`. In
the desktop app, and in browsers without a share menu, it is copied. TVs have no such button.

- The link contains the address of the server that you use yourself. Someone outside of your network can only open it
  when you use an address that works there.
- It opens the web client. Those who aren't signed in reach the title after signing in, and only see it when they are
  allowed to.
- On phones and tablets, the web client has **Open in the app** beside it, and below the login.

The Android and iOS apps open links like `anystream://open/media/{id}?server={address}`, where `server` is optional.
Because anyone can write such links, they never play, change or sign in to anything:

- `anystream://open/play/{id}` also only shows the title, unless it comes from the launcher of your TV.
- When you are signed out, the title opens after you sign in.
- For another server than the one you use, the app asks before it contacts it. **Open here** is for another address of
  the same server, **Sign out and switch** leads to the login of the other one. Only sign in to servers that you know.

## Android

An Android client is available that provides a native experience for phones, tablets, and Google TV devices.

### Google TV

The app starts from the row of apps on your TV and is used with the arrows and **OK** of the remote control. The selected
title is slightly larger and has a border. Hold **OK** on a title for more options, such as marking it as watched.
**Right** leads to the buttons of an episode or a search result, and **Left** back to it. Text fields only open the
keyboard when you press **OK**.

When you go back, the title you came from is still selected.

#### Continue watching from the launcher

The row of your TV for what to watch next (**Continue watching** or **Play Next**) shows what you have started
and the next episodes of your shows, like the home screen. Selecting one plays it from where you left off. The row is updated whenever you open
or leave the app, so something watched on another device appears after the next start.

A title that you remove from the row only returns after you have watched it again. The row belongs to the user who is
signed in, everyone who uses the TV can see it, and signing out empties it. It needs Android 8 or newer, and not every
TV has such a row.

### Device Pairing

AnyStream supports device pairing to simplify signing in on devices where typing credentials is inconvenient
(such as a TV). To pair a device:

1. Open the AnyStream app on the device you want to pair and enter the address of your server.
2. A pairing QR code appears beside the form. This needs a TV, a tablet or a large window.
3. On a phone where you are already signed in, open **Profile**, choose **Pair Device** and scan the code.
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
| Media keys                   | Play, pause, seek, and switch to the previous or next episode                         |

The video continues at the new position shortly after the last key, press **OK** to go there at once. While you seek,
the player shows the time and the chapter, with a picture if the server has created them. Lines on the seek bar mark
the chapters.

A button skips the intro, the recap or the credits when the server [knows where they are](6-streaming.md#skipping-intros-and-credits).
On a TV it is selected when it appears, so **OK** is enough. In **Settings > Playback** you can choose to skip intros and
recaps automatically, or to turn the button off. While a screen reader is on, the controls stay visible.

## iOS / Apple TV

**Coming soon**

## Chromecast

**Coming Soon**
