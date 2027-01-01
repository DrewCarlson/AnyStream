import com.android.build.gradle.internal.cxx.configure.gradleLocalProperties

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("spotless")
    alias(libsCommon.plugins.jsPlainObjects)
    alias(libsCommon.plugins.serialization)
    alias(libsCommon.plugins.kotlinVite)
    alias(libsCommon.plugins.metro)
}

val localProperties = gradleLocalProperties(rootDir, providers)

composeCompiler {
    // Only tools for developers read them, but every browser would load them.
    includeSourceInformation = false
    includeTraceMarkers = false
}

kotlinVite {
    viteVersion = "8.4.6"
    configFilePath.set(file("vite.config.mjs"))
    val anystreamUrl = localProperties.getProperty("anystream.serverUrl", "http://localhost:8888")
    environment["ANYSTREAM_SERVER_URL"] = anystreamUrl
}

kotlin {
    js {
        useEsModules()
        browser {
            binaries.executable()
            testTask {
                useKarma {
                    useFirefoxHeadless()
                }
            }
        }
    }

    compilerOptions {
        optIn.addAll(
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
            "kotlinx.coroutines.FlowPreview",
        )
    }

    sourceSets {
        named("jsMain") {
            kotlin.srcDir("../ui/src/visualizer/kotlin")
            kotlin.srcDir(files(project(":client:ui").layout.buildDirectory.dir("generated/visualizers/common"))
                .builtBy(":client:ui:generateVisualizerShaders"))
            dependencies {
                implementation(projects.client.core)
                implementation(projects.client.presentation)
                implementation(libsCommon.coroutines.core)
                implementation(libsCommon.ktor.client.js)

                implementation(libsClient.compose.html.core)
                implementation(libsClient.compose.runtime)
                implementation(libsClient.routingCompose)

                implementation(libsClient.kotlinjs.web)
                implementation(libsClient.kotlinjs.browser)
                npmDev("bootstrap", "5.3.9")
                npmDev("bootstrap-icons", "1.13.2")
                npmDev("@fontsource/open-sans", "5.3.1")
                npmDev("@popperjs/core", "2.11.8")
                npmDev("video.js", "8.24.1")
                npmDev("qrcode", "1.5.4")
                npmDev("sass", "1.109.0")
            }
        }
        named("jsTest") {
            kotlin.srcDir("../presentation/src/fixtures/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(libsCommon.coroutines.test)
                implementation(libsCommon.ktor.client.mock)
            }
        }
    }
}
