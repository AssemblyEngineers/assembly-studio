import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException


plugins {
    `java-library`
    `java-test-fixtures`
    jacoco
    alias(libs.plugins.spotless)
}

jacoco {
    toolVersion = "0.8.14"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    implementation(project(":studio-api"))
    implementation(libs.flatlaf.core)
    implementation(libs.flatlaf.extras)
    implementation(libs.flatlaf.jetbrains.mono)
    implementation(libs.rsyntaxtextarea)
    implementation(libs.autocomplete)
    implementation(libs.moderndocking.api)
    implementation(libs.moderndocking.single.app)
    implementation(libs.moderndocking.ui)
    implementation(libs.lwjgl.core)
    implementation(libs.lwjgl.opengl)
    implementation(libs.slf4j.api)
    // The packaged 3D view currently ships native libraries for macOS arm64.
    val lwjglVersion = libs.versions.lwjgl.get()
    runtimeOnly("org.lwjgl:lwjgl:$lwjglVersion:natives-macos-arm64")
    runtimeOnly("org.lwjgl:lwjgl-opengl:$lwjglVersion:natives-macos-arm64")

    // The guards a test needs wherever it opens a workspace, shared with the root project's tests.
    testFixturesImplementation(platform(libs.junit.bom))
    testFixturesImplementation(libs.junit.jupiter)
    testImplementation(platform(libs.junit.bom))
    testImplementation(project(":studio-testkit"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.launcher)
}

// Folders outside this project that ship in the app, and where each goes in its resources.
val copiedResources = mapOf("contracts/engine/schemas" to "org/assemblyengine/studio/serve/schemas")

// Keep the packaged resource names stable for Studio's schema reader.
tasks.processResources {
    copiedResources.forEach { (source, target) ->
        from(rootProject.layout.projectDirectory.dir(source)) { into(target) }
    }
}

tasks.register("studioJavaHome") { dependsOn(":studioJavaHome") }

// Builds the Engine revision Studio is pinned to (tools/engine-runtime/runtime-revision) and installs
// it in Studio's runtimes folder, where "Use default engine" finds it. ./studio runs it first.
// Nothing is declared as output, so it always runs; tools/engine-runtime/install.py returns at
// once when that revision is installed.
val engineCheckout: Provider<String> = providers.gradleProperty("engineCheckout")
    .orElse(providers.environmentVariable("AE_ENGINE_CHECKOUT"))
    .orElse(rootProject.file("../assembly-engine").absolutePath)
fun Exec.installsEngine(pin: String, runtimes: Provider<String>) {
    val toolchain = javaToolchains.launcherFor(java.toolchain)
    val checkout = engineCheckout
    val work = layout.buildDirectory.dir("engine-install")
    workingDir = rootProject.projectDir
    // Unbuffered, so "Building Engine" shows when the build starts, not when it ends.
    commandLine("python3", "-B", "-u", rootProject.file("tools/engine-runtime/install.py").path)
    argumentProviders.add(CommandLineArgumentProvider {
        // Resolved here, not at configuration, and an empty value when there is none, so the
        // script can say so in its own words, and only when it has to build.
        val java = try {
            toolchain.get().metadata.installationPath.asFile.absolutePath
        } catch (missing: Exception) {
            ""
        }
        listOf("--pin", pin, "--runtimes", runtimes.get(), "--engine-repo", checkout.get(),
            "--java-home", java, "--work", work.get().asFile.path)
    })
    // The script's one-line message becomes the failure, instead of Gradle's exit code message.
    val errors = ByteArrayOutputStream()
    errorOutput = errors
    isIgnoreExitValue = true
    doLast {
        if (executionResult.get().exitValue != 0) {
            throw GradleException(errors.toString().trim().ifEmpty { "Could not install the engine." })
        }
    }
}

val studioFolder = System.getProperty("user.home") + "/.config/assembly-studio"
val installEngine = tasks.register<Exec>("installEngine") {
    group = "distribution"
    description = "Installs the pinned Engine revision as Studio's default engine."
    installsEngine("runtime-revision", providers.gradleProperty("engineRuntimes")
        .orElse(providers.environmentVariable("AE_STUDIO_RUNTIMES"))
        .orElse("$studioFolder/runtimes"))
}

// The last Engine that serves a site.ae folder, for the tests of such a folder. It has a folder of
// its own, since Studio takes the newest engine in the runtimes folder for its default.
tasks.register<Exec>("installOldSiteEngine") {
    group = "verification"
    description = "Installs the last Engine that serves a site.ae folder, which some tests need."
    installsEngine("old-site-revision", provider { "$studioFolder/test-runtimes" })
}

// Existing build scripts can still request the distribution from the old task path.
tasks.register("installDist") {
    dependsOn(":installDist")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // Swing components are Serializable, but Studio never serializes them. Doc comments are
    // linted on every member, private ones included, so a broken link or tag fails the build;
    // `-missing` because a member whose name says it all needs no comment.
    options.compilerArgs.addAll(
        listOf("-Xlint:all,-serial", "-Xdoclint:all/private,-missing", "-Werror"),
    )
}

fun Test.exposeRuntimeClasspath() {
    val runtime = classpath
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dstudio.test.classpath=${runtime.asPath}")
    })
}

// ArchitectureTest inspects desktop bytecode alongside the shared library without linking it.
fun Test.exposeDesktopClasses() {
    for (task in listOf("compileJava", "compileTestJava")) {
        val classes = rootProject.tasks.named<JavaCompile>(task).flatMap { it.destinationDirectory }
        inputs.dir(classes).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty("studio.desktop.$task", classes.get().asFile.absolutePath)
    }
}

fun Test.refuseSkippedTests(message: (Long) -> String) {
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) = Unit
        override fun beforeTest(test: TestDescriptor) = Unit
        override fun afterTest(test: TestDescriptor, result: TestResult) = Unit

        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            // The root suite aggregates the results from all forks.
            if (suite.parent == null && result.skippedTestCount > 0) {
                throw GradleException(message(result.skippedTestCount))
            }
        }
    })
}

val displayTests = listOf(
    "*ShellScreenshotTest",
    "*SolvePreviewWindowTest",
    "*SolvePreviewListWindowTest",
    "*DockingHostTest",
    "*MutationPanelTest.frozenReviewTakesFocusOnCancel",
    "*DialogEditAcceleratorsTest",
    "*CommandWindowTest",
    "*SettingsWindowTest",
    "*DialogScaffoldCardWindowTest",
    "*SheetPlacementTest.aSheetStaysInsideItsWindowWhenItsContentGrows",
    "*SheetPlacementTest.aSheetSendsItsTitleToTheWindowOnceItIsOpen",
    "*QuitExitTest.quitActionLetsASecondStudioCreateItsOwnWindow",
    "*StartupDrawingKeysTest",
    "*FocusAfterChangeWindowTest",
    "*OverlayCommandsWindowTest",
    "*DialogFocusWindowTest",
    "*KitWindowTest",
    "*KitSettingWindowTest",
    "*PicturePickerFocusWindowTest",
    "*ModuleQuestionWindowTest",
    "*DrawingPickWindowTest",
    "*MemberDataFileTest.inAWindow*",
    "*SolveSetWorkspaceTest.inAWindow*",
    "*ToolGestureEditorsTest.rangeSheetGrowsToShowTheRangeLineNote",
    "*WelcomeActionsTest.reopeningAnOpenEarthworksSiteRaisesItsOriginalWindow",
    "*WelcomeActionsTest.openingANewerFormatSaysThatItNeedsANewerStudio",
    "*WorldWindowTest",
    "*WelcomeActionsTest.aRefusedWriteIsTitledForWhatItIsAndOffersNoRetry",
)

// The real terrain fixture is kept outside the checkout. `-PrealTerrainCache=<folder>` or
// AE_REAL_TERRAIN_CACHE puts it elsewhere, and the tests are told where it is.
val realTerrainCache by lazy {
    file(providers.gradleProperty("realTerrainCache").orNull
        ?: System.getenv("AE_REAL_TERRAIN_CACHE")
        ?: "${System.getProperty("user.home")}/Library/Caches/AssemblyStudio/real-terrain-v1")
}
// The tests that draw the real terrain fail when a capture of it is not on the machine. A machine
// that cannot have the captures says so with `-PrealTerrain=absent` or AE_REAL_TERRAIN=absent, and
// those tests are then skipped and listed at the end of the run.
val realTerrainAbsent by lazy {
    val setting = providers.gradleProperty("realTerrain").orNull ?: System.getenv("AE_REAL_TERRAIN")
    check(setting.isNullOrBlank() || setting == "absent") {
        "realTerrain is \"absent\" or not set, and it is \"$setting\""
    }
    setting == "absent"
}
val realTerrainArchiveHash = "59adbe4e79d9e6c6a200185339dafdb071fd78bd47f11da82252dd1af07093e1"

fun pinnedEngine(): File {
    val runtime = System.getenv("AE_EARTHWORKS_RUNTIME")
        ?: File(System.getProperty("user.home"), ".config/assembly-studio/runtimes/" +
            rootProject.file("tools/engine-runtime/runtime-revision").readText().trim()).absolutePath
    val ae = file("$runtime/ae")
    check(ae.canExecute()) { "Install the pinned Engine runtime or set AE_EARTHWORKS_RUNTIME: $ae" }
    return ae
}

/// A command of the pinned Engine, run with the environment Studio runs the engine with and
/// nothing else of the environment of the build, so no token of the person building reaches it.
fun engineCommand(vararg command: String): ProcessBuilder {
    val process = ProcessBuilder(*command)
    process.environment().clear()
    process.environment().putAll(mapOf("PATH" to "/usr/bin:/bin", "LANG" to "C", "LC_ALL" to "C", "TZ" to "UTC", "AE_LOG" to "off"))
    return process
}

/// Ends a command of the Engine and whatever it started: `ae` is a launcher, and ending it alone
/// leaves what it launched.
fun endAll(process: Process) {
    val started = process.descendants().toList()
    process.destroyForcibly().waitFor()
    started.forEach { it.destroyForcibly() }
}

/// How long the download of the client may take in all before the build fails.
val realTerrainDownloadSeconds =
    providers.gradleProperty("realTerrainDownloadSeconds").map { it.toLong() }.getOrElse(900L)

/// Downloads `from` to `target`, which then holds all of the file with the SHA-1 `sha1` or is left
/// as it was. The bytes go to a file of their own beside it and are moved into place whole, so a
/// download cut short leaves no half a file under the name the next build looks for. A server that
/// does not connect or stops sending fails the build and does not hold it. Neither does one that
/// keeps sending a little at a time, which no wait for the next bytes ever catches: the whole
/// download has `realTerrainDownloadSeconds` to finish.
fun download(from: URI, target: File, sha1: String) {
    val draft = Files.createTempFile(target.parentFile.toPath(), "${target.name}.", ".part")
    try {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(realTerrainDownloadSeconds)
        val connection = from.toURL().openConnection()
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.getInputStream().use { input ->
            Files.newOutputStream(draft).use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (System.nanoTime() > deadline) {
                        throw GradleException(
                            "The download of $from did not finish in $realTerrainDownloadSeconds seconds")
                    }
                }
            }
        }
        check(digest(draft.toFile(), "SHA-1") == sha1) { "Checksum mismatch in the download of $from" }
        Files.move(draft, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(draft)
    }
}

/// How long a command of the Engine or one answer of `ae serve` may take before it is ended.
val realTerrainEngineSeconds =
    providers.gradleProperty("realTerrainEngineSeconds").map { it.toLong() }.getOrElse(600L)

/// Runs `work` with the cache locked, so two checkouts do not build into one store at once. The
/// other build is waited for: what it built is then found and not built again.
fun <T> withRealTerrainLock(work: () -> T): T {
    realTerrainCache.mkdirs()
    val file = realTerrainCache.resolve("build.lock").toPath()
    FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
        var lock = channel.tryLock()
        if (lock == null) {
            logger.lifecycle("Real terrain: another build is using $realTerrainCache. Waiting for it.")
            lock = channel.lock()
        }
        try {
            return work()
        } finally {
            lock.release()
        }
    }
}

val prepareRealTerrainAssets = tasks.register("prepareRealTerrainAssets") {
    group = "verification"
    description = "Builds the recorded terrain's asset archive from the official 1.20.1 client."
    val archive = realTerrainCache.resolve("assets.zip")
    outputs.file(archive)
    outputs.upToDateWhen {
        archive.isFile && sha256(archive) == realTerrainArchiveHash
    }
    doLast { withRealTerrainLock {
        // Another build may have made the archive while this one waited.
        if (archive.isFile && sha256(archive) == realTerrainArchiveHash) return@withRealTerrainLock
        val client = realTerrainCache.resolve("minecraft-1.20.1-client.jar")
        val clientHash = "0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838"
        fun clientValid() = client.isFile && digest(client, "SHA-1") == clientHash
        if (!clientValid()) {
            download(URI("https://piston-data.mojang.com/v1/objects/$clientHash/client.jar"), client, clientHash)
        }
        check(clientValid()) { "Minecraft 1.20.1 client checksum mismatch: $client" }
        val ae = pinnedEngine()
        val build = engineCommand(ae.absolutePath, "assets", "build", "--game", "1.20.1",
            "--client", client.absolutePath, "--out", archive.absolutePath).inheritIO().start()
        // A cancelled build interrupts the wait. The engine is ended on every way out but its own
        // end, or it would go on building into the cache with nobody waiting for it.
        var ended = false
        try {
            ended = build.waitFor(realTerrainEngineSeconds, TimeUnit.SECONDS)
        } finally {
            if (!ended) endAll(build)
        }
        if (!ended) throw GradleException("ae assets build did not end in $realTerrainEngineSeconds seconds")
        check(build.exitValue() == 0 && archive.isFile && sha256(archive) == realTerrainArchiveHash) {
            "Could not reproduce assets.zip from the Minecraft 1.20.1 client. Expected SHA-256: $realTerrainArchiveHash"
        }
    } }
}

/// One `ae serve` of a site, spoken to over its standard streams.
///
/// @param seconds how long one answer may take, after which the engine is ended
class EngineServe(command: ProcessBuilder, site: File, world: String, log: File, private val seconds: Long) : AutoCloseable {
    private val process = command.directory(site)
        .redirectError(ProcessBuilder.Redirect.appendTo(log)).start()
    private val toEngine = process.outputStream
    private val fromEngine = BufferedInputStream(process.inputStream)
    private val log = log
    private var requests = 0

    init {
        call("initialize", mapOf(
            "processId" to ProcessHandle.current().pid(),
            "rootUri" to site.toURI().toString(),
            "capabilities" to mapOf<String, Any>(),
            "initializationOptions" to mapOf("ae" to mapOf("worldFormat" to 2, "world" to world, "assembly" to "bay"))))
        send(mapOf("jsonrpc" to "2.0", "method" to "initialized", "params" to mapOf<String, Any>()))
    }

    private fun send(message: Map<String, Any?>) {
        val body = groovy.json.JsonOutput.toJson(message).toByteArray()
        toEngine.write("Content-Length: ${body.size}\r\n\r\n".toByteArray())
        toEngine.write(body)
        toEngine.flush()
    }

    private fun read(): Map<*, *> {
        var length = -1
        while (true) {
            val line = StringBuilder()
            while (true) {
                val byte = fromEngine.read()
                check(byte >= 0) { "ae serve ended before it answered; see $log" }
                if (byte == '\n'.code) break
                if (byte != '\r'.code) line.append(byte.toChar())
            }
            if (line.isEmpty()) break
            val header = line.split(":", limit = 2)
            if (header[0].equals("Content-Length", ignoreCase = true)) length = header[1].trim().toInt()
        }
        check(length >= 0) { "ae serve sent a message with no length; see $log" }
        return groovy.json.JsonSlurper().parse(fromEngine.readNBytes(length)) as Map<*, *>
    }

    private fun answerTo(id: Int): Map<*, *> {
        while (true) {
            val message = read()
            if (message["method"] == null && (message["id"] as? Number)?.toInt() == id) return message
        }
    }

    /// The result of a request. What the engine sends of its own accord meanwhile is passed over.
    fun call(method: String, params: Map<String, Any?>): Map<*, *> {
        val id = ++requests
        send(mapOf("jsonrpc" to "2.0", "id" to id, "method" to method, "params" to params))
        // The answer is read on another thread, so an engine that never answers is ended and does
        // not hold the build. Ending it ends the read.
        val answer = CompletableFuture.supplyAsync { answerTo(id) }
        val message = try {
            answer.get(seconds, TimeUnit.SECONDS)
        } catch (late: TimeoutException) {
            end()
            throw GradleException("ae serve did not answer $method in $seconds seconds; see $log")
        } catch (failed: ExecutionException) {
            throw failed.cause ?: failed
        }
        check(message["error"] == null) { "$method was refused: ${message["error"]}" }
        return message["result"] as? Map<*, *> ?: mapOf<String, Any>()
    }

    override fun close() {
        // The process is never left running, whatever it does with the end of its input.
        runCatching { toEngine.close() }
        if (!process.waitFor(10, TimeUnit.SECONDS)) end()
    }

    /// Ends the engine and whatever it started: `ae` is a launcher.
    private fun end() {
        val started = process.descendants().toList()
        process.destroyForcibly().waitFor()
        started.forEach { it.destroyForcibly() }
    }
}

/// A saved site of the real terrain fixture and the tiles its tests draw.
///
/// @param inputs what the tiles are made from, which a server gave once and nothing here can make
/// @param tiles the first and last tile on each axis, asked for once the inputs are there
class TerrainSite(val name: String, val snapshot: String, val inputs: () -> List<File>, val tiles: () -> IntRange)

val realTerrainDigest = Regex("\"digest\":\"([0-9a-f]{64})\"")
val realTerrainBox = Regex("\"box\":\\{\"count_x\":(\\d+),\"count_z\":(\\d+),\"cx\":(-?\\d+),\"cz\":(-?\\d+)}")
val regionSnapshot = "10bcb49543e5848a6de4dacc6c52726c33b0da16d19b366f7d5c5054e6af7595"
val localSnapshot = "276b5a7c77beb60d1b92f08633351e97396a09af44647b8a50d713952fa86308"
val realTerrainSites = listOf(
    // The capture of 100 by 100 chunks: a list of sixteen snapshots, and the snapshots. Its tests
    // look at the 25 by 25 tiles of it and as far round them as their views reach.
    TerrainSite("region-site", regionSnapshot, {
        val site = realTerrainCache.resolve("region-site")
        val list = site.resolve(".ae/manifests/$regionSnapshot.json")
        val snapshots = if (list.isFile) realTerrainDigest.findAll(list.readText())
            .map { site.resolve(".ae/snapshots/${it.groupValues[1]}.json") }.toList() else listOf()
        listOf(site.resolve("site.ae"), list) + snapshots
    }, { -10..34 }),
    // The smaller site: one snapshot of 32 by 32 chunks, which says where it lies. Its tests draw
    // every tile of it.
    TerrainSite("local-site", localSnapshot, {
        val site = realTerrainCache.resolve("local-site")
        listOf(site.resolve("site.ae"), site.resolve(".ae/snapshots/$localSnapshot.json"))
    }, {
        val file = realTerrainCache.resolve("local-site/.ae/snapshots/$localSnapshot.json")
        val head = file.inputStream().use { String(it.readNBytes(200), Charsets.ISO_8859_1) }
        val box = checkNotNull(realTerrainBox.find(head)) { "$file does not say which chunks it holds" }
        val (countX, countZ, cx, cz) = box.destructured
        check(countX == countZ && cx == cz) { "$file is not the square snapshot the tests were written for" }
        Math.floorDiv(cx.toInt(), 4)..Math.floorDiv(cx.toInt() + countX.toInt() - 1, 4)
    }),
)

// Only the inputs of a capture travel. Convert in a disposable folder, never in the source cache.
fun prepareTerrainWorld(ae: File, site: TerrainSite, folder: File, log: File): String {
    val source = realTerrainCache.resolve(site.name)
    for (input in site.inputs()) {
        val dest = folder.resolve(input.relativeTo(source))
        dest.parentFile.mkdirs()
        Files.copy(input.toPath(), dest.toPath())
    }
    val launcher = javaToolchains.launcherFor(java.toolchain).get()
    val convert = ProcessBuilder(
        launcher.executablePath.asFile.absolutePath, "-cp", sourceSets.test.get().runtimeClasspath.asPath,
        "org.assemblyengine.studio.RealTerrainFixture", ae.absolutePath, folder.absolutePath)
        .redirectError(ProcessBuilder.Redirect.appendTo(log))
        .apply { environment()["AE_LOG"] = "off" }.start()
    if (!convert.waitFor(realTerrainEngineSeconds, TimeUnit.SECONDS)) {
        endAll(convert)
        throw GradleException("Terrain conversion timed out. See $log")
    }
    check(convert.exitValue() == 0) { "Could not convert the terrain capture. See $log" }
    return convert.inputStream.bufferedReader().use { it.readText().trim() }
}

val prepareRealTerrainTiles = tasks.register("prepareRealTerrainTiles") {
    group = "verification"
    description = "Has the pinned Engine build the tiles of the saved real terrain that the tests draw."
    // The conversion runs with the whole test classpath, which holds more than the test classes.
    dependsOn(prepareRealTerrainAssets, sourceSets.test.get().runtimeClasspath)
    // What there is to do is found by looking, which costs a second, so the task always runs.
    outputs.upToDateWhen { false }
    doLast { withRealTerrainLock {
        val archive = realTerrainCache.resolve("assets.zip")
        val ae = pinnedEngine()
        // The engine that built the tiles is part of what was asked: the folder of the pinned
        // runtime, which is named for its build, and the digest of its command.
        val runtime = "${ae.parentFile.name} ${sha256(ae).take(16)}"
        for (site in realTerrainSites) {
            val folder = realTerrainCache.resolve("${site.name}-world")
            val missing = site.inputs().filter { !it.isFile }
            if (missing.isNotEmpty()) {
                // A capture of a world cannot be made here. The tests that draw it say so, and they
                // fail unless the build was told the captures are absent.
                logger.warn(
                    "Real terrain: ${site.name} is not complete, so the tests that draw it " +
                        (if (realTerrainAbsent) "are skipped" else "fail") +
                        ". Restore the missing capture files: ${missing.joinToString(", ")}." +
                        (if (realTerrainAbsent) "" else " Pass -PrealTerrain=absent to skip those tests."))
                continue
            }
            // The note of what was built: the request, then the file of each tile. While it is as
            // the request would be and every file is there, there is nothing to do.
            val tiles = site.tiles()
            val note = realTerrainCache.resolve("${site.name}-world.detail-0-tiles")
            val asked = "snapshot ${site.snapshot} tiles ${tiles.first} to ${tiles.last} " +
                "assets $realTerrainArchiveHash runtime $runtime"
            if (note.isFile) {
                val lines = note.readLines()
                if (lines.firstOrNull() == asked && lines.drop(1).all { folder.resolve(it).isFile }) continue
            }
            val paths = sortedSetOf<String>()
            var built = 0
            val log = layout.buildDirectory.file("real-terrain/${site.name}.log").get().asFile
            log.parentFile.mkdirs()
            val scratch = Files.createTempDirectory(realTerrainCache.toPath(), "${site.name}-").toFile()
            try {
                val world = prepareTerrainWorld(ae, site, scratch, log)
                EngineServe(engineCommand(ae.absolutePath, "serve"), scratch, world, log, realTerrainEngineSeconds).use { engine ->
                    // A request is for at most 25 tiles, so one is made for each block of 5 by 5, as
                    // Studio makes them. The engine does not build a tile that is already there.
                    for (bz in Math.floorDiv(tiles.first, 5)..Math.floorDiv(tiles.last, 5)) {
                        for (bx in Math.floorDiv(tiles.first, 5)..Math.floorDiv(tiles.last, 5)) {
                            val result = engine.call("ae/scene/tiles", mapOf(
                                "assets" to archive.absolutePath,
                                "compile" to null,
                                "detail" to 0,
                                "layers" to listOf("world"),
                                "region" to mapOf(
                                    "min" to listOf(64 * maxOf(5 * bx, tiles.first), 0, 64 * maxOf(5 * bz, tiles.first)),
                                    "max" to listOf(
                                        64 * minOf(5 * bx + 4, tiles.last) + 63, 0, 64 * minOf(5 * bz + 4, tiles.last) + 63)),
                                "registry" to null,
                                "snapshot" to site.snapshot.take(12)))
                            for (tile in result["tiles"] as List<*>) {
                                tile as Map<*, *>
                                paths.add(tile["path"] as String)
                                if (tile["built"] == true) built++
                            }
                        }
                    }
                }
                val side = tiles.last - tiles.first + 1
                check(paths.size == side * side) {
                    "The engine named ${paths.size} tiles of ${site.name} where ${side * side} were asked for; see $log"
                }
                check(paths.all { scratch.resolve(it).isFile }) { "Missing generated tiles. See $log" }
                Folders.delete(folder.toPath())
                Files.move(scratch.toPath(), folder.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Folders.delete(scratch.toPath())
            }
            // The note is written whole under a name no other build has and then moved into place,
            // so a reader sees the old note or the new one.
            val draft = Files.createTempFile(realTerrainCache.toPath(), "${note.name}.", ".part")
            try {
                Files.writeString(draft, (listOf(asked) + paths).joinToString("\n") + "\n")
                Files.move(draft, note.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(draft)
            }
            logger.lifecycle("Real terrain: ${site.name} has its ${paths.size} tiles of detail 0, $built of them built now.")
        }
    } }
}

fun digest(file: File, algorithm: String): String {
    val hash = MessageDigest.getInstance(algorithm)
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

fun sha256(file: File) = digest(file, "SHA-256")

// Split Gradle's class files, including tests with no naming convention. Keep nested classes
// together and use their combined size as a rough measure of work. Ties always follow path order.
fun Test.selectPart(value: String) {
    val match = Regex("([1-9][0-9]*)/([1-9][0-9]*)").matchEntire(value)
    val part = match?.groupValues?.get(1)?.toIntOrNull()
    val count = match?.groupValues?.get(2)?.toIntOrNull()
    require(part != null && count != null && part <= count) {
        "Expected -PtestPart=number/count with 1 <= number <= count, got '$value'."
    }
    testLogging {
        events("skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
    doFirst {
        val sizes = sortedMapOf<String, Long>()
        testClassesDirs.asFileTree.matching { include("**/*.class") }.visit {
            if (!isDirectory) {
                val path = relativePath.pathString
                check(sizes.put(path, size) == null) { "Duplicate test class: $path" }
            }
        }
        val groups = sizes.keys.groupBy { it.removeSuffix(".class").substringBefore('$') }
        check(count <= groups.size) { "Cannot split ${groups.size} class groups into $count parts." }
        val parts = List(count) { mutableListOf<String>() }
        val weights = LongArray(count)
        val work = groups.values.associateWith { files -> files.sumOf { sizes.getValue(it) } }
        for ((group, weight) in work.entries.sortedByDescending { it.value }) {
            val next = weights.indices.minBy { weights[it] }
            parts[next].addAll(group)
            weights[next] += weight
        }
        val assigned = parts.flatten()
        check(assigned.size == sizes.size && assigned.toSet() == sizes.keys && parts.none { it.isEmpty() }) {
            "Each test class must belong to exactly one nonempty part."
        }
        val selected = parts[part - 1]
        logger.lifecycle("Test part $value selects ${selected.size} of ${sizes.size} class files.")
        setIncludes(selected)
    }
}

tasks.test {
    // The tests resolve installed runtimes, fixture locks and component overrides when they run.
    doNotTrackState("Integration tests read mutable Engine runtimes, extension components and terrain fixtures.")
    dependsOn(":studio-api:jar")
    dependsOn(prepareRealTerrainTiles)
    exposeDesktopClasses()
    exposeRuntimeClasspath()
    // The tile budget's measurements take minutes; `tileBudget` runs them.
    useJUnitPlatform { excludeTags("bench") }
    displayTests.forEach { filter.excludeTestsMatching(it) }
    // Frame times mean nothing beside other tests. `regionFrames` measures them afterwards.
    filter.excludeTestsMatching("*RealRegionTest")
    providers.gradleProperty("testPart").orNull?.let { selectPart(it) }
    // Screenshot tests paint the screens' panels with no window, so they need no display.
    systemProperty("java.awt.headless", "true")
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
    )
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
    // ExtensionNamesTest reads what ships, so it has to read the copied folders too.
    systemProperty("studio.copiedResources", copiedResources.keys.joinToString(","))
    systemProperty("studio.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
    // Thousands of tests in one JVM paint full workspaces in three themes; the default heap ran out.
    maxHeapSize = "1536m"
    // The suite is mostly live engine tests that wait on a process rather than the CPU, so four JVMs
    // cut a full run from 43 to 15 minutes with no change to any class's own time. -PtestForks=1
    // runs it in one JVM again.
    maxParallelForks = (findProperty("testForks") as String?)?.toInt() ?: 4
}

object Folders {
    /** Deletes a folder and the links in it, never what they lead to. Kotlin's deleteRecursively
     *  goes through links, and the stand-in engine is made of links to the installed one. */
    fun delete(folder: Path) {
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(folder).use { found -> found.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
    }
}

// What a run started, told to a script that ends it all when Gradle goes away without doing so.
class Leftovers(private val script: File) : AutoCloseable {
    private val cleaner = if (!File("/bin/sh").canExecute()) null
        else ProcessBuilder("/bin/sh", script.path).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()

    fun process(started: Process) {
        tell("process ${started.pid()}")
        started.onExit().thenRun { tell("ended ${started.pid()}") }
    }

    fun folder(made: Path) = tell("folder $made")

    /** The disk that has no volume to know it by yet, or null once it has one. */
    fun disk(device: String?) = tell("disk ${device ?: ""}")

    /** The command that removes the memory disk mounted at the folder. */
    fun removal(folder: Path, device: String?) =
        arrayOf("/bin/sh", script.resolveSibling("remove-disk.sh").path, folder.toString(), device ?: "")

    @Synchronized
    private fun tell(line: String) {
        try {
            cleaner?.outputStream?.run { write("$line\n".toByteArray()); flush() }
        } catch (gone: java.io.IOException) {
            // The run cleans up after itself, and the script is only there for when it cannot.
        }
    }

    override fun close() = tell("done")
}

// Engines that many tests share, each one JVM that serves `ae serve` sessions over a socket, so that
// a session does not start a JVM. The installed Engine has the program in its test-host folder.
class SharedEngines(private val runtime: File, work: File, leftovers: Leftovers) : AutoCloseable {
    // A socket's path has to be short, which the build folder's may not be.
    private val folder = Files.createTempDirectory(Path.of("/tmp"), "aeh")
    private val engines = mutableListOf<Process>()
    /** The Engine the tests start, whose `java` joins a shared engine when the test class has one. */
    val standIn = work.resolve("runtime/${runtime.name}")
    val sockets get() = engines.indices.map { folder.resolve("${it + 1}").toString() }

    init {
        leftovers.folder(folder)
        try {
            // The last serves the tests that compile a captured region of a real world.
            for (heap in listOf("8g", "8g", "24g")) {
                val number = engines.size + 1
                engines += ProcessBuilder(runtime.resolve("jdk/bin/java").path, "-Xmx$heap", "-XX:+UseParallelGC",
                    "--add-modules", "ALL-DEFAULT", "--enable-native-access=org.assemblyengine.cli",
                    "--patch-module", "org.assemblyengine.cli=${runtime.resolve("test-host/host.jar")}",
                    "-p", runtime.resolve("lib").listFiles { jar -> jar.extension == "jar" }!!.sorted().joinToString(":"),
                    "-m", "org.assemblyengine.cli/org.assemblyengine.cli.EngineHost", folder.resolve("$number").toString())
                    .apply { environment()["AE_LOG"] = "off" }
                    .redirectErrorStream(true).redirectOutput(work.resolve("engine-$number.txt")).start()
                    .also(leftovers::process)
            }
            await(work)
            makeStandIn()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun await(work: File) {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (sockets.any { !File(it).exists() }) {
            if (engines.any { !it.isAlive } || System.nanoTime() > deadline)
                throw GradleException("A shared engine did not start. See $work.")
            Thread.sleep(20)
        }
    }

    private fun makeStandIn() {
        fun link(from: File, to: File, except: String) {
            to.mkdirs()
            from.listFiles()!!.filter { it.name != except }
                .forEach { Files.createSymbolicLink(to.resolve(it.name).toPath(), it.toPath()) }
        }
        link(runtime, standIn, "jdk")
        link(runtime.resolve("jdk"), standIn.resolve("jdk"), "bin")
        link(runtime.resolve("jdk/bin"), standIn.resolve("jdk/bin"), "java")
        // The launcher finds the runtime from its own path, so it cannot be a link.
        standIn.resolve("ae").toPath().let { Files.delete(it); Files.copy(runtime.resolve("ae").toPath(), it) }
        val java = standIn.resolve("jdk/bin/java")
        // `SharedEngine` leaves a link to a socket under the number of the test's process. An engine
        // of a test's own lives for seconds, so it spends less than usual on compiling its code.
        java.writeText("""
            #!/bin/sh
            socket=$folder/${'$'}PPID
            if [ -S "${'$'}socket" ]; then
              case "${'$'}*" in *cli.Main\ serve) exec "$runtime/test-host/ae-host-client" "${'$'}socket" ;; esac
            fi
            exec "$runtime/jdk/bin/java" -XX:+UseSerialGC -XX:Tier4InvocationThreshold=100000 -XX:Tier4MinInvocationThreshold=12000 -XX:Tier4CompileThreshold=300000 -XX:Tier4BackEdgeThreshold=800000 "${'$'}@"
        """.trimIndent() + "\n")
        java.setExecutable(true)
    }

    override fun close() {
        engines.forEach { it.destroyForcibly() }
        // Unlike `waitFor`, this is not cut short when the build is cancelled.
        engines.forEach { it.onExit().join() }
        Folders.delete(folder)
        Folders.delete(standIn.toPath())
    }
}

// A disk in memory for the tests' temporary files on macOS, where forcing a file to the disk takes
// milliseconds and the tests of saved work do it many thousands of times. It takes only the memory
// that files fill, and it stands inside the usual temporary folder, where the tests expect to be.
class MemoryDisk private constructor(val folder: Path, private val leftovers: Leftovers) : AutoCloseable {
    private var unnamed: String? = null

    override fun close() {
        run(*leftovers.removal(folder, unnamed))
    }

    companion object {
        private const val GIGABYTES = 24
        private const val SECTORS_IN_A_GIGABYTE = 2097152

        /** A new disk, or null where this computer cannot make one. */
        fun make(leftovers: Leftovers): MemoryDisk? {
            if (!System.getProperty("os.name").startsWith("Mac")) return null
            val temporary = run("getconf", "DARWIN_USER_TEMP_DIR") ?: return null
            val folder = Files.createTempDirectory(Path.of(temporary), "studio-tests").also(leftovers::folder)
            val device = run("hdiutil", "attach", "-owners", "on", "-nomount",
                "ram://${GIGABYTES * SECTORS_IN_A_GIGABYTE}")?.substringBefore(' ')
            if (device == null) {
                Files.delete(folder)
                return null
            }
            leftovers.disk(device)
            val disk = MemoryDisk(folder, leftovers).also { it.unnamed = device }
            var mounted = false
            try {
                val name = folder.fileName.toString()
                val volume = run("diskutil", "erasevolume", "APFS", name, device)
                    ?.let { run("diskutil", "info", "/Volumes/$name") }
                    ?.lines()?.firstOrNull { "Device Node:" in it }?.substringAfter(':')?.trim()
                mounted = volume != null && run("diskutil", "unmount", volume) != null
                    && run("diskutil", "mount", "-mountPoint", folder.toString(), volume) != null
                    && run("chmod", "700", folder.toString()) != null
            } finally {
                if (!mounted) disk.close()
            }
            disk.unnamed = null
            leftovers.disk(null)
            return disk.takeIf { mounted }
        }

        /** What the command printed, or null when it failed. Cancelling the build does not cut it
         *  short: a disk whose name was not read yet could not be detached. */
        private fun run(vararg command: String): String? {
            val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val printed = process.inputStream.bufferedReader().readText().trim()
            return printed.takeIf { process.onExit().join().exitValue() == 0 }
        }
    }
}

// The tests of `test`, handed out as each process becomes free and with engines that they share.
// Gradle deals its classes out in advance, so with many processes most of them sit idle while the
// unluckiest finishes. A class that fails runs once more with engines of its own. If it then passes,
// the task does too, and names the class as unreliable.
// -PtestForks sets how many processes run, and -PqueueClasses=Name,Other runs only those classes.
abstract class QueuedTest : DefaultTask() {
    @get:javax.inject.Inject abstract val layout: ProjectLayout

    @get:Internal lateinit var suite: Test
    @get:Internal lateinit var runtime: File
    @get:Internal var processes = 4
    @get:Internal var only: Set<String> = emptySet()
    @get:Internal var without: List<String> = emptyList()
    @get:Internal lateinit var cleaner: File
    @get:Internal lateinit var skips: File

    @TaskAction
    fun run() {
        val classes = suite.testClassesDirs.files.filter { it.isDirectory }.flatMap { root ->
            root.walk().filter { it.name.endsWith("Test.class") && '$' !in it.name }
                .map { it.relativeTo(root).path.removeSuffix(".class").replace(File.separatorChar, '.') }
        }.filter { only.isEmpty() || it.substringAfterLast('.') in only }
        val unknown = only - classes.map { it.substringAfterLast('.') }.toSet()
        if (classes.isEmpty() || unknown.isNotEmpty())
            throw GradleException("No test class is named ${unknown.joinToString()}.")
        // The processes add to both files.
        skips.also { it.parentFile.mkdirs() }.delete()
        suite.extensions.getByType<JacocoTaskExtension>().destinationFile?.delete()
        // The slowest of the last run go first, so none is left to start at the end.
        val times = layout.buildDirectory.file("queued-test/times.txt").get().asFile
        val took = if (times.isFile) times.readLines().associate { it.substringBefore(' ') to it.substringAfter(' ').toDouble() } else emptyMap()
        val work = temporaryDir.also { Folders.delete(it.toPath()); it.mkdirs() }
        val results = suite.reports.junitXml.outputLocation.get().asFile.also { Folders.delete(it.toPath()); it.mkdirs() }
        val queue = classes.sortedWith(compareByDescending<String> { took[it] ?: Double.MAX_VALUE }.thenBy { it })
        Leftovers(cleaner).use { runAll(queue, work, results, times, took, it) }
    }

    private fun runAll(queue: List<String>, work: File, results: File, times: File, took: Map<String, Double>, leftovers: Leftovers) {
        if (runtime.resolve("test-host").isDirectory) SharedEngines(runtime, work, leftovers).use { engines ->
            MemoryDisk.make(leftovers).use { disk -> take(queue, work, results, leftovers, engines, disk) }
        }
        else {
            logger.lifecycle("$runtime has no shared engine, so each test starts its own.")
            take(queue, work, results, leftovers)
        }
        val first = read(results)
        times.parentFile.mkdirs()
        times.writeText((took + first.associate { it.getAttribute("name") to it.getAttribute("time").toDouble() })
            .entries.joinToString("\n") { "${it.key} ${it.value}" })
        val failed = first.filter { it.getAttribute("failures") != "0" }
        report(first, "failed")
        RealTerrainSkips.list(skips, cases(first, "skipped").map { (test, _) -> test.getAttribute("classname") to test.getAttribute("name") }, logger)
        val idle = first.filter { it.getAttribute("tests") == "0" }.map { it.getAttribute("name").substringAfterLast('.') }
        if (only.any { it in idle }) throw GradleException("No test ran in ${only.filter { it in idle }.joinToString()}.")
        if (failed.isEmpty()) return
        // Something is broken when this many fail, and running them again would only take longer.
        if (failed.size > 20) throw GradleException("There were failing tests. See the results in $results.")
        // The second run writes over these, and what an unreliable class did is worth reading.
        val kept = work.resolve("failed-once").also { it.mkdirs() }
        failed.map { "TEST-${it.getAttribute("name")}.xml" }.forEach { Files.move(results.resolve(it).toPath(), kept.resolve(it).toPath()) }
        val again = work.resolve("again").also { it.mkdirs() }
        logger.lifecycle("Running ${failed.size} failed classes again with engines of their own.")
        take(failed.map { it.getAttribute("name") }, again, results, leftovers)
        val second = read(results).filter { suite -> failed.any { it.getAttribute("name") == suite.getAttribute("name") } }
        report(second, "failed again")
        if (second.any { it.getAttribute("failures") != "0" })
            throw GradleException("There were failing tests. See the results in $results.")
        logger.warn("Unreliable, passed only when run again: ${failed.joinToString { it.getAttribute("name").substringAfterLast('.') }}. See $kept.")
    }

    /** Runs the classes in processes that each take the next, and waits for them all. */
    private fun take(classes: List<String>, work: File, results: File, leftovers: Leftovers, shared: SharedEngines? = null, disk: MemoryDisk? = null) {
        val list = work.resolve("classes.txt").also { it.writeText(classes.joinToString("\n")) }
        val started = (1..minOf(processes, classes.size)).map { number ->
            val command = listOf(suite.javaLauncher.get().executablePath.asFile.path) + suite.allJvmArgs + listOf(
                "-Dorg.gradle.test.worker=$number", "-Dstudio.queue.without=${without.joinToString(",")}",
                "-Dstudio.engineHosts=${shared?.sockets?.joinToString(",") ?: ""}") +
                listOfNotNull(disk?.let { "-Djava.io.tmpdir=${it.folder}" }) + listOf(
                "-cp", suite.classpath.asPath, "org.assemblyengine.studio.queue.TestQueue",
                list.path, work.resolve("taken").path, results.path)
            ProcessBuilder(command).directory(suite.workingDir).redirectErrorStream(true)
                .redirectOutput(work.resolve("output-$number.txt"))
                .also { builder ->
                    builder.environment().clear()
                    suite.environment.forEach { (name, value) -> builder.environment()[name] = value.toString() }
                    builder.environment()["AE_TEST_RUNTIME"] = (shared?.standIn ?: runtime).path
                }.start().also(leftovers::process)
        }
        val ended = try {
            started.map { it.waitFor() }
        } finally {
            started.forEach { process -> process.descendants().forEach { it.destroy() }; process.destroy() }
        }
        // A process that ends in the middle of a class, whatever its status, takes that class's
        // results with it. Each class that reached its end has left a file.
        val unfinished = classes.filterNot { results.resolve("TEST-$it.xml").isFile }
        if (unfinished.isEmpty() && ended.all { it == 0 }) return
        report(read(results), "failed")
        throw GradleException("Test processes ended with ${ended.distinct().joinToString()}. " +
            "Classes that did not finish: ${unfinished.joinToString().ifEmpty { "none" }}. See $work.")
    }

    private fun read(results: File): List<org.w3c.dom.Element> {
        val builder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return results.listFiles { file -> file.name.endsWith(".xml") }!!.map { builder.parse(it).documentElement }
    }

    private fun report(suites: List<org.w3c.dom.Element>, failed: String) {
        fun total(name: String) = suites.sumOf { it.getAttribute(name).toInt() }
        val ran = suites.count { it.getAttribute("tests") != "0" }
        logger.lifecycle("${total("tests")} tests in $ran classes, ${total("failures")} $failed, ${total("skipped")} skipped")
        for ((test, failure) in cases(suites, "failure"))
            logger.error("${test.getAttribute("classname")} > ${test.getAttribute("name")} ${failed.uppercase()}\n    ${failure.getAttribute("message")}")
    }

    /** The tests with this outcome, each with the element that tells it. */
    private fun cases(suites: List<org.w3c.dom.Element>, outcome: String) = suites.flatMap { suite ->
        val found = suite.getElementsByTagName(outcome)
        (0 until found.length).map { found.item(it) as org.w3c.dom.Element }
            .map { it.parentNode as org.w3c.dom.Element to it }
    }
}

tasks.register<QueuedTest>("queuedTest") {
    group = "verification"
    description = "Runs the tests of `test`, each process taking the next class when it is free."
    suite = tasks.test.get()
    runtime = file(providers.environmentVariable("AE_TEST_RUNTIME").orNull ?: "${System.getProperty("user.home")}/.config/assembly-studio/runtimes/"
        + rootProject.file("tools/engine-runtime/runtime-revision").readText().trim())
    // Everything the suite reads, since some tests read more than the class path, such as the desktop classes.
    dependsOn(suite.inputs.files, suite.dependsOn)
    processes = (findProperty("testForks") as String?)?.toInt() ?: 4
    only = providers.gradleProperty("queueClasses").orNull?.split(",")?.toSet() ?: emptySet()
    without = displayTests + "*RealRegionTest"
    cleaner = rootProject.file("tools/queued-test/clean-up.sh")
    skips = layout.buildDirectory.file("real-terrain/skipped-test.txt").get().asFile
    doNotTrackState("Integration tests read mutable Engine runtimes, extension components and terrain fixtures.")
}

fun offlineTestEnvironment(home: File, os: String): Map<String, String> {
    val environment = mutableMapOf(
        "HOME" to home.absolutePath,
        "LANG" to "C",
        "LC_ALL" to "C",
        "TZ" to "UTC",
        "AE_LOG" to "off",
    )
    if (os.startsWith("Windows")) {
        // Windows needs its system directory to start native child processes.
        val root = providers.environmentVariable("SystemRoot")
            .orElse(providers.environmentVariable("WINDIR")).get()
        val system = File(root, "System32")
        environment.putAll(mapOf(
            "SystemRoot" to root,
            "WINDIR" to root,
            "PATH" to listOf(system.path, root).joinToString(File.pathSeparator),
            "ComSpec" to system.resolve("cmd.exe").path,
            "USERPROFILE" to home.absolutePath,
            "TEMP" to home.absolutePath,
            "TMP" to home.absolutePath,
        ))
    } else {
        environment["PATH"] = "/usr/bin:/bin"
    }
    return environment
}

// This subset runs from a source checkout without installing Engine, fetching the game
// client or reading a captured world. The regular test task also runs these cases.
tasks.register<Test>("offlineTest") {
    group = "verification"
    description = "Checks architecture, editing and recovery using only bundled fixtures."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    exposeDesktopClasses()
    exposeRuntimeClasspath()
    displayTests.forEach { filter.excludeTestsMatching(it) }
    systemProperty("java.awt.headless", "true")
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
    // Local workspaces discover Engine and server settings even in headless mode.
    val home = temporaryDir.resolve("home")
    localState.register(home)
    val os = providers.systemProperty("os.name").get()
    environment = offlineTestEnvironment(home, os)
    inputs.property("offlineOs", os)
    inputs.property("offlineArch", providers.systemProperty("os.arch"))
    if (os.startsWith("Mac")) {
        // Offscreen workspaces still bind the same trackpad listeners as the desktop app.
        jvmArgs("--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED")
    }
    systemProperty("user.home", home.absolutePath)
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    systemProperty("user.timezone", "UTC")
    // The worker can populate its home with caches, even when the tests use only bundled data.
    doFirst {
        val directory = home.toPath()
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.walk(directory).use { entries ->
                entries.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
            }
        }
        Files.createDirectories(directory)
    }
    val screenshots = layout.buildDirectory.dir("screenshots/offline")
    systemProperty("studio.screenshots", screenshots.get().asFile.absolutePath)
    outputs.dir(screenshots)
    inputs.dir(rootProject.file("fixtures/test-extension")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.file("demo")).withPathSensitivity(PathSensitivity.RELATIVE)
    filter {
        includeTestsMatching("*ArchitectureTest")
        includeTestsMatching("*PendingOperationStoreTest")
        includeTestsMatching("*DesignStateTest")
        includeTestsMatching("*OperationFollowThroughTest")
        includeTestsMatching("*OperationReadRunnerTest")
        includeTestsMatching("*WorkspaceQuitTest")
        includeTestsMatching("*DynamicPaneTest")
        includeTestsMatching("*FrozenReviewSiteChangeTest")
        includeTestsMatching("*MutationDefaultsTest")
        includeTestsMatching("*MutationPanelTest")
        includeTestsMatching("*WorldOwnershipTest")
        includeTestsMatching("*MutationReviewTest")
        includeTestsMatching("*MutationEventsTest")
        includeTestsMatching("*FetchWorldTest")
        includeTestsMatching("*CompactCommandConfirmationTest")
        includeTestsMatching("*TestExtensionContractTest")
        includeTestsMatching("*SourceChangeLayoutTest")
        includeTestsMatching("*SourceChangeMarksTest")
        includeTestsMatching("*EditorWorkspaceEditTest")
        includeTestsMatching("*SessionOperationsTest")
        includeTestsMatching("*QuitDuringPreviewTest")
        includeTestsMatching("*KitEditorTest")
        includeTestsMatching("*KitWorkspaceTest")
        includeTestsMatching("*KitDocumentIdentityTest")
        includeTestsMatching("*KitGuardsTest")
        includeTestsMatching("*LibraryWriteTest")
        includeTestsMatching("*SecureDirectoriesTest")
        includeTestsMatching("*StoreDiskTest")
        includeTestsMatching("*ModuleContextTest")
    }
}

// These tests exercise real windows and must not compete with the headless test task for focus.
val shellScreenshots = tasks.register<Test>("shellScreenshots") {
    group = "verification"
    description = "Runs the display-dependent tests, including ModernDocking shell screenshots."
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    // This selection test also exercises a useful headless path in the regular test task.
    // With -PworldWindows, select only the cases for the runtime sent by tools/window-tests/run.py.
    // Pinned Engine: --tests '*WorldWindowTest.oldEngineRefusesOpenAndCreation'
    // Format 2 Engine: --tests '*WorldWindowTest.createAndOpenWorld'
    //                  --tests '*WorldWindowTest.previewCancelConfirmAndRestore'
    val nativeTests = displayTests.filterNot { it == "*WorldWindowTest" } +
        (if (providers.gradleProperty("worldWindows").isPresent) listOf("*WorldWindowTest") else emptyList()) +
        "*NeedsSolveScreenshotTest.firstSelectionSettlesFromEitherSurface"
    // Filter class files before forking. With one JVM per class, a JUnit method filter alone
    // can launch a worker for every test class, even those without a window.
    nativeTests.forEach { selector ->
        include("**/${selector.substringBefore('.')}.class")
        filter.includeTestsMatching(selector)
    }
    dependsOn(":studio-api:jar")
    mustRunAfter(tasks.test, ":test")
    maxParallelForks = 1
    forkEvery = 1
    doFirst {
        if (System.getProperty("os.name").startsWith("Mac")) {
            val process = ProcessBuilder("/usr/sbin/ioreg", "-l", "-w0").redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "Could not inspect macOS secure input before display tests." }
            val pid = Regex("\"kCGSSessionSecureInputPID\"=(\\d+)").find(output)?.groupValues?.get(1)?.toLong()
            if (pid != null && pid != ProcessHandle.current().pid()) {
                val name = ProcessHandle.of(pid).flatMap { it.info().command() }.orElse("unknown process")
                throw GradleException("Display tests cannot acquire keyboard focus: another app holds secure input: $pid $name")
            }
        }
    }
    onlyIf("display tests explicitly disabled") {
        !providers.gradleProperty("skipDisplayTests").map(String::toBoolean).getOrElse(false)
    }
    refuseSkippedTests { skipped ->
        "Display tests skipped $skipped tests; a working display is required."
    }
    exposeRuntimeClasspath()
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.displayWatchdog", "true")
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
    )
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
    systemProperty("studio.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
    doNotTrackState("Display tests require the current desktop session and keyboard focus.")
    testLogging { showStandardStreams = true }
}

// Measures what a region of 10,000 chunks costs to parse, mesh, hold and draw, through the real
// offscreen render path. Run separately because this needs a GPU and takes minutes.
tasks.register<Test>("tileBudget") {
    group = "verification"
    description = "Measures the tile budget at 625 tiles."
    useJUnitPlatform { includeTags("bench") }
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("java.awt.headless", "true")
    // The app's own direct memory limit, so the run meets what the app meets.
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
        "-XX:MaxDirectMemorySize=1g",
    )
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
    systemProperty("studio.bench.direct", "1g")
    systemProperty("studio.bench.label", providers.gradleProperty("benchLabel").orElse("").get())
    doNotTrackState("Tile timings depend on the current machine and GPU load.")
    testLogging { showStandardStreams = true }
}

fun Test.measureRegionFrames() {
    group = "verification"
    dependsOn(prepareRealTerrainTiles)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*RealRegionTest")
    systemProperty("java.awt.headless", "true")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-XX:MaxDirectMemorySize=1g")
    maxHeapSize = "1536m"
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
    doNotTrackState("Frame timings depend on the saved terrain and current machine and GPU load.")
}

// Part of `check`, by the time the render thread and the graphics card work on a frame. It waits
// for the tests that would compete with it.
val regionFrames = tasks.register<Test>("regionFrames") {
    description = "Checks the real-terrain frame budget once the other tests have finished."
    measureRegionFrames()
    mustRunAfter(tasks.test, "queuedTest", rootProject.tasks.named("test"), ":studio-api:test", ":studio-testkit:test")
}
tasks.check { dependsOn(regionFrames) }

tasks.register<Test>("regionFrameBudget") {
    description = "Runs the strict real-terrain wall clock budget on an idle GPU workstation."
    measureRegionFrames()
    // The budget is not kept by tests that did not run, whatever the build was told is absent.
    refuseSkippedTests { skipped ->
        "The region frame budget skipped $skipped tests; it needs the real terrain fixture."
    }
    systemProperty("studio.strictRegionWallClock", "true")
    testLogging { showStandardStreams = true }
}

tasks.register<Test>("workspaceResponsiveness") {
    group = "verification"
    description = "Measures Swing dispatch latency in a copied Earthworks workspace."
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*WorkspaceResponsivenessTest")
    if (!providers.gradleProperty("classicBenchmark").isPresent) {
        classpath += files(rootProject.tasks.named<Jar>("jar"))
        systemProperty("studio.desktopBenchmark", "true")
    }
    jvmArgs("--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED")
    environment("STUDIO_MEASURE_EDT", "1")
    systemProperty("java.awt.headless", "true")
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
    maxHeapSize = "1536m"
    extensions.configure<JacocoTaskExtension> { isEnabled = false }
    doNotTrackState("Workspace timings depend on the current machine and Earthworks installation.")
    testLogging { showStandardStreams = true }
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    // It writes the same coverage file, for a check that leaves `test` out.
    mustRunAfter("queuedTest")
    reports {
        xml.required = true
        html.required = true
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestReport)
    // The display tests open windows and take the keyboard focus, so a check runs them only when
    // asked. tools/window-tests/run.py runs them where nobody is working.
    if (providers.gradleProperty("studioDisplay").isPresent) {
        dependsOn(shellScreenshots)
    } else {
        doLast {
            logger.lifecycle("The display tests did not run. Run tools/window-tests/run.py, or add -PstudioDisplay to run them on this screen.")
        }
    }
}

spotless {
    java {
        // The Engine formats its own code, and loggingCopy compares it byte for byte.
        targetExclude("src/main/java/org/assemblyengine/logging/**")
        googleJavaFormat(libs.versions.googleJavaFormat.get())
    }
}

apply(from = rootProject.file("gradle/dependency-policy.gradle.kts"))

val dependencyPolicyControls = tasks.register<Exec>("dependencyPolicyControls") {
    group = "verification"
    description = "Exercises the dependency policy in offline fixture builds."
    commandLine("python3", rootProject.file("gradle/test-dependency-policy.py"))
}
tasks.check { dependsOn(dependencyPolicyControls) }

val macLauncherControls = tasks.register<Exec>("macLauncherControls") {
    group = "verification"
    description = "Exercises the launcher install in an offline fixture build."
    commandLine("python3", rootProject.file("gradle/test-mac-launcher.py"))
}
tasks.check { dependsOn(macLauncherControls) }

val macReleaseTests = tasks.register<Exec>("macReleaseTests") {
    group = "verification"
    description = "Tests what the release command for the Mac app refuses."
    workingDir = rootProject.projectDir
    commandLine("python3", "-B", "-m", "unittest", "discover", "-s", "tools/macos-app")
}
tasks.check { dependsOn(macReleaseTests) }

// The install and skip logic behind installEngine, with a fake Engine build in temporary
// folders, and the strict builder's launcher tests. engineInstallReal builds the real Engine.
val engineRuntimeTests = tasks.register<Exec>("engineRuntimeTests") {
    group = "verification"
    description = "Tests the engine install and the candidate runtime builder's launcher."
    workingDir = rootProject.projectDir
    commandLine("python3", "-B", "-m", "unittest", "discover", "-s", "tools/engine-runtime")
}
tasks.check { dependsOn(engineRuntimeTests) }

val loggingCopy = tasks.register<Exec>("loggingCopy") {
    group = "verification"
    description = "Checks that the copied logging code is that of the pinned Engine."
    workingDir = rootProject.projectDir
    commandLine("python3", "-B", "tools/engine-runtime/logging_copy.py")
}
tasks.check { dependsOn(loggingCopy) }

// Not part of `check`: it builds the pinned Engine, which takes minutes, into a temporary folder.
tasks.register<Exec>("engineInstallReal") {
    group = "verification"
    description = "Installs the real pinned Engine in a temporary folder and runs its ae --help."
    workingDir = rootProject.projectDir
    val toolchain = javaToolchains.launcherFor(java.toolchain)
    commandLine("python3", "-B", "-m", "unittest", "discover", "-s", "tools/engine-runtime",
        "-p", "test_install.py", "-k", "RealInstallTest")
    environment("STUDIO_INSTALL_ENGINE_REAL", "1")
    environment("AE_LOG", "off")
    doFirst {
        environment("STUDIO_JAVA_HOME", toolchain.get().metadata.installationPath.asFile.absolutePath)
        // The same checkout installEngine would use, -PengineCheckout included.
        environment("AE_ENGINE_CHECKOUT", engineCheckout.get())
    }
}

// This invokes javac in a child process, not a Java source set: Engine APIs never enter Studio's
// main or test classpaths. The fixture's lock is written by the real pinned ae.
tasks.register<Exec>("testExtensionFixture") {
    dependsOn(":studio-api:jar")
    dependsOn(":studio-testkit:test")
    group = "verification"
    description = "Rebuilds and relocks the isolated test extension with the pinned Engine."
    workingDir = rootProject.projectDir
    commandLine("python3", rootProject.file("fixtures/test-extension/build.py"))
    environment("AE_LOG", "off")
    providers.gradleProperty("testExtensionRuntime").orNull?.let {
        args("--runtime", it)
    }
}

object RealTerrainSkips {
    /** Names the skipped tests, each a class and a test, whose class wrote to the file that it
     *  has no terrain. A line of the file is a class, a tab and why its tests were skipped. */
    fun list(file: File, skipped: List<Pair<String, String>>, logger: Logger) {
        if (!file.isFile) return
        val reasons = file.readLines().filter { it.contains('\t') }
            .associate { it.substringBefore('\t') to it.substringAfter('\t') }
        val listed = skipped.filter { (type, _) -> type in reasons }
        if (listed.isEmpty()) return
        logger.warn("Real terrain: ${listed.size} tests were skipped, as realTerrain=absent asks:")
        for (test in listed.map { (type, name) -> "${type.substringAfterLast('.')}.$name" }.sorted())
            logger.warn("  $test")
        for (reason in reasons.values.distinct()) logger.warn("  $reason")
    }
}

// The live suites are told where the real terrain fixture is, since the folder can be moved.
tasks.withType<Test>().configureEach {
    if (name == "offlineTest") return@configureEach
    systemProperty("studio.realTerrainCache", realTerrainCache.absolutePath)
    // The tests write why they were skipped here, and the run lists them when it ends.
    val skips = layout.buildDirectory.file("real-terrain/skipped-$name.txt").get().asFile
    systemProperty("studio.realTerrainSkips", skips.absolutePath)
    if (realTerrainAbsent) systemProperty("studio.realTerrain", "absent")
    doFirst {
        skips.parentFile.mkdirs()
        skips.delete()
    }
    val skipped = mutableListOf<TestDescriptor>()
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun beforeTest(test: TestDescriptor) {}
        override fun afterTest(test: TestDescriptor, result: TestResult) {
            if (result.resultType == TestResult.ResultType.SKIPPED) synchronized(skipped) { skipped.add(test) }
        }
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent != null) return
            RealTerrainSkips.list(skips, synchronized(skipped) { skipped.map { (it.className ?: "") to it.name } }, logger)
        }
    })
}
