# Moving from Radarr, Sonarr and Prowlarr

AnyStream can take over the movies of Radarr, the shows of Sonarr, and the sites of Prowlarr. All of them keep running while you try
it, and nothing changes in them.

| Radarr                                 | Sonarr                                              | Prowlarr                                           |
|----------------------------------------|-----------------------------------------------------|----------------------------------------------------|
| Movies, and whether they are monitored | Shows, and which seasons and episodes are monitored | Sites that AnyStream supports, with their priority |
| Quality profiles that are in use       | Quality profiles that are in use                    | Minimum seeders and seeding goals                  |
| Which release the files are from       | Which release the files are from                    | Limits per day                                     |
| Blocked releases                       | Blocked releases                                    |                                                    |
| File names, if a library has none yet  | File names, if a library has none yet               |                                                    |

The import was tried with Radarr 7.1 and Prowlarr 3.2. It also accepts Radarr 4 to 6 and Prowlarr 1 and 2, but these weren't tried.
For Sonarr, you need version 4 or newer.

Custom formats, lists, tags, release profiles, and size limits aren't imported. The preview shows which profiles use formats. AnyStream
takes over one Sonarr. A second one, for example for anime, can't be added.

If you use several of them, import from Radarr first, then from Sonarr. You can switch over from each at a different time.

## Before You Start

1. Add your movies and shows to [libraries](2-library-management.md) and wait until they are scanned. AnyStream and the other programs
   can use the same files.
2. Copy the API key. You find it in each program below **Settings > General**.

The key gives full access to the other program. AnyStream only uses it for the import, only sends it to the address you enter, and
doesn't store it. AnyStream only reads.

## Import

Only administrators with all permissions can import, and only in the web client. Open **Settings > Backups and import**, and choose
**Import** under **Radarr, Sonarr and Prowlarr**:

1. **Connect**: Choose the program, and enter its address and API key.
2. **Folders**: Choose which folder of this server has the movies or shows of each folder in the other program. They often have
   different names, for example with Docker. AnyStream suggests one and shows how many files it found there. What is in
   folders that you leave out isn't imported.
3. **Quality**: Choose which quality of AnyStream replaces each profile, or create a new one.
4. **Preview**: See what will be imported. What is new or has changed is selected. You can search the list, and leave some out.
5. **Result**: The import continues if you close the page. If you cancel it, everything imported so far stays.

For Prowlarr, there are no steps for folders and quality. A site that needs an API key stays off until you enter it in
**Settings > Downloads**.

A preview can be imported for 24 hours. If something changes in AnyStream meanwhile, that part isn't overwritten.

If the server restarts during an import, import again. Nothing is imported twice.

### Shows and Episodes

Sonarr counts episodes like TheTVDB, and AnyStream like TMDB unless you chose another order. AnyStream therefore compares each episode by
its file, number, title, and date. The order of your episodes doesn't change.

A show whose episodes aren't clear says so in the preview, and **Show** lists some of them. Episodes that aren't clear aren't monitored
after the import. Turn them on yourself on the page of the show. After the import, you find what wasn't fully imported in the menu next
to the program.

Files that were deleted in Radarr or Sonarr count as deleted in AnyStream too, even if they are still monitored there. They aren't
downloaded unless you choose **Download again**. AnyStream learns that from the history of the other program. If that was cleaned
up, a deleted file only looks missing.

### Files Without a Known Source

For some files, the other program doesn't know which release they are from, for example because they were there before it or were
renamed. AnyStream then doesn't know how good they are, and never replaces them by itself. The preview shows how many there are. To
get a better file for one of them, choose a release yourself with **Show releases**.

### Import Again

You can import as often as you like until you switch over:

- **Changed**: Only the other program has changed them. They are selected.
- **Changed in both**: What you set in AnyStream stays. To use the other values, set them in AnyStream. Only file names can be
  selected here, to use the ones of the other program.
- **Removed there**: They are no longer in the other program. Select them if AnyStream should stop monitoring them.
  Sites that are no longer in Prowlarr are turned off when you select them.
- **Removed here**: You have removed them in AnyStream. Select them to get them back.

If you go back to an earlier step, your selection stays.

If much is different or the program has another address, AnyStream asks if it's still the same one. Answer **No** if you've set up a new
one.

## Switch Over

After the import, Radarr keeps taking care of its movies, and Sonarr of its shows. AnyStream doesn't download, replace, or rename them by
itself, and only shows suggestions. When you're ready, do this for Radarr or Sonarr:

1. Let its running downloads finish.
2. Import once more. The import can't be older than a day.
3. Turn off the program or its automatic search. Otherwise, both download the same movies or episodes.
4. Choose **Switch over** next to it in **Settings > Backups and import**.
5. Choose whether movies or episodes that are missing already are downloaded, too. With **Only from now on**, AnyStream only suggests
   releases for them.

This doesn't turn on [automatic downloads](4-automatic-downloads.md), and AnyStream tells you when they are off or set to **Suggest**.
Change them in **Settings > Downloads**. The question also shows how many movies or episodes could get a better file. When automatic
downloads are on, better releases also replace files that are there already.

The disks of your libraries have to be connected when you switch over. Movies and episodes whose files the other program had and
AnyStream doesn't find count as deleted, so they aren't downloaded unless you choose **Download again**. The question shows how many
there are.

Torrents that are still seeded stay in your download client, and AnyStream doesn't remove them.

If you import again after you switched over, the other program only takes care of what is new. Switch over again for that. What has changed
there isn't selected anymore, as AnyStream takes care of it now. If you select old movies or episodes that were turned on there,
AnyStream only suggests releases for them.

To go back, choose for example **Let Radarr take care again** in the menu next to it, and turn on the program again. **Remove** forgets the
program and keeps everything that was imported. It's only available once the program doesn't take care of anything.
