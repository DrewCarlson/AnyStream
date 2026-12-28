# Automatic Downloads

AnyStream can look for the movies that you want by itself, and download them as soon as a good release appears. For now, this only
works for movies. For shows, [search for releases](4-searching-for-releases.md) yourself.

## Turn It On

First [set up searching](4-searching-for-releases.md#set-it-up): a download client, at least one site, and the file names of your
libraries. Then open **Settings > Downloads**. This requires the **Configure the server** permission.

| Automatic downloads | What happens                                                                               |
|---------------------|--------------------------------------------------------------------------------------------|
| **Off**             | Only downloads that you start.                                                             |
| **Suggest**         | AnyStream finds releases for monitored movies, and you choose which ones to download.      |
| **On**              | AnyStream downloads monitored movies as soon as a good release is found.                   |

**Suggest** is selected at first, so nothing is downloaded before you turn it on.

When you select **On** and monitored movies are missing already, AnyStream shows how many there are, about how much space they need,
and how much is free:

- **Only from now on**: Those movies only get suggestions. Movies that you add later are downloaded.
- **Also the missing ones**: They are downloaded one after the other, at most two an hour.

AnyStream also tells you how many movies in your library could get a better file. When one is found, it replaces the present file.
The old file is moved to the recycle bin.

AnyStream only replaces files that it knows. Files stay if their quality isn't known, or if you chose or restored them yourself.
A release with another year in its name never replaces a file by itself either, as it can be another movie with the same title.

## Monitor Movies

AnyStream only looks for movies that are monitored. This requires the **Manage downloads** permission.

- **A new movie**: [Add it](4-searching-for-releases.md#add-a-title). **Monitor** and **Search now** are selected. With
  **Search now**, the best release is downloaded right away, even if automatic downloads are off. It's only offered when a site and a
  download client are on.
- **A movie in your library**: Choose **Monitor** in its **More** menu. AnyStream then looks for a better file if the quality of the
  movie allows one.
- **Several movies**: Select them in their library, and choose **Monitor** in the menu. AnyStream shows first how many are
  missing and what happens then.

**Stop monitoring** is in the same menus. It keeps the files.

## See What Is Missing

**Downloads > Wanted** lists the monitored movies in the web client:

| List                     | Movies                                                                                       |
|--------------------------|----------------------------------------------------------------------------------------------|
| **Missing**              | Released, but no good release was found yet. You see when AnyStream searches again.           |
| **Suggested**            | AnyStream found a release, and you decide.                                                   |
| **Waiting**              | A release was found, but AnyStream waits for a better one, for other downloads or for space.  |
| **Not released**         | They can't be good yet, so AnyStream doesn't search for them.                                 |
| **No date**              | Nobody has announced when they are released.                                                 |
| **Better file possible** | They are in your library, but a better file would replace theirs.                            |
| **File deleted**         | Their file is gone. AnyStream never downloads it again by itself.                            |
| **File unclear**         | It has several files, or its disk isn't connected. Nothing is replaced until you choose one.  |
| **Managed elsewhere**    | [Radarr](8-moving-from-radarr.md) still takes care of them.                                   |

Lists without movies aren't shown. What you can do is next to each movie or in its menu:

- **Download** and **Not this release** answer a suggestion. A rejected release isn't suggested again.
- **Search now** searches the sites right away and downloads the best release. If the movie isn't released yet, AnyStream asks first, as
  releases before the date are often bad or fake. AnyStream tells you if nothing suitable is found or no site can be reached.
- **Show releases** shows [all of them](4-searching-for-releases.md#choose-a-release).
- **Download again** gets a deleted file back.
- **Choose a file** tells AnyStream which of several files belongs to the movie. That file is never replaced automatically.

The page of a movie shows the same. If you delete the files of a monitored movie in the storage overview, you can stop monitoring it there.
Even if you don't, the movie isn't downloaded again. If a download for it is already running, it waits in the queue with **Needs
attention**. **Import anyway** adds it to your library, and **Remove** ends it.

### When a Movie Is Searched

A movie counts as released when it's available digitally or on disc. If only the cinema date is known, AnyStream estimates the date and
shows a month, like **Expected around June**.

AnyStream regularly compares the newest releases of your sites with your movies. In addition, it searches for each missing movie, often
in the first weeks after the release and rarely after that, so that the sites aren't asked too much.

If **Search now** can't start anything yet, for example because no site can be reached, AnyStream keeps trying for up to 14 days. **Stop
monitoring** ends that, too.

## Pause

The **Automatic downloads** menu at the top of **Downloads** pauses them for an hour, until tomorrow, or until you resume them. Nothing
new starts, but downloads that are running finish. **Resume** ends the pause.

If you remove an automatic download, AnyStream only suggests releases for its movie from then on. Select **Stop monitoring** when you
don't want the movie at all.

After you [restore a backup](7-maintenance.md#restore-a-backup), automatic downloads are paused, since AnyStream doesn't know what has changed since the
backup. Scan your libraries first, so that AnyStream knows the files that were added since then. Check **Downloads**, then choose
**Resume**. Downloads that hadn't started when the backup was made wait for you in the queue.

## When Nothing Is Downloaded

**Downloads > Wanted** shows the reason at the top:

- **No search site is on** or **No download client is on**: Turn one on in **Settings > Downloads**.
- **Not enough space**: Free some space on this disk. AnyStream keeps some of it free.
- **Downloads at once** in **Settings > Downloads** limits how many run at the same time. Those of **Search now** count as well.
- **The clock of the server is wrong**: Correct the date of the server. Without it, AnyStream doesn't know what is released.
- **Stopped after several failures**: Several downloads in a row failed, for example because the download client refuses them. Look at
  **Failed** in the queue, then choose **Continue**.

If a movie shows **Its folder has a video that isn't in your library yet**, nothing is downloaded for it, as it may be this movie. Scan the
library.
