// Keeps the macOS app bundle's launcher in step with tools/macos-app/launcher.c. The launcher is a
// small compiled program, so installDist alone never replaced it and the installed app kept
// running an old one. Applied by the root build.gradle.kts; test-mac-launcher.py runs it in fixtures.
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

abstract class InstallMacLauncher : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val source: RegularFileProperty

    // install.sh can update the bundle metadata without changing the launcher source.
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val infoPlist: RegularFileProperty

    // The paths the launcher bakes in, so a moved checkout or a new Java recompiles it.
    @get:Input
    abstract val repository: Property<String>

    @get:Input
    abstract val javaHome: Property<String>

    @get:Input
    abstract val logFile: Property<String>

    // Outside the build directory: the installed bundle. Gradle compares its content, so an old
    // launcher left there is replaced and an unchanged one is not rebuilt.
    @get:OutputFile
    abstract val executable: RegularFileProperty

    @TaskAction
    fun install() {
        val target = executable.get().asFile
        target.parentFile.mkdirs()
        File(logFile.get()).parentFile.mkdirs()
        // Compiled beside the old executable and renamed over it, so a running Studio is not disturbed.
        val next = File(target.parentFile, target.name + ".new")
        try {
            runTool(
                "Could not compile the app launcher ${source.get().asFile}. " +
                    "Fix the launcher or install the Xcode command line tools (clang).",
                "clang", "-O2", "-Wall", "-Werror",
                "-DSTUDIO_REPO=\"${repository.get()}\"",
                "-DSTUDIO_JAVA_HOME=\"${javaHome.get()}\"",
                "-DSTUDIO_LOG=\"${logFile.get()}\"",
                "-o", next.path, source.get().asFile.path,
            )
            Files.move(next.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            next.delete()
        }

        // A standalone executable signature does not seal the app's resources.
        val bundle = infoPlist.get().asFile.parentFile.parentFile.path
        runTool("Could not sign the app bundle at $bundle.", "/usr/bin/codesign", "--force", "--sign", "-", bundle)
        runTool("Could not verify the app bundle signature at $bundle.", "/usr/bin/codesign", "--verify", bundle)
    }

    private fun runTool(message: String, vararg command: String) {
        val result = try {
            ProcessBuilder(*command).redirectErrorStream(true).start()
        } catch (failure: java.io.IOException) {
            throw GradleException("$message\n${failure.message}", failure)
        }
        val output = result.inputStream.bufferedReader().use { it.readText() }
        if (result.waitFor() != 0) throw GradleException("$message\n$output")
    }
}

val macBundle = File(
    providers.gradleProperty("macAppBundle")
        .orElse(System.getProperty("user.home") + "/Applications/Assembly Studio.app").get(),
)

val installMacLauncher = tasks.register<InstallMacLauncher>("installMacLauncher") {
    group = "distribution"
    description = "Compiles the launcher into the installed Assembly Studio app and signs the bundle."
    source.set(
        providers.gradleProperty("macLauncherSource")
            .map { layout.projectDirectory.file(it) }
            .orElse(rootProject.layout.projectDirectory.file("tools/macos-app/launcher.c")),
    )
    infoPlist.set(File(macBundle, "Contents/Info.plist"))
    repository.set(rootProject.projectDir.absolutePath)
    javaHome.set(
        providers.gradleProperty("macJavaHome").orElse(
            project.provider {
                val toolchains = project.extensions.getByType<JavaToolchainService>()
                val java = project.extensions.getByType<JavaPluginExtension>()
                toolchains.launcherFor(java.toolchain).get().metadata.installationPath.asFile.absolutePath
            },
        ),
    )
    logFile.set(System.getProperty("user.home") + "/Library/Logs/Assembly Studio/runtime.log")
    executable.set(File(macBundle, "Contents/MacOS/AssemblyStudio"))
    // Only where the bundle was installed: a checkout that never ran install.sh has none, and
    // other systems have no bundle at all.
    onlyIf { System.getProperty("os.name").startsWith("Mac") && infoPlist.get().asFile.isFile }
}

pluginManager.withPlugin("application") {
    tasks.named("installDist") { finalizedBy(installMacLauncher) }
}
