plugins {
    application
    alias(libs.plugins.spotless)
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

dependencies {
    implementation(project(":app"))
    implementation(project(":studio-api"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(testFixtures(project(":app")))
    testRuntimeOnly(libs.junit.launcher)
}

application {
    applicationName = "assembly-studio"
    mainClass = "org.assemblyengine.studio.StudioMain"
    applicationDefaultJvmArgs =
        listOf(
            "-Dapple.awt.application.name=Assembly Studio",
            // The macOS trackpad pinch comes through the JDK's own gesture classes.
            "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
            "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
            // The 3D view's GL binding calls native code; this says so up front instead of warning.
            "--enable-native-access=ALL-UNNAMED",
            // The 3D view's tile cache keeps up to 512 MiB of vertices in direct buffers, plus the
            // texture atlas (up to 64 MiB) and the tiles being meshed. An evicted buffer is freed
            // only when the garbage collector reaches it, so the limit leaves room for as much
            // again. The default is the heap size, which is smaller than that on a small machine.
            "-XX:MaxDirectMemorySize=1g",
        )
}

// Share the exact public file inventory with the example opener. In particular, the optional
// game artwork and any files beside a developer's copy of the site stay out of all distributions.
val exampleFiles = file("app/src/main/resources/org/assemblyengine/studio/example-files.txt")
    .readLines().filter { it.isNotBlank() && !it.startsWith("#") }
distributions.main {
    contents {
        from("demo") {
            into("demo")
            include(exampleFiles)
            includeEmptyDirs = false
            val source = projectDir.canonicalFile.resolve("demo")
            eachFile {
                check(file.canonicalFile == source.resolve(relativeSourcePath.pathString)) {
                    "The example file must not be a symbolic link: ${relativeSourcePath.pathString}"
                }
            }
        }
    }
}

// Prints the Java home of the toolchain the app is built for, so ./studio can launch with it
// whatever Java the shell's PATH has.
tasks.register("studioJavaHome") {
    val home = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.asFile.absolutePath }
    doLast { println(home.get()) }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Xdoclint:all/private,-missing", "-Werror"))
}

val studioDistribution = tasks.distZip.flatMap { it.archiveFile }

tasks.test {
    doNotTrackState("Desktop tests use the current desktop session and mutable Engine fixtures and runtimes.")
    useJUnitPlatform()
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
    )
    outputs.dir("app/build/screenshots/workspace")
    inputs.file(studioDistribution)
    systemProperty("studio.test.distribution", studioDistribution.get().asFile.absolutePath)
    systemProperty("java.awt.headless", !providers.gradleProperty("studioDisplay").isPresent)
}

// Draws the shipped workspace in known states, for looking at before and after a visual change.
// -Pscenario, -Psize and -Ptheme narrow the run and take comma-separated values; -Pscale draws at a
// display scale. See docs/visual-review.md.
val captureHome = layout.buildDirectory.dir("tmp/screenshots-home")
fun captureTask(name: String, folder: String, about: String) = tasks.register<JavaExec>(name) {
    group = "verification"
    description = about
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "org.assemblyengine.studio.capture.WorkspaceCapture"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
        "-XX:MaxDirectMemorySize=1g",
    )
    systemProperty("java.awt.headless", "false")
    systemProperty("apple.laf.useScreenMenuBar", "true")
    systemProperty("user.home", captureHome.get().asFile.absolutePath)
    systemProperty("studio.capture.root", projectDir.absolutePath)
    systemProperty("studio.capture.output", layout.buildDirectory.dir(folder).get().asFile.absolutePath)
    for ((option, property) in mapOf("scenario" to "scenarios", "size" to "sizes", "theme" to "themes",
        "scale" to "scale", "listScenarios" to "list"))
        providers.gradleProperty(option).orNull?.let { systemProperty("studio.capture.$property", it) }
    // An engine on the caller's PATH would give the local sites a different state on each machine.
    environment("PATH", "/usr/bin:/bin")
    doFirst { captureHome.get().asFile.run { deleteRecursively(); mkdirs() } }
    outputs.upToDateWhen { false }
}
captureTask("screenshots", "screenshots", "Writes PNGs of the workspace's scenarios to build/screenshots.")
captureTask("baselineScreenshots", "screenshots-baseline",
    "Writes the same PNGs to build/screenshots-baseline, to compare a later change against.")

spotless {
    java {
        target("src/**/*.java", "fixtures/**/*.java")
        googleJavaFormat(libs.versions.googleJavaFormat.get())
    }
}

tasks.check {
    dependsOn(":app:check", ":studio-api:check", ":studio-testkit:check")
}

apply(from = "gradle/dependency-policy.gradle.kts")
apply(from = "gradle/java-quality.gradle")
apply(from = "gradle/install-distribution.gradle.kts")
apply(from = "gradle/mac-launcher.gradle.kts")
