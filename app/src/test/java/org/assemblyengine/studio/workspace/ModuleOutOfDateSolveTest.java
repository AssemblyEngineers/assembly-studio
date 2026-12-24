package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The test extension's toolbar item starts Studio's solve of everything out of date, through the
/// same preview as Studio's own command.
class ModuleOutOfDateSolveTest {
  @TempDir Path temporary;
  private WorkspaceView view;
  private final AtomicInteger runs = new AtomicInteger();

  @AfterEach
  void dispose() throws Exception {
    if (view != null)
      edt(() -> {
        view.dispose();
        return null;
      });
  }

  // Plants: a module start that runs without the preview, or one that skips the window's reasons.
  @Test
  void theToolbarItemShowsTheCommandAndOnlyEnterRunsIt() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = open.view();
    var refusal =
        edt(() ->
            assertThrows(
                RuntimeException.class,
                () ->
                    view.extensionSession()
                        .loadedModules()
                        .getFirst()
                        .context()
                        .jobs()
                        .solveOutOfDate()));
    assertEquals("The engine is not ready.", refusal.getMessage());

    ScriptedSolveEngine.connect(open.site().lsp(), open.site().root(), temporary);
    edt(() -> {
      var review = proposals(view.proposals());
      review.noticeForTest(text -> {});
      review.confirmationForTest((plan, unsaved) -> true);
      review.staleSolveForTest(invocation -> {
        runs.incrementAndGet();
        return nothingPending();
      });
      return null;
    });
    until(() -> view.unavailableReason("solve.out-of-date") == null);

    click();
    until(() -> SolvePreviewSteps.showing(view).isPresent());
    assertEquals(
        "ae --json solve --stale",
        edt(() -> SolvePreviewSteps.command(SolvePreviewSteps.showing(view).orElseThrow())));
    SolvePreviewSteps.close(view);
    assertTrue(edt(() -> SolvePreviewSteps.showing(view).isEmpty()));
    assertEquals(0, runs.get());

    click();
    SolvePreviewSteps.start(view);
    until(() -> runs.get() == 1 && !proposals(view.proposals()).busy());

    edt(() -> {
      view.run("app.skip-solve-preview");
      return null;
    });
    click();
    assertTrue(edt(() -> SolvePreviewSteps.showing(view).isEmpty()));
    until(() -> runs.get() == 2);
  }

  // Plant: the notice that asks for the waiting solve to be answered stays once none waits, or a
  // newer notice is taken down with it.
  @Test
  void theNoticeToAnswerTheWaitingSolveLeavesWithThePreview() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = open.view();
    ScriptedSolveEngine.connect(open.site().lsp(), open.site().root(), temporary);
    edt(() -> {
      var review = proposals(view.proposals());
      review.noticeForTest(text -> {});
      review.confirmationForTest((plan, unsaved) -> true);
      review.staleSolveForTest(invocation -> nothingPending());
      return null;
    });
    until(() -> view.unavailableReason("solve.out-of-date") == null);

    for (boolean replaced : new boolean[] {false, true}) {
      click();
      until(() -> SolvePreviewSteps.showing(view).isPresent());
      edt(() -> {
        var refusal = assertThrows(RuntimeException.class, () -> startModuleSolve());
        assertEquals(SolveCommands.WAITING, refusal.getMessage());
        return null;
      });
      until(() -> notices().contains(SolveCommands.WAITING));
      if (replaced) {
        ((LanguageServerSession) open.site().lsp()).disconnect();
        edt(() -> assertThrows(RuntimeException.class, () -> startModuleSolve()));
        until(() -> notices().contains(EngineReadiness.NOT_RUNNING));
      }
      SolvePreviewSteps.close(view);
      var after = edt(this::notices);
      assertFalse(after.contains(SolveCommands.WAITING), after.toString());
      assertEquals(replaced, after.contains(EngineReadiness.NOT_RUNNING), after.toString());
    }
  }

  // Plant: the card reads the engine only as it opens, and goes on offering a solve it can't run.
  @Test
  void theCardFollowsTheEngine() throws Exception {
    var open = connected();
    click();
    until(() -> SolvePreviewSteps.showing(view).isPresent());
    assertEquals("", edt(this::cardReason));
    ((LanguageServerSession) open.site().lsp()).disconnect();
    until(() -> cardReason().equals("The engine isn’t connected."));
  }

  // Plant: a refusal takes the running solve's notice, and leaves with the preview.
  @Test
  void aRunningSolveKeepsItsNoticeWhileAnotherSolveWaits() throws Exception {
    connected();
    edt(() ->
        view.extensionSession()
            .loadedModules()
            .getFirst()
            .context()
            .jobs()
            .start(
                new Jobs.Request(
                    "link", Map.of("path", "piece.ae", "line", "0", "character", "0"))));
    SolvePreviewSteps.start(view);
    // The scripted engine takes the job and never ends it.
    until(() -> notices().contains("Solving"));

    edt(() -> {
      view.run("solve.out-of-date");
      return null;
    });
    until(() -> SolvePreviewSteps.showing(view).isPresent());
    var refusal =
        edt(() ->
            assertThrows(
                RuntimeException.class,
                () ->
                    view.extensionSession()
                        .loadedModules()
                        .getFirst()
                        .context()
                        .jobs()
                        .solveOutOfDate()));
    assertEquals(SolveCommands.WAITING, refusal.getMessage());
    var waiting = edt(this::notices);
    assertTrue(waiting.contains("Solving"), waiting);
    edt(() -> assertThrows(RuntimeException.class, this::startModuleSolve));
    var asked = edt(this::notices);
    assertTrue(asked.contains("Solving"), asked);
    assertEquals(
        "An extension already has a solve in progress for this site.",
        edt(() -> view.statusBar().message()));
    // A survey is a module job too.
    var survey = edt(() -> assertThrows(RuntimeException.class, this::startModuleSurvey));
    assertEquals(
        "An extension already has a solve in progress for this site.", survey.getMessage());
    SolvePreviewSteps.close(view);
    var after = edt(this::notices);
    assertTrue(after.contains("Solving"), after);
  }

  private void startModuleSurvey() {
    var request =
        new Jobs.SurveyRequest("copy_style", Jobs.SurveyArea.DRAWN_BOX, Map.of(), "surveyed.ae");
    view.extensionSession().loadedModules().getFirst().context().jobs().startSurvey(request);
  }

  /// A window on the scripted engine, with the solve of everything out of date on offer.
  private ExtensionUiFixture.Open connected() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    view = open.view();
    ScriptedSolveEngine.connect(open.site().lsp(), open.site().root(), temporary);
    edt(() -> {
      var review = proposals(view.proposals());
      review.noticeForTest(text -> {});
      review.confirmationForTest((plan, unsaved) -> true);
      review.staleSolveForTest(invocation -> nothingPending());
      return null;
    });
    until(() -> view.unavailableReason("solve.out-of-date") == null);
    return open;
  }

  private String cardReason() {
    var card = SolvePreviewSteps.showing(view).orElseThrow();
    return ((JTextComponent) SolvePreviewSteps.find(card, "solvePreviewReason")).getText();
  }

  private Jobs.OwnedJob startModuleSolve() {
    return view.extensionSession()
        .loadedModules()
        .getFirst()
        .context()
        .jobs()
        .start(Jobs.Request.forElement("link", "a"));
  }

  /// What the module notices on show say, or empty.
  private String notices() {
    var texts = new StringBuilder();
    collect(view, texts);
    return texts.toString();
  }

  private static void collect(Component root, StringBuilder texts) {
    if (!root.isVisible()) return;
    if ("extensionSolveNotice".equals(root.getName())) text(root, texts);
    else if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, texts);
  }

  private static void text(Component root, StringBuilder texts) {
    if (root instanceof JTextComponent text) texts.append(text.getText()).append(' ');
    if (root instanceof JLabel label) texts.append(label.getText()).append(' ');
    if (root instanceof Container container)
      for (var child : container.getComponents()) text(child, texts);
  }

  private void click() throws Exception {
    edt(() -> {
      var button =
          ExtensionUiFixture.named(
              view.workspaceToolbar().previewTools(),
              "extension-action-"
                  + ExtensionPresentation.actionId("fixture.test", "solve-out-of-date"));
      assertNotNull(button);
      ((AbstractButton) button).doClick();
      return null;
    });
  }

  private static StaleSolveEvents.Outcome nothingPending() {
    try (InputStream in =
        ModuleOutOfDateSolveTest.class.getResourceAsStream(
            "/contracts/solve-stale/nothing-pending.jsonl")) {
      return StaleSolveEvents.parse(
          new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8), 0);
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private void until(java.util.concurrent.Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition)) {
      assertTrue(System.nanoTime() < deadline, "Timed out waiting for the window.");
      Thread.sleep(10);
    }
  }
}
