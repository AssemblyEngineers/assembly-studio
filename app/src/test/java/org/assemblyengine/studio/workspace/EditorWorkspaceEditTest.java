package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorWorkspaceEditTest {
  @TempDir Path directory;

  private static WorkspaceEdit.TextEdit replace(int line, int from, int to, String text) {
    return new WorkspaceEdit.TextEdit(
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(line, from), new WorkspaceEdit.Position(line, to)),
        text);
  }

  @Test
  void anOpenTabAndAClosedFileChangeTogetherAndOneUndoRevertsBoth() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    var root = directory.toRealPath();
    Files.writeString(root.resolve("site.ae"), "alpha beta\n");
    Files.writeString(root.resolve("other.ae"), "other\n");
    var versions = new AtomicReference<>(Map.of("site.ae", 3));
    var fallback = new UnavailableLanguageServer();
    LanguageServer server =
        (LanguageServer)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("fileVersions")
                        ? versions.get()
                        : method.invoke(fallback, args));
    var ref = new AtomicReference<EditorPanel>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new EditorPanel(
              DemoSite.openLocal(root),
              ignored -> {},
              ignored -> null,
              new SessionOperations(),
              server);
      ref.set(panel);
      panel.onStateChanged(() -> {
        if (panel.currentFile() != null && !panel.isBusy()) opened.countDown();
      });
      panel.open(Path.of("site.ae"));
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    var panel = ref.get();
    var area = find(panel, RSyntaxTextArea.class);
    assertNotNull(area);

    WorkspaceEdit edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.FileEdit(
                    root.resolve("site.ae").toUri().toString(),
                    3L,
                    List.of(replace(0, 6, 10, "BETA"))),
                new WorkspaceEdit.FileEdit(
                    root.resolve("other.ae").toUri().toString(),
                    null,
                    List.of(replace(0, 0, 5, "OTHER")))));

    var stale = new AtomicReference<WorkspaceEditApplier.Outcome>();
    var staleDone = new CountDownLatch(1);
    versions.set(Map.of("site.ae", 4));
    SwingUtilities.invokeAndWait(() ->
        panel.applyWorkspaceEdit(
            edit,
            outcome -> {
              stale.set(outcome);
              staleDone.countDown();
            }));
    assertTrue(staleDone.await(5, TimeUnit.SECONDS));
    assertInstanceOf(WorkspaceEditApplier.Refused.class, stale.get());
    assertEquals("other\n", Files.readString(root.resolve("other.ae")));
    assertEquals("alpha beta\n", textOf(area));

    var applied = new AtomicReference<WorkspaceEditApplier.Outcome>();
    var done = new CountDownLatch(1);
    versions.set(Map.of("site.ae", 3));
    SwingUtilities.invokeAndWait(() -> EditorCompositionTest.composeAt(panel.selectedEditor(), 6));
    SwingUtilities.invokeAndWait(() ->
        panel.applyPrintedEdit(
            edit,
            "Change value",
            outcome -> {
              applied.set(outcome);
              done.countDown();
            }));
    assertTrue(done.await(5, TimeUnit.SECONDS));
    var result = assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get());
    assertEquals("alpha BETA\n", textOf(area));
    assertEquals("OTHER\n", Files.readString(root.resolve("other.ae")));
    assertEquals("alpha beta\n", Files.readString(root.resolve("site.ae")), "the tab is unsaved");

    assertTrue(result.undo().isEmpty());
    assertEquals("alpha beta\n", textOf(area));
    assertEquals("other\n", Files.readString(root.resolve("other.ae")));

    assertTrue(result.redo().isEmpty());
    assertEquals("alpha BETA\n", textOf(area));
    assertEquals("OTHER\n", Files.readString(root.resolve("other.ae")));
  }

  private static String textOf(RSyntaxTextArea area) throws Exception {
    var text = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> text.set(area.getText()));
    return text.get();
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
