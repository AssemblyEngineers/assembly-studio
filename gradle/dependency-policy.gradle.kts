import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.tasks.SourceSetContainer

val approvedFile = rootProject.file("gradle/approved-app-dependencies.txt")
val checkedSourceSets = extensions.getByType<SourceSetContainer>()
val checkedConfigurations = configurations
val desktop = plugins.hasPlugin("application")
val library = project.path == ":app"
val approvedProjects = setOf(":app", ":studio-api", ":studio-testkit")
val verifyAppDependencies = tasks.register("verifyAppDependencies") {
    group = "verification"
    description = "Checks resolved source-set classpaths against reviewed coordinates."
    doLast {
        if (!approvedFile.isFile) throw GradleException("Missing dependency allowlist: $approvedFile")
        val approved = mutableSetOf<String>()
        approvedFile.readLines(Charsets.UTF_8).forEachIndexed { index, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isNotEmpty()) {
                if ((!line.matches(Regex("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+")) && approvedProjects.none { line == "project:$it" }) || !approved.add(line)) {
                    throw GradleException("Malformed or duplicate dependency coordinate at ${approvedFile.name}:${index + 1}")
                }
            }
        }
        if (approved.isEmpty()) throw GradleException("Dependency allowlist is empty")
        // Both modules use the same external coordinates. Only the desktop can depend
        // on the library, and only the library tests use the extension test kit.
        if (desktop) approved.remove("project::studio-testkit")
        if (library) approved.remove("project::app")
        val errors = sortedSetOf<String>()
        val sourceSets = checkedSourceSets
        if (sourceSets.isEmpty()) throw GradleException("No Java source sets to inspect")
        val observed = mutableSetOf<String>()
        sourceSets.forEach { sourceSet ->
            listOf(sourceSet.compileClasspathConfigurationName, sourceSet.runtimeClasspathConfigurationName).forEach { name ->
                val configuration = checkedConfigurations.findByName(name)
                if (configuration == null || !configuration.isCanBeResolved) {
                    errors.add("$name: missing or unresolvable configuration")
                } else {
                    configuration.allDependencies.filterIsInstance<FileCollectionDependency>().forEach {
                        errors.add("$name: local file dependency ${it.name}")
                    }
                    val result = configuration.incoming.resolutionResult
                    val root = result.rootComponent.get()
                    result.allDependencies.filterIsInstance<UnresolvedDependencyResult>().forEach {
                        errors.add("$name: unresolved dependency ${it.requested.displayName}: ${it.failure.message}")
                    }
                    result.allComponents.forEach { component ->
                        val id = component.id
                        if (id != root.id) {
                            if (id is ModuleComponentIdentifier) {
                                val coordinate = "${id.group}:${id.module}:${id.version}"
                                observed.add(coordinate)
                                if (coordinate !in approved) errors.add("$name: unapproved module $coordinate")
                            } else if (id is ProjectComponentIdentifier &&
                                id.build == (root.id as? ProjectComponentIdentifier)?.build &&
                                id.projectPath in approvedProjects) {
                                val coordinate = "project:${id.projectPath}"
                                observed.add(coordinate)
                                if (coordinate !in approved) errors.add("$name: unapproved project $coordinate")
                            } else {
                                errors.add("$name: non-module component ${id.displayName}")
                            }
                        }
                    }
                }
            }
        }
        if (observed.none { !it.startsWith("project:") }) errors.add("No external module components found in source-set classpaths")
        (approved - observed).sorted().forEach { errors.add("Unused approved coordinate $it") }
        if (errors.isNotEmpty()) throw GradleException("Dependency policy failed:\n" + errors.joinToString("\n"))
    }
}
tasks.named("check") { dependsOn(verifyAppDependencies) }
