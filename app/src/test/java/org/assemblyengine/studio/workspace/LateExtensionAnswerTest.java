package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// An answer about extension permissions that arrives after its window closed changes nothing.
@Timeout(30)
class LateExtensionAnswerTest {
  private static final String UNREADABLE = "Studio couldn’t load saved extension permissions.";

  @TempDir Path temporary;
  private WorkspaceView view;

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void aFailedReadOfSavedPermissionsIsDroppedWhenTheWindowClosedFirst() throws Exception {
    view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    makeSavedPermissionsUnreadable();

    // While the window is open the failure is reported, which shows the read does fail.
    SwingUtilities.invokeAndWait(() -> view.run("extensions.manage"));
    awaitReported();
    edt(() -> {
      view.statusBar().clearProblem("extensions.manage");
      return null;
    });

    SwingUtilities.invokeAndWait(() -> {
      view.run("extensions.manage");
      view.dispose();
    });
    awaitAnswers();
    assertFalse(edt(() -> view.statusBar().message().contains(UNREADABLE)));
  }

  /// Puts a file where the saved decisions folder is, so listing it fails.
  private void makeSavedPermissionsUnreadable() throws Exception {
    var decisions = temporary.resolve("state/extension-consent");
    try (var files = Files.walk(decisions)) {
      for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
    Files.writeString(decisions, "not a folder\n");
  }

  private void awaitReported() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(() -> view.statusBar().message().contains(UNREADABLE))) {
      assertTrue(System.nanoTime() < deadline, "The failed read was never reported");
      Thread.sleep(20);
    }
  }

  /// Waits for the read to finish and for its answer, posted to the event thread, to run.
  private static void awaitAnswers() throws Exception {
    assertTrue(ForkJoinPool.commonPool().awaitQuiescence(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
  }
}
