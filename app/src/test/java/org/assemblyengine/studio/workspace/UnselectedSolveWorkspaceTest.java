package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the toolbar's Solve offers while nothing is selected, on a scripted engine and the test
/// extension. No window opens.
class UnselectedSolveWorkspaceTest {
  private static final String DESIGN = "test_link a {\n}\ntest_link b {\n}\n\n";
  private static final String ELEMENTS =
      """
      [{"name": "a", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": false,
        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 1, "character": 1}}},
       {"name": "b", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": false,
        "range": {"start": {"line": 2, "character": 0}, "end": {"line": 3, "character": 1}}}]
      """;
  private static final String ABSENT = "{\"members\": [], \"solved\": {\"solution\": \"absent\"}}";

  /// A window with an engine set judges the engine ready once one is connected, which the solve of
  /// everything out of date needs. This one exits at once, and the scripted engine takes its place.
  private static final Path STAND_IN_ENGINE = Path.of("/usr/bin/true");

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServer engine;
  private Path site;
  // Each element the module was asked to solve, in order.
  private final List<String> solves = new ArrayList<>();

  @AfterEach
  void dispose() throws Exception {
    if (view != null)
      edt(() -> {
        view.dispose();
        return null;
      });
  }

  @Test
  void theOneElementThatNeedsASolveIsOfferedAndOnlyAPressSolvesIt() throws Exception {
    open();
    // The element that was selected last is what Solve offers while nothing waits for a solve.
    edt(() -> {
      view.reveal("a");
      return null;
    });
    until("its members", () -> !view.extensionHost().solveElementLoading());
    putCaretOutsideTheElements();
    until("the last solve", () -> "Solve a".equals(solve().getText()));

    needsSolve("b");

    until("the offer", () -> "Solve b".equals(solve().getText()) && solve().isEnabled());
    assertEquals("solve.for-plan", edt(() -> solve().getClientProperty("studio.actionId")));
    assertFalse(edt(() -> why().isVisible()));
    assertNull(edt(() -> view.unavailableReason("solve.for-plan")));
    FakeDesignEngine.settle();
    assertTrue(edt(solves::isEmpty), "nothing starts before the press");
    assertNull(edt(view::selectedElementForTest));

    press();
    SolvePreviewSteps.start(view);

    until("the solve", () -> !solves.isEmpty());
    assertEquals(List.of("b"), edt(() -> List.copyOf(solves)));
    assertEquals("b", edt(view::selectedElementForTest));
  }

  @Test
  void severalElementsAreSolvedTogether() throws Exception {
    open();

    needsSolve("a", "b");

    until("the offer", () -> "Solve everything out of date".equals(solve().getText()));
    until("the command", solve()::isEnabled);
    assertEquals("solve.out-of-date", edt(() -> solve().getClientProperty("studio.actionId")));
    assertFalse(edt(() -> why().isVisible()));
    assertTrue(edt(solves::isEmpty));
  }

  @Test
  void anUndecidedChangeIsSaidBesideTheDisabledSolve() throws Exception {
    open();
    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    Files.writeString(site.resolve("piece.ae"), DESIGN + "// The agent's change.\n");
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    // The editor takes the agent's text, which clears what the engine had said about the old.
    until(
        "the agent's text",
        () -> view.editorPanel().selectedEditor().area().getText().contains("agent's change"));
    FakeDesignEngine.settle();

    needsSolve("a", "b");

    var reason = "Decide the changes in Review first.";
    until("the reason", () -> why().isVisible() && reason.equals(why().getText()));
    assertEquals("Solve everything out of date", edt(() -> solve().getText()));
    assertFalse(edt(() -> solve().isEnabled()));
  }

  @Test
  void withNothingToSolveTheDisabledSolveSaysWhy() throws Exception {
    open();
    needsSolve("b");
    until("the offer", () -> "Solve b".equals(solve().getText()));

    needsSolve();

    until("no offer", () -> "Solve".equals(solve().getText()) && !solve().isEnabled());
    assertTrue(edt(() -> why().isVisible()));
    assertEquals("Select an element to solve it.", edt(() -> why().getText()));
    assertEquals(
        "No plan is waiting for a solve.", edt(() -> view.unavailableReason("solve.for-plan")));
  }

  /// Opens the window on the elements `a` and `b` with nothing selected, and a module that offers
  /// to solve whichever is.
  private void open() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK, null, STAND_IN_ENGINE);
    view = open.view();
    engine = open.site().lsp();
    site = open.site().root();
    Files.writeString(site.resolve("piece.ae"), DESIGN);
    ScriptedSolveEngine.connect(engine, site, temporary, ELEMENTS, ABSENT);
    edt(() -> {
      view.editorPanel().open(Path.of("piece.ae"));
      return null;
    });
    until("the elements", () -> engine.elements().size() == 2);
    until("the open file", () -> view.editorPanel().hasTab(Path.of("piece.ae")));
    putCaretOutsideTheElements();
    edt(() -> {
      offerSolve();
      return null;
    });
    until("no selection", () -> view.selectedElementForTest() == null);
  }

  private void putCaretOutsideTheElements() throws Exception {
    edt(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(area.getText().length());
      return null;
    });
  }

  private void offerSolve() {
    ModuleContext module = view.extensionSession().loadedModules().getFirst().context();
    module.action(
        new Contributions.Action(
            "solve",
            "Solve",
            "Propose the blocks.",
            Optional.empty(),
            Optional.empty(),
            Optional::empty,
            () -> {
              var element = module.selection().current().elements().getFirst().id();
              solves.add(element);
              module.jobs().start(Jobs.Request.forElement("link", element));
            }));
    module.selection().listen(selected -> publishStanding(module, selected));
    publishStanding(module, module.selection().current());
  }

  private static void publishStanding(ModuleContext module, Workspace.Selected selected) {
    var standing =
        selected.elements().stream()
            .findFirst()
            .map(element ->
                new Contributions.SolveStatus(
                    element.id(),
                    Contributions.SolveStanding.NEEDS_SOLVE,
                    Optional.of("solve"),
                    Optional.empty(),
                    Optional.empty()));
    module.publishSolveStatus(standing);
    module.refreshActionAvailability();
  }

  /// Has the engine report that each of `names` has no solve, and nothing else.
  private void needsSolve(String... names) throws Exception {
    var findings = new ArrayList<Map<String, Object>>();
    for (var name : names) {
      int line = name.equals("a") ? 0 : 2;
      findings.add(
          Map.of(
              "range",
              Map.of(
                  "start",
                  Map.of("line", line, "character", 0),
                  "end",
                  Map.of("line", line, "character", 4)),
              "severity",
              1,
              "code",
              "AE3005",
              "message",
              "Needs a solve.",
              "data",
              Map.of("cause", "absent", "name", name)));
    }
    engine
        .request(
            "test/publish",
            Map.of("uri", site.resolve("piece.ae").toUri().toString(), "diagnostics", findings))
        .get(10, TimeUnit.SECONDS);
    until("the findings", () -> engine.diagnostics().size() == names.length);
  }

  private void press() throws Exception {
    edt(() -> {
      solve().doClick(0);
      return null;
    });
  }

  /// The run widget's button. Call it on the event thread.
  private JButton solve() {
    return (JButton) named(view, "workspaceSolve");
  }

  /// The words beside the run widget. Call it on the event thread.
  private JLabel why() {
    return (JLabel) named(view, "workspaceSolveReason");
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () ->
              "Timed out waiting for "
                  + what
                  + ". Solve says "
                  + solve().getText()
                  + " / "
                  + solve().getToolTipText()
                  + ". Findings "
                  + engine.diagnostics());
      Thread.sleep(10);
    }
  }
}
