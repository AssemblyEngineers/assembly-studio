package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.theme.Theme;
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
    view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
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
