plugins {
    id("multiplatform-lib")
    alias(libsCommon.plugins.metro)
}

kotlin {
    sourceSets {
        val commonMain by getting {
            dependencies {
                api(projects.client.dataModels)
                implementation(libsCommon.coroutines.core)
                implementation(libsCommon.serialization.core)
                implementation(libsCommon.serialization.json)

                implementation(libsCommon.ktor.client.core)
                implementation(libsCommon.ktor.client.contentNegotiation)
                implementation(libsCommon.ktor.client.websockets)
                implementation(libsCommon.ktor.serialization)
                implementation(libsCommon.ktor.client.logging)

                api(libsClient.objectstore.core)
                api(libsClient.objectstore.json)
                api(libsCommon.coroutines.core)

                api(libsCommon.ktor.client.core)
                api(libsCommon.ktor.client.websockets)
                implementation(libsCommon.ktor.serialization)
            }
        }
        val commonTest by getting {
            dependencies {
            }
        }

        if (hasAndroidSdk) {
            val androidMain by getting {
                dependencies {
                    implementation(libsCommon.ktor.client.okhttp)
                    implementation(libsClient.objectstore.secure)
                }
            }
        }

        val jsMain by getting {
            dependencies {
                implementation(libsCommon.ktor.client.js)
            }
        }

        val iosMain by getting {
            dependencies {
                implementation(libsCommon.ktor.client.darwin)
                implementation(libsClient.objectstore.secure)
            }
        }

        val jvmMain by getting {
            dependencies {
                implementation(libsClient.objectstore.fs)
                implementation(libsCommon.jmdns)
                implementation(libsCommon.ktor.client.okhttp)
            }
        }

        val jvmTest by getting {
            dependencies {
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
