plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    id("spotless")
    alias(libsCommon.plugins.metro)
}

android {
    namespace = "anystream.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        minSdk = 24
        targetSdk = 36
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes.add("META-INF/versions/*/*.bin")
            pickFirsts.add("META-INF/AL2.0")
            pickFirsts.add("META-INF/LGPL2.1")
        }
    }
    signingConfigs {
        named("debug") {
            storeFile = file("DevSigningKey")
            storePassword = "password"
            keyAlias = "key0"
            keyPassword = "password"
        }
    }
    buildTypes {
        named("debug") {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.findByName("debug")
        }

        named("release") {
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
        optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        optIn.add("coil.annotation.ExperimentalCoilApi")
    }
}

dependencies {
    implementation(projects.client.core)
    implementation(projects.client.ui)
    implementation(libsAndroid.androidx.core.ktx)
    implementation(libsAndroid.androidx.appcompat.core)
    implementation(libsAndroid.androidx.leanback.core)
    implementation(libsAndroid.androidx.activity.ktx)
    implementation(libsAndroid.androidx.activity.compose)
    implementation(libsAndroid.androidx.splashscreen)
    implementation(libsAndroid.androidx.work.runtime)
    implementation(libsClient.compose.ui.ui)
    implementation(libsClient.compose.ui.tooling.preview)
    implementation(libsClient.compose.livedata)
    implementation(libsClient.compose.foundation)
    implementation(libsClient.compose.material)
    implementation(libsClient.compose.icons)
    implementation(libsClient.coil.compose)
    implementation(libsClient.molecule)
    implementation(libsAndroid.okhttp)
    implementation(libsCommon.ktor.client.cio)

    debugImplementation(libsAndroid.anrWatchdog)
    debugImplementation(libsAndroid.leakcanary)

    androidTestImplementation(libsCommon.coroutines.test) {
        // conflicts with mockito due to direct inclusion of byte buddy
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-debug")
    }
}
