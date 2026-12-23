plugins {
    `java-library`
    alias(libs.plugins.spotless)
}

version = "1.9.0"
description = "Assembly Studio test utilities for extension authors"
apply(from = rootProject.file("gradle/api-publication.gradle"))

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

dependencies {
    api(project(":studio-api"))
    api(platform(libs.junit.bom))
    api("org.junit.jupiter:junit-jupiter-api")
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

// Ship the authoritative tokens, not a second copy that can drift from Studio.
sourceSets.main {
    resources.srcDir(rootProject.file("app/src/main/resources"))
    resources.include("org/assemblyengine/studio/theme/tokens.json")
}
sourceSets.test {
    java.srcDir(rootProject.file("fixtures/test-extension/studio"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Xdoclint:all/private,-missing", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
    systemProperty("studio.root", rootProject.projectDir.absolutePath)
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat(libs.versions.googleJavaFormat.get())
    }
}
