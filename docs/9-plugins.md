# Plugins

Plugins are small programs that extend the server. They can

- find titles that the server doesn't know, such as home videos,
- find subtitles, next to OpenSubtitles.com,
- pass on what happens on the server, like a [webhook](8-api-and-webhooks.md#webhooks),
- do regular work.

!!! danger "A plugin has all rights of the server"

    A plugin is a program that runs inside of the server. It can read, change and delete all files that the server can,
    see the database with all users, use your network and send anything to the internet. Nothing limits that. The server
    protects itself from the mistakes of a plugin, but not from a plugin that wants to do harm.

    Only use plugins from people you trust, and don't use one if you aren't sure.

## Add a Plugin

The server never downloads plugins, and they can't be uploaded in the web client. Only somebody with access to the files
of the server can add one:

1. Copy the `.jar` file of the plugin into the folder `plugins` in the data folder. With [Docker](installation/docker.md),
   this is `/app/storage/plugins` in the container. The server creates the folder when it starts, and
   **Settings > Integrations** shows its path.
2. Open **Settings > Integrations** as an administrator and click **Look for plugins** below **Plugins**.
3. Enter its settings if it needs some.
4. Click **Turn on** and confirm it. Nothing of the plugin runs before that.

A plugin that finds titles is asked for new files. For files that already have no title, use "Retry processing" on their
page in the activity or choose one with "Fix match".

It continues to run after the server was started again. Make sure that only you can write into the folder `plugins`:
a file with the ID of a plugin that is turned on replaces it, and runs without another question.

Only administrators see plugins and can change them, the permission "Configure the server" isn't enough. An
[API key](8-api-and-webhooks.md#api-keys) can't do it either.

## Update or Remove a Plugin

- To update it, replace its file and click **Look for plugins**. It is stopped, and the new version starts with the same
  settings. There must only be one file of each plugin.
- To pause it, click **Turn off**. Its settings are kept.
- To remove it, turn it off and delete its file. Its own files are in the folder `plugins/data`, in a folder with its ID,
  which you can delete as well.

Titles that a plugin found stay when it is turned off, but can't be refreshed until it is turned on again. To change
that, choose another match for them.

## When Something Goes Wrong

**Settings > Integrations** shows why a plugin can't be used or didn't start, and the last thing that failed while it was
running. The [log](7-maintenance.md#log) contains the details.

A plugin that fails or is slow doesn't stop the server:

- Calls end after 30 seconds. After three of them in a row, the server doesn't ask the plugin for 5 minutes.
- Playing and scanning never wait for a plugin that is told about events.
- Everything else works without the plugin. Only files that the server itself finds no title for wait for it, and are
  listed as a problem when it doesn't answer. Try them again when it works, or after you have turned it off.

This doesn't help when a plugin uses all of the memory, or ends the server. Move its file out of the folder and start the
server again if the server doesn't start with it.

## Settings and Backups

Secrets such as keys are never sent to the web client again after you have entered them. They are stored in the database
as they are, so they are part of every [backup](7-maintenance.md#backups). The plugins themselves and the folder
`plugins/data` are not.

A [restored](7-maintenance.md#restore-a-backup) backup also restores which plugins are turned on.

## Write a Plugin

See [Plugins](development/plugins.md) for developers.
