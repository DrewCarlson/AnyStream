import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
    id("server-lib")
    application
    id("com.gradleup.shadow")
}

application {
    applicationName = "anystream"
    mainClass.set("anystream.ApplicationKt")
}

distributions.configureEach {
    distributionBaseName.set("anystream-server")
}
val web = evaluationDependsOn(":client:web")

tasks.withType<ShadowJar> {
    val includeWebClient = providers.gradleProperty("buildWebClient").orNull?.toBoolean() ?: true
    if (includeWebClient) {
        dependsOn(web.tasks.getByName("jsBrowserProductionDist"))
        from(web.layout.buildDirectory.file("vite/js/productionExecutable")) {
            into("anystream-client-web")
        }
    }
    // Several libraries have files with the same name here, all of them count.
    mergeServiceFiles()
    filesMatching(listOf("META-INF/services/**", "**/*.kotlin_module")) {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    archiveFileName.set("anystream.jar")
    archiveBaseName.set("anystream")
    archiveClassifier.set("anystream")
    manifest {
        attributes(mapOf("Main-Class" to application.mainClass.get(), "Implementation-Version" to project.version))
    }
}

val testGenSrcPath = "build/generated-kotlin"

kotlin {
    sourceSets["test"].kotlin.srcDirs(testGenSrcPath)
    compilerOptions {
        optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
    }
    target {
        compilations.getByName("test") {
            compileTaskProvider.get().doFirst {
                file(testGenSrcPath).also { if (!it.exists()) it.mkdirs() }
                val configFile = file("$testGenSrcPath/config.kt")
                if (!configFile.exists()) {
                    val resources = file("src/test/resources").absolutePath
                    configFile.createNewFile()
                    configFile.writeText(
                        buildString {
                            appendLine("package anystream.test")
                            appendLine("const val RESOURCES = \"${resources.replace('\\', '/')}\"")
                        },
                    )
                }
            }
        }
    }
}

dependencies {
    implementation(projects.client.dataModels)
    implementation(projects.server.acquisition)
    implementation(projects.server.dbModels)
    implementation(projects.server.libraryManager)
    implementation(projects.server.metadataManager)
    implementation(projects.server.pluginApi)
    implementation(projects.server.shared)
    implementation(projects.server.streamService)

    implementation(libsCommon.datetime)
    implementation(libsCommon.serialization.json)
    implementation(libsCommon.coroutines.core)
    implementation(libsCommon.coroutines.jdk8)

    implementation(libsServer.bundles.icu4j)

    implementation(libsCommon.ktor.serialization)
    implementation(libsCommon.ktor.server.core)
    implementation(libsCommon.ktor.server.netty) {
        // HTTP/3 isn't used and has large native files for all systems.
        exclude(group = "io.netty", module = "netty-codec-http3")
    }
    implementation(libsCommon.ktor.server.sessions)
    implementation(libsCommon.ktor.server.metrics)
    implementation(libsCommon.ktor.server.partialContent)
    implementation(libsCommon.ktor.server.defaultHeaders)
    implementation(libsCommon.ktor.server.cachingHeaders)
    implementation(libsCommon.ktor.server.contentNegotiation)
    implementation(libsCommon.ktor.server.autoHeadResponse)
    implementation(libsCommon.ktor.server.compression)
    implementation(libsCommon.ktor.server.callLogging)
    implementation(libsCommon.ktor.server.statusPages)
    implementation(libsCommon.ktor.server.cors)
    implementation(libsCommon.ktor.server.auth)
    implementation(libsCommon.ktor.server.authJwt)
    implementation(libsCommon.ktor.server.websockets)
    implementation(libsCommon.yamlkt)
    implementation(libsServer.ktor.server.permissions)

    implementation(libsCommon.ktor.client.core)
    implementation(libsCommon.ktor.client.cio)
    implementation(libsCommon.ktor.client.logging)
    implementation(libsCommon.ktor.client.contentNegotiation)

    implementation(libsServer.bouncyCastle)

    implementation(libsServer.logback)

    implementation(libsServer.bundles.jooq)
    implementation(libsServer.jdbc.sqlite)


    implementation(libsServer.jaffree)

    implementation(libsServer.imageio.webp)

    implementation(libsServer.oshi.core)

    implementation(libsCommon.jmdns)

    implementation(libsCommon.ktor.client.apache5)
    testImplementation(libsCommon.coroutines.test)
    testImplementation(libsCommon.ktor.server.tests)
    testImplementation(projects.server.dbModels.testing)
    testImplementation(libsServer.flyway.core)
}

tasks.getByName<JavaExec>("run") {
    val includeWebClient = providers.gradleProperty("buildWebClient").orNull?.toBoolean() ?: true
    if (includeWebClient) {
        val webClientPath = providers.gradleProperty("webClientPath").orNull
            ?: environment["WEB_CLIENT_PATH"]
            ?: run {
                dependsOn(web.tasks.getByName("jsBrowserDevelopmentDist"))
                web.layout.buildDirectory
                    .dir("vite/js/developmentExecutable")
                    .get()
                    .asFile.absolutePath
            }
        environment("WEB_PATH", webClientPath)
    }
    environment(
        "DATABASE_URL",
        providers.gradleProperty("databaseUrl").orNull
            ?: environment["DATABASE_URL"]
            ?: rootDir.resolve("anystream.db"),
    )
}
