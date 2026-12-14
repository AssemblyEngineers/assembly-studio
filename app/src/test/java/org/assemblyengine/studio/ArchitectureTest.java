package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchitectureTest {
  private static final String STUDIO = "org.assemblyengine.studio";

  @Test
  void productionPackagesAreAcyclicAndNeitherSourceSetLinksEngine() throws Exception {
    Path main = Path.of(Screens.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Path tests =
        Path.of(ArchitectureTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Path api =
        Path.of(StudioModule.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    List<Edge> mainEdges = dependencies(main);
    List<Edge> testEdges = dependencies(tests);
    Path desktop = Path.of(System.getProperty("studio.desktop.compileJava"));
    Path desktopTests = Path.of(System.getProperty("studio.desktop.compileTestJava"));
    mainEdges.addAll(dependencies(desktop));
    testEdges.addAll(dependencies(desktopTests));
    List<Edge> apiEdges = dependencies(api);
    mainEdges.addAll(apiEdges);
    assertFalse(mainEdges.isEmpty(), "jdeps did not report production dependencies");
    assertFalse(testEdges.isEmpty(), "jdeps did not report test dependencies");
    assertEquals(List.of(), forbidden(mainEdges));
    assertEquals(List.of(), forbidden(testEdges));
    assertTrue(
        apiEdges.stream()
            .allMatch(edge ->
                edge.to().equals(STUDIO + ".api")
                    || edge.to().startsWith("java.")
                    || edge.to().startsWith("javax.")),
        () -> "studio-api must depend only on itself and the JDK: " + apiEdges);
    Path testkit =
        Path.of(
            FakeStudioContext.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    List<Edge> kitEdges = dependencies(testkit);
    assertFalse(kitEdges.isEmpty(), "jdeps did not report test-kit dependencies");
    assertTrue(
        kitEdges.stream()
            .allMatch(edge ->
                edge.to().equals(STUDIO + ".testkit")
                    || edge.to().equals(STUDIO + ".api")
                    || edge.to().startsWith("org.junit.")
                    || edge.to().startsWith("java.")
                    || edge.to().startsWith("javax.")
                    || edge.to().startsWith("com.sun.source.")),
        () -> "studio-testkit must depend only on studio-api, JUnit and the JDK: " + kitEdges);
    Set<String> productionPackages = new HashSet<>(packages(main));
    productionPackages.addAll(packages(api));
    productionPackages.addAll(packages(desktop));
    assertFalse(
        hasCycle(mainEdges, productionPackages),
        () -> "production package dependencies contain a cycle: " + mainEdges);
  }

  @Test
  void dependencyRulesRejectViolationsAndAcceptValidEdges() {
    assertTrue(
        hasCycle(
            List.of(new Edge(STUDIO + ".a", STUDIO + ".b"), new Edge(STUDIO + ".b", STUDIO + ".a")),
            Set.of(STUDIO + ".a", STUDIO + ".b")));
    assertFalse(
        hasCycle(
            List.of(new Edge(STUDIO + ".a", STUDIO + ".b"), new Edge(STUDIO + ".b", STUDIO + ".b")),
            Set.of(STUDIO + ".a", STUDIO + ".b")));
    assertTrue(
        hasCycle(
            List.of(new Edge("other", STUDIO), new Edge(STUDIO, "other")),
            Set.of("other", STUDIO)));
    assertEquals(1, forbidden(List.of(new Edge(STUDIO, "org.assemblyengine.engine"))).size());
    assertEquals(1, forbidden(List.of(new Edge(STUDIO, "org.assemblyengine"))).size());
    assertTrue(
        forbidden(
                List.of(
                    new Edge(STUDIO, STUDIO + ".demo"),
                    new Edge(STUDIO, STUDIO + ".api"),
                    new Edge(STUDIO + ".api", "java.lang")))
            .isEmpty());
  }

  @Test
  void compiledViolationsAreDetected(@TempDir Path dir) throws Exception {
    Path a = dir.resolve("A.java");
    Path b = dir.resolve("B.java");
    Path engine = dir.resolve("Engine.java");
    Path other = dir.resolve("Other.java");
    Path api = dir.resolve("BadApi.java");
    Files.writeString(
        a,
        "package org.assemblyengine.studio.a; public class A { org.assemblyengine.studio.b.B b; org.assemblyengine.engine.Engine e; }");
    Files.writeString(
        b,
        "package org.assemblyengine.studio.b; public class B { org.assemblyengine.studio.a.A a; }");
    Files.writeString(engine, "package org.assemblyengine.engine; public class Engine {}");
    Files.writeString(
        other, "package other; public class Other { org.assemblyengine.engine.Engine e; }");
    Files.writeString(
        api,
        "package org.assemblyengine.studio.api; public interface BadApi { org.assemblyengine.engine.Engine engine(); }");
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-d",
                dir.toString(),
                a.toString(),
                b.toString(),
                engine.toString(),
                other.toString(),
                api.toString()));
    List<Edge> edges = dependencies(dir);
    assertTrue(hasCycle(edges, packages(dir)));
    assertTrue(forbidden(edges).contains(new Edge("other", "org.assemblyengine.engine")));
    assertTrue(forbidden(edges).contains(new Edge(STUDIO + ".api", "org.assemblyengine.engine")));
  }

  private static List<Edge> dependencies(Path classes) throws Exception {
    Path jdeps = Path.of(System.getProperty("java.home"), "bin", "jdeps");
    Path outputFile = Files.createTempFile("studio-jdeps", ".txt");
    String output;
    try {
      Process process =
          new ProcessBuilder(
                  jdeps.toString(), "-verbose:package", "-filter:none", classes.toString())
              .redirectErrorStream(true)
              .redirectOutput(outputFile.toFile())
              .start();
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new AssertionError("jdeps did not finish within 30 seconds");
      }
      output = Files.readString(outputFile, StandardCharsets.UTF_8);
      assertEquals(0, process.exitValue(), output);
    } finally {
      Files.deleteIfExists(outputFile);
    }
    List<Edge> result = new ArrayList<>();
    for (String line : output.lines().toList()) {
      String[] fields = line.trim().split("\\s+");
      // jdeps also emits unindented artifact summaries, including "jar -> not found".
      if (line.startsWith(" ") && fields.length >= 4 && fields[1].equals("->")) {
        result.add(new Edge(fields[0], fields[2]));
      }
    }
    return result;
  }

  private static List<Edge> forbidden(List<Edge> edges) {
    return edges.stream()
        .filter(edge ->
            (edge.to().equals("org.assemblyengine") || edge.to().startsWith("org.assemblyengine."))
                && !isStudio(edge.to()))
        .toList();
  }

  private static boolean isStudio(String name) {
    return name.equals(STUDIO) || name.startsWith(STUDIO + ".");
  }

  private static Set<String> packages(Path classes) throws Exception {
    try (var files = Files.walk(classes)) {
      return files
          .filter(path -> path.toString().endsWith(".class"))
          .map(classes::relativize)
          .map(Path::getParent)
          .filter(java.util.Objects::nonNull)
          .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "."))
          .collect(java.util.stream.Collectors.toSet());
    }
  }

  private static boolean hasCycle(List<Edge> edges, Set<String> packages) {
    Map<String, Set<String>> graph = new HashMap<>();
    for (Edge edge : edges) {
      if (packages.contains(edge.from())
          && packages.contains(edge.to())
          && !edge.from().equals(edge.to())) {
        graph.computeIfAbsent(edge.from(), ignored -> new HashSet<>()).add(edge.to());
      }
    }
    Set<String> visiting = new HashSet<>();
    Set<String> visited = new HashSet<>();
    for (String node : graph.keySet()) {
      if (cycleFrom(node, graph, visiting, visited)) return true;
    }
    return false;
  }

  private static boolean cycleFrom(
      String node, Map<String, Set<String>> graph, Set<String> visiting, Set<String> visited) {
    if (visiting.contains(node)) return true;
    if (visited.contains(node)) return false;
    visiting.add(node);
    for (String target : graph.getOrDefault(node, Set.of())) {
      if (cycleFrom(target, graph, visiting, visited)) return true;
    }
    visiting.remove(node);
    visited.add(node);
    return false;
  }

  private record Edge(String from, String to) {}
}
