plugins {
    `java-library`
    alias(libs.plugins.spotless)
}

version = "2.0.0"
description = "Assembly Studio interfaces for extension panels and tools"
apply(from = rootProject.file("gradle/api-publication.gradle"))

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Xdoclint:all/private,-missing", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
}

spotless {
    java { googleJavaFormat(libs.versions.googleJavaFormat.get()) }
}
