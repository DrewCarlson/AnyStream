plugins {
    id("multiplatform-lib")
    alias(libsCommon.plugins.metro)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.client.dataModels)
            implementation(libsCommon.coroutines.core)
            implementation(libsCommon.datetime)
            implementation(libsCommon.serialization.core)
            implementation(libsCommon.serialization.json)

            implementation(libsCommon.ktor.client.core)
            implementation(libsCommon.ktor.client.contentNegotiation)
            implementation(libsCommon.ktor.client.websockets)
            implementation(libsCommon.ktor.serialization)
            implementation(libsCommon.ktor.client.logging)
            implementation(libsCommon.ktor.network)
            implementation(libsCommon.cryptography.core)
            implementation(libsCommon.cryptography.provider)

            api(libsClient.objectstore.core)
            api(libsClient.objectstore.json)
            api(libsCommon.coroutines.core)

            api(libsCommon.ktor.client.core)
            api(libsCommon.ktor.client.websockets)
            implementation(libsCommon.ktor.serialization)
        }

        if (hasAndroidSdk) {
            androidMain.dependencies {
                implementation(libsCommon.ktor.client.okhttp)
                implementation(libsClient.objectstore.secure)
            }
        }

        jsMain.dependencies {
            implementation(libsCommon.ktor.client.js)
        }

        iosMain.dependencies {
            implementation(libsCommon.ktor.client.darwin)
            implementation(libsClient.objectstore.secure)
        }

        jvmMain.dependencies {
            implementation(libsClient.objectstore.fs)
            implementation(libsCommon.jmdns)
            implementation(libsCommon.ktor.client.okhttp)
        }

        jvmTest.dependencies {
            implementation(libsCommon.ktor.client.cio)
            implementation(libsCommon.ktor.client.mock)
            implementation(libsCommon.ktor.server.tests)
            implementation(libsCommon.ktor.server.websockets)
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
