plugins {
    application
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":zhihu-core"))
    testImplementation(kotlin("test"))
}

application {
    applicationName = "zhihu"
    mainClass = "com.github.zly2006.zhihu.cli.MainKt"
}
