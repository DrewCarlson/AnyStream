plugins {
    kotlin("jvm")
    id("spotless")
    `maven-publish`
}

group = "dev.anystream"
// The first number is PLUGIN_API_VERSION.
version = "1.0"

kotlin {
    explicitApi()
    jvmToolchain(21)
}

java {
    withSourcesJar()
}

dependencies {
    // Everything here is part of the interface: plugins use the classes of the server.
    api(libsCommon.coroutines.core)
}

publishing {
    publications {
        create<MavenPublication>("pluginApi") {
            artifactId = "plugin-api"
            from(components["java"])
        }
    }
}
