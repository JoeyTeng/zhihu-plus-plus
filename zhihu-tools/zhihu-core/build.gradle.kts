plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

val usedByApp = rootProject.findProject(":shared") != null
if (usedByApp) {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("zhihu-core"))
}

kotlin {
    jvmToolchain(17)
    jvm()

    // The app build also consumes these variants. The standalone CLI uses only Java.
    if (usedByApp) {
        iosArm64()
        iosSimulatorArm64()
        macosArm64()
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
