import net.ltgt.gradle.errorprone.errorprone

plugins {
    application
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone) apply false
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

// Test workers and their child processes must never write to a shared Engine log.
allprojects {
    tasks.withType<Test>().configureEach { environment("AE_LOG", "off") }
}

// A window run may be interrupted while the daemon owns its worker. Only that run's JVMs
// carry the marker, so the runner can stop them without touching the daemon or another build.
providers.gradleProperty("studioWindowRun").orNull?.let { run ->
    allprojects {
        tasks.withType<Test>().configureEach { systemProperty("studio.windowRun", run) }
        tasks.withType<JavaExec>().configureEach { systemProperty("studio.windowRun", run) }
    }
}

// Keeping a dialog in front of its window on macOS goes through the JDK's own window classes.
val macWindowAccess =
    listOf(
        "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.lwawt=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED",
    )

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
        ) + macWindowAccess
}

// Main source fails to build on a null mistake. Everything in Studio's own packages is non-null
// unless marked @Nullable. Tests and test fixtures are exempt.
configure(listOf(project(":studio-api"), project(":studio-testkit"), project(":app"), rootProject)) {
    apply(plugin = "net.ltgt.errorprone")
    // A module applies its Java plugin after this script runs.
    pluginManager.withPlugin("java") {
        dependencies {
            "errorprone"(rootProject.libs.errorprone.core)
            "errorprone"(rootProject.libs.nullaway)
            // Compile time only: a JVM and a consumer's compiler do without the annotation classes.
            "compileOnly"(rootProject.libs.jspecify)
        }
    }
    tasks.withType<JavaCompile>().configureEach {
        val compile = name
        options.errorprone {
            enabled = compile == "compileJava"
            // Error Prone only hosts NullAway here. With -Werror, each of its own default
            // warnings would fail the build.
            disableAllChecks = true
            error("NullAway")
            option("NullAway:AnnotatedPackages", "org.assemblyengine.studio")
            option("NullAway:JSpecifyMode", "true")
            option("NullAway:CheckOptionalEmptiness", "true")
            option("NullAway:CheckContracts", "true")
            option("NullAway:ExhaustiveOverride", "true")
        }
    }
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
    jvmArgs(macWindowAccess)
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
    )
    outputs.dir("app/build/screenshots/workspace")
    inputs.file(studioDistribution)
    systemProperty("studio.test.distribution", studioDistribution.get().asFile.absolutePath)
    systemProperty("java.awt.headless", !providers.gradleProperty("studioDisplay").isPresent)
    if (providers.gradleProperty("studioDisplay").isPresent) {
        systemProperty("junit.jupiter.extensions.autodetection.enabled", "true")
        systemProperty("studio.displayWatchdog", "true")
    }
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
    jvmArgs(macWindowAccess)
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
    environment("AE_LOG", "off")
    doFirst { captureHome.get().asFile.run { deleteRecursively(); mkdirs() } }
    outputs.upToDateWhen { false }
}
captureTask("screenshots", "screenshots", "Writes PNGs of the workspace's scenarios to build/screenshots.")
captureTask("baselineScreenshots", "screenshots-baseline",
    "Writes the same PNGs to build/screenshots-baseline, to compare a later change against.")

// Drives the four people of docs/ux-review.md through the running workspace and records motion.
// Not part of check: it needs a desktop session and takes minutes. -Pwalk=mina,motion narrows it.
// The home directory, the temporary folder and HOME for any engine it starts all point under
// build/tmp, so a walk never reads or writes the builder's own preferences.
val walkHome = layout.buildDirectory.dir("tmp/walkthrough-home")
tasks.register<JavaExec>("walkthrough") {
    group = "verification"
    description = "Writes walkthrough and motion PNGs to build/visual-review."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "org.assemblyengine.studio.capture.Walkthroughs"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    jvmArgs(macWindowAccess)
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
        "-XX:MaxDirectMemorySize=1g",
    )
    val home = walkHome.get().asFile
    systemProperty("java.awt.headless", "false")
    systemProperty("apple.laf.useScreenMenuBar", "true")
    systemProperty("user.home", home.absolutePath)
    systemProperty("java.io.tmpdir", home.resolve("tmp").absolutePath)
    systemProperty("studio.capture.root", projectDir.absolutePath)
    providers.gradleProperty("walk").orNull?.let { systemProperty("studio.walk.only", it) }
    environment("HOME", home.absolutePath)
    environment("PATH", "/usr/bin:/bin")
    environment("AE_LOG", "off")
    doFirst { home.run { deleteRecursively(); resolve("tmp").mkdirs() } }
    outputs.upToDateWhen { false }
}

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
