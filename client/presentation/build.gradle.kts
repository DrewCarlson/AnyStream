plugins {
    id("multiplatform-lib")
    kotlin("plugin.compose")
    alias(libsCommon.plugins.metro)
    alias(libsClient.plugins.composejb)
}

composeCompiler {
    // Only tools for developers read them, but every browser would load them.
    includeSourceInformation = false
    includeTraceMarkers = false
}

kotlin {
    if (hasAndroidSdk) {
        configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget> {
            androidResources { enable = true }
        }
    }

    compilerOptions {
        optIn.add("kotlinx.coroutines.FlowPreview")
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.client.core)
            api(projects.client.dataModels)
            api(libsClient.compose.runtime)
            api(libsClient.molecule)
            implementation(libsCommon.serialization.core)
            implementation(libsCommon.serialization.json)
        }

        // The tests of the apps and the web client use them, too.
        jvmTest { kotlin.srcDir("src/fixtures/kotlin") }
        jvmTest.dependencies {
            implementation(libsCommon.coroutines.test)
            implementation(libsCommon.ktor.client.mock)
            implementation(libsCommon.ktor.client.contentNegotiation)
            implementation(libsCommon.ktor.serialization)
            implementation(libsCommon.kotest.runner.junit5)
            implementation(libsCommon.kotest.assertions.core)
        }
    }
}

configurations.named("jvmTestRuntimeClasspath").configure {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-test-junit")
}
configurations.named("jvmTestCompileClasspath").configure {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-test-junit")
}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
}
