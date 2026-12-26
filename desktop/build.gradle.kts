import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    // The screens and the view model are the phone app's own.
    sourceSets.main { kotlin.srcDir("../app/src/shared/kotlin") }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

sourceSets.main {
    resources.srcDir("../app/src/main/res")
    resources.include("drawable/**", "assistant-guide.md")
}

val compose = "1.10.3"
val skiko = "0.9.37.4"

/** Drawing code for Windows, which this build machine may not be. */
val windows: Configuration by configurations.creating { isTransitive = false }

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20250517")
    implementation("org.jetbrains.compose.desktop:desktop:$compose")
    implementation("org.jetbrains.compose.ui:ui:$compose")
    implementation("org.jetbrains.compose.foundation:foundation:$compose")
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.9.6")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    windows("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:$skiko")
    testRuntimeOnly("org.jetbrains.skiko:skiko-awt-runtime-linux-x64:$skiko")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

tasks.test { useJUnitPlatform() }

/** Everything that the Windows app needs besides Java itself. */
tasks.register<Sync>("windowsJars") {
    from(tasks.jar, configurations.runtimeClasspath, windows)
    into(layout.buildDirectory.dir("windows/app"))
}
