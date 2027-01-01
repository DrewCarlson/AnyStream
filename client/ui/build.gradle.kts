plugins {
    id("multiplatform-lib")
    kotlin("plugin.compose")
    alias(libsClient.plugins.composejb)
    alias(libsCommon.plugins.metro)
}

compose {
    resources {
        publicResClass = true
        generateResClass = always
    }
}

kotlin {
    configure(
        listOf(
            iosArm64(),
            iosSimulatorArm64(),
        ),
    ) {
        compilations.getByName("main").cinterops.create("observer")
        compilations.getByName("main").cinterops.create("musicTap")
    }
    if (hasAndroidSdk) {
        configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget> {
            androidResources { enable = true }
            compilations.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation> {
                isReturnDefaultValues = true
            }
        }
    }

    sourceSets {
        named { it.startsWith("ios") }.configureEach {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }

        commonMain.dependencies {
            api(projects.client.core)
            api(projects.client.dataModels)
            api(projects.client.presentation)
            implementation(libsClient.coil.compose)
            implementation(libsClient.coil.ktor)
            implementation(libsClient.haze.core)
            implementation(libsClient.haze.materials)
            implementation(libsClient.compose.lifecycle)
            implementation(libsClient.compose.bundle)
            implementation(libsClient.compose.viewmodel)
            implementation(libsClient.compose.navigationevent)
            implementation(libsClient.compose.runtime)
            implementation(libsClient.compose.foundationjb)
            implementation(libsClient.compose.materialjb)
            implementation(libsClient.compose.materialjb.icons)
            api(libsClient.compose.resources)
        }

        val jvmCommonMain = create("jvmCommonMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libsClient.zxing.core)
            }
        }

        if (hasAndroidSdk) {
            named("androidMain") {
                dependsOn(jvmCommonMain)
                dependencies {
                    implementation(libsClient.compose.ui.tooling)
                    implementation(libsClient.compose.ui.tooling.preview)
                    implementation(libsClient.bundles.camerax)
                    implementation(libsClient.bundles.media3)
                    implementation(libsClient.mediarouter)
                    implementation(libsClient.lifecycle.process)
                    implementation(libsAndroid.androidx.activity.ktx)
                    implementation(libsAndroid.androidx.activity.compose)
                    implementation(libsAndroid.androidx.browser)
                    implementation(libsAndroid.androidx.tvprovider)
                }
            }
        }

        named("jvmMain") {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(libsCommon.ktor.server.core)
                implementation(libsCommon.ktor.server.cio)
                implementation(libsClient.compose.desktop)
                implementation(libsClient.vlcj)
            }
        }

        named("jvmTest") {
            kotlin.srcDir("../presentation/src/fixtures/kotlin")
            dependencies {
                implementation(libsCommon.ktor.client.contentNegotiation)
                implementation(libsCommon.ktor.serialization)
                implementation(libsCommon.ktor.server.tests)
                implementation(libsCommon.ktor.server.websockets)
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

// Host tools only. Neither the compiler nor its native libraries ship with the app.
val shaderCompiler = configurations.create("shaderCompiler") {
    isCanBeConsumed = false
}
val shaderHost = run {
    val os = System.getProperty("os.name").lowercase()
    val platform = when {
        os.startsWith("mac") -> "macos"
        os.startsWith("windows") -> "windows"
        else -> "linux"
    }
    val arch = when (System.getProperty("os.arch").lowercase()) {
        "aarch64", "arm64" -> "-arm64"
        "amd64", "x86_64" -> ""
        else -> "-" + System.getProperty("os.arch")
    }
    "natives-$platform$arch"
}
dependencies {
    for (module in listOf("lwjgl", "lwjgl-shaderc", "lwjgl-spvc")) {
        val tool = "org.lwjgl:$module:3.3.6"
        shaderCompiler(tool)
        shaderCompiler("$tool:$shaderHost")
    }
}

val generatedShaders = layout.buildDirectory.dir("generated/visualizers")
val generateVisualizerShaders = tasks.register<JavaExec>("generateVisualizerShaders") {
    val compiler = layout.projectDirectory.file("shader-tools/CompileShaders.java")
    val sources = layout.projectDirectory.dir("src/shaders")
    inputs.file(compiler).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    // Android also looks for baselineProfiles alongside the source roots.
    // Only the two Kotlin directories belong to the shader generator.
    outputs.dir(generatedShaders.map { it.dir("common") })
    outputs.dir(generatedShaders.map { it.dir("ios") })
    classpath = shaderCompiler
    mainClass.set(compiler.asFile.absolutePath)
    args(sources.asFile.absolutePath, generatedShaders.get().asFile.absolutePath)
}

kotlin.sourceSets {
    commonMain {
        kotlin.srcDir("src/visualizer/kotlin")
        kotlin.srcDir(generateVisualizerShaders.map { generatedShaders.get().dir("common") })
    }
    iosMain { kotlin.srcDir(generateVisualizerShaders.map { generatedShaders.get().dir("ios") }) }
}
