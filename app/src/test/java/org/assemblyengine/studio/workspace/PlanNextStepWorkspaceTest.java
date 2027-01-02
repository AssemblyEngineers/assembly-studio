package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.plan.PlanPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The one next step the Plan pane offers after an applied plan, on a scripted engine and the test
/// extension. No window opens.
class PlanNextStepWorkspaceTest {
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

  private static final String PLAN = "p-49bcd844612d72ac";
  private static final Path CONTRACTS = Path.of("src/test/resources/contracts");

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
  void anAppliedPlanGivesWayToReviewThenSolveThenTheNextPlan() throws Exception {
    open();
    until("the applied plan", () -> title().startsWith("Plan "));
    var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    Files.writeString(site.resolve("piece.ae"), DESIGN + "// The agent's change.\n");
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    // The editor takes the agent's text, which clears what the engine had said about the old.
    until(
        "the agent's text",
        () -> view.editorPanel().selectedEditor().area().getText().contains("agent's change"));
    FakeDesignEngine.settle();
    needsSolve("b");

    until("the review", () -> "Review the agent’s changes".equals(step().getText()));
    assertTrue(edt(() -> step().isVisible() && step().isEnabled()));
    assertEquals("Next plan", edt(this::title));
    assertEquals("Decide the changes in Review first.", edt(() -> text("planLeadSentence")));
    assertFalse(edt(() -> named(view, "applyPlan").isVisible()));
    assertTrue(edt(() -> text("planLeadApplied").startsWith("Plan ")));
    assertEquals(List.of(), edt(this::otherSteps));

    press();
    edt(() -> {
      assertTrue(solves.isEmpty(), "reviewing starts nothing");
      MenuBars.dispatch(view, "proposal.accept");
      return null;
    });

    until("the solve", () -> "Solve b".equals(step().getText()) && step().isEnabled());
    assertTrue(edt(solves::isEmpty), "nothing starts before the press");
    assertEquals("Next plan", edt(this::title));
    assertEquals(List.of(), edt(this::otherSteps));
    press();
    SolvePreviewSteps.start(view);
    until("the press", () -> !solves.isEmpty());
    assertEquals(List.of("b"), edt(() -> List.copyOf(solves)));

    needsSolve();

    until("the plan", () -> "Create plan…".equals(step().getText()));
    assertEquals("Next plan", edt(this::title));
    assertFalse(edt(() -> named(view, "applyPlan").isVisible()));
    assertEquals(List.of(), edt(this::otherSteps));
  }

  @Test
  void severalElementsAreSolvedTogetherAndNoneLeavesTheAppliedPlan() throws Exception {
    open();
    until("the applied plan", () -> title().startsWith("Plan "));

    needsSolve("a", "b");

    until("the solve", () -> "Solve everything out of date".equals(step().getText()));
    assertEquals("Next plan", edt(this::title));

    needsSolve();

    until("the applied plan again", () -> !step().isVisible() && title().startsWith("Plan "));
    assertTrue(edt(() -> named(view, "applyPlan").isVisible()));
    assertTrue(edt(solves::isEmpty));
  }

  /// Opens the window on a site with one applied plan, the elements `a` and `b`, and a module that
  /// offers to solve whichever is selected.
  private void open() throws Exception {
    site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    Files.writeString(site.resolve("piece.ae"), DESIGN);
    saveAppliedPlan();
    var state = temporary.resolve("state");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setEnginePath(STAND_IN_ENGINE);
    ExtensionUiFixture.rememberConsent(site, state);
    var open =
        ExtensionUiFixture.openSite(site, preferences, Theme.DARK, STAND_IN_ENGINE, new StandIns());
    view = open.view();
    engine = open.site().lsp();
    ScriptedSolveEngine.connect(engine, site, temporary, ELEMENTS, ABSENT);
    edt(() -> {
      view.editorPanel().open(Path.of("piece.ae"));
      return null;
    });
    until("the elements", () -> engine.elements().size() == 2);
    until("the open file", () -> view.editorPanel().hasTab(Path.of("piece.ae")));
    edt(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(area.getText().length());
      offerSolve();
      return null;
    });
  }

  private void saveAppliedPlan() throws Exception {
    copy(
        CONTRACTS.resolve("plan-directory/one-box/.ae/plans").resolve(PLAN),
        site.resolve(".ae/plans").resolve(PLAN));
    copy(CONTRACTS.resolve("receipt-store/applied/receipts"), site.resolve("receipts"));
    // A world snapshot and a block list, so the next plan does not wait for a fetch first.
    var read = SiteArtifacts.read(site).plans().getFirst();
    Files.writeString(
        Files.createDirectories(site.resolve(".ae/snapshots")).resolve(read.snapshot() + ".json"),
        "{}");
    Files.copy(
        site.resolve(".ae/plans").resolve(PLAN).resolve("registry.json"),
        Files.createDirectories(site.resolve(".ae/registry")).resolve(read.registry() + ".json"));
  }

  private static void copy(Path source, Path target) throws Exception {
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var destination = target.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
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
      step().doClick(0);
      return null;
    });
  }

  /// The Plan pane's step. Call it on the event thread, like the two below.
  private JButton step() {
    return (JButton) named(view, "planLeadStep");
  }

  /// The buttons besides the header's step that the pane shows for a plan or a solve.
  private List<String> otherSteps() {
    var found = new ArrayList<String>();
    collect(SwingUtilities.getAncestorOfClass(PlanPane.class, step()), found);
    return found;
  }

  private void collect(Component component, List<String> found) {
    if (!component.isVisible() || component == step()) return;
    if (component instanceof JButton button
        && (button.getText().startsWith("Create plan") || button.getText().startsWith("Solve")))
      found.add(button.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, found);
  }

  private String title() {
    return ((javax.swing.JLabel) named(view, "selectedPlanTitle")).getText();
  }

  private String text(String name) {
    return ((JTextArea) named(view, name)).getText();
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () ->
              "Timed out waiting for "
                  + what
                  + ". The step says "
                  + step().getText()
                  + " / "
                  + step().getToolTipText()
                  + " under "
                  + title()
                  + ". Findings "
                  + engine.diagnostics());
      Thread.sleep(10);
    }
  }
}
