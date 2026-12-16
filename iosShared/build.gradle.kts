/*
 * The iOS app shell. Builds the static framework ReChordKit that
 * the Xcode project in iosApp/ links. iOS targets only, so it is included on a
 * Mac alone (settings.gradle.kts).
 */
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val cmp = "1.10.3"

/** librempeg and the C wrapper in native/ios, one static library per SDK under build/ios-native. */
val iosNativeDir = rootProject.layout.projectDirectory.dir("build/ios-native")
val buildIosNative by tasks.registering(Exec::class) {
    description = "Builds librechordnative.a for iOS devices and simulators (native/ffmpeg/build-ios.sh)."
    val script = rootProject.layout.projectDirectory.file("native/ffmpeg/build-ios.sh")
    inputs.file(script)
    inputs.dir(rootProject.layout.projectDirectory.dir("native/ios"))
    inputs.dir(rootProject.layout.projectDirectory.dir("native/analyzer"))
    outputs.dir(iosNativeDir)
    commandLine(script.asFile.path)
}

kotlin {
    listOf(iosArm64() to "iphoneos", iosSimulatorArm64() to "iphonesimulator").forEach { (target, sdk) ->
        target.binaries.framework {
            baseName = "ReChordKit"
            isStatic = true
            binaryOption("bundleId", "com.music.bitchord.ios.kit")
        }
        target.compilations.getByName("main").cinterops.create("rechord") {
            definitionFile.set(file("src/nativeInterop/cinterop/rechord.def"))
            includeDirs(rootProject.file("native/ios/include"))
        }
        // The test-only entry points (native/ios/include/rechord_tests.h), for test code alone.
        target.compilations.getByName("test").cinterops.create("rechordTests") {
            definitionFile.set(file("src/nativeInterop/cinterop/rechordTests.def"))
            includeDirs(rootProject.file("native/ios/include"))
        }
        // The static framework is not linked here (Xcode links the app's library); test binaries
        // link the variant with the test-only entry points.
        target.binaries.all { linkerOpts("-L${iosNativeDir.dir(sdk).asFile.path}", "-lrechordnative-tests", "-lc++") }
    }

    sourceSets {
        iosMain.dependencies {
            // shared brings Ktor (Darwin engine), coroutines, serialization and InnerTubeX.
            implementation(project(":shared"))
            // The shared screens; they bring Compose, Material3 (iOS release), Coil and Haze.
            implementation(project(":sharedUi"))
            // Coil fetches artwork over the shared Ktor client (Darwin engine).
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.0.4")
        }
        iosTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The library must exist before anything links against it: the cinterop runs first in every build.
tasks.matching { it.name.startsWith("cinteropRechord") }.configureEach { dependsOn(buildIosNative) }
// Test binaries link the library itself, so a rebuilt one relinks them.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink>().configureEach {
    inputs.files(buildIosNative).withPropertyName("rechordNative")
}

// Decoder tests read their audio from a copy outside the repo: macOS privacy protection holds a
// simulated process's open() of anything under ~/Documents waiting for a prompt nobody can answer.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    val fixtures = file("src/iosTest/resources/audio")
    val copy = File(System.getProperty("java.io.tmpdir"), "rechord-ios-fixtures")
    inputs.dir(fixtures)
    doFirst {
        copy.deleteRecursively()
        fixtures.copyRecursively(copy)
    }
    // simctl hands SIMCTL_CHILD_* variables to the simulated process without the prefix.
    environment("SIMCTL_CHILD_RECHORD_FIXTURES", copy.path)
}
