import org.gradle.kotlin.dsl.*

plugins {
    kotlin("multiplatform")
    id("com.diffplug.spotless")
    kotlin("plugin.serialization")
    id("dev.zacsweers.redacted")
    id("dev.drewhamilton.poko")
}

enableSpotlessPlugin(enableComposeRules = true)

if (hasAndroidSdk) {
    apply(plugin = "com.android.kotlin.multiplatform.library")
    apply(plugin = "com.android.lint")
    // Its rules are for Android and wrong for the desktop.
    tasks.matching { it.name == "lintJvm" }.configureEach { enabled = false }
}

redacted {
    replacementString.set("***")
}

val enableJsTarget = project.name != "ui"

kotlin {
    jvmToolchain(JAVA_TARGET.majorVersion.toInt())
    if (enableJsTarget) {
        js {
            browser {
                testTask {
                    useKarma {
                        useFirefoxHeadless()
                    }
                }
            }
        }
    }
    jvm()
    if (hasAndroidSdk) {
        configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget> {
            namespace = "anystream.${project.name.replace("-", "")}"
            compilerOptions {
                jvmTarget.set(JVM_TARGET_ANDROID)
            }
            compileSdk { version = release(37) { minorApiLevel = 1 } }
            minSdk { version = release(24) }
            namespace = "anystream.${project.name.replace("-", "")}"
            packaging {
                resources.excludes.add("META-INF/versions/*/*.bin")
            }
            withHostTest {
                isIncludeAndroidResources = true
            }
            withDeviceTest {
            }
            lint {
                disable.add("InvalidPackage")
            }
        }
    }

    iosArm64()
    iosSimulatorArm64()
    applyDefaultHierarchyTemplate()
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        val libsCommon =
            project.extensions.getByType<VersionCatalogsExtension>().named("libsCommon")
        val libsAndroid =
            project.extensions.getByType<VersionCatalogsExtension>().named("libsAndroid")

        commonMain.dependencies {
            implementation(kotlin("stdlib-common"))
            implementation(libsCommon.findLibrary("redacted-annotations").get())
        }

        commonTest.dependencies {
            implementation(kotlin("test-common"))
            implementation(kotlin("test-annotations-common"))
        }

        if (hasAndroidSdk) {
            androidMain.dependencies {
                implementation(libsAndroid.findLibrary("androidx-core-ktx").get())
            }

            named("androidHostTest") {
                dependencies {
                    implementation(libsAndroid.findLibrary("androidx-test-runner").get())
                    implementation(kotlin("test"))
                    implementation(kotlin("test-junit"))
                }
            }
        }

        sourceSets.findByName("jvmTest")?.apply {
            dependencies {
                implementation(kotlin("test"))
                implementation(kotlin("test-junit"))
            }
        }

        if (enableJsTarget) {
            jsTest.dependencies {
                implementation(kotlin("test-js"))
            }
        }
    }
}
