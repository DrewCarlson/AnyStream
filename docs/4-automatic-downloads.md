# Automatic Downloads

AnyStream can look for the movies and episodes that you want by itself, and download them as soon as a good release appears.
What other users would like to have is in their [requests](4-requests.md), which don't depend on the settings here.

## Turn It On

First [set up searching](4-searching-for-releases.md#set-it-up): a download client, at least one site, and the file names of your
libraries. Then open **Settings > Downloads**. This requires the **Configure the server** permission.

| Automatic downloads | What happens                                                                              |
|---------------------|-------------------------------------------------------------------------------------------|
| **Off**             | Only downloads that you start.                                                            |
| **Suggest**         | AnyStream finds releases for monitored movies and episodes. You choose which to download. |
| **On**              | AnyStream downloads monitored movies and episodes as soon as a good release is found.     |

**Suggest** is selected at first, so nothing is downloaded before you turn it on.

When you select **On** and monitored movies or episodes are missing already, AnyStream shows how many there are, about how much
space they need, and how much is free:

- **Only from now on**: Those that are missing only get suggestions. What you add later is downloaded.
- **Also the missing ones**: They are downloaded one after the other, at most two movies, eight single episodes, or two
  seasons an hour.

AnyStream also tells you how many movies and episodes in your library could get a better file. When one is found, it replaces the
present file. The old file is moved to the recycle bin.

AnyStream only replaces files that it knows. Files stay if their quality isn't known, or if you chose or restored them yourself.
A release with another year in its name never replaces a file by itself either, as it can be another movie with the same title.

## Monitor Movies

AnyStream only looks for what is monitored. This requires the **Manage downloads** permission.

- **A new movie**: [Add it](4-searching-for-releases.md#add-a-title). **Monitor** and **Search now** are selected. With
  **Search now**, the best release is downloaded right away, even if automatic downloads are off. It's only offered when a site and a
  download client are on.
- **A movie in your library**: Choose **Monitor** in its **More** menu. AnyStream then looks for a better file if the quality of the
  movie allows one.
- **Several movies**: Select them in their library, and choose **Monitor** in the menu. AnyStream shows first how many are
  missing and what happens then.

**Stop monitoring** is in the same menus. It keeps the files.

## Monitor Shows

Shows aren't monitored until you turn them on, also those that are in your library already. When you
[add a show](4-searching-for-releases.md#add-a-title), or choose **Monitor** in its **More** menu, you select which episodes you want:

| Which episodes?    | What is monitored                                                           |
|--------------------|-----------------------------------------------------------------------------|
| **All episodes**   | Everything but the specials                                                 |
| **New episodes**   | Episodes that haven't aired yet                                             |
| **None**           | Nothing, until you turn on seasons or episodes yourself                     |
| **Choose seasons** | The seasons you select. A new season isn't one of them until you turn it on |

AnyStream shows how many of these episodes have aired already, about how much space they need, and how much is free. You then choose
between **Also the missing ones** and **Only from now on**. For a new show, **All episodes** and **Also the missing ones** are
selected. For a show in your library, **Only from now on** is. If AnyStream can't find out how many there are, old episodes are only
suggested.

To monitor several shows, select them in their library and choose **Monitor** in the menu. All of them then get the same choice.

Seasons and episodes can differ from that. Use the **More** menu next to the season or the episode on the page of the show:

- **Monitor season** and **Stop monitoring** for a season
- **Monitor** and **Stop monitoring** for a single episode

If you change **Monitored episodes** in the menu of the show later, AnyStream asks whether what you chose separately stays that way.

### Seasons in One Release

When a season is over and at least half of its episodes are needed, AnyStream can download all of it in one release. With Usenet, two
thirds have to be needed, as everything in a release is always loaded. Otherwise, it downloads single episodes.

Only the episodes that are needed are added to your library. Those that you deleted, turned off, or have in a quality that is as good
stay as they are. Releases with several seasons are only downloaded when you choose them yourself.

### What AnyStream Leaves to You

Sites don't always count episodes like your library. When it isn't certain which episode a release has, AnyStream never downloads it by
itself:

- **The seasons are numbered differently**: This is common for anime. Choose a suitable release once under **Show releases**. AnyStream
  then knows how the episodes of this show are counted.
- **There are several shows with this name**: Only releases with the year or country are used, until you choose **These releases are
  right** on the page of the show.
- **The order of the seasons has changed**: Choose the seasons again.
- **Specials** are only suggested, even if you monitor them, since sites number them differently.
- **Episodes that are added to an older season later**, or whose numbers change, are only suggested, too.

Releases of daily shows are named by date, and those of anime often count through all seasons. AnyStream recognizes both. If it gets
one wrong, set **Numbering** under **More** in **Monitored episodes**.

### Deleted Episodes

An episode that you delete stays away. Neither a rule, nor a search for its season, nor a release with the whole season brings it back.
To get it again, choose **Download again** in the menu of the episode, or **Download deleted episodes again** in the menu of the season.
If you choose a release yourself, you get everything in it. The list then says for example **Also brings back 2 deleted episodes**.

## See What Is Missing

**Downloads > Wanted** lists the monitored movies and shows in the web client. A show is one row that opens to its seasons and
episodes:

| List                     | Movies and episodes                                                                          |
|--------------------------|----------------------------------------------------------------------------------------------|
| **Missing**              | Released, but no good release was found yet. You see when AnyStream searches again.          |
| **Suggested**            | AnyStream found a release, and you decide.                                                   |
| **Waiting**              | A release was found, but AnyStream waits for a better one, for other downloads or for space. |
| **Not released**         | They can't be good yet, so AnyStream doesn't search for them.                                |
| **No date**              | Nobody has announced when they are released.                                                 |
| **Better file possible** | They are in your library, but a better file would replace theirs.                            |
| **File deleted**         | Their file is gone. AnyStream never downloads it again by itself.                            |
| **File unclear**         | It has several files, or its disk isn't connected. Nothing is replaced until you choose one. |
| **Managed elsewhere**    | [Another program](8-moving-from-radarr.md) still takes care of them.                         |

Lists without entries aren't shown. What you can do is next to each entry or in its menu:

- **Download** and **Not this release** answer a suggestion. A rejected release isn't suggested again.
- **Search now** searches the sites right away and downloads the best release. If it isn't released yet, AnyStream asks first, as
  releases before the date are often bad or fake. AnyStream tells you if nothing suitable is found or no site can be reached.
- **Show releases** shows [all of them](4-searching-for-releases.md#choose-a-release).
- **Download again** gets a deleted file back.
- **Choose a file** tells AnyStream which of several files belongs to the movie or episode. That file is never replaced automatically.
  For an episode, **Keep this file** does the same with its only file.
- **Search for this season** searches everything that is missing in it. Deleted episodes stay away.

The pages of movies, shows, and episodes show the same. If you delete the files of a monitored movie in the storage overview, you
can stop monitoring it there. Even if you don't, the movie isn't downloaded again. If a download for it is already running, it waits
in the queue with **Needs attention**. **Import anyway** adds it to your library, and **Remove** ends it.

### When Something Is Searched

A movie counts as released when it's available digitally or on disc. If only the cinema date is known, AnyStream estimates the date and
shows a month, like **Expected around June**. An episode counts from the day on which it airs. Without an air date, it's only suggested,
unless it comes in a release with its whole season and a later episode aired more than 30 days ago.

AnyStream regularly compares the newest releases of your sites with what you monitor. In addition, it searches for each missing movie and
episode, often in the first weeks after the release and rarely after that, so that the sites aren't asked too much. A season that is over
is searched as a whole when most of it is missing. A long show with many missing episodes therefore takes a while.

If **Search now** can't start anything yet, for example because no site can be reached, AnyStream keeps trying for up to 14 days. **Stop
monitoring** ends that, too.

## Pause

The **Automatic downloads** menu at the top of **Downloads** pauses them for an hour, until tomorrow, or until you resume them. Nothing
new starts, but downloads that are running finish. **Resume** ends the pause. This also applies to [requests](4-requests.md).

If you remove an automatic download, AnyStream only suggests releases for its movie or episodes from then on. Select
**Stop monitoring** when you don't want them at all.

After you [restore a backup](7-maintenance.md#restore-a-backup), automatic downloads are paused, since AnyStream doesn't know what
has changed since the backup. Scan your libraries first, so that AnyStream knows the files that were added since then. Check
**Downloads**, then choose **Resume**. Downloads that hadn't started when the backup was made wait for you in the queue.

## When Nothing Is Downloaded

**Downloads > Wanted** shows the reason at the top:

- **No search site is on** or **No download client is on**: Turn one on in **Settings > Downloads**.
- **Not enough space**: Free some space on this disk. AnyStream keeps some of it free.
- **Downloads at once** in **Settings > Downloads** limits how many run at the same time. Those of **Search now** count as well.
- **The clock of the server is wrong**: Correct the date of the server. Without it, AnyStream doesn't know what is released.
- **Stopped because several downloads failed or need attention**: The last five automatic downloads failed through no fault of the
  release, for example because the download client refuses them, or ten of them need your attention. Look at **Failed** and **Needs
  attention** in the queue, then choose **Continue**. Only downloads that start after that count again.

If a movie shows **Its folder has a video that isn't in your library yet**, nothing is downloaded for it, as it may be this movie. The
same can happen for a show. Scan the library.

## What Doesn't Work Yet

- In the apps, you can't choose what is monitored. Use the web client.
- All versions of a show have the same monitored episodes.
- There are no rules for words in the names of releases.
