# Importing Downloads

When you add a download for a movie or show, AnyStream follows it in [qBittorrent](4-connecting-qbittorrent.md) or
[SABnzbd](4-connecting-sabnzbd.md), names the finished files, and adds them to your library. You don't have to move or rename
anything.

AnyStream can [search sites for releases](4-searching-for-releases.md), or you add a magnet link, a torrent file, or an NZB file
yourself. Nothing is downloaded until you choose it.

## Set It Up

1. Connect [qBittorrent](4-connecting-qbittorrent.md) or [SABnzbd](4-connecting-sabnzbd.md).
2. Make sure AnyStream can find the [folder of the downloads](4-connecting-qbittorrent.md#folders) and write to your library
   folders.
3. Open **Settings > Downloads**. Under **File names**, open each library that downloads should be added to, and choose
   how its files are named.

Nothing is added to a library until its file names are set up. Downloads for it wait, and continue once you've saved the names.

## Add a Download

This requires the **Manage downloads** permission.

- On the page of a movie or show, choose **Add download** in the **More** menu. If there's nothing to play yet and no
  [search site](4-searching-for-releases.md#set-it-up) is turned on, it's the main button.
- On the **Downloads** page, click **Add download** and search for the title. It doesn't have to be in your library.

If the archives of an NZB file need a password, enter it below the file. AnyStream also finds it in the name of the file.

For a show, choose a season or episode if the name of the download doesn't tell. A download without a title is only downloaded and
never added to a library.

You can also use a finished or running download that you added in the client itself. Open **All downloads**, and choose **Import into
your library** in its menu. AnyStream never pauses, changes, or removes such a download.

## Follow It

The page of the title shows how far the download is, for everyone who can see the title. The **Queue** on the **Downloads** page has all
downloads for titles that you have access to. **History** shows what was added, replaced, and what failed.

When a release from a search doesn't work, AnyStream [tries the next one](4-searching-for-releases.md#when-a-release-fails). **Failed** in
the queue lists what didn't work, with the reason and what comes next.

**Needs attention** lists downloads that can't continue without you, with the reason and what you can do:

| Problem                                                  | What to do                                                                                                           |
|----------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------|
| It isn't clear which file is which                       | **Assign files** lets you choose the episode of each file, or the file of the movie.                                 |
| File names aren't set up                                 | **Set up file names** opens the settings.                                                                            |
| There's already a file with this name                    | **Replace file** moves the files that are named there to the [recycle bin](#replaced-files). Other episodes in them are named too. |
| The download was removed in the client, or the client in the settings | **Remove** takes it off the list.                                                                       |
| The disk of the client is full, or it can't write to its folder | Solve that where the client runs, then click **Try again**.                                                   |
| The client saved the file directly in the library        | Move it to another folder in the client, then click **Try again**.                                                   |
| The video has another quality or language                | **Import anyway** adds it as it is. If something else is wrong too, AnyStream asks again. **Remove** takes the download off the list. |
| The video has no sound, or is much shorter than the title | **Import anyway** adds it as it is, for example a silent movie. If something else is wrong too, AnyStream asks again. **Remove** takes the download off the list. |
| The file in your library was deleted during the download | **Import anyway** gets the movie back. **Remove** ends the download.                                                 |
| A backup was restored before the download started        | **Try again** starts it. **Remove** takes it off the list.                                                           |
| The copy isn't the same as the downloaded file           | Nothing was replaced or removed. Check the disks and the memory of the server, then click **Try again**.             |
| The video couldn't be checked                            | Check that FFmpeg works and the disk can be read, then click **Try again**. Nothing was removed.                     |
| Anything else, such as a folder AnyStream can't write to | Solve the problem, then click **Try again**.                                                                         |

Some downloads wait and continue by themselves, for example when the download client is paused, when it or a disk is disconnected, when
there isn't enough space, or while someone plays the file that would be replaced. AnyStream waits up to 12 hours for the player.

## File Names

**Simple** gives names like these:

```text
Movies/
  Varnholm (2019)/
    Varnholm (2019).mkv
Shows/
  The Show/
    Season 01/
      The Show - S01E01 - Pilot.mkv
```

**With quality** also adds the resolution, and the edition of a movie. The quality, codecs, and release group have
placeholders of their own. With **Custom**, you can change every name. The preview shows what the result looks like.

Files that are already in your library aren't renamed, and new files of a title go to the folder that it already has.

### Placeholders

Names consist of text and placeholders in curly brackets. These are the most useful ones. The form has more under **Placeholders**. Click
one there to insert it.

| Placeholder                                  | Example                      |
|----------------------------------------------|------------------------------|
| `{Movie Title}`, `{Series Title}`            | `Varnholm`                   |
| `{Release Year}`, `{Series Year}`            | `2019`                       |
| `{season:00}`, `{episode:00}`                | `01`                         |
| `{Episode Title}`                            | `Pilot`                      |
| `{Air-Date}`                                 | `2024-03-01`                 |
| `{TmdbId}`, `{ImdbId}`                       | `693134`                     |
| `{Quality Full}`                             | `WEBDL-1080p Proper`         |
| `{MediaInfo VideoCodec}`, `{MediaInfo AudioCodec}` | `x265`, `EAC3`         |
| `{Release Group}`                            | `GROUP`                      |

- Text inside the brackets is left out together with a missing value. `{edition-{Edition Tags}}` becomes `{edition-Director's Cut}`, or
  nothing if the movie has no special edition.
- `{movie.title}` gives the title in lower case with dots instead of spaces, and `{MOVIE TITLE}` in upper case.
- `{Movie Title:30}` shortens a long title to 30 characters.
- `{TvdbId}` is accepted in names that you already use, but AnyStream doesn't know this ID, so it's left out.
- `{season:00}` always has two digits, and `{season}` only as many as needed.

AnyStream refuses names that its own library couldn't recognize later. A movie needs its title and year. An episode needs its number or
air date.

With **Custom**, you can also choose names for specials, daily shows, and anime. **Colons in titles** sets what replaces
a colon, and **Files with several episodes** how those are named.

## Hard Links, Copies, and Moves

- **Torrents** are hard linked, so the library and the torrent share one file and the torrent keeps seeding. If the folders are on
  different disks or Docker mounts, the file is copied instead and takes up space twice.
- **Usenet** downloads are moved. SABnzbd doesn't need them anymore.

A copy gets its real name only when it's complete and has been compared with the downloaded file, so your library never contains half
a file.

### Copies Are Compared

When a file goes to another disk, AnyStream writes the copy, then reads both files again and compares every byte. Only then does the
copy replace anything, and only then can the download be removed. This includes subtitles and Usenet files that are moved to another
disk. The queue shows the progress.

- If there is a difference, AnyStream copies the file once more. If that copy is different too, the download goes to **Needs
  attention**. The downloaded file and the file in your library both stay.
- Comparing takes about as long as copying. It pauses regularly, so others can use the disks. You can remove the download at any time.
- If the server restarts during the comparison, it compares the present copy again. A copy that wasn't complete is written again.
- Hard links and moves on the same disk aren't compared, because no new data is written.

AnyStream asks the system to read from the disk instead of its memory. Not every system or file system does that. ZFS, for example,
may answer from its own cache, but has checksums for its data. Network drives and the electronics of a disk also have caches that no
program can skip. The comparison finds errors of copying. It can't tell whether a file was already damaged when it was downloaded, or
whether a disk will lose data later.

### Downloads on One Disk, Media on Another

If downloads are on an SSD and your library is on a hard disk or a RAID, every import is a copy. The torrent keeps seeding from the
SSD, so seeding doesn't read from the disks of your library. If you don't want to seed, choose
[**Don't seed**](4-connecting-qbittorrent.md#dont-seed), and the torrent leaves the SSD once your library has everything.

To find out whether files have to be copied, open the client in **Settings > Downloads** and choose **Test connection**.

Subtitles in the download are added next to the video if AnyStream can tell which video they belong to. Their name has the language
if AnyStream recognizes it. If there are several in the same language, the others get a number, such as `.en-2`. So do new ones if your
library already has different subtitles with that name.

Samples, extras, pictures, and text files are left out. So are files that AnyStream can't add, such as `.rmvb` videos, subtitles in
`.idx` and `.sub` files, and subtitles that don't belong to any video. A download with such files counts as
[partly added](#after-the-import). If a movie comes with a second, smaller video that is large enough to be another movie, that one is
left out too, and the download also counts as partly added.

## Replaced Files

A download that you add for a title replaces the files it has in this library. To keep them, select **Keep the current files** when you
add it. A file with more episodes than the new one stays, unless it has the same name and you choose **Replace file**.

- The new file is added first. The old one is only removed once the new one can be read.
- If the new file has the same name, watched state and playback positions stay with it.
- Old files go to the folder `.anystream-bin` on the same disk and are deleted after 7 days. If the disk is almost
  full, the oldest ones go earlier, but only as many as needed, only after a day, and only while the new file is there and works.
- To get one back, open **History** on the **Downloads** page and click **Restore**. The file that replaced it goes to the recycle
  bin, together with its subtitles, unless it has other episodes too.

## What Is Checked

Torrents and NZB files contain what someone else put into them. AnyStream checks them at three points:

**Before the content is downloaded**, if the client already knows the files. Downloads fail if they contain programs, scripts, or paths
that lead out of their folder, no video, only a sample, a disc image, or, for torrents, archives. The whole torrent is checked before its content is
loaded. SABnzbd only knows the names in the NZB file, and archives can hide what's inside, so most Usenet downloads are only checked when
they're finished.

**When it's finished**, the files are checked again, together with whether they fit the title. If their names look like something else,
AnyStream asks you, because you chose the title.

**Before a file is added**, AnyStream reads the video. A file fails if it can't be read, has no video, or is less than half as long as
the title. If you chose the release for the title yourself, AnyStream asks you about a video that is too short, as the known length can be
wrong. It also asks when no video has sound, since silent movies don't have any either, and when you left out a video in the client.

This is what it can't do:

- It isn't a virus scanner. It goes by names and by whether FFmpeg can read the file.
- It can't tell whether a video really shows the title. A different movie of a similar length looks right.
- It reads the start and structure of a video, not every second of it, so damage in the middle can go unnoticed.
- Downloads without a title aren't checked at all.

## After the Import

Torrents stay in qBittorrent until they reach their [seeding goal](4-connecting-qbittorrent.md#seeding), or are stopped and removed if
you choose [**Don't seed**](4-connecting-qbittorrent.md#dont-seed). Usenet downloads are removed from the history of SABnzbd, together
with what is left of their files.

Before AnyStream removes a finished download with its files, it looks again. The download stays in the client in these cases, and you
decide when to remove it:

- Only a part of it could be added to your library. Samples, extras, pictures, and text files don't count.
- Its files aren't in your library anymore, or don't have the right size. A newer download that replaced them is fine.
- AnyStream can't tell, for example because a disk is disconnected. It looks again later.

If another torrent uses the same files, or if AnyStream can't tell, only the torrent is removed and the files stay.

A download that failed because of its release, such as a broken video or the wrong language, is removed with its files. It stays if
something of it was already added to your library, if your library may use its files, if some of its files were there before the
download, or if you downloaded it without a title at first.
Torrents of private trackers stay too, once they have loaded something. With **Don't seed**, there are
[more cases](4-connecting-qbittorrent.md#refused-torrents) in which a refused torrent stays. Problems of the server, a disk, or the
client never remove anything.

Turn off **Remove finished downloads** under **Advanced** in the settings of the client to keep them there.

Removing a download from the queue doesn't remove anything from your library.
