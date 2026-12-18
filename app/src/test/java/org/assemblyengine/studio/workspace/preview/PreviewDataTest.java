package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.junit.jupiter.api.Test;

class PreviewDataTest {
  private static final String PLAN = "p-0123456789abcdef";

  private static PlanInspection.Result plan(PlanCells.Status status, List<PlanCells.Cell> cells) {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "Inspected",
        new PlanInspection.Manifest(
            PLAN, false, 0, new PlanInspection.Provenance("model", "snapshot", "build"), List.of()),
        new PlanCells.Result(
            status,
            status == PlanCells.Status.AVAILABLE ? "Available" : "Cell limit exceeded",
            cells));
  }

  private static void showPlan(PreviewData data, String id, PlanInspection.Result inspection) {
    data.showPlan(
        Path.of("/site"), PlanProvenance.fromInspection(id, null, inspection), inspection);
  }

  @Test
  void inspectedPlansRetainIdentityProvenanceAndRefusalsAcrossRefresh() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var data = new PreviewData(new UnavailableLanguageServer(), false);
      var publications = new ArrayList<List<PlanCells.Cell>>();
      data.onPlanCells(publications::add);
      var changes = new ArrayList<String>();
      data.onChange(() -> changes.add(data.provenance() + "\n" + data.reason()));
      assertTrue(changes.getLast().contains("Connect the engine"));
      showPlan(data, PLAN, plan(PlanCells.Status.AVAILABLE, List.of()));
      assertTrue(data.isPlanShowing());
      assertTrue(data.isPlanAvailable());
      assertTrue(data.planReason().contains("no cells"));
      assertTrue(changes.getLast().contains("This plan contains no cells."));
      var source = data.planProvenance();
      assertTrue(source.startsWith("Saved plan\nPlan: " + PLAN));
      assertTrue(source.contains("world and design files may have changed"));
      assertTrue(source.contains("Design: model\nWorld snapshot: snapshot\nEngine build: build"));
      data.refresh();
      assertTrue(data.isPlanAvailable());
      assertEquals(source, data.planProvenance());
      assertEquals(1, publications.size());
      showPlan(data, PLAN, plan(PlanCells.Status.LIMIT_EXCEEDED, List.of()));
      assertFalse(data.isPlanAvailable());
      assertEquals("Cell limit exceeded", data.planReason());
      assertTrue(publications.getLast().isEmpty());
      showPlan(data, "p-ffffffffffffffff", plan(PlanCells.Status.AVAILABLE, List.of()));
      assertFalse(data.isPlanAvailable());
      assertTrue(data.planReason().contains("different plan"));
      var low =
          new PlanCells.Cell(
              0,
              Integer.MIN_VALUE,
              0,
              PlanCells.Kind.CONFLICT,
              null,
              List.of(),
              List.of("a", "b"),
              null,
              null);
      var high =
          new PlanCells.Cell(
              0,
              Integer.MAX_VALUE,
              0,
              PlanCells.Kind.CONFLICT,
              null,
              List.of(),
              List.of("a", "b"),
              null,
              null);
      showPlan(data, PLAN, plan(PlanCells.Status.AVAILABLE, List.of(low, high)));
      assertFalse(data.isPlanAvailable());
      assertTrue(data.planReason().contains("Top and Side"));
      assertEquals(PreviewData.ConflictResult.UNAVAILABLE, data.conflictResult("a"));
      data.showLanguage();
      assertFalse(data.isPlanShowing());
      assertNull(publications.getLast());
      assertEquals("", data.planProvenance());
    });
  }

  @Test
  void collectionAndConflictLimitsRecoverWithoutPublishingPartialData() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var delegate =
          DemoSite.open(
                  Path.of(System.getProperty("studio.root", "."), "demo/sites/neotrains-east"))
              .lsp();
      var mode = new String[] {"elements"};
      var run = new LanguageServer.Run(0, 0, 0, 1, "write", "stone");
      var lsp =
          (LanguageServer)
              Proxy.newProxyInstance(
                  getClass().getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) -> {
                    if (mode[0].equals("unavailable")) {
                      if (method.getName().equals("state")) return LanguageServer.State.UNAVAILABLE;
                      if (List.of("elements", "diagnostics", "elementCells")
                          .contains(method.getName()))
                        throw new AssertionError("Unavailable service read: " + method.getName());
                    }
                    if (mode[0].equals("elements") && method.getName().equals("elements"))
                      return Collections.nCopies(
                          SchematicSnapshot.ELEMENT_LIMIT + 1, delegate.elements().getFirst());
                    if (mode[0].equals("runs") && method.getName().equals("elementCells"))
                      return Optional.of(
                          new LanguageServer.ElementCells(
                              (String) args[0],
                              Map.of(),
                              Collections.nCopies(SchematicSnapshot.RUN_LIMIT + 1, run)));
                    if (mode[0].equals("diagnostics") && method.getName().equals("diagnostics"))
                      return Collections.nCopies(
                          Overlaps.INPUT_LIMIT + 1, delegate.diagnostics().getFirst());
                    return method.invoke(delegate, args);
                  });
      var data = new PreviewData(lsp, true);
      var publications = new ArrayList<Map<String, List<LanguageServer.Run>>>();
      data.onSite((cells, overlaps) -> publications.add(cells));
      for (var limited : List.of("elements", "runs")) {
        mode[0] = limited;
        data.refresh();
        assertEquals(SchematicSnapshot.Status.LIMIT_EXCEEDED, data.snapshot().status());
        assertTrue(publications.getLast().isEmpty());
        assertEquals(PreviewData.ConflictResult.LIMIT_EXCEEDED, data.conflictResult("a"));
        assertTrue(data.reason().contains("Whole-site conflict inspection exceeded Studio limits"));
        mode[0] = "ready";
        data.refresh();
        assertEquals(SchematicSnapshot.Status.COMPLETE, data.snapshot().status());
        assertFalse(publications.getLast().isEmpty());
        assertEquals(Overlaps.Status.COMPLETE, data.overlaps().status());
      }
      mode[0] = "diagnostics";
      data.refresh();
      assertFalse(data.snapshot().cells().isEmpty());
      assertEquals(Overlaps.Status.LIMIT_EXCEEDED, data.overlaps().status());
      assertEquals("Conflict inspection exceeded Studio limits.", data.reason());
      mode[0] = "unavailable";
      data.refresh();
      assertTrue(data.snapshot().cells().isEmpty());
      assertEquals(PreviewData.ConflictResult.UNAVAILABLE, data.conflictResult("a"));
      assertEquals("Recorded demo cells", data.sourceLabel());
    });
  }

  @Test
  void conflictEvidenceIsBoundedAndOnlyRevealsFindingNamedElements() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var delegate =
          DemoSite.open(
                  Path.of(System.getProperty("studio.root", "."), "demo/sites/neotrains-east"))
              .lsp();
      var data = new PreviewData(delegate, true);
      var run = new LanguageServer.Run(8, 3, 4, 2, "write", "stone");
      var cells = Map.of("a", List.of(run), "b", List.of(run));
      var result = Overlaps.of(cells, List.of("a"));
      data.useSite(
          new SchematicSnapshot(SchematicSnapshot.Status.COMPLETE, List.of(), cells), result);
      assertEquals(PreviewData.ConflictResult.SHOWN, data.conflictResult("a"));
      assertEquals("conflict", data.conflictRuns("a").getFirst().role());
      assertEquals(PreviewData.ConflictResult.NOT_FOUND, data.conflictResult("b"));
      assertTrue(data.conflictRuns("b").isEmpty());
    });
  }

  @Test
  void staleAndStoppedReadingsKeepTheirVersionAndRecoveryExplanation() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var delegate =
          DemoSite.open(
                  Path.of(System.getProperty("studio.root", "."), "demo/sites/neotrains-east"))
              .lsp();
      var state = new LanguageServer.State[] {LanguageServer.State.PAUSED};
      var lsp =
          (LanguageServer)
              Proxy.newProxyInstance(
                  getClass().getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> state[0];
                        case "elementsStale" -> true;
                        case "checkingDesign" -> state[0] == LanguageServer.State.READY;
                        case "elementVersions" -> Map.of("site.ae", 1);
                        case "fileVersions" -> Map.of("site.ae", 2);
                        default -> method.invoke(delegate, args);
                      });
      var data = new PreviewData(lsp, false);
      var changes = new ArrayList<String>();
      data.onChange(() -> changes.add(data.provenance() + "\n" + data.reason()));
      assertFalse(data.snapshot().cells().isEmpty());
      assertTrue(changes.getLast().contains("site.ae has changed since this preview was made"));
      assertTrue(changes.getLast().contains("last checked design"));
      state[0] = LanguageServer.State.READY;
      var retained = data.snapshot();
      data.refresh();
      assertSame(retained, data.snapshot());
      assertTrue(PreviewData.updating(lsp));
      assertEquals("Design changed", data.summary());
      assertTrue(data.details().contains("checking the design"));
      state[0] = LanguageServer.State.STOPPED;
      data.refresh();
      assertTrue(changes.getLast().contains("The engine stopped"));
      assertEquals(PreviewData.ConflictResult.UNAVAILABLE, data.conflictResult("old_shed"));
    });
  }
}
