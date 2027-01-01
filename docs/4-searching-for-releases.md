# Searching for Releases

AnyStream can search sites for a movie, show, season, or episode, and shows which releases suit your library. You choose one, and
AnyStream [downloads and adds it](4-importing-downloads.md).

For what you monitor, AnyStream can also [search by itself](4-automatic-downloads.md).

## Set It Up

This requires the **Configure the server** permission. The **Downloads** page shows what is still missing.

1. Connect [qBittorrent](4-connecting-qbittorrent.md) for torrents or [SABnzbd](4-connecting-sabnzbd.md) for Usenet.
2. Open **Settings > Downloads**. Under **Search sites**, turn on the sites that you want to search.
3. Choose the [file names](4-importing-downloads.md#file-names) of your libraries.

| Site           | Kind     | Content                         |
|----------------|----------|---------------------------------|
| The Pirate Bay | Torrents | Everything                      |
| YTS            | Torrents | Movies                          |
| EZTV           | Torrents | Shows                           |
| 1337x          | Torrents | Everything                      |
| Nyaa           | Torrents | Anime, and more                 |
| NZBgeek        | Usenet   | Everything, requires an API key |

All sites are off until you turn them on. Only use them for content that you're allowed to download.

### Settings of a Site

- **API key**: You find it in your account on the site. AnyStream stores it encrypted and never shows it again. If you change the
  address, enter the key again.
- **Address**: Choose another one if the site can't be reached, or enter your own under **Other address**.
- **Priority**: Between equally good releases, the site with the higher priority is used.
- **Minimum seeders**: Torrents with fewer seeders aren't suitable.
- **Seeding goal**: How long torrents of this site are seeded. Without one, the goal of the download client applies. Whole seasons can
  have their own.
- **Languages of MULTI releases**: Some releases only say that they have several languages. Choose which ones those are on this site.
- **Searches in 24 hours** and **Downloads in 24 hours**: For sites that limit them.

**Test** searches the site once. If a site fails repeatedly, AnyStream waits longer each time before it asks again. The list of
sites shows until when. Saving its settings ends the pause.

### Quality

**Settings > Downloads > Quality** lists the qualities that titles can have, and which releases each one accepts. **Use for new titles**
changes what is selected when you add one.

## Add a Title

This requires the **Manage downloads** permission. Other users can [request a title](4-requests.md).

Search for the title with **Search**. Below the results of your libraries, **Not in your library** shows what else there is. Open a
title and choose **Add to library**. If there is more than one library or quality, you can choose. For a show, you also choose
[which episodes you want](4-automatic-downloads.md#monitor-shows), and whether AnyStream also looks for those that aired already.

For a movie, **Search now** is selected, so AnyStream downloads the best release right away. **Monitor** lets it [look for the
movie](4-automatic-downloads.md) later, too. Without **Search now**, nothing is downloaded yet. The title gets its own page, where
you can search for releases.

## Choose a Release

On the page of a title, choose **Show releases**. If there's something to play already, it's in the **More** menu. For a show, choose
the season or episode, or search for the whole show. Only then, a release with several seasons counts as suitable.

The best release that suits is at the top. A release that doesn't state a language counts as one in the original language,
but for titles that aren't in English, one that states it comes first. You can also sort by quality, size, age, seeders, or name.
Select a release to see more about it, and its page on the site. The results of fast sites appear while slow ones are still being searched. If a site fails, the reason is shown.

**Not suitable** lists the others with the most important reason, for example that the quality isn't wanted or that it's another title.
In the details, **Download anyway** ignores these reasons. This isn't possible for releases with programs or scripts in them, or if no
download client can load them.

### Replace a File

AnyStream never replaces files that you added yourself without asking. When you choose a release for a title that has one, its details
name the file, and **Download and replace** confirms it. The old file is only replaced once the new one is complete, and stays in the
recycle bin for 7 days. A season keeps the files of the episodes that you added yourself, unless you choose to replace them, too.

### Several Versions

To have a title in another quality or library too, choose **Add another version** in its **More** menu. When you then search
for releases, you choose the version. **Wanted versions** changes or removes them. Removing one keeps its files.

## Search the Sites Yourself

**Downloads > Search** searches the sites for any text. You can choose a category and the sites, and sort and filter the results.

When you download a result, choose the movie or show that it's for. Without one, it's only downloaded, and AnyStream never adds, renames,
or removes it. Users with limits on what they can see don't have this page.

## When a Release Fails

If the download of a release that suits fails, for example because parts are missing or it contains a program, AnyStream removes it,
blocks the release, and downloads the next suitable one of the same search. This doesn't happen after **Download anyway** or **Download and replace**.

Until another release is downloaded, the page of the title and **Failed** in the queue show what comes next:

- **Looking for another release**: AnyStream waits for a suitable release, for example because a site doesn't answer. You don't have to do
  anything. To choose one yourself, open the menu of the download and select **Show releases**.
- **No other release found**: Five releases failed, two failed ones still take up space in the client, no suitable release could be
  loaded for a day, or none is left. Choose one with **Show releases**.

Files of a failed torrent stay in the client if it's from a private tracker, or could be. The queue shows how much space they take up.
**Remove** deletes them if **Also delete the downloaded files** is selected.

- **Try another release** in the menu of a download removes it, blocks its release, and lets you choose another one.
- **Remove** also ends the search for another release. It only blocks the release if you select **Don't use this release again**. A release
  that failed is already blocked.
- **History** has the **Blocked releases**. **Allow** lets a release be downloaded again.
