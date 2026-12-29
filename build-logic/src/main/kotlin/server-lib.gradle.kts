import org.gradle.kotlin.dsl.kotlin
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    id("com.diffplug.spotless")
    kotlin("plugin.serialization")
    id("dev.zacsweers.redacted")
    id("dev.zacsweers.metro")
    id("dev.drewhamilton.poko")
}

enableSpotlessPlugin(enableComposeRules = false)

kotlin {
    jvmToolchain(JAVA_TARGET.majorVersion.toInt())
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        optIn.add("kotlin.io.path.ExperimentalPathApi")
    }
}

tasks.named<KotlinCompile>("compileKotlin") {
    doLast(ForbiddenCalls(destinationDirectory))
}

java {
    sourceCompatibility = JAVA_TARGET
    targetCompatibility = JAVA_TARGET
}

redacted {
    replacementString.set("***")
}

sourceSets {
    val libsCommon = extensions.getByType<VersionCatalogsExtension>().named("libsCommon")
    val libsServer = extensions.getByType<VersionCatalogsExtension>().named("libsServer")
    test {
        dependencies {
            testImplementation(libsServer.findLibrary("mockk").get())

            testImplementation(libsCommon.findLibrary("kotest-runner-junit5").get())
            testImplementation(libsCommon.findLibrary("kotest-assertions-core").get())
            testImplementation(libsCommon.findLibrary("kotest-property").get())

            testImplementation(kotlin("test"))
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
