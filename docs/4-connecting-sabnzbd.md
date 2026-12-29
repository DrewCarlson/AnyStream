# Connecting SABnzbd

*[SABnzbd](https://sabnzbd.org/) is a free program that downloads from Usenet.*

AnyStream can show and manage your SABnzbd downloads. It requires SABnzbd 4.0 or newer. For torrents, see
[Connecting qBittorrent](4-connecting-qbittorrent.md). You can use both at the same time.

You need an account with a Usenet provider, which you set up in SABnzbd. AnyStream never connects to it.

## Setting Up SABnzbd

1. [Install SABnzbd](https://sabnzbd.org/downloads) and complete its setup wizard. For Docker, see the [example](#docker) below.
2. Open **Config > General** and copy the **API Key**. The NZB Key isn't enough, because it can only add downloads.

## Connecting It

This requires the **Configure the server** permission.

1. Open **Settings > Downloads** and choose **Add download client**.
2. Choose **SABnzbd** and enter its address, such as `http://localhost:8080`. If you changed the URL base of SABnzbd, include it.
3. Enter the API key.
4. Choose **Add download client**. AnyStream checks the connection first.

Downloads you add in AnyStream get the category `anystream`, which AnyStream creates in SABnzbd if it's missing. To
choose another one, change it when you add the client, or later in **Settings > Downloads**. The category also decides where
SABnzbd saves the files.

AnyStream stores the API key encrypted and never shows it again. If you restore a [backup](7-maintenance.md) on another server, enter
the key again.

## Folders

AnyStream has to find the **Completed Download Folder** of SABnzbd, which is set under **Config > Folders**. This works without any
further settings if the folder has the same path in both programs. Otherwise, add a **path mapping** with the path in SABnzbd and
the path on the server. [Connecting qBittorrent](4-connecting-qbittorrent.md#folders) explains how it works.

Don't use a folder inside a library. The **Temporary Download Folder** doesn't have to be available to AnyStream.

### Docker

This adds SABnzbd to the [example with one shared folder](installation/docker.md#one-folder-for-downloads-and-media):

```yaml
services:
  sabnzbd:
    image: lscr.io/linuxserver/sabnzbd:latest
    container_name: sabnzbd
    restart: unless-stopped
    environment:
      - PUID=1000
      - PGID=1000
      - TZ=America/Los_Angeles
    ports:
      - "8080:8080"
    volumes:
      - /path/to/sabnzbd/config:/config
      - /path/to/data/downloads:/data/downloads
```

Set the **Completed Download Folder** to `/data/downloads/usenet` and the **Temporary Download Folder** to
`/data/downloads/usenet-incomplete`. In AnyStream, the address is `http://sabnzbd:8080`.

SABnzbd refuses names that it doesn't know. Add `sabnzbd` to `host_whitelist` under **Config > Special**, or AnyStream can't connect.
This isn't needed for an IP address, `localhost`, and names that end in `.local`, or if SABnzbd has a user name and password under
**Config > General**.

## Using SABnzbd in AnyStream

Users with the **Manage downloads** permission find SABnzbd's queue and history under **Downloads** in the menu of the web client. They
can:

- View all downloads with their progress, including verifying, repairing, and extracting
- Add an NZB file, or the public address of one
- Pause and resume downloads that are still in the queue
- Remove downloads. Their files stay on the server, unless you select **Also delete the files from disk**

If you add a download for a movie or show, AnyStream names the files, moves them to your library, and removes the download from
SABnzbd's history. See [Importing Downloads](4-importing-downloads.md). To keep the history, open the client in
**Settings > Downloads** and turn off **Remove finished downloads**.

SABnzbd doesn't delete the files of finished downloads, so AnyStream does it. This requires that AnyStream can find and write to the
[download folder](#folders), and it only works for downloads that were added in AnyStream. Otherwise, the download isn't removed.

A download also stays in SABnzbd with its remaining files if a video in it couldn't be added to your library.

If a download for a movie or show makes no progress for too long, AnyStream removes it and tries another release. Under **Time
limits**, you can choose how long it waits, from 30 seconds to 30 days:

| Setting                                     | Default |
|---------------------------------------------|---------|
| **Wait without progress while downloading** | 1 day   |
| **Wait without progress while extracting**  | 6 hours |

The second one also applies to verifying and repairing. Time in which a download is paused or waits for others doesn't count, and
neither does time in which SABnzbd isn't connected to a news server. If the download finishes before it's removed, its files stay.

Users who can only see some libraries or have an age limit don't have access to **All downloads**, even with the permission, because
AnyStream can't tell what a download contains. They can still add downloads for titles they have access to.

SABnzbd doesn't have tags, so AnyStream adds a short code to the names of downloads it adds. You can see it in SABnzbd. Keep
`max_foldername_length` under **Config > Special** at 246, because SABnzbd would cut off the code otherwise.

## Troubleshooting

The **Downloads** page, **Test** in the settings, and [Health](7-maintenance.md#health) show these problems:

- **Couldn't connect to SABnzbd**. AnyStream must be able to open the address. If both run in Docker, use the name of the container
  instead of `localhost`.
- **SABnzbd rejected the login**. The API key is wrong, it's the NZB key, or the name in the address isn't in `host_whitelist`.
  AnyStream doesn't try again until you change the settings, click **Test**, or restart the server.
- **SABnzbd has no category**. Add it under **Config > Categories**.
- **SABnzbd doesn't unpack downloads**. Turn it on under **Config > Switches**.
- **The server couldn't delete the files**. See [above](#using-sabnzbd-in-anystream). You can remove the download without its files, and
  delete them yourself.
- **SABnzbd is paused**. Nothing is downloaded until you resume it in SABnzbd.
