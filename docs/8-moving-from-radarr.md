# Moving from Radarr and Prowlarr

AnyStream can take over the movies of Radarr and the sites of Prowlarr. Both keep running while you try it, and nothing changes in
them.

| Radarr                                             | Prowlarr                                               |
|----------------------------------------------------|--------------------------------------------------------|
| Movies, and whether they are monitored             | Sites that AnyStream supports, with their priority     |
| Quality profiles that are in use                   | Minimum seeders and seeding goals                      |
| Which release the files are from                   | Limits per day                                         |
| Blocked releases                                   |                                                        |
| File names, if a library has none yet              |                                                        |

The import was tried with Radarr 7.1 and Prowlarr 3.2. It also accepts Radarr 4 to 6 and Prowlarr 1 and 2, but these weren't tried.

Custom formats, lists, tags, and size limits aren't imported. The preview shows which profiles use formats.

## Before You Start

1. Add your movies to a [library](2-library-management.md) and wait until it's scanned. AnyStream and Radarr can use the same files.
2. Copy the API key. You find it in Radarr or Prowlarr below **Settings > General**.

The key gives full access to the other program. AnyStream only uses it for the import, only sends it to the address you enter, and
doesn't store it. AnyStream only reads.

## Import

Only administrators with all permissions can import, and only in the web client. Open **Settings > Backups and import**, and choose
**Import** under **Radarr and Prowlarr**:

1. **Connect**: Choose the program, and enter its address and API key.
2. **Folders**: Choose which folder of this server has the movies of each folder in Radarr. They often have different names, for example
   with Docker. AnyStream suggests one and shows how many files it found there. Movies in folders that you leave out aren't imported.
3. **Quality**: Choose which quality of AnyStream replaces each profile, or create a new one.
4. **Preview**: See what will be imported. New and changed movies are selected. You can search for movies, and leave some out.
5. **Result**: The import continues if you close the page. If you cancel it, everything imported so far stays.

For Prowlarr, there are no steps for folders and quality. A site that needs an API key stays off until you enter it in
**Settings > Downloads**.

A preview can be imported for 24 hours. If something changes in AnyStream meanwhile, that part isn't overwritten.

If the server restarts during an import, import again. Nothing is imported twice.

### Import Again

You can import as often as you like until you switch over:

- **Changed**: Only Radarr has changed these movies. They are selected.
- **Changed in both**: What you set in AnyStream stays. To use the values of Radarr, set them in AnyStream. Only file names can be
  selected here, to use the ones of Radarr.
- **Removed there**: They are no longer in Radarr. Select them if AnyStream should stop monitoring them.
  Sites that are no longer in Prowlarr are turned off when you select them.
- **Removed here**: You have removed them in AnyStream. Select them to get them back.

If you go back to an earlier step, your selection stays.

If many movies are different or Radarr has another address, AnyStream asks if it's still the same Radarr. Answer **No** if you've set up a new one.

## Switch Over

After the import, Radarr keeps taking care of its movies. AnyStream doesn't download, replace, or rename them by itself, and only
shows suggestions. When you're ready:

1. Let running downloads finish in Radarr.
2. Import once more. The import can't be older than a day.
3. Turn off Radarr or its automatic search. Otherwise, both download the same movies.
4. Choose **Switch over** next to Radarr in **Settings > Backups and import**.
5. Choose whether movies that are missing already are downloaded, too. With **Only from now on**, AnyStream only suggests releases for
   them.

This doesn't turn on [automatic downloads](4-automatic-downloads.md), and AnyStream tells you when they are off or set to **Suggest**.
Change them in **Settings > Downloads**. The question also shows how many movies could get a better file. When automatic downloads are on, better releases also replace files that these movies already have.

The disks of your libraries have to be connected when you switch over. Movies whose files Radarr had and AnyStream doesn't find count as
deleted, so they aren't downloaded unless you choose **Download again**. The question shows how many there are.

Torrents that are still seeded stay in your download client, and AnyStream doesn't remove them.

If you import again after you switched over, Radarr only takes care of the new movies. Switch over again for those.

To go back, choose **Let Radarr take care again** in the menu next to it, and turn on Radarr again. **Remove** forgets the program and
keeps everything that was imported. It's only available once Radarr doesn't take care of any movies.
