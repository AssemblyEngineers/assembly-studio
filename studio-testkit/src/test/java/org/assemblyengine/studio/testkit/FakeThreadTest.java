package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.line;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class FakeThreadTest {
  private static final String UI = "Studio UI calls require the EDT";
  private static final String BLOCKING = "Blocking site reads require a background thread";

  @Test
  void whatStudioTakesOnTheEventThreadIsRefusedOffIt() {
    var context = new FakeStudioContext("dark", Map.of("a.ae", "text"));
    var calls = new LinkedHashMap<String, Executable>();
    var handles = new ArrayList<AutoCloseable>();
    var job =
        Edt.call(() -> {
          register(context, calls);
          return services(context, calls, handles);
        });
    int before = context.outstandingRegistrations().size();
    calls.forEach((name, call) -> {
      var error = assertThrows(IllegalStateException.class, call, name);
      assertEquals(UI, error.getMessage(), name);
    });
    // A refused call changes nothing: the job still runs and the context is still open.
    assertEquals(before, context.outstandingRegistrations().size());
    Edt.call(() -> {
      assertEquals("running", job.current().state());
      context.selection();
      context.close();
      return null;
    });
  }

  private static void register(FakeStudioContext context, Map<String, Executable> calls) {
    var tool =
        new Viewport.Tool(
            "tool", "Tool", "Draw.", "area", "worker", "action", Optional::empty, true);
    calls.put(
        "pane", () -> context.pane(new Contributions.Pane("pane", "Pane", "right", JPanel::new)));
    calls.put(
        "toolbar",
        () -> context.toolbar(new Contributions.ToolbarGroup("toolbar", "Toolbar", List.of())));
    calls.put(
        "inspector",
        () ->
            context.inspector(
                new Contributions.InspectorSection("section", "Section", JPanel::new)));
    calls.put(
        "shape tool",
        () ->
            context.shapeTool(
                new Contributions.ShapeTool("pad", "Pad", "Draw.", "area", Set.of("e"), "pads")));
    calls.put("tool", () -> context.tool(tool));
    calls.put("overlay", () -> context.overlay("o", () -> new Viewport.Overlay(List.of())));
    calls.put("profile", () -> context.profile("p", line("Deck")));
    calls.put("checkpoint store", () -> context.checkpointStore("store"));
    calls.put("kit format", () -> context.kitFormat(null));
    calls.put("pictures", () -> context.pictures(null));
    calls.put("solve status", () -> context.publishSolveStatus(Optional.empty()));
    calls.put("cell role names", () -> context.cellRoleNames(Map.of()));
    calls.put("level ranges", () -> context.levelRanges((address, footprint) -> Optional.empty()));
  }

  private static Jobs.OwnedJob services(
      FakeStudioContext context, Map<String, Executable> calls, List<AutoCloseable> handles) {
    var selection = context.selection();
    var findings = context.findings();
    var camera = context.camera();
    var files = context.siteFiles();
    var jobs = context.jobs();
    var job = jobs.start(new Jobs.Request("job", Map.of()));
    var edits = context.proposedEdits();
    var tokens = context.tokens();
    var registered =
        context.tool(
            new Viewport.Tool(
                "drawn", "Tool", "Draw.", "area", "worker", "action", Optional::empty, true));
    var proposal = (ProposedEdits.Proposal) null;
    handles.add(registered);
    calls.put("selection()", context::selection);
    calls.put("selected", selection::current);
    calls.put("selection listener", () -> selection.listen(value -> {}));
    calls.put("findings()", context::findings);
    calls.put("current findings", () -> findings.current("a"));
    calls.put("findings listener", () -> findings.listen("a", value -> {}));
    calls.put("camera()", context::camera);
    calls.put("camera place", camera::current);
    calls.put("camera listener", () -> camera.listen(value -> {}));
    var origin = new Workspace.Point(0, 0, 0);
    calls.put("camera move", () -> camera.requestMove(new Workspace.CameraPlace(origin, origin)));
    calls.put("see through", () -> camera.seeThrough("a"));
    calls.put("siteFiles()", context::siteFiles);
    calls.put("design listener", () -> files.listenDesignChanges(() -> {}));
    calls.put("jobs()", context::jobs);
    calls.put("job start", () -> jobs.start(new Jobs.Request("job", Map.of())));
    calls.put("job state", job::current);
    calls.put("job follow", () -> job.follow(update -> {}));
    calls.put("job cancel", job::cancel);
    calls.put("job close", job::close);
    calls.put("proposedEdits()", context::proposedEdits);
    calls.put("review", () -> edits.review(proposal));
    calls.put("one undo step", () -> edits.oneUndoStep("drawn", proposal));
    calls.put("tokens()", context::tokens);
    calls.put("color", () -> tokens.color("accent-text"));
    calls.put("type", () -> tokens.type("ui-caption"));
    calls.put("size", () -> tokens.size("space-8"));
    calls.put("theme listener", () -> tokens.listen(() -> {}));
    calls.put("background()", context::background);
    calls.put("tool availability", registered::unavailableReason);
    calls.put("tool activation", registered::requestActivation);
    calls.put("finish listener", () -> registered.listenFinished(value -> {}));
    calls.put("legacy store", files::showLegacyStore);
    calls.put("latest stop", () -> jobs.latestStop("a"));
    calls.put("proposed data", job::proposedData);
    var ranges = context.levelRanges((address, footprint) -> Optional.empty());
    calls.put("closing level ranges", ranges::close);
    calls.put("closing a handle", registered::close);
    calls.put("closing the context", context::close);
    return job;
  }

  @Test
  void blockingSiteReadsAreRefusedOnTheEventThread() throws IOException {
    var context = new FakeStudioContext("dark", Map.of("a.ae", "text"));
    var files = Edt.call(context::siteFiles);
    Edt.call(() -> {
      context.setBinaryFile("stored", new byte[1]);
      for (Executable read :
          List.<Executable>of(
              () -> files.list(""),
              () -> files.readText("a.ae"),
              () -> files.readBytes("a.ae", 10),
              () -> files.readBytes("stored", 10),
              () -> files.readDesignText("a.ae"),
              () -> files.appliedReceipt("a"),
              files::legacyStorePresent)) {
        var error = assertThrows(IllegalStateException.class, read);
        assertEquals(BLOCKING, error.getMessage());
      }
      context.close();
      return null;
    });
  }

  @Test
  void theServicesTheInterfaceLeavesOutAnswerOnTheirOwnThreads() throws Exception {
    var context = new FakeStudioContext();
    var files = Edt.call(context::siteFiles);
    Edt.call(() -> {
      context.publishSolveStatus(Optional.empty());
      context.cellRoleNames(Map.of(Viewport.CellRole.CLEARS, "Cut"));
      var error =
          assertThrows(
              IllegalArgumentException.class,
              () -> context.cellRoleNames(Map.of(Viewport.CellRole.CLEARS, " ")));
      assertEquals("Cell role names must not be blank.", error.getMessage());
      context.levelRanges((address, footprint) -> Optional.empty()).close();
      files.showLegacyStore();
      assertEquals(Optional.empty(), context.jobs().latestStop("a"));
      var job = context.jobs().start(new Jobs.Request("job", Map.of()));
      assertEquals(Optional.empty(), job.proposedData());
      return null;
    });
    assertEquals(false, files.legacyStorePresent());
    Edt.call(() -> {
      context.close();
      return null;
    });
  }
}
