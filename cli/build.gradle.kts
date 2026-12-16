plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.pdfbox)
    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

application {
    mainClass.set("io.github.archydre.colophon.cli.MainKt")
    applicationName = "colophon"
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
}
