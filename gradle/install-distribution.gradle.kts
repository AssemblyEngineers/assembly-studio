import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFileAttributeView

fun permissions(file: Path) =
    Files.getFileAttributeView(file, PosixFileAttributeView::class.java)?.readAttributes()?.permissions()

fun publishFile(source: Path, target: Path) {
    if (Files.isRegularFile(target, NOFOLLOW_LINKS) &&
        Files.mismatch(source, target) == -1L && permissions(source) == permissions(target)
    ) return

    // Copying over an open JAR would invalidate the JVM's cached ZIP offsets.
    val next = Files.createTempFile(target.parent, ".studio-install-", ".tmp")
    try {
        Files.copy(source, next, REPLACE_EXISTING, COPY_ATTRIBUTES)
        Files.move(next, target, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(next)
    }
}

fun removeStaleEntries(staged: Path, installed: Path) {
    check(Files.isDirectory(installed, NOFOLLOW_LINKS)) { "Invalid Studio installation: $installed" }
    Files.walk(installed).use { entries ->
        entries.sorted(Comparator.reverseOrder()).forEach { entry ->
            val source = staged.resolve(installed.relativize(entry))
            if (!Files.exists(source, NOFOLLOW_LINKS) ||
                Files.isDirectory(source, NOFOLLOW_LINKS) != Files.isDirectory(entry, NOFOLLOW_LINKS)
            ) {
                Files.deleteIfExists(entry)
            }
        }
    }
}

fun writeInstalledLauncher(generated: Path, hook: Path, target: Path) {
    val script = Files.readString(generated)
    // Reuse Gradle's path resolution. The launcher in the archive needs no checkout or hook.
    val appHome = script.lineSequence().singleOrNull { it.startsWith("APP_HOME=\$(") }
        ?: error("The generated Studio launcher must resolve APP_HOME before selecting the installed build.")
    val endOfAssignment = script.indexOf('\n', script.indexOf(appHome))
    check(endOfAssignment >= 0) { "The generated Studio launcher ended before Java startup." }
    val insertion = endOfAssignment + 1
    Files.copy(generated, target, REPLACE_EXISTING, COPY_ATTRIBUTES)
    Files.writeString(target, script.replaceRange(insertion, insertion, "\n${Files.readString(hook)}\n"))
}

val installedDistribution = layout.buildDirectory.dir("install/assembly-studio")
val stagedDistribution = layout.buildDirectory.dir("tmp/installDist/staged")
val installedImage = layout.buildDirectory.file("install/.assembly-studio.tar")
val distributionImage = tasks.named<Tar>("distTar").flatMap { it.archiveFile }
val launchHook = layout.projectDirectory.file("gradle/installed-launch.sh")

tasks.named<Sync>("installDist") {
    // Gradle's Sync can rewrite staging in place. No launcher ever reads from staging.
    into(stagedDistribution)
    inputs.file(distributionImage).withPathSensitivity(PathSensitivity.NONE)
    inputs.file(launchHook).withPathSensitivity(PathSensitivity.NONE)
    outputs.dir(installedDistribution)
    outputs.file(installedImage)

    doLast {
        val staged = stagedDistribution.get().asFile.toPath()
        val installed = installedDistribution.get().asFile.toPath()
        val launcher = Path.of("bin", "assembly-studio")
        val preparedLauncher = Files.createTempFile(temporaryDir.toPath(), "launcher-", ".sh")
        try {
            writeInstalledLauncher(staged.resolve(launcher), launchHook.asFile.toPath(), preparedLauncher)
            Files.createDirectories(installed)
            removeStaleEntries(staged, installed)
            Files.walk(staged).use { entries ->
                entries.forEach { source ->
                    val relative = staged.relativize(source)
                    val target = installed.resolve(relative)
                    if (Files.isDirectory(source)) {
                        Files.createDirectories(target)
                    } else if (relative != launcher) {
                        publishFile(source, target)
                    }
                }
            }
            // A launch opens one complete image, even if another install publishes while it extracts.
            publishFile(distributionImage.get().asFile.toPath(), installedImage.get().asFile.toPath())
            publishFile(preparedLauncher, installed.resolve(launcher))
        } finally {
            Files.deleteIfExists(preparedLauncher)
        }
    }
}

val installDistributionControls = tasks.register<Exec>("installDistributionControls") {
    group = "verification"
    description = "Checks lazy loads across distribution installs in an isolated checkout."
    commandLine("python3", layout.projectDirectory.file("gradle/test-install-distribution.py"))
}
tasks.named("check") { dependsOn(installDistributionControls) }
