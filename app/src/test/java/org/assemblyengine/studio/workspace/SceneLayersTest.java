package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.BoxPlan;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.PlanLayer;
import org.assemblyengine.studio.view3d.SceneComparison;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The plan and finding layers on the demo site, whose built-in scene they draw over: the plan
/// chosen in Plans, the markers of the findings the list shows, the keys that toggle them, and the
/// round trip between a marker, the findings list and the camera.
class SceneLayersTest {
  private static final String PLAN = "p-6078b9ce6df0ac89";

  private WorkspaceView view;
  private DemoSite site;

  @BeforeEach
  void open() throws Exception {
    site = DemoSite.open(Path.of("..", "demo", "sites", "neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = new WorkspaceView(site);
      view.view3dPane().setSize(800, 520);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  /// Framing slides its subject clear of the floating tool palette, off the lens's center, which
  /// SceneProjectionTest covers. Hiding the palette checks the camera lands on the subject itself.
  private void hideToolPalette() {
    view.workspaceToolbar().previewTools().setVisible(false);
  }

  private void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(Condition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      flush();
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(5);
    }
  }

  private void choosePlan() throws Exception {
    var result = PlanInspection.inspect(site.root(), PLAN);
    SwingUtilities.invokeAndWait(() -> view.showInspectedPlan(PLAN, result));
    until(() -> view.sceneLayers().plan().state() != null);
    until(() -> view.sceneLayers().comparison() != SceneComparison.NONE);
  }

  private String text() throws Exception {
    var texts = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> collect(view.view3dPane(), texts));
    return String.join("   ", texts);
  }

  private static void collect(Component component, List<String> texts) {
    if (component instanceof JLabel label && label.getText() != null) texts.add(label.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, texts);
  }

  @Test
  void theLayerIsEmptyUntilAPlanIsSelected() {
    assertNull(view.sceneLayers().plan().state());
    assertSame(SceneComparison.NONE, view.sceneLayers().comparison());
  }

  @Test
  void aSelectedPlansWrittenAndClearedCellsAreDrawnAndSaidOnTheReadout() throws Exception {
    choosePlan();

    var state = view.sceneLayers().plan().state();
    assertEquals(453, state.added());
    assertEquals(0, state.replaced());
    assertEquals(140, state.removed());
    assertFalse(state.truncated());
    until(() -> text().contains("453 added, 140 removed"));
  }

  @Test
  void selectingAPlanFramesItsCellsWhileTheCameraIsUntouched() throws Exception {
    choosePlan();
    var extent = view.sceneLayers().plan().state().extent();

    until(() -> {
      var camera = view.view3dPane().camera();
      return Math.abs(camera.x() - (extent.minX() + extent.maxX() + 1) / 2.0) < 0.01;
    });
    assertFalse(view.view3dPane().cameraMoved(), "framing is not a move by the user");
  }

  @Test
  void clearingThePlanSelectionEmptiesTheLayer() throws Exception {
    choosePlan();

    SwingUtilities.invokeAndWait(view::clearInspectedPlan);

    assertNull(view.sceneLayers().plan().state());
    assertSame(SceneComparison.NONE, view.sceneLayers().comparison());
  }

  @Test
  void aPlanThatCannotBeInspectedDrawsNothing() throws Exception {
    var refused = PlanInspection.inspect(site.root(), "p-ffffffffffffffff");

    SwingUtilities.invokeAndWait(() -> view.showInspectedPlan("p-ffffffffffffffff", refused));

    assertNull(view.sceneLayers().plan().state());
  }

  @Test
  void recordedEmptyPlanShowsAResultAndMissingFilesStillFail(@TempDir Path root) throws Exception {
    String id = "p-b378ba7fd977ab4c";
    var directory = root.resolve(".ae/plans").resolve(id);
    Files.createDirectories(directory);
    Files.writeString(
        directory.resolve("manifest.json"),
        """
        {"blocking":false,"data_files":["data/solved/grade.solved"],"dimension":"minecraft:overworld","elements":["berm","grade"],"files":{"order.json":"sha256:4e4d3e3621e5f53c45f827e3b7c53929b87963fc2e4971ec0d6c219c9429cfaf","registry.json":"sha256:20ced67f5287ecf35f03f5d281ac188daf997b3ad0d44ba37c5bc0a31aba90f8"},"info":{"engine":{"build":"sha256:2c901e7c9f69c5d2ed43aff87feffbc774e3dfa3fcb2b195cb5f93db971cb372"},"snapshot":"sha256:6eb8a0c9f7f49cb351c994728667e83eb0ec3fa7ae64f79f6b62aed43e21df27"},"model":"sha256:b8a7c9ee94b6f8cec6b94163ec833444ceb40907dfa5acb15c23afaf14a2b5f0","plan_id":"p-b378ba7fd977ab4c","roles":{}}
        """
            .strip());
    Files.writeString(directory.resolve("order.json"), "{\"units\":[]}");
    Files.writeString(
        directory.resolve("registry.json"),
        """
        {"blocks":{"minecraft:air":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false}},"minecraft:dirt":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false,"sturdy":[{"faces":["down","up","north","south","west","east"],"when":{}}]}},"minecraft:stone":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false,"sturdy":[{"faces":["down","up","north","south","west","east"],"when":{}}]}}},"game":"1.20.1","mods":{"minecraft":"1.20.1"}}
        """
            .strip());
    var pane = new View3dPane[1];
    var source = new LayeredScene[1];
    var marks = new SceneMarks[1];
    SwingUtilities.invokeAndWait(() -> {
      source[0] = new LayeredScene(new SwitchingScene(null));
      pane[0] = new View3dPane(source[0], ignored -> {});
      marks[0] = new SceneMarks(pane[0], source[0]);
      marks[0].onShowPlan(() -> {});
      marks[0].showPlan(root, id, null);
    });
    try {
      until(() -> source[0].plan().state() != null);
      until(() -> {
        var labels = new ArrayList<String>();
        SwingUtilities.invokeAndWait(() -> collect(pane[0], labels));
        return String.join(" ", labels).contains("This plan changes no cells.");
      });
      assertNull(source[0].plan().state().failure());
      Files.delete(directory.resolve("registry.json"));
      SwingUtilities.invokeAndWait(() -> marks[0].showPlan(root, id, null));
      until(() -> onUiThread(() -> button(pane[0], "view.plan") != null));
      assertNotNull(source[0].plan().state().failure());
      var labels = new ArrayList<String>();
      SwingUtilities.invokeAndWait(() -> collect(pane[0], labels));
      assertTrue(String.join(" ", labels).contains("Studio couldn’t show cells for plan"));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  @Test
  void onlyTheCellsOfThePlanThemselvesSayWhichElementsAreNotDrawn() throws Exception {
    var marks = new SceneMarks[1];
    var source = new LayeredScene[1];
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      source[0] = new LayeredScene(new SwitchingScene(null));
      pane[0] = new View3dPane(source[0], ignored -> {});
      marks[0] = new SceneMarks(pane[0], source[0]);
      marks[0].showPlan(site.root(), PLAN, null);
      // A reading that stopped before the element's cells.
      source[0].plan().load("p-cut", () -> new PlanLayer.Loaded(List.of(), true, true, null));
    });
    try {
      until(() -> onUiThread(() -> marks[0].elementUnavailable(PLAN, "deck") != null));
      SwingUtilities.invokeAndWait(
          () -> assertNull(marks[0].elementUnavailable("p-ffffffffffffffff", "deck")));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  /// A receipt takes over the Plan pane and leaves the preview on the plan.
  @Test
  void onlyAnotherPlanStopsTheCellsStillBeingRead() throws Exception {
    var marks = new SceneMarks[1];
    var source = new LayeredScene[1];
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      source[0] = new LayeredScene(new SwitchingScene(null));
      pane[0] = new View3dPane(source[0], ignored -> {});
      marks[0] = new SceneMarks(pane[0], source[0]);
      marks[0].showPlan(site.root(), PLAN, null);
      marks[0].chosen(null);
    });
    try {
      until(() -> source[0].plan().state() != null);
      SwingUtilities.invokeAndWait(() -> {
        marks[0].showPlan(site.root(), PLAN, null);
        marks[0].chosen("p-ffffffffffffffff");
      });
      for (int i = 0; i < 20; i++) {
        Thread.sleep(25);
        flush();
      }
      assertNull(source[0].plan().state());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  @Test
  void anUnavailablePlanOffersPlanSelectionAndDetailsInsteadOfRetry(@TempDir Path root)
      throws Exception {
    var pane = new View3dPane[1];
    var source = new LayeredScene[1];
    var marks = new SceneMarks[1];
    var shown = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scene = new LayeredScene(new SwitchingScene(null));
      source[0] = scene;
      pane[0] = new View3dPane(scene, ignored -> {});
      marks[0] = new SceneMarks(pane[0], scene);
      marks[0].onShowPlan(shown::incrementAndGet);
      marks[0].showPlan(root, PLAN, null);
    });
    try {
      until(() -> onUiThread(() -> button(pane[0], "view.plan") != null));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(pane[0].previewProgressUnavailable("scene.retry-loading"));
        assertNull(pane[0].previewProgressUnavailable("scene.loading-details"));
        button(pane[0], "view.plan").doClick();
        assertEquals(1, shown.get());
        marks[0].clearPlan();
        assertNotNull(pane[0].previewProgressUnavailable("scene.loading-details"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  @Test
  void aPlanDrawnInPartSaysSoAndItsCountsAreOfWhatIsDrawn(@TempDir Path root) throws Exception {
    String id = BoxPlan.of(500, 1, 501).write(root);
    var pane = new View3dPane[1];
    var source = new LayeredScene[1];
    var marks = new SceneMarks[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      source[0] = new LayeredScene(new SwitchingScene(null));
      pane[0] = new View3dPane(source[0], ignored -> {});
      marks[0] = new SceneMarks(pane[0], source[0]);
      marks[0].showPlan(root, id, null);
    });
    try {
      until(() -> {
        var labels = new ArrayList<String>();
        SwingUtilities.invokeAndWait(() -> collect(pane[0], labels));
        return String.join(" ", labels)
            .contains(
                "only the first 250,000 changed cells are drawn, and the plan has more."
                    + " Of those drawn: 250,000 added.");
      });
      assertTrue(source[0].plan().state().truncated());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  @Test
  void choosingAnotherPlanLeavesOneStillBeingRead(@TempDir Path root) throws Exception {
    String id = BoxPlan.of(64, 4, 64).write(root);
    var pane = new View3dPane[1];
    var source = new LayeredScene[1];
    var marks = new SceneMarks[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      source[0] = new LayeredScene(new SwitchingScene(null));
      pane[0] = new View3dPane(source[0], ignored -> {});
      marks[0] = new SceneMarks(pane[0], source[0]);
      marks[0].showPlan(root, id, null);
      // Before the read can be published, which takes a later turn of this thread.
      marks[0].chosen("p-0000000000000000");
    });
    try {
      // A read that was left publishes nothing, however long it is given.
      Thread.sleep(1_000);
      assertNull(onUiThread(() -> source[0].plan().state()));

      SwingUtilities.invokeAndWait(() -> {
        marks[0].showPlan(root, id, null);
        marks[0].chosen(id);
      });
      until(() -> onUiThread(() -> source[0].plan().state() != null));
      SwingUtilities.invokeAndWait(() -> marks[0].chosen("p-0000000000000000"));
      assertNotNull(
          onUiThread(() -> source[0].plan().state()), "a plan already drawn stays until replaced");
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        marks[0].close();
        pane[0].close();
        source[0].close();
      });
    }
  }

  private static JButton button(Component component, String id) {
    if (component instanceof JButton button
        && button.isVisible()
        && id.equals(button.getClientProperty("studio.actionId"))) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var result = button(child, id);
        if (result != null) return result;
      }
    return null;
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var result = named(child, name);
        if (result != null) return result;
      }
    return null;
  }

  @Test
  void theBarsCloseButtonClosesTheComparisonAndTheLayersCommandBringsItBack() throws Exception {
    choosePlan();
    until(() -> onUiThread(() -> named(view.view3dPane(), "planChangesBar").isVisible()));

    SwingUtilities.invokeAndWait(
        () -> ((JButton) named(view.view3dPane(), "planChangesClose")).doClick(0));

    assertFalse(view.sceneLayers().plan().isVisible());
    assertFalse(onUiThread(() -> named(view.view3dPane(), "planChangesBar").isVisible()));
    assertNotNull(view.unavailableReason("scene.close-comparison"));
    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-plan"));
    assertTrue(onUiThread(() -> named(view.view3dPane(), "planChangesBar").isVisible()));
  }

  @Test
  void theTogglesAreAlwaysAvailableAndFlipTheirLayers() throws Exception {
    choosePlan();
    for (var id : List.of("scene.toggle-plan", "scene.toggle-findings", "scene.show-finding"))
      assertNull(view.unavailableReason(id), id);

    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-plan"));
    assertFalse(view.sceneLayers().plan().isVisible());
    assertSame(SceneComparison.NONE, view.sceneLayers().comparison());
    assertTrue(text().contains("Hiding the plan."));
    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-plan"));
    assertTrue(view.sceneLayers().plan().isVisible());

    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-findings"));
    assertFalse(view.sceneLayers().findings().isVisible());
    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-findings"));
    assertTrue(view.sceneLayers().findings().isVisible());
  }

  @Test
  void theOpenPlansSidesAndChangesAreReachedFromAnyViewByCommand() throws Exception {
    for (var id : List.of("scene.show-before", "scene.flip-plan", "scene.next-change"))
      assertNotNull(view.unavailableReason(id), id);
    choosePlan();
    until(() -> view.unavailableReason("scene.next-change") == null);

    SwingUtilities.invokeAndWait(() -> {
      view.run("scene.mode-plan");
      var home = view.view3dPane().camera();
      view.run("scene.show-before");
      assertSame(ViewMode.SCENE, view.view3dPane().mode());
      assertTrue(view.isActionSelected("scene.show-before"));
      view.run("scene.flip-plan");
      assertTrue(view.isActionSelected("scene.show-after"));
      view.run("scene.toggle-highlight");
      assertFalse(view.isActionSelected("scene.toggle-highlight"));
      assertEquals(home, view.view3dPane().camera(), "only going to a change moves the camera");
      view.run("scene.next-change");
      assertNotEquals(home, view.view3dPane().camera());
    });
    assertTrue(text().contains("1 of "));

    SwingUtilities.invokeAndWait(() -> view.run("scene.toggle-plan"));
    assertNotNull(view.unavailableReason("scene.next-change"));
  }

  private static List<JButton> elementRows(Component part) {
    var found = new ArrayList<JButton>();
    if (part instanceof JButton button && "planElementChange".equals(button.getName()))
      found.add(button);
    if (part instanceof Container container)
      for (var child : container.getComponents()) found.addAll(elementRows(child));
    return found;
  }

  /// The plan is not in the 3D view before the row is chosen, and a plan that opens there is framed
  /// as a whole. The row has the last word.
  @Test
  void anElementOfThePlanPaneOpensThePlanAtThatElement() throws Exception {
    until(() -> !elementRows(view.planPane()).isEmpty());
    SwingUtilities.invokeAndWait(() -> {
      hideToolPalette();
      elementRows(view.planPane()).getLast().doClick();
    });
    until(() -> view.sceneLayers().comparison() != SceneComparison.NONE);
    var plan = view.sceneLayers().plan().state();
    var last = plan.changes().groups().getLast();
    var one =
        plan.changes().groups().stream()
            .filter(group -> Objects.equals(group.element(), last.element()))
            .toList();
    assertEquals(1, one.size(), "the element is one group in the demo");
    var extent = one.getFirst().extent();
    until(() -> view.view3dPane().cameraMoved());
    flush();
    assertEquals((extent.minX() + extent.maxX() + 1) / 2.0, view.view3dPane().camera().x(), 1.0);
    assertNotEquals(plan.extent(), extent);
  }

  @Test
  void theDemoFloatingFenceFindingIsMarkedAtItsCells() throws Exception {
    until(() -> view.sceneLayers().findings().count() == 1);

    // AE4090 on the fence line, whose cells the demo plan writes along z -42. The finding is the
    // second of the list, after the conflict, which has no cells.
    var cell = view.sceneLayers().findings().focus(1).orElseThrow();
    assertEquals(92, cell.x());
    assertEquals(65, cell.y());
    assertEquals(-42, cell.z());
    until(() -> !view.sceneLayers().findings().meshes().isEmpty());
  }

  @Test
  void selectingAFindingMovesTheCameraToItAndAFindingWithNoCellsLeavesItAlone() throws Exception {
    var withCells = new Findings.Finding[1];
    var without = new Findings.Finding[1];
    SwingUtilities.invokeAndWait(() -> {
      for (var finding : Findings.of(site, Findings.Source.LIVE_AND_PLAN)) {
        if (finding.cells().isEmpty()) without[0] = finding;
        else withCells[0] = finding;
      }
    });
    assertNotNull(withCells[0]);
    assertNotNull(without[0]);

    SwingUtilities.invokeAndWait(() -> assertTrue(view.allFindings().select(without[0])));
    var before = view.view3dPane().camera();
    assertFalse(view.view3dPane().cameraMoved());
    SwingUtilities.invokeAndWait(() -> assertTrue(view.allFindings().select(withCells[0])));

    var after = view.view3dPane().camera();
    assertEquals(92.5, after.x(), 0.001);
    assertEquals(65.5, after.y(), 0.001);
    assertEquals(-41.5, after.z(), 0.001);
    assertTrue(before.x() != after.x());
  }

  /// A command's report shows a finding that no list holds, through the same way to its cells.
  @Test
  void showInViewOnAnApplyResultMarksAndFramesTheCellsItCouldNotPutBack(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var stream = notPutBack(plan.id(), "[[92,65,-40],[93,65,-40]]");
    var runs = runs(new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()));
    var run = apply(fixture, runs, plan.id());
    until(() -> view.sceneLayers().findings().count() == 1);
    SwingUtilities.invokeAndWait(this::hideToolPalette);
    var panel = panelShowing(fixture, runs, run);

    SwingUtilities.invokeAndWait(
        () -> ((JButton) ExtensionUiFixture.named(panel, "mutationShowInView")).doClick(0));

    // The list's one marker and the report's.
    until(() -> view.sceneLayers().findings().count() == 2);
    assertEquals(93.0, view.view3dPane().camera().x(), 0.001);

    SwingUtilities.invokeAndWait(() -> {
      for (var finding : Findings.of(site, Findings.Source.LIVE_AND_PLAN))
        if (!finding.cells().isEmpty()) view.allFindings().select(finding);
    });
    until(() -> view.sceneLayers().findings().count() == 1);
  }

  private static Findings.Finding reported(long x) {
    return reported(x, 0);
  }

  private static Findings.Finding reported(long x, long omitted) {
    var finding =
        EngineFinding.parse(
            Map.of(
                "code",
                "AE6019",
                "cause",
                "changed",
                "message",
                "Left.",
                "cells",
                List.of(List.of(x, 65L, -40L)),
                "cells_omitted",
                omitted));
    return Findings.fromEngine(List.of(finding)).getFirst();
  }

  private int markers() throws Exception {
    return onUiThread(() -> view.sceneLayers().findings().count());
  }

  /// Marks of this test's own, once the view's list has settled, so only this test changes them.
  private SceneMarks ownMarks() throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> view.sceneLayers().findings().count() == 1);
    var marks = onUiThread(() -> new SceneMarks(view.view3dPane(), view.sceneLayers()));
    SwingUtilities.invokeAndWait(() -> marks.findingsShown(List.of()));
    return marks;
  }

  @Test
  void aReportsMarkerStaysThroughARefreshAndGoesWhenItIsOutOfDate() throws Exception {
    var marks = ownMarks();
    var report = reported(92);
    var listed = reported(93);
    Runnable show = () -> marks.showFinding(report, ignored -> {});

    SwingUtilities.invokeAndWait(() -> {
      marks.worldSnapshot("first");
      marks.findingsShown(List.of(listed));
      show.run();
    });
    assertEquals(2, markers());
    // The list is read again, and the same snapshot is named again.
    SwingUtilities.invokeAndWait(() -> {
      marks.findingsShown(List.of(listed));
      marks.worldSnapshot("first");
    });
    assertEquals(2, markers());

    SwingUtilities.invokeAndWait(() -> marks.findingSelected(null));
    assertEquals(1, markers(), "a cleared selection");

    SwingUtilities.invokeAndWait(show::run);
    SwingUtilities.invokeAndWait(() -> marks.worldSnapshot("second"));
    assertEquals(1, markers(), "another world snapshot");

    SwingUtilities.invokeAndWait(() -> {
      marks.showPlan(site.root(), PLAN, null);
      show.run();
      marks.showPlan(site.root(), PLAN, null);
      marks.clearPlan();
      marks.showPlan(site.root(), PLAN, null);
    });
    assertEquals(2, markers(), "the same plan, left and shown again");
    SwingUtilities.invokeAndWait(() -> marks.showPlan(site.root(), "p-0000000000000000", null));
    assertEquals(1, markers(), "another plan");
  }

  /// A warning such as `AE4091` is marked like a finding that stops a plan.
  @Test
  void aListedWarningIsMarkedAtItsCells() throws Exception {
    var marks = ownMarks();
    var warning =
        new Findings.Finding(
            "Command result",
            "warning",
            "AE4091",
            "",
            "built_in_air",
            "Built in the air.",
            "",
            null,
            reported(92).engineFinding());

    SwingUtilities.invokeAndWait(() -> marks.findingsShown(List.of(warning)));
    assertEquals(1, markers());
  }

  @Test
  void aFindingThatLeftCellsOutSaysHowManyWhereItsCellsAreShown() throws Exception {
    var marks = ownMarks();
    var whole = reported(92);
    var cut = reported(93, 1_234);
    var said = new ArrayList<String>();

    SwingUtilities.invokeAndWait(() -> assertTrue(marks.showFinding(whole, said::add)));
    assertEquals(List.of(), said);
    assertFalse(readout().contains("no marker"), readout());

    SwingUtilities.invokeAndWait(() -> assertTrue(marks.showFinding(cut, said::add)));
    assertEquals(List.of("Showing 1 cell. 1,234 more cells are not listed."), said);
    assertTrue(readout().contains("1,234 cells have no marker."), readout());
    assertTrue(
        FindingCopy.details(cut).endsWith("\n1,234 more cells are not listed."),
        FindingCopy.details(cut));

    SwingUtilities.invokeAndWait(() -> marks.showFinding(reported(94, 1), said::add));
    assertTrue(readout().contains(" 1 cell has no marker."), readout());
  }

  private String readout() throws Exception {
    var labels = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> collect(view.view3dPane(), labels));
    return String.join(" ", labels);
  }

  @Test
  void aListedFindingGetsNoMarkerOfItsOwn() throws Exception {
    var marks = ownMarks();
    var listed = reported(92);

    SwingUtilities.invokeAndWait(() -> {
      marks.findingsShown(List.of(listed));
      assertTrue(marks.showFinding(listed, ignored -> {}));
    });
    assertEquals(1, markers());
    // Once the list drops it, nothing is left of it in the view.
    SwingUtilities.invokeAndWait(() -> marks.findingsShown(List.of()));
    assertEquals(0, markers());
  }

  /// A report's marker is in no list, so a click on it must not say the list has dropped it.
  @Test
  void clickingAReportsMarkerSaysWhereItIs(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var stream = notPutBack(plan.id(), "[[92,65,-40]]");
    var runs = runs(new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()));
    var run = apply(fixture, runs, plan.id());
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> view.sceneLayers().findings().count() == 1);
    SwingUtilities.invokeAndWait(this::hideToolPalette);
    var panel = panelShowing(fixture, runs, run);
    var pane = view.view3dPane();

    SwingUtilities.invokeAndWait(() -> {
      ((JButton) ExtensionUiFixture.named(panel, "mutationShowInView")).doClick(0);
      var base = pane.camera();
      pane.moveTo(new Camera(92.5, 65.5, -39.5, base.yaw(), base.pitch(), base.distance()));
      View3dPaneTest.layoutAfresh(pane);
    });
    until(() -> view.sceneLayers().findings().count() == 2);
    until(() -> !view.sceneLayers().findings().meshes().isEmpty());
    View3dPaneTest.awaitCurrentSceneFrame(pane);

    SwingUtilities.invokeAndWait(() -> pane.click(pane.getWidth() / 2, pane.getHeight() / 2));

    String readout = onUiThread(pane::readoutText);
    assertTrue(readout.contains("Finding at X 92, Y 65, Z -40."), readout);
    assertFalse(text().contains("no longer in the list"), text());
  }

  /// The window's own Apply and Roll back runs end what an earlier result marked.
  @Test
  void aNewerWorldCommandTakesAwayTheMarkerOfAnEarlierResult(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var stream = notPutBack(plan.id(), "[[92,65,-40]]");
    var runs = runs(new ProcessRunner.Nonzero(1, stream, "", ProcessLifecycleFixtures.exited()));
    SwingUtilities.invokeAndWait(view::dispose);
    var local = DemoSite.openLocal(fixture.site);
    SwingUtilities.invokeAndWait(() -> {
      view = WorkspaceView.of(local).mutationRuns(runs).build();
      view.view3dPane().setSize(800, 520);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    var first = apply(fixture, runs, plan.id());
    var panel = panelShowing(fixture, runs, first);
    var listed = markers();

    SwingUtilities.invokeAndWait(
        () -> ((JButton) ExtensionUiFixture.named(panel, "mutationShowInView")).doClick(0));
    until(() -> view.sceneLayers().findings().count() == listed + 1);

    apply(fixture, runs, plan.id());
    until(() -> view.sceneLayers().findings().count() == listed);
  }

  private static String notPutBack(String plan, String cells) throws Exception {
    try (var in =
        SceneLayersTest.class.getResourceAsStream(
            "/cli/mutation/apply-failed-not-put-back-json.jsonl")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("p-fa33de085ac59a25", plan)
          .replace("[[1,0,0],[2,0,0]]", cells);
    }
  }

  private static MutationRuns runs(ProcessRunner.Result result) {
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                return result;
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1),
        (review, outcome) ->
            new MutationEvidence.Result(
                Instant.EPOCH,
                MutationEvidence.Status.UNKNOWN,
                "Not read.",
                null,
                null,
                List.of(),
                List.of(),
                List.of()));
  }

  private static MutationRuns.Run apply(
      StagedOperationFixture fixture, MutationRuns runs, String plan) throws Exception {
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                "sandbox",
                plan));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    return run;
  }

  /// The view's Apply window with `run` chosen among the earlier results.
  private MutationPanel panelShowing(
      StagedOperationFixture fixture, MutationRuns runs, MutationRuns.Run run) throws Exception {
    var panel = new AtomicReference<MutationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new MutationPanel(
              fixture.site,
              runs,
              MutationReview.Mode.APPLY,
              fixture.engines,
              MutationReview::capture));
      view.mutationFormForTest(panel.get());
    });
    var history = (JComboBox<?>) ExtensionUiFixture.named(panel.get(), "mutationHistory");
    until(() -> history.getItemCount() == 1);
    SwingUtilities.invokeAndWait(() -> history.setSelectedItem(run));
    return panel.get();
  }

  @Test
  void showFindingsForAnUncheckedChangeSelectsItsFindingsInTheList() throws Exception {
    var finding = new EngineFinding("AE6010", "not_done", "Not checked.", null, null, null, null);
    var report =
        new CommandReport(
            "Checked",
            "",
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            new CommandReport.Check(new CheckEvents.NotChecked(List.of(finding))));
    var entry =
        view.commandRuns()
            .submit(
                "checkEvidence",
                new Invocation(Path.of("/ae").toAbsolutePath(), site.root(), List.of("check")),
                new LocalCommandPanel.Run() {
                  public CommandReport run(Invocation invocation) {
                    return report;
                  }

                  public void cancel() {}
                },
                10_000);
    until(() -> !entry.running());

    SwingUtilities.invokeAndWait(() -> view.commandResultAction(entry));

    until(() ->
        view.allFindings().selectedFinding() != null
            && view.allFindings().selectedFinding().code().equals("AE6010"));
  }

  @Test
  void theKeyboardActionMovesTheCameraToTheSelectedFindingOrSaysWhyNot() throws Exception {
    var withCells = new Findings.Finding[1];
    SwingUtilities.invokeAndWait(() -> {
      for (var finding : Findings.of(site, Findings.Source.LIVE_AND_PLAN))
        if (!finding.cells().isEmpty()) withCells[0] = finding;
      hideToolPalette();
      view.allFindings().select(withCells[0]);
      view.view3dPane().resetCamera();
    });

    SwingUtilities.invokeAndWait(() -> view.run("scene.show-finding"));

    var cells = withCells[0].cells().cells();
    assertEquals(
        (cells.stream().mapToInt(c -> c.x()).min().orElseThrow()
                + cells.stream().mapToInt(c -> c.x()).max().orElseThrow()
                + 1)
            / 2.0,
        view.view3dPane().camera().x(),
        0.001);
  }

  @Test
  void recordedAndUnknownFindingsKeepTheirMessageAndFrameAllCells() throws Exception {
    for (var code : List.of("AE4090", "AE4999")) {
      var engine =
          EngineFinding.parse(
              Map.of(
                  "code",
                  code,
                  "cause",
                  "newly_floating",
                  "message",
                  "The cells of ledge leave a component of blocks with no support.",
                  "path",
                  "ledge.ae",
                  "line",
                  1L,
                  "column",
                  1L,
                  "cells",
                  List.of(
                      List.of(2L, 0L, 2L),
                      List.of(3L, 0L, 2L),
                      List.of(2L, 0L, 3L),
                      List.of(3L, 0L, 3L))));
      var finding = Findings.fromEngine(List.of(engine)).getFirst();
      assertEquals(engine.message(), FindingCopy.title(finding));
      SwingUtilities.invokeAndWait(() -> {
        hideToolPalette();
        var marks = new SceneMarks(view.view3dPane(), view.sceneLayers());
        marks.findingsShown(List.of(finding));
        assertTrue(marks.showFinding(finding, ignored -> {}));
      });
      assertEquals(3.0, view.view3dPane().camera().x(), 0.001);
      assertEquals(0.5, view.view3dPane().camera().y(), 0.001);
      assertEquals(3.0, view.view3dPane().camera().z(), 0.001);
    }
  }

  @Test
  void clickingAMarkerSelectsItsFindingInTheListWithoutMovingTheCamera() throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> view.sceneLayers().findings().count() == 1);
    var pane = view.view3dPane();
    var withCells = new Findings.Finding[1];
    var without = new Findings.Finding[1];
    SwingUtilities.invokeAndWait(() -> {
      for (var finding : Findings.of(site, Findings.Source.LIVE_AND_PLAN)) {
        if (finding.cells().isEmpty()) without[0] = finding;
        else withCells[0] = finding;
      }
      view.allFindings().select(without[0]);
      // Looking straight at the marker's first cell, so the middle of the view is a click on
      // it.
      var base = pane.camera();
      pane.moveTo(new Camera(92.5, 65.5, -41.5, base.yaw(), base.pitch(), base.distance()));
      View3dPaneTest.layoutAfresh(pane);
    });
    assertEquals(without[0], onUiThread(() -> view.allFindings().selectedFinding()));
    until(() -> !view.sceneLayers().findings().meshes().isEmpty());
    View3dPaneTest.awaitCurrentSceneFrame(pane);

    SwingUtilities.invokeAndWait(() -> pane.click(pane.getWidth() / 2, pane.getHeight() / 2));

    assertEquals(withCells[0], onUiThread(() -> view.allFindings().selectedFinding()));
    var camera = view.view3dPane().camera();
    assertEquals(92.5, camera.x(), 0.001, "a click on a marker does not recentre the view");
    // The complete readout is what the tooltip and screen reader expose when layout elides it.
    String readout = onUiThread(pane::readoutText);
    assertTrue(readout.contains("Finding at X 92, Y 65, Z -42."), readout);
    assertFalse(readout.contains("AE4090"), "the selection does not expose a code as its headline");
  }

  private static <T> T onUiThread(Supplier<T> read) throws Exception {
    var out = new Object[1];
    SwingUtilities.invokeAndWait(() -> out[0] = read.get());
    @SuppressWarnings("unchecked")
    var value = (T) out[0];
    return value;
  }
}
