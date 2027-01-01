# Plugins

A plugin is a `.jar` file with a manifest and a class that extends `AnyStreamPlugin`. [Plugins](../9-plugins.md) tells how
administrators use them. The interface is the module
[`server/plugin-api`](https://github.com/DrewCarlson/AnyStream/tree/main/server/plugin-api), and
[`server/example-plugin`](https://github.com/DrewCarlson/AnyStream/tree/main/server/example-plugin) uses every part of it.

Build the example and copy it into the plugins folder of a server to try it:

```shell
./gradlew :server:example-plugin:jar
cp server/example-plugin/build/libs/example-plugin*.jar /path/to/data/plugins/
```

## Create a Plugin

The interface isn't in a public repository yet. Put it into your local one:

```shell
./gradlew :server:plugin-api:publishToMavenLocal
```

The `build.gradle.kts` of your plugin:

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
}

repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    // Not in the jar, as the server has it.
    compileOnly("dev.anystream:plugin-api:1.0")
}

kotlin {
    jvmToolchain(21)
}
```

The class needs a constructor without parameters:

```kotlin
class LightsPlugin : AnyStreamPlugin() {
    override var notifier: Notifier? = null

    override suspend fun start(context: PluginContext) {
        val address = URI(context.settings.getValue("address"))
        notifier = object : Notifier {
            override val events = setOf(ServerEvent.PLAYBACK_STARTED)

            override suspend fun send(event: ServerEvent) = dimLights(address)
        }
    }
}
```

## Manifest

The file `src/main/resources/META-INF/anystream-plugin.json` is read before anything of the plugin runs:

```json
{
  "id": "org.example.lights",
  "name": "Lights",
  "version": "1.0",
  "apiVersion": 1,
  "main": "org.example.lights.LightsPlugin",
  "author": "Lea",
  "description": "Dims the lights when something is played.",
  "settings": [
    { "key": "address", "title": "Address of the lamp", "isRequired": true },
    { "key": "token", "title": "Token", "type": "secret" }
  ]
}
```

| Field         | Content                                                                                                      |
|---------------|--------------------------------------------------------------------------------------------------------------|
| `id`          | Lowercase letters, digits, underscores and hyphens, with at least one dot. It must never change, as settings and titles are stored with it. |
| `name`        | What administrators see.                                                                                     |
| `version`     | Any text.                                                                                                    |
| `apiVersion`  | The value of `PLUGIN_API_VERSION` that the plugin was made for. Servers with a lower one refuse the plugin.  |
| `main`        | The full name of the class.                                                                                  |
| `description`, `author`, `settings` | Optional.                                                                              |

Each setting has a `key`, a `title`, and optionally:

| Field         | Content                                                                                         |
|---------------|-------------------------------------------------------------------------------------------------|
| `type`        | `text`, `secret`, `number` (a whole one), `switch` (`true` or `false`) or `choice`. The default is `text`. |
| `choices`     | The possible values of a `choice`.                                                              |
| `default`     | The value when nobody has entered one.                                                          |
| `isRequired`  | The plugin can only be turned on with a value.                                                  |
| `description` | Shown below the field.                                                                          |

`PluginContext.settings` has the values of all settings as texts, or an empty text without a value. When they change, the
server stops the plugin and starts a new instance.

## What a Plugin Can Add

The server reads the properties of `AnyStreamPlugin` once after `start`.

- **`MetadataProvider`** finds movies and shows. A scan asks it when the server itself finds nothing, and it is part of
  the results when a user looks for another match. `load` returns the complete title and is also called to refresh it.
  It has to have the id it was asked for. When an [NFO file](../2-library-management.md#nfo-files) names an id of TMDB
  or IMDb, the server loads the first five results and only takes one with that id. The address of a picture can be a web address, or anything that `loadPicture` understands. JPEG, PNG and WebP work.
- **`SubtitleProvider`** finds subtitles in the SubRip format. Its results are next to those of OpenSubtitles.com, which
  isn't needed then. The [automatic downloads](../6-streaming.md#find-subtitles-online) use it as well.
- **`Notifier`** gets the events of [webhooks](../8-api-and-webhooks.md#webhooks), one after the other.
  Up to 100 events wait for a slow plugin. After that, the oldest ones are left out, and the log says how many.
- **`ScheduledTask`** is regular work. It is listed in **Settings > Overview > Activity**, where it can also be started.

## Rules

**Threads.** Each plugin has 8 threads. Do blocking work in `withContext(Dispatchers.IO)`. Start work that runs all the
time in `PluginContext.scope`, which ends with the plugin. Threads that you create yourself have to end in `stop`.

**Time.** `start` and all calls end after 30 seconds, `stop` after 10 seconds, and tasks after 6 hours. They are
cancelled then, so don't catch `CancellationException`. After three calls in a row without an answer, the plugin isn't
called for 5 minutes.

**Failures.** Throw what you like. The server logs it and shows the message in the settings, so don't put secrets
into it. Throw a `UserMessageException` when users should read the reason, for example a daily limit of a website.

**Classes.** Each plugin has its own class loader. It only gets these from the server:

- `anystream.plugin.api`,
- the standard library of Kotlin and `kotlinx.coroutines`,
- Java itself.

Everything else has to be in your `.jar`, for example with the
[Shadow plugin](https://gradleup.com/shadow/). It can have another version than the one in the server. Don't pack the
first two, the server ignores them.

**Files.** `PluginContext.dataPath` is the folder of the plugin, and stays when it is updated. The server loads a copy of
the `.jar`, so its file can be replaced at any time.

**Privacy.** A plugin sees the names of all users and titles, without the limits of
[content access](content-access.md). Tell administrators what you send to other services.

## Versions of the Interface

A plugin that works with one version of the interface has to work with all later ones. When you change `server/plugin-api`:

- Never remove or rename anything, and don't change types or parameters.
- New functions and properties of what plugins implement need a default.
- A new value of a class that the server or a plugin creates is a `var` with a default, not a parameter of the
  constructor. That's why none of them is a data class.
- Don't use types of libraries other than coroutines, and none of the server.
- Raise `PLUGIN_API_VERSION` and the version of the module with every addition.

If that isn't possible one day, the server has to refuse plugins below a version, with a message that says so.

## How the Server Uses Them

All of it is in the package `anystream.service.plugins` of `server/application`.

- `PluginFiles` finds the files and reads their manifests.
- `PluginRunner` is the only place where code of a plugin is called. It turns everything that is thrown and every
  timeout into a `PluginException`. Reading a property or a list of a plugin is such a call too.
- `PluginMetadata`, `PluginSubtitles` and `toServerEvent` translate between the interface and the types of the server, so
  that those can change.
- `Plugins` starts and stops them. The table `server_plugin` has a row for each plugin that was changed, and one without
  a row is off.

AnyStream has the [AGPL license](https://github.com/DrewCarlson/AnyStream/blob/main/LICENSE). Consider what that means for a
plugin that you pass on.
