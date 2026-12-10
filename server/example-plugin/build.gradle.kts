plugins {
    id("server-lib")
}

dependencies {
    // The server has it, so it must not be in the jar.
    compileOnly(projects.server.pluginApi)
    testImplementation(projects.server.pluginApi)
}
