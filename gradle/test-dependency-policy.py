#!/usr/bin/env python3
"""Exercise the real dependency policy against isolated, offline Gradle projects."""
import pathlib
import subprocess
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
POLICY = (ROOT / "gradle/dependency-policy.gradle.kts").read_text(encoding="utf-8")


def module(repo, name, version, dependency=""):
    directory = repo / "fixture" / name / version
    directory.mkdir(parents=True)
    (directory / f"{name}-{version}.pom").write_text(
        f"<project><modelVersion>4.0.0</modelVersion><groupId>fixture</groupId>"
        f"<artifactId>{name}</artifactId><version>{version}</version>{dependency}</project>",
        encoding="utf-8",
    )
    with zipfile.ZipFile(directory / f"{name}-{version}.jar", "w"):
        pass


def run(case, extra, allowed, expected, settings="", task="verifyAppDependencies"):
    with tempfile.TemporaryDirectory(prefix="studio-dependency-policy-") as temp:
        root = pathlib.Path(temp)
        (root / "gradle").mkdir()
        (root / "gradle/dependency-policy.gradle.kts").write_text(POLICY, encoding="utf-8")
        if allowed is not None:
            (root / "gradle/approved-app-dependencies.txt").write_text(allowed, encoding="utf-8")
        (root / "local.jar").write_bytes(b"fixture")
        (root / "settings.gradle.kts").write_text('rootProject.name = "fixture"\n' + settings, encoding="utf-8")
        repo = root / "repo"
        module(repo, "leaf", "1")
        module(repo, "leaf", "2")
        module(repo, "top", "1", "<dependencies><dependency><groupId>fixture</groupId>"
               "<artifactId>leaf</artifactId><version>1</version></dependency></dependencies>")
        (root / "build.gradle.kts").write_text(
            'plugins { java }\nrepositories { maven { url = uri("repo") } }\n'
            'dependencies { implementation("fixture:top:1") }\n'
            + extra + '\napply(from = "gradle/dependency-policy.gradle.kts")\n',
            encoding="utf-8",
        )
        if 'include(":app")' in settings:
            (root / "app").mkdir()
            (root / "app/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'include(":other")' in settings:
            (root / "other").mkdir()
            (root / "other/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'include(":studio-api")' in settings:
            (root / "studio-api").mkdir()
            (root / "studio-api/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'include(":nested:studio-api")' in settings:
            (root / "nested/studio-api").mkdir(parents=True)
            (root / "nested/studio-api/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'include(":studio-testkit")' in settings:
            (root / "studio-testkit").mkdir()
            (root / "studio-testkit/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'include(":nested:studio-testkit")' in settings:
            (root / "nested/studio-testkit").mkdir(parents=True)
            (root / "nested/studio-testkit/build.gradle.kts").write_text('plugins { java }\n', encoding="utf-8")
        if 'includeBuild("foreign")' in settings:
            name = "studio-testkit" if "fixture:studio-testkit:1" in extra else "studio-api"
            (root / f"foreign/{name}").mkdir(parents=True)
            (root / "foreign/settings.gradle.kts").write_text(
                f'rootProject.name = "foreign"\ninclude(":{name}")\n', encoding="utf-8")
            (root / f"foreign/{name}/build.gradle.kts").write_text(
                'plugins { java }\ngroup = "fixture"\nversion = "1"\n', encoding="utf-8")
        try:
            result = subprocess.run([str(ROOT / "gradlew"), "-p", str(root), "--offline", *task.split()],
                                    text=True, encoding="utf-8", errors="replace", timeout=90,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        except subprocess.TimeoutExpired as error:
            raise AssertionError(f"{case}: Gradle timed out after {error.timeout}s; output: {error.stdout!r}") from error
        if expected is None:
            ok = result.returncode == 0
            if task == "check --dry-run":
                ok = ok and ":verifyAppDependencies SKIPPED" in result.stdout
        else:
            ok = result.returncode != 0 and expected in result.stdout
        if not ok:
            raise AssertionError(f"{case}: expected {expected!r}, exit {result.returncode}\n{result.stdout}")
        print(f"PASS {case}", flush=True)


approved = "fixture:top:1\nfixture:leaf:1\n"
run("approved transitive", "", approved, None)
run(
    "approved shared application library", 'dependencies { implementation(project(":app")) }',
    approved + "project::app\n", None, 'include(":app")\n',
)
run(
    "shared application library requires approval", 'dependencies { implementation(project(":app")) }',
    approved, "unapproved project project::app", 'include(":app")\n',
)
run("unused approved coordinate", "", approved + "fixture:leaf:2\n", "Unused approved coordinate fixture:leaf:2")
run("unapproved transitive", "", "fixture:top:1\n", "unapproved module fixture:leaf:1")
run(
    "changed transitive version",
    'configurations.all { resolutionStrategy.force("fixture:leaf:2") }',
    approved, "unapproved module fixture:leaf:2",
)
run(
    "inherited local file",
    'val localFiles = configurations.create("localFiles")\n'
    'configurations.named("implementation") { extendsFrom(localFiles) }\n'
    'dependencies { "localFiles"(files("local.jar")) }',
    approved, "local file dependency",
)
run("unresolved", 'dependencies { implementation("fixture:missing:1") }', approved, "unresolved dependency")
run(
    "project substitution",
    'configurations.all { resolutionStrategy.dependencySubstitution { '
    'substitute(module("fixture:leaf")).using(project(":other")) } }',
    approved, "non-module component", 'include(":other")\n',
)
run(
    "new source set compile",
    'sourceSets.create("extra")\ndependencies { "extraImplementation"("fixture:leaf:2") }',
    approved, "extraCompileClasspath: unapproved module fixture:leaf:2",
)
run(
    "new source set runtime",
    'sourceSets.create("extra")\ndependencies { "extraRuntimeOnly"("fixture:leaf:2") }',
    approved, "extraRuntimeClasspath: unapproved module fixture:leaf:2",
)
run("malformed allowlist", "", approved + "bad coordinate\n", "Malformed or duplicate")
run(
    "project dependency", 'dependencies { implementation(project(":other")) }',
    approved, "non-module component", 'include(":other")\n',
)
run(
    "approved Studio API", 'dependencies { implementation(project(":studio-api")) }',
    approved + "project::studio-api\n", None, 'include(":studio-api")\n',
)
run(
    "Studio API requires approval", 'dependencies { implementation(project(":studio-api")) }',
    approved, "unapproved project project::studio-api", 'include(":studio-api")\n',
)
run("unused Studio API approval", "", approved + "project::studio-api\n",
    "Unused approved coordinate project::studio-api")
run(
    "nested namesake is not Studio API",
    'dependencies { implementation(project(":nested:studio-api")) }',
    approved + "project::studio-api\n", "non-module component", 'include(":nested:studio-api")\n',
)
run(
    "included build namesake is not Studio API",
    'dependencies { implementation("fixture:studio-api:1") }',
    approved + "project::studio-api\n", "non-module component", 'includeBuild("foreign")\n',
)
run(
    "Studio API transitives still checked",
    'project(":studio-api") { repositories { maven { url = uri(rootProject.file("repo")) } }; '
    'apply(plugin = "java"); dependencies { "implementation"("fixture:leaf:2") } }\n'
    'dependencies { implementation(project(":studio-api")) }',
    approved + "project::studio-api\n", "unapproved module fixture:leaf:2", 'include(":studio-api")\n',
)
run(
    "approved Studio test kit", 'dependencies { testImplementation(project(":studio-testkit")) }',
    approved + "project::studio-testkit\n", None, 'include(":studio-testkit")\n',
)
run(
    "Studio test kit requires approval", 'dependencies { testImplementation(project(":studio-testkit")) }',
    approved, "unapproved project project::studio-testkit", 'include(":studio-testkit")\n',
)
run("unused Studio test kit approval", "", approved + "project::studio-testkit\n",
    "Unused approved coordinate project::studio-testkit")
run(
    "nested namesake is not Studio test kit",
    'dependencies { implementation(project(":nested:studio-testkit")) }',
    approved + "project::studio-testkit\n", "non-module component", 'include(":nested:studio-testkit")\n',
)
run(
    "included build namesake is not Studio test kit",
    'dependencies { implementation("fixture:studio-testkit:1") }',
    approved + "project::studio-testkit\n", "non-module component", 'includeBuild("foreign")\n',
)
run(
    "Studio test kit transitives still checked",
    'project(":studio-testkit") { repositories { maven { url = uri(rootProject.file("repo")) } }; '
    'apply(plugin = "java"); dependencies { "implementation"("fixture:leaf:2") } }\n'
    'dependencies { testImplementation(project(":studio-testkit")) }',
    approved + "project::studio-testkit\n", "unapproved module fixture:leaf:2", 'include(":studio-testkit")\n',
)
run("unapproved project allowlist syntax", "", approved + "project::other\n",
    "Malformed or duplicate")
run("duplicate allowlist", "", approved + "fixture:leaf:1\n", "Malformed or duplicate")
run("missing allowlist", "", None, "Missing dependency allowlist")
run("empty allowlist", "", "# no entries\n", "Dependency allowlist is empty")
run(
    "zero module graph", 'configurations.configureEach { exclude(group = "fixture") }',
    approved, "No external module components",
)
run(
    "missing configuration", 'configurations.remove(configurations.getByName("compileClasspath"))',
    approved, "compileClasspath: missing or unresolvable configuration",
)
run(
    "unresolvable configuration",
    'configurations.remove(configurations.getByName("compileClasspath"))\n'
    'configurations.create("compileClasspath") { isCanBeResolved = false }',
    approved, "compileClasspath: missing or unresolvable configuration",
)
run("check wiring", "", approved, None, task="check --dry-run")
