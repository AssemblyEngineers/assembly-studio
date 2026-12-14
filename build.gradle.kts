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

tasks.test {
    useJUnitPlatform()
    jvmArgs(
        "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED",
    )
    inputs.property("snowfield", providers.environmentVariable("STUDIO_NEXT_SNOWFIELD").orElse(""))
    inputs.property("engineFixture", providers.environmentVariable("STUDIO_NEXT_FIXTURE").orElse(""))
    inputs.property("testRuntime", providers.environmentVariable("AE_TEST_RUNTIME").orElse(""))
    inputs.property("textures", providers.environmentVariable("STUDIO_NEXT_TEXTURES").orElse(""))
    inputs.property("earthworks", providers.environmentVariable("STUDIO_NEXT_EARTHWORKS").orElse(""))
    inputs.dir("demo/sites/neotrains-east")
    inputs.dir("fixtures/test-extension")
    outputs.dir("app/build/screenshots/workspace")
    systemProperty("java.awt.headless", !providers.gradleProperty("studioDisplay").isPresent)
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
apply(from = "gradle/mac-launcher.gradle.kts")
