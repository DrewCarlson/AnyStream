# Plugins

Plugins are small programs that extend the server. They can:

- find metadata for titles the server doesn't know, such as home videos
- find subtitles, in addition to OpenSubtitles.com
- send notifications about server events, like a [webhook](8-api-and-webhooks.md#webhooks)
- run scheduled tasks

!!! danger "Plugins have full access to your server"

    A plugin runs inside the server. It can read, change, and delete every file the server can access, read the database with
    all users, use your network, and send anything to the internet. Nothing limits this. The server protects itself from
    mistakes in a plugin, but not from a malicious plugin.

    Only install plugins from people you trust. If you aren't sure, don't install it.

## Add a Plugin

The server never downloads plugins, and you can't upload them in the web client. You need access to the server's files to add one:

1. Copy the plugin's `.jar` file to the `plugins` folder in the data folder. With [Docker](installation/docker.md), this is
   `/app/storage/plugins` in the container. The server creates the folder when it starts.
2. Open **Settings > Integrations** as an administrator and choose **Look for new plugins** under **Plugins**. The path
   of the folder is shown there, too.
3. Open the plugin and fill in its settings, if it has any.
4. Choose **Turn on** and confirm. The plugin doesn't run until you do this.

The server asks plugins that find metadata about new files. For existing files without a title, open them in
**Settings > Overview > Files** in the web client and choose **Retry processing**, or choose a title yourself.

The plugin keeps running after you restart the server. Make sure only you can write to the `plugins` folder. If a file has the ID
of a plugin that's turned on, it replaces that plugin and runs without asking.

Only administrators can see and manage plugins. The "Configure the server" permission isn't enough, and
[API keys](8-api-and-webhooks.md#api-keys) can't manage plugins either.

## Update or Remove a Plugin

- To update a plugin, replace its file and choose **Look for new plugins**. The new version starts with the same settings.
  Keep only one file for each plugin.
- To pause a plugin, click **Turn off**. Its settings are kept.
- To remove a plugin, turn it off and delete its file. Its own files are in the `plugins/data` folder, in a folder with its ID.
  You can delete that too.

Titles found by a plugin stay in your library when you turn it off, but their metadata can't be refreshed until you turn it on
again. To change this, choose another match for them.

## Troubleshooting

**Settings > Integrations** shows why a plugin can't be used or didn't start, and its latest error. The
[log](7-maintenance.md#log) has the details.

A plugin that fails or is slow doesn't stop the server:

- Calls time out after 30 seconds. After three timeouts in a row, the server stops calling the plugin for 5 minutes.
- Playback and scans never wait for a plugin that receives notifications.
- Everything else works without the plugin. Only files that the server can't match on its own wait for it. If the plugin doesn't
  respond, they're listed as a problem. Retry them when the plugin works again, or after you turn it off.

This doesn't help if a plugin uses all the memory or stops the server. If the server doesn't start because of a plugin, move the
plugin's file out of the folder and start the server again.

## Settings and Backups

Secrets such as keys are never sent to the web client after you enter them. They're stored unencrypted in the database, so
they're part of every [backup](7-maintenance.md#backups). Backups don't include the plugins themselves or the `plugins/data`
folder.

[Restoring](7-maintenance.md#restore-a-backup) a backup also restores which plugins are turned on.

## Write a Plugin

See [Plugins](development/plugins.md) in the developer documentation.
