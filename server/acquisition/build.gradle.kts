plugins {
    id("server-lib")
}

dependencies {
    implementation(projects.client.dataModels)
    implementation(projects.server.dbModels)
    implementation(projects.server.libraryManager)
    implementation(projects.server.metadataManager)
    implementation(projects.server.pluginApi)
    implementation(projects.server.shared)

    implementation(libsCommon.datetime)
    implementation(libsCommon.serialization.json)
    implementation(libsCommon.coroutines.core)
    implementation(libsCommon.coroutines.jdk8)

    implementation(libsCommon.ktor.client.core)

    implementation(libsServer.logback)
    implementation(libsServer.bundles.jooq)

    implementation(libsServer.qbittorrent.client)
    implementation(libsServer.torrentsearch)

    testImplementation(projects.server.dbModels.testing)
    testImplementation(libsCommon.coroutines.test)
    testImplementation(libsCommon.ktor.client.cio)
    testImplementation(libsCommon.ktor.client.mock)
    testImplementation(libsCommon.ktor.server.tests)
    testImplementation(libsServer.jdbc.sqlite)
    testImplementation(libsServer.jimfs)
}
