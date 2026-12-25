package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Contributions.NoLevel;
import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.assemblyengine.studio.api.Contributions.UncheckedLevel;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EarthworksProtectionLiveTest {
  private static final Path DESIGN = EarthworksWorkspaceFixture.DESIGN;
  private static final Path BOUNDARY = Path.of("boundary.ae");
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final String PAD = "extension.earthworks.action.pad";
  private static final Jobs.Subject PAD_LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
  private static final int GROUND = -61;
  private static final int FILL = -60;
  private static final int PLAN_LAYER = -56;
  private static final Span FILLED_CELL = new Span(new Point(7, FILL, 7), new Point(7, FILL, 7));
  // The west cell is in the existing pad. The east cell is in the footprint drawn by the Pad tool.
  private static final Jobs.Box OVER_PADS =
      new Jobs.Box(new Jobs.Cell(7, FILL, 7), new Jobs.Cell(8, FILL, 7));
  private static final Jobs.Box AWAY_FROM_PADS =
      new Jobs.Box(new Jobs.Cell(1, FILL, 1), new Jobs.Cell(1, FILL, 1));
  private static final UncheckedLevel UNKNOWN_PROTECTIONS =
      new UncheckedLevel("Site protections are unavailable. Solve to check this pad level.");
  private static final String GRADE =
      """
      earthwork grade {
        areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
        pads = [{ box = { min = [6, -64, 6] max = [7, -56, 7] } level = -60 }]
        replant = none
      }
      """;

  @TempDir Path temporary;

  @Test
  void aSecondDesignFileWithdrawsAndRestoresTheSurveyedPadLevel() throws Exception {
    var site = EarthworksSite.copyTo(temporary.resolve("site"), EarthworksSite.Contents.UNSOLVED);
    Files.writeString(site.site().resolve(DESIGN), GRADE);
    Files.writeString(site.site().resolve(BOUNDARY), "# Site protection\n");
    var fixture =
        new EarthworksWorkspaceFixture(site, site.preferences(temporary.resolve("state")));
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try {
      var workspace = new WorkspaceClient(ServeChannel.over(engine));
      var boundary = openGradeAndBoundary(fixture, view, engine);
      requireProtectionSettings(workspace, engine);
      awaitProtections(view, List.of());
      acceptFreshSurvey(view);
      assertTrue(
          Files.isRegularFile(site.site().resolve("data/stores/earthworks/grade/ground.aeground")));
      awaitInspectorRange(view, true);
      startToolbarPad(view);
      checkToolbarPick(view, true);
      var session = view.toolsForTest().session();
      var draft = onEdt(session::hostDraft);

      assertIncompleteProtectionIsUnchecked(view, engine, workspace, boundary);
      awaitToolbarReach(view, UNKNOWN_PROTECTIONS::equals, "unchecked with incomplete protection");
      editBoundary(view, boundary, protection(OVER_PADS));
      awaitProtections(view, List.of(OVER_PADS));
      awaitInspectorRange(view, false);
      awaitToolbarReach(
          view, EarthworksProtectionLiveTest::refusesFill, "checked with protection over the pad");
      SwingUtilities.invokeAndWait(() -> {
        assertSame(draft, session.hostDraft());
        assertEquals(new Point(8, FILL, 7), session.levelPick());
        var reach = session.levelRange().orElseThrow();
        assertEquals(LevelValidation.refusal(FILL, reach), view.unavailableReason("tools.commit"));
        view.run("tools.commit");
        assertSame(draft, session.hostDraft());
        assertEquals(GRADE, view.editorPanel().currentText());
        view.run("tools.cancel");
      });
      assertInspectorRefusesFill(view);
      startToolbarPad(view);
      checkToolbarPick(view, false);
      closeToolbarPad(view);
      assertProtectedSolveStops(engine);

      editBoundary(view, boundary, protection(AWAY_FROM_PADS));
      awaitProtections(view, List.of(AWAY_FROM_PADS));
      awaitInspectorRange(view, true);
      startToolbarPad(view);
      checkToolbarPick(view, true);
      closeToolbarPad(view);
      var restored = solve(engine);
      assertEquals(JobClient.Outcome.DONE, restored.outcome(), restored::toString);
      assertTrue(restored.edit().isPresent(), restored::toString);
      assertEquals(GRADE, Files.readString(site.site().resolve(DESIGN)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static JTextComponent openGradeAndBoundary(
      EarthworksWorkspaceFixture fixture, WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, SECONDS);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(BOUNDARY, 1, 1));
    WorkspaceTestSupport.awaitLoaded(view);
    var boundary = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    assertEquals("# Site protection\n", onEdt(boundary::getText));
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN, 1, 1));
    WorkspaceTestSupport.awaitLoaded(view);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.dockHost().showPane("inspector");
      view.view3dPane().setMode(ViewMode.PLAN);
      view.setSize(1440, 900);
      layout(view);
    });
    awaitState(engine::designCurrent, "the current site design", 30);
    return boundary;
  }

  private static void requireProtectionSettings(
      WorkspaceClient workspace, LanguageServerSession engine) throws Exception {
    var snapshot = engine.elementsSnapshot().orElseThrow();
    var settings = workspace.settings(snapshot).get(15, SECONDS);
    assertEquals(snapshot, settings.retained().snapshot());
    // A fresh unsolved earthwork can have findings in a current, bound compile.
    engine
        .completedDesignCheck()
        .ifPresent(check -> assertEquals(check.compile(), settings.retained().compile()));
    assertEquals(
        Optional.of(List.of()),
        settings.protections(),
        () ->
            "The pinned engine must report known absence of protections for "
                + settings.retained());
  }

  private static void acceptFreshSurvey(WorkspaceView view) throws Exception {
    runAvailable(view, SOLVE);
    SolvePreviewSteps.start(view);
    awaitState(
        () -> view.proposals().isOpen() && !proposals(view.proposals()).busy(), "solve review", 60);
    runAvailable(view, ProposalController.ACCEPT);
    awaitState(
        () ->
            !view.proposals().isOpen()
                && named(view.elementInspector(), "earthworks-solve-state")
                    instanceof JTextComponent state
                && "Solved".equals(state.getText()),
        "the accepted ground survey",
        60);
  }

  private static void editBoundary(WorkspaceView view, JTextComponent boundary, String text)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      boundary.setText(text);
      // A source edit withdraws the previous boxes before the new check can publish.
      assertEquals(Optional.empty(), protections(view));
      assertUnchecked(earthworks(view).levelRange(PAD_LEVEL, Optional.empty()));
      var session = view.toolsForTest().session();
      if (session.footprintLevelStep()) assertUnchecked(session.levelRange());
    });
  }

  private static void assertUnchecked(Optional<ReachableLevels> reach) {
    assertTrue(reach.isEmpty() || reach.orElseThrow() instanceof UncheckedLevel, reach::toString);
  }

  private static void assertIncompleteProtectionIsUnchecked(
      WorkspaceView view,
      LanguageServerSession engine,
      WorkspaceClient workspace,
      JTextComponent boundary)
      throws Exception {
    long previousCheck = engine.designCheckRevision();
    editBoundary(view, boundary, "protection garden {}\n");
    awaitState(
        () ->
            engine.designCheckRevision() > previousCheck
                && !engine.checkingDesign()
                && earthworks(view)
                    .levelRange(PAD_LEVEL, Optional.empty())
                    .equals(Optional.of(UNKNOWN_PROTECTIONS))
                && named(view.elementInspector(), "unchecked-pads-0-level")
                    instanceof JTextComponent note
                && note.isVisible()
                && note.getParent().isVisible()
                && UNKNOWN_PROTECTIONS.reason().equals(note.getText()),
        "the Inspector to show that the incomplete protection leaves the level unchecked",
        30);
    var settings = workspace.settings(engine.elementsSnapshot().orElseThrow()).get(15, SECONDS);
    assertEquals(Optional.empty(), settings.protections());
  }

  private static String protection(Jobs.Box box) {
    return """
    protection garden {
      box = { min = %s max = %s }
    }
    """
        .formatted(coordinates(box.min()), coordinates(box.max()));
  }

  private static String coordinates(Jobs.Cell cell) {
    return "[%d, %d, %d]".formatted(cell.x(), cell.y(), cell.z());
  }

  private static void awaitProtections(WorkspaceView view, List<Jobs.Box> expected)
      throws Exception {
    awaitState(
        () -> protections(view).equals(Optional.of(expected)), "site protections " + expected, 30);
  }

  private static Optional<List<Jobs.Box>> protections(WorkspaceView view) {
    return view.elementInspector()
        .levelSettings("earthworks", "grade")
        .flatMap(LevelSettings::protections);
  }

  private static void awaitInspectorRange(WorkspaceView view, boolean allowsFill) throws Exception {
    awaitState(
        () -> {
          var reach = earthworks(view).levelRange(PAD_LEVEL, Optional.empty());
          if (!(reach.orElse(null) instanceof LevelRange range)) return false;
          var input = named(view.elementInspector(), "field-pads-0-level");
          if (input == null) return false;
          var field = (NumberField) SwingUtilities.getAncestorOfClass(NumberField.class, input);
          return matches(range, allowsFill)
              && field != null
              && field.rangeText().equals(range.lowest() + " to " + range.highest());
        },
        allowsFill
            ? "the Inspector to offer the fill level"
            : "the Inspector to hold the ground level",
        30);
  }

  private static boolean matches(LevelRange range, boolean allowsFill) {
    return allowsFill
        ? range.lowest() <= FILL && FILL <= range.highest()
        : range.lowest() <= GROUND && range.highest() == GROUND;
  }

  private static void assertInspectorRefusesFill(WorkspaceView view) throws Exception {
    // Ending a drawing can start another check, and the field refuses only a range it knows.
    awaitInspectorRange(view, false);
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      var field = assertInstanceOf(JTextField.class, named(inspector, "field-pads-0-level"));
      assertTrue(field.isEnabled() && field.isEditable());
      field.setText(Integer.toString(FILL));
      field.postActionEvent();
      var refusal =
          assertInstanceOf(JTextComponent.class, named(inspector, "refusal-pads-0-level"));
      assertTrue(refusal.isVisible() && refusal.getParent().isVisible());
      var reach = earthworks(view).levelRange(PAD_LEVEL, Optional.empty()).orElseThrow();
      assertEquals(LevelValidation.refusal(FILL, reach), refusal.getText());
      assertEquals(GRADE, view.editorPanel().currentText());
    });
  }

  private static void startToolbarPad(WorkspaceView view) throws Exception {
    awaitState(() -> view.unavailableReason(PAD) == null, "the Pad tool", 30);
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(ViewMode.PLAN);
      view.view3dPane().sliceView().setLayerY(PLAN_LAYER);
      layout(view);
    });
    var session = view.toolsForTest().session();
    // Pad says it is available while a design check runs, but the host then refuses to start the
    // drawing until the selected element has loaded and says so only as a drawing error. Click
    // again until the drawing starts, as a person would.
    awaitState(
        () -> {
          if (session.drawingFootprint()) return true;
          if (view.unavailableReason(PAD) != null) return false;
          var pad = assertInstanceOf(AbstractButton.class, named(view, "extension-action-" + PAD));
          assertTrue(pad.isVisible() && pad.isEnabled());
          pad.doClick(0);
          return session.drawingFootprint();
        },
        "pad placement",
        30);
    SwingUtilities.invokeAndWait(() -> {
      clickCell(view, 8, PLAN_LAYER, 6);
      clickCell(view, 8, PLAN_LAYER, 7);
    });
  }

  private static boolean refusesFill(ReachableLevels reach) {
    return (reach instanceof LevelRange || reach instanceof NoLevel)
        && LevelValidation.refusal(FILL, reach) != null;
  }

  private static DrawingPrompt prompt(WorkspaceView view) {
    return WorkspaceTestSupport.component(view.view3dPane(), DrawingPrompt.class);
  }

  private static void awaitToolbarReach(
      WorkspaceView view, Predicate<ReachableLevels> expected, String description)
      throws Exception {
    var session = view.toolsForTest().session();
    var prompt = onEdt(() -> prompt(view));
    try {
      awaitState(
          () ->
              session.footprintLevelStep()
                  && session
                      .levelRange()
                      .filter(expected)
                      .filter(reach -> drawingShows(prompt, LevelValidation.text(reach)))
                      .isPresent(),
          "the Pad tool to show the footprint " + description,
          30);
    } catch (AssertionError failure) {
      String state =
          onEdt(() ->
              "Protections "
                  + protections(view)
                  + ", reach "
                  + session.levelRange()
                  + ", prompt "
                  + prompt.guidance());
      throw new AssertionError(failure.getMessage() + ". " + state, failure);
    }
  }

  private static void checkToolbarPick(WorkspaceView view, boolean allowsFill) throws Exception {
    Predicate<ReachableLevels> expected =
        allowsFill
            ? reach -> reach instanceof LevelRange && LevelValidation.refusal(FILL, reach) == null
            : EarthworksProtectionLiveTest::refusesFill;
    String description = allowsFill ? "checked and allowing fill" : "checked and refusing fill";
    awaitToolbarReach(view, expected, description);
    var session = view.toolsForTest().session();
    // A design check that starts after the wait withdraws the protections the reach came from
    // until it ends. Pick in the same event as a look at the reach, and only once, since a poll
    // already queued can run after the pick.
    var picked = new AtomicBoolean();
    awaitState(
        () -> {
          if (picked.get()) return true;
          var current = session.levelRange();
          if (current.filter(expected).isEmpty()) return false;
          picked.set(true);
          pickFill(view, session, current.orElseThrow(), allowsFill);
          return true;
        },
        "the Pad tool to pick with the footprint " + description,
        30);
  }

  private static void pickFill(
      WorkspaceView view, ToolSession session, ReachableLevels reach, boolean allowsFill) {
    assertTrue(reach instanceof LevelRange || reach instanceof NoLevel, reach::toString);
    var explanation = LevelValidation.refusal(FILL, reach);
    assertEquals(allowsFill, explanation == null, reach::toString);
    view.view3dPane().setMode(ViewMode.ELEVATION);
    view.view3dPane().sliceView().setSectionZ(7);
    layout(view);
    clickCell(view, 8, FILL, 7);
    if (allowsFill) {
      assertEquals(new Point(8, FILL, 7), session.levelPick());
      assertNull(view.unavailableReason("tools.commit"));
    } else {
      assertNull(session.levelPick());
      assertEquals(explanation, session.drawingError());
      assertTrue(prompt(view).guidance().contains(explanation), () -> prompt(view).guidance());
    }
    assertEquals(GRADE, view.editorPanel().currentText());
  }

  private static void closeToolbarPad(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
    awaitState(
        () -> !view.toolsForTest().session().drawingFootprint(), "pad placement to close", 15);
  }

  private static boolean drawingShows(DrawingPrompt prompt, String text) {
    var description = prompt.getAccessibleContext().getAccessibleDescription();
    return prompt.isVisible() && description != null && description.contains(text);
  }

  private static void clickCell(WorkspaceView view, int x, int y, long z) {
    var slice = view.view3dPane().sliceView();
    var pixel = slice.placementPixel(x, y, z);
    int px = (int) pixel[0], py = (int) pixel[1];
    assertTrue(slice.drawingBounds().contains(px, py));
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      slice.dispatchEvent(new MouseEvent(slice, id, 1, 0, px, py, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static void assertProtectedSolveStops(LanguageServerSession engine) throws Exception {
    var stopped = solve(engine);
    assertEquals(JobClient.Outcome.STOPPED, stopped.outcome(), stopped::toString);
    assertTrue(stopped.edit().isEmpty(), stopped::toString);
    assertTrue(
        stopped.report().stops().stream()
            .anyMatch(
                stop -> stop.box().equals(FILLED_CELL) && stop.reason().contains("protection")),
        stopped::toString);
  }

  private static JobClient.Result solve(LanguageServerSession engine) throws Exception {
    var jobs = new JobClient(ServeChannel.over(engine));
    var target =
        Target.of(DESIGN.toString(), new Position(0, 0))
            .at(engine.elementsSnapshot().orElseThrow());
    var started = jobs.start("earthworks", "earthwork", target).get(15, SECONDS);
    try {
      return jobs.result(started.job()).get(60, SECONDS);
    } finally {
      jobs.discard(started.job()).get(15, SECONDS);
    }
  }

  private static ModuleContext earthworks(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals("earthworks"))
        .findFirst()
        .orElseThrow()
        .context();
  }

  private static void runAvailable(WorkspaceView view, String action) throws Exception {
    awaitState(() -> view.unavailableReason(action) == null, action, 60);
    SwingUtilities.invokeAndWait(() -> view.run(action));
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }
}
