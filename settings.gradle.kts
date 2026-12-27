rootProject.name = "AnyStream"

include(
    ":client:android",
    ":client:core",
    ":client:desktop",
    ":client:web",
    ":client:ui",
    ":client:ui:xc-framework",
    ":client:presentation",
    ":client:data-models",
    ":server:acquisition",
    ":server:application",
    ":server:db-models",
    ":server:db-models:testing",
    ":server:db-models:jooq-generator",
    ":server:example-plugin",
    ":server:library-manager",
    ":server:metadata-manager",
    ":server:plugin-api",
    ":server:shared",
    ":server:stream-service",
)

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        google()
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libsServer") {
            from(files("gradle/libsServer.versions.toml"))
        }
        create("libsCommon") {
            from(files("gradle/libsCommon.versions.toml"))
        }
        create("libsClient") {
            from(files("gradle/libsClient.versions.toml"))
        }
        create("libsAndroid") {
            from(files("gradle/libsAndroid.versions.toml"))
        }
    }
}
