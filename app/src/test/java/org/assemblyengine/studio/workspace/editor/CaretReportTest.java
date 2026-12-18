package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the status line and the Inspector learn from the caret. A reload replaces the text under
/// the caret, which moves it, but that is no navigation.
class CaretReportTest {
  private static final Path FILE = Path.of("first.ae");
  private static final String BEFORE = "# one\n# two\n# three\n";
  private static final String ON_DISK = "# zero\n# one\n# two\n# three\n";

  @TempDir Path root;

  private EditorPanel panel;

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void aReloadPublishesNoElementAndACaretMoveDoes() throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    Files.writeString(root.resolve(FILE), BEFORE);
    var operations = new SessionOperations();
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              DemoSite.openLocal(root),
              ignored -> {},
              ignored -> null,
              operations,
              new UnavailableLanguageServer());
        });
    var opened = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> panel.openForDrawing(FILE, () -> opened.complete(null)));
    opened.get(5, TimeUnit.SECONDS);
    var elements = new ArrayList<EditorPanel.CaretSelection>();
    var positions = new ArrayList<String>();
    edt(() -> {
      panel.onElementAtCaret(() -> 0, (name, source) -> elements.add(source));
      panel.reportCaretPositionTo(positions::add);
      panel.selectedEditor().area().setCaretPosition(BEFORE.indexOf("# three"));
      return null;
    });
    assertEquals(List.of(EditorPanel.CaretSelection.FOLLOW), elements, "a caret move publishes");
    assertEquals("Line 3, column 1", positions.getLast());

    Files.writeString(root.resolve(FILE), ON_DISK);
    elements.clear();
    positions.clear();
    var reloaded = new CompletableFuture<EditorPanel.SaveOutcome>();
    edt(() -> {
      panel.reloadCurrent(reloaded::complete);
      return null;
    });
    var outcome = reloaded.get(5, TimeUnit.SECONDS);
    assertEquals(StudioDocument.SaveResult.SAVED, outcome.result(), outcome::toString);
    edt(() -> {
      assertEquals(ON_DISK, panel.currentText());
      return null;
    });
    assertEquals(List.of(), elements, "a reload is no navigation");
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
