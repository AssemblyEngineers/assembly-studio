package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class StateFolderTest {
  // Count references rather than exempting whole files. A removed reference needs no update.
  private static final Map<String, Integer> REVIEWED =
      Map.ofEntries(
          Map.entry("agent/AgentGate", 1),
          Map.entry("agent/AgentPolicy", 3),
          Map.entry("artifacts/ArtifactScope", 5),
          Map.entry("artifacts/InspectionRecordInspection", 1),
          Map.entry("artifacts/MutationArtifactInspection", 1),
          Map.entry("artifacts/PlanDesignInputs", 1),
          Map.entry("artifacts/PlanInspection", 3),
          Map.entry("artifacts/PlanManifestSchema", 1),
          Map.entry("artifacts/PlanViewLook", 1),
          Map.entry("artifacts/RenderImage", 1),
          Map.entry("artifacts/RenderInspection", 1),
          Map.entry("artifacts/SiteArtifacts", 4),
          Map.entry("artifacts/SiteWriteLock", 3),
          Map.entry("artifacts/WorldFormat", 1),
          Map.entry("checkpoint/SiteFiles", 2),
          Map.entry("checkpoint/SiteRestore", 1),
          Map.entry("checkpoint/WorldCheckpoint", 1),
          Map.entry("cli/FetchRegistryEvents", 1),
          Map.entry("cli/FetchSnapshotEvents", 1),
          Map.entry("cli/Invocation", 1),
          Map.entry("cli/MutationEvidence", 1),
          Map.entry("cli/MutationReview", 4),
          Map.entry("cli/PlanEvents", 1),
          Map.entry("cli/ReceiptNote", 2),
          Map.entry("cli/ReceiptNoteEvents", 1),
          Map.entry("cli/RenderEvents", 1),
          Map.entry("cli/RenderGeneration", 2),
          Map.entry("contracts/DesignFiles", 2),
          Map.entry("contracts/LibraryStore", 1),
          Map.entry("contracts/SitePath", 1),
          Map.entry("demo/DemoSite", 2),
          Map.entry("documents/WorkspaceEditApplier", 2),
          Map.entry("extensions/LockedModules", 1),
          Map.entry("extensions/ModuleContext", 2),
          Map.entry("extensions/WorldModuleFiles", 1),
          Map.entry("lsp/SiteWatcher", 2),
          Map.entry("proposal/Annotations", 1),
          Map.entry("proposal/ReviewedDesigns", 4),
          Map.entry("proposal/SolverOffer", 1),
          Map.entry("workspace/KitFiles", 1),
          Map.entry("workspace/command/CommandDefaults", 1),
          Map.entry("workspace/command/SavedRender", 3),
          Map.entry("workspace/command/SnapshotAge", 1),
          Map.entry("workspace/editor/FindingFix", 1),
          Map.entry("workspace/plan/PlanCellComparison", 1),
          Map.entry("workspace/plan/RenderAllPanel", 1),
          Map.entry("workspace/preview/SceneMarks", 1),
          Map.entry("workspace/review/StaleSolveRun", 1),
          Map.entry("workspace/site/SiteScope", 1));

  private static final Pattern SITE_FOLDER = Pattern.compile("(?<![\\w\\\\])\\.ae(?:/|\")");

  @Test
  void newStatePathsUseTheOpenScope() throws Exception {
    var remaining = new HashMap<>(REVIEWED);
    var unexpected = new ArrayList<String>();
    var project = Path.of(System.getProperty("studio.root"));
    for (var module : List.of("", "app", "studio-api", "studio-testkit")) {
      var root = project.resolve(module).resolve("src/main/java/org/assemblyengine/studio");
      try (var files = Files.walk(root)) {
        for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
          var name = root.relativize(file).toString().replace('\\', '/').replace(".java", "");
          long count = 0;
          for (var line : Files.readAllLines(file)) {
            if (line.stripLeading().startsWith("//")
                || line.contains("endsWith(\".ae\")")
                || line.contains("SUFFIX = \".ae\"")
                || line.contains("AE_EXTENSION = \".ae\"")
                || line.contains("name + \".ae\"")
                || line.contains("neither a .ae\"")) continue;
            count += SITE_FOLDER.matcher(line).results().count();
          }
          if (count > remaining.getOrDefault(name, 0)) unexpected.add(file.toString());
          remaining.remove(name);
        }
      }
    }
    assertTrue(
        unexpected.isEmpty(),
        () -> "Check the state folder against the open scope in " + unexpected);
  }
}
