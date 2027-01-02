package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.StringEntry;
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
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchitectureTest {
  private static final String STUDIO = "org.assemblyengine.studio";

  /// Studio compiles its own copy of the Engine's logging code, which loggingCopy keeps equal to
  /// the original. Only the class that starts the log may use it: other code logs through SLF4J.
  private static final String LOGGING = "org.assemblyengine.logging";

  // Count compiled literals, including inlined constants and string concatenations. A display
  // sentence mentioning a file is not a path. The bare "libraries" catches split Path.of calls.
  private static final Pattern LAYOUT_NAME =
      Pattern.compile("(?:^|/)(?:ae\\.lock|site\\.ae|data|libraries)(?:/|$)");

  private static final Set<String> LAYOUT_OWNERS =
      Set.of(
          // Detecting a legacy site, opening a recording or checking a conversion boundary.
          "artifacts.SiteWriteLock",
          "artifacts.WorldFormat",
          "artifacts.WorldInspection",
          "cli.WorldInspect",
          "contracts.NewerWorld",
          "contracts.SiteFile",
          "demo.DemoSite",
          "demo.RecordedSite",
          "shell.FolderChecks",
          "workspace.setup.WorldFiles",
          // File formats, spelling rules and physical paths inside an inspected assembly.
          "api.Jobs",
          "artifacts.PlanManifestSchema",
          "artifacts.WorldPlanInputs",
          "contracts.DesignFiles",
          "contracts.LibraryStore",
          "contracts.SitePath",
          "demo.WorldDocuments",
          "documents.NewDesignFile",
          "documents.NewKitFile",
          "documents.StudioDocument",
          "documents.WorkspaceEditApplier",
          "documents.WorldDesigns",
          "extensions.WorldModuleFiles",
          "extensions.ModuleContext",
          "extensions.LockedModules",
          "extensions.ExtensionSession",
          // Review and recovery use both physical paths and paths local to a site or assembly.
          "checkpoint.CheckpointStore",
          "checkpoint.RestoreScope",
          "checkpoint.SiteFiles",
          "checkpoint.SiteRestore",
          "checkpoint.WorldCheckpoint",
          "proposal.ProposalState",
          "proposal.ProposedFiles",
          "proposal.ReviewedDesigns",
          "proposal.SolverAcceptance",
          "proposal.SolverOffer",
          "workspace.review.JobPreviews",
          // Agent permissions, engine watches and plan input selection.
          "agent.AgentGate",
          "agent.AgentPolicy",
          "cli.MutationReview",
          "lsp.LiveLanguageServer",
          "lsp.SiteWatch",
          "lsp.SiteWatcher",
          "workspace.command.CommandDefaults",
          "workspace.command.DesignFingerprint",
          "workspace.command.PlanInputScope",
          "workspace.site.SiteComponents",
          "workspace.site.SnapshotExtent",
          // Kit and data resolution, header diagnostics and the legacy-only element rename.
          "workspace.KitCommands",
          "workspace.KitFiles",
          "workspace.editor.EditorPanel",
          "workspace.editor.ElementRename",
          "workspace.inspector.DataValues",
          "workspace.inspector.DesignMessages",
          "workspace.inspector.SiteDataFiles");

  // These classes use "data" as a JSON key. They get no exception for a path.
  private static final Set<String> DATA_KEYS =
      Set.of(
          "agent.AgentClient",
          "checkpoint.Checkpoint",
          "demo.DemoLanguageServer",
          "demo.RecordedServe",
          "lsp.DiagnosticDecoder",
          "lsp.RepairLocation",
          "lsp.ServeRefusal",
          "tools.ToolSession",
          "workspace.drawing.DrawingToolCatalog",
          "workspace.editor.CompletionResponse");

  @Test
  void onlyFormatOwnersNameSiteAndWorldPaths() throws Exception {
    var violations = new java.util.TreeSet<String>();
    for (var classes :
        List.of(
            Path.of(Screens.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
            Path.of(StudioModule.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
            Path.of(System.getProperty("studio.desktop.compileJava")))) {
      try (var jar =
              Files.isDirectory(classes) ? null : java.nio.file.FileSystems.newFileSystem(classes);
          var files = Files.walk(jar == null ? classes : jar.getPath("/"))) {
        for (var file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
          var type = ClassFile.of().parse(Files.readAllBytes(file));
          var name = type.thisClass().asInternalName().replace('/', '.');
          if (!name.startsWith(STUDIO + ".")) continue;
          var owner = name.substring(STUDIO.length() + 1).split("\\$", 2)[0];
          if (LAYOUT_OWNERS.contains(owner)) continue;
          for (var entry : type.constantPool()) {
            if (!(entry instanceof StringEntry string)) continue;
            var value = string.stringValue().replace('\\', '/');
            if (value.equals("data") && DATA_KEYS.contains(owner)) continue;
            if (LAYOUT_NAME.matcher(value).find()) violations.add(name + " uses " + value);
          }
        }
      }
    }
    assertTrue(violations.isEmpty(), () -> "Use the open scope for " + violations);
  }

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
    assertTrue(
        productionPackages.contains(STUDIO + ".workspace.editor"),
        () -> "the app's own packages were not found: " + productionPackages);
    assertTrue(
        packages(main).contains(LOGGING), "the logging code must be Studio's copy, not a library");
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
    String diagnostics = STUDIO + ".diagnostics";
    assertEquals(1, forbidden(List.of(new Edge(STUDIO + ".ui", LOGGING))).size());
    assertEquals(1, forbidden(List.of(new Edge(diagnostics, LOGGING + ".other"))).size());
    assertEquals(1, forbidden(List.of(new Edge(diagnostics, "org.assemblyengine.world"))).size());
    assertEquals(1, forbidden(List.of(new Edge(LOGGING, "org.assemblyengine.engine"))).size());
    assertTrue(
        forbidden(
                List.of(
                    new Edge(diagnostics, LOGGING),
                    new Edge(LOGGING, LOGGING),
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

  /**
   * Classes outside a big class's own package that keep it whole, as a field or a constructor
   * parameter. Each one makes every public method a forward that cannot be deleted. The budget is
   * the count when the rule landed; it may only go down.
   */
  @Test
  void bigClassesGainNoNewHolders() throws Exception {
    Path main = Path.of(Screens.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Path desktop = Path.of(System.getProperty("studio.desktop.compileJava"));
    Map<String, Integer> budget =
        Map.of(
            STUDIO + ".workspace.editor.EditorPanel", 17,
            STUDIO + ".view3d.View3dPane", 14,
            STUDIO + ".workspace.review.ProposalController", 0);
    List<String> problems = new ArrayList<>();
    for (Map.Entry<String, Integer> entry : budget.entrySet()) {
      Set<String> holders = new java.util.TreeSet<>(holders(main, entry.getKey()));
      holders.addAll(holders(desktop, entry.getKey()));
      String simple = entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1);
      if (holders.size() > entry.getValue()) {
        problems.add(
            simple
                + " has "
                + holders.size()
                + " holders, budget "
                + entry.getValue()
                + ". A new class takes it whole as a field or constructor parameter. Give that"
                + " class the owner it uses instead (for example editorPanel().openFiles() or a"
                + " narrow interface it defines), built in WorkspaceView. Holders: "
                + holders);
      } else if (holders.size() < entry.getValue()) {
        problems.add(
            simple
                + " now has "
                + holders.size()
                + " holders, budget "
                + entry.getValue()
                + ". Lower its budget in ArchitectureTest to "
                + holders.size()
                + " so the removed holder cannot come back. Holders: "
                + holders);
      }
    }
    assertEquals(List.of(), problems);
  }

  @Test
  void holderRuleSeesFieldsAndConstructorParameters(@TempDir Path dir) throws Exception {
    Path big = dir.resolve("Big.java");
    Path field = dir.resolve("FieldHolder.java");
    Path parameter = dir.resolve("ParameterHolder.java");
    Path same = dir.resolve("SamePackage.java");
    Path user = dir.resolve("MethodUser.java");
    Files.writeString(big, "package org.assemblyengine.studio.big; public class Big {}");
    Files.writeString(
        same, "package org.assemblyengine.studio.big; class SamePackage { Big big; }");
    Files.writeString(
        field,
        "package org.assemblyengine.studio.a; class FieldHolder {"
            + " static class Inner { org.assemblyengine.studio.big.Big big; } }");
    Files.writeString(
        parameter,
        "package org.assemblyengine.studio.a; class ParameterHolder {"
            + " ParameterHolder(org.assemblyengine.studio.big.Big big) {} }");
    Files.writeString(
        user,
        "package org.assemblyengine.studio.a; class MethodUser {"
            + " void use(org.assemblyengine.studio.big.Big big) {} }");
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-d",
                dir.toString(),
                big.toString(),
                same.toString(),
                field.toString(),
                parameter.toString(),
                user.toString()));
    assertEquals(
        Set.of(STUDIO + ".a.FieldHolder", STUDIO + ".a.ParameterHolder"),
        holders(dir, STUDIO + ".big.Big"));
  }

  /**
   * Top-level classes that hold {@code target} in a field or constructor parameter, counting their
   * nested classes. The target's own package and the composition roots are allowed.
   */
  private static Set<String> holders(Path classes, String target) throws Exception {
    String descriptor = "L" + target.replace('.', '/') + ";";
    String ownPackage = target.substring(0, target.lastIndexOf('.'));
    Set<String> allowed =
        Set.of(
            STUDIO + ".workspace.WorkspaceView",
            STUDIO + ".workspace.StudioDesk",
            STUDIO + ".workspace.CellEditor");
    Set<String> result = new HashSet<>();
    // The test runtime may see the main classes as a jar rather than a directory.
    try (var jar =
            Files.isDirectory(classes) ? null : java.nio.file.FileSystems.newFileSystem(classes);
        var files = Files.walk(jar == null ? classes : jar.getPath("/"))) {
      for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
        java.lang.classfile.ClassModel model =
            java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file));
        String name = model.thisClass().asInternalName().replace('/', '.');
        String topLevel = name.contains("$") ? name.substring(0, name.indexOf('$')) : name;
        String pkg = topLevel.substring(0, Math.max(0, topLevel.lastIndexOf('.')));
        if (pkg.equals(ownPackage) || allowed.contains(topLevel)) continue;
        boolean field =
            model.fields().stream()
                .anyMatch(candidate -> candidate.fieldType().stringValue().equals(descriptor));
        boolean parameter =
            model.methods().stream()
                .filter(method -> method.methodName().stringValue().equals("<init>"))
                .anyMatch(method -> method.methodType().stringValue().contains(descriptor));
        if (field || parameter) result.add(topLevel);
      }
    }
    return result;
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
                && !isStudio(edge.to())
                && !usesLogging(edge))
        .toList();
  }

  private static boolean usesLogging(Edge edge) {
    return edge.to().equals(LOGGING)
        && (edge.from().equals(LOGGING) || edge.from().equals(STUDIO + ".diagnostics"));
  }

  private static boolean isStudio(String name) {
    return name.equals(STUDIO) || name.startsWith(STUDIO + ".");
  }

  private static Set<String> packages(Path classes) throws Exception {
    // The test runtime sees the app's main classes as a jar, which walks as one file.
    try (var jar =
            Files.isDirectory(classes) ? null : java.nio.file.FileSystems.newFileSystem(classes);
        var files = Files.walk(jar == null ? classes : jar.getPath("/"))) {
      Path root = jar == null ? classes : jar.getPath("/");
      return files
          .filter(path -> path.toString().endsWith(".class"))
          .map(root::relativize)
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
