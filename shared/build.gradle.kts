import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    iosArm64()
    iosSimulatorArm64()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.add("kotlin.concurrent.atomics.ExperimentalAtomicApi")
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.io.encoding.ExperimentalEncodingApi")
    }

    // Android and desktop are both JVM, but the default hierarchy gives them no source set in
    // common.
    applyDefaultHierarchyTemplate()

    sourceSets {
        val jvmSharedMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                // Compile-only: the two applications supply the runtime artifact themselves.
                compileOnly("com.microsoft.onnxruntime:onnxruntime:1.20.0")
                // The JVM engine under the common Ktor client: both applications
                // call the same code, so they resolve the same libraries.
                api("io.ktor:ktor-client-okhttp:3.6.0")
                api("org.jsoup:jsoup:1.22.2")
                // The JavaScript engine the source modules run in (the phone's QuickJsExecutor).
                api("io.github.dokar3:quickjs-kt:1.0.14")
                // NewPipe, the stream fallback, is compile-only because the
                // phone ships a trimmed jar of it.
                compileOnly("com.github.TeamNewPipe:NewPipeExtractor:v0.26.3")
            }
        }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        commonMain.dependencies {
            // Models in this module intentionally have no Android or Compose dependency.
            // The network stack the lyrics providers and the YouTube Music client
            // run on, at the phone's versions; each platform adds its engine.
            api("io.ktor:ktor-client-core:3.6.0")
            api("io.ktor:ktor-client-websockets:3.6.0")
            api("io.ktor:ktor-client-content-negotiation:3.6.0")
            api("io.ktor:ktor-serialization-kotlinx-json:3.6.0")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            // Locks that compile for every target, iOS included.
            api("org.jetbrains.kotlinx:atomicfu:0.33.0")
            // YouTube stream resolution, as the phone does it: InnerTubeX's client
            // catalog and cipher tiers (QuickJS inside, iOS included).
            api("com.github.MetrolistGroup.innertubex:innertubex:v0.13.2")
        }
        iosMain.dependencies {
            api("io.ktor:ktor-client-darwin:3.6.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmTest.dependencies {
            implementation("com.squareup.okhttp3:mockwebserver:5.3.2")
        }
    }
}

android {
    namespace = "com.music.bitchord.shared"
    compileSdk = 36
    // Without a minSdk the library's manifest has no <uses-sdk>, which the
    // manifest merger reads as targetSdk < 4 and answers by granting every app
    // that depends on it READ_PHONE_STATE — a permission nothing here uses.
    defaultConfig {
        minSdk = 26
    }
}
