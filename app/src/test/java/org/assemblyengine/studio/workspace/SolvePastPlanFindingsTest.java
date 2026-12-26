package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The Solve of a selected element while the design has errors, on a scripted engine and the test
/// extension. An error that judges only the finished plan leaves it on. No window opens.
class SolvePastPlanFindingsTest {
  private static final String ACTION = "extension.fixture.test.action.solve-a";
  private static final String RUNS = "Solve runs for the selected element, a.";
  private static final String ELEMENTS =
      """
      [{"name": "a", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": false,
        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 1, "character": 1}}}]
      """;
  private static final String ABSENT = "{\"members\": [], \"solved\": {\"solution\": \"absent\"}}";

  /// A member reply that names a setting and no solved file.
  private static final String NO_SOLVED =
      """
      {"members": [{"name": "width", "type": "INTEGER", "presence": "optional", "words": null,
                    "fields": null, "value": null, "range": null}]}
      """;

  /// The same setting, and a solved file that is current.
  private static final String CURRENT =
      """
      {"members": [{"name": "width", "type": "INTEGER", "presence": "optional", "words": null,
                    "fields": null, "value": null, "range": null}],
       "solved": {"solution": "current"}}
      """;

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServer engine;
  private Path site;

  @AfterEach
  void dispose() throws Exception {
    if (view != null)
      edt(() -> {
        view.dispose();
        return null;
      });
  }

  @ParameterizedTest
  @ValueSource(strings = {"AE4090", "AE4160", "AE4161", "AE4170", "AE4171", "AE4173", "AE5004"})
  void solveStaysOnAndStartsOverAFindingAboutTheFinishedPlan(String code) throws Exception {
    open(ABSENT);

    publish("piece.ae", code);
    counted("1 error");

    boolean enabled = edt(() -> solve().isEnabled());
    String tooltip = edt(() -> solve().getToolTipText());
    assertTrue(enabled, tooltip);
    assertEquals(ACTION, edt(() -> solve().getClientProperty("studio.actionId")));
    assertEquals(RUNS, edt(() -> view.unavailableReason("solve.last-element")));
    assertNotNull(
        edt(() -> view.unavailableReason("scene.open-blocking-finding")),
        "nothing blocks the preview");
    edt(() -> {
      solve().doClick(0);
      return null;
    });
    SolvePreviewSteps.start(view);
    until("the solve to start", () -> notices().contains("Solving"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"AE4090", "AE4160", "AE4161", "AE4170", "AE4171", "AE4173", "AE5004"})
  void anyOtherErrorTurnsSolveOffAndIsTheOneNamed(String code) throws Exception {
    open(ABSENT);

    // The plan's finding comes first in the engine's list, in the element's own file.
    publish("piece.ae", code);
    publish("settings.ae", "AE1001");
    counted("2 errors");

    var reason = "Fix the error in settings.ae to solve";
    assertFalse(edt(() -> solve().isEnabled()));
    assertNull(edt(() -> solve().getClientProperty("studio.actionId")));
    assertEquals(reason, edt(() -> solve().getToolTipText()));
    assertEquals(reason, edt(() -> view.unavailableReason("solve.last-element")));
    assertNull(edt(() -> view.unavailableReason("scene.open-blocking-finding")));
  }

  /// With no solved file known, Studio shows what the module reports. A current one is what an
  /// element has when snow falls on what its last solve built. The finding changes neither.
  @ParameterizedTest
  @ValueSource(strings = {NO_SOLVED, CURRENT})
  void aFindingAboutTheFinishedPlanChangesNothingTheModuleReports(String reply) throws Exception {
    open(reply);
    var before = edt(() -> solve().getToolTipText());
    assertTrue(edt(() -> solve().isEnabled()), before);

    publish("piece.ae", "AE5004");
    counted("1 error");

    assertTrue(edt(() -> solve().isEnabled()));
    assertEquals(before, edt(() -> solve().getToolTipText()));
  }

  /// Opens the window on the element `a`, selected, with a module that offers to solve it.
  private void open(String reply) throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = open.view();
    engine = open.site().lsp();
    site = open.site().root();
    Files.writeString(site.resolve("piece.ae"), "test_link a {\n}\n");
    ScriptedSolveEngine.connect(engine, site, temporary, ELEMENTS, reply);
    edt(() -> {
      view.editorPanel().open(Path.of("piece.ae"));
      return null;
    });
    until("the element", () -> engine.elements().stream().anyMatch(e -> e.name().equals("a")));
    edt(() -> {
      view.reveal("a");
      return null;
    });
    until("its members", () -> !view.extensionHost().solveElementLoading());
    edt(() -> {
      offerSolve();
      return null;
    });
    until("Solve", () -> solve().isEnabled());
    assertEquals(ACTION, edt(() -> solve().getClientProperty("studio.actionId")));
  }

  private void offerSolve() {
    ModuleContext module = view.extensionSession().loadedModules().getFirst().context();
    module.action(
        new Contributions.Action(
            "solve-a",
            "Solve a",
            "Propose the blocks of a.",
            Optional.empty(),
            Optional.empty(),
            Optional::empty,
            () -> module.jobs().start(Jobs.Request.forElement("link", "a"))));
    module.publishSolveStatus(
        Optional.of(
            new Contributions.SolveStatus(
                "a",
                Contributions.SolveStanding.NEEDS_SOLVE,
                Optional.of("solve-a"),
                Optional.empty(),
                Optional.empty())));
    module.refreshActionAvailability();
  }

  /// Has the engine report one error at the start of `file`.
  private void publish(String file, String code) throws Exception {
    var start = Map.of("line", 0, "character", 0);
    var finding =
        Map.of(
            "range",
            Map.of("start", start, "end", Map.of("line", 0, "character", 4)),
            "severity",
            1,
            "code",
            code,
            "message",
            "Refused.",
            "data",
            Map.of("cause", "cause"));
    engine
        .request(
            "test/publish",
            Map.of("uri", site.resolve(file).toUri().toString(), "diagnostics", List.of(finding)))
        .get(10, TimeUnit.SECONDS);
    until(code, () -> engine.diagnostics().stream().anyMatch(d -> d.code().equals(code)));
  }

  /// Waits for the window to have read the findings, and for what that queued.
  private void counted(String errors) throws Exception {
    until(errors, () -> engine.designCurrent() && counts().equals(errors));
    FakeDesignEngine.settle();
  }

  private String counts() {
    return named(view, "findingCounts") instanceof JLabel label ? label.getText() : "";
  }

  /// The run widget's button. Call it on the event thread.
  private JButton solve() {
    return (JButton) named(view, "workspaceSolve");
  }

  /// What the module notices on show say, or empty.
  private String notices() {
    var texts = new StringBuilder();
    collect(view, false, texts);
    return texts.toString();
  }

  private static void collect(Component root, boolean inNotice, StringBuilder texts) {
    if (!root.isVisible()) return;
    boolean notice = inNotice || "extensionSolveNotice".equals(root.getName());
    if (notice && root instanceof JTextComponent text) texts.append(text.getText()).append(' ');
    if (notice && root instanceof JLabel label) texts.append(label.getText()).append(' ');
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, notice, texts);
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () -> "Timed out waiting for " + what + ". Findings " + engine.diagnostics());
      Thread.sleep(10);
    }
  }
}
