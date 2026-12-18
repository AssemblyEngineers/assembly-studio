package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The warning above the tabs after a block move stopped partway, and its Dismiss button.
class MoveNoticeTest {
  private static final String WORDS = "a.ae was saved, b.ae was not.";

  @TempDir Path root;

  private EditorPanel panel;

  @AfterEach
  void close() throws Exception {
    if (panel != null) SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void dismissWithNoActionsBoundClearsTheNotice() throws Exception {
    open();
    edt(() -> {
      panel.moveStopped(WORDS);
      assertEquals(Optional.of(WORDS), panel.moveNotice());
      var banner = named(panel, "editorMoveStopped");
      assertNotNull(banner, "the notice is shown by name");
      var dismiss = dismiss(banner);
      assertEquals(EditorPanel.DISMISS_MOVE_NOTICE, dismiss.getClientProperty("studio.actionId"));
      dismiss.doClick(0);
      assertEquals(Optional.empty(), panel.moveNotice());
      assertNull(named(panel, "editorMoveStopped"));
      return null;
    });
  }

  @Test
  void dismissWithActionsBoundDispatchesTheDismissCommand() throws Exception {
    open();
    var ran = new ArrayList<String>();
    edt(() -> {
      panel.bindActions(
          new ActionContext() {
            @Override
            public void run(String id) {
              ran.add(id);
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}
          });
      panel.moveStopped(WORDS);
      dismiss(named(panel, "editorMoveStopped")).doClick(0);
      // The command owns the dismissal, so the notice stays until it runs.
      assertEquals(List.of("file.dismiss-move-notice"), ran);
      assertEquals(Optional.of(WORDS), panel.moveNotice());
      panel.dismissMoveNotice();
      assertNull(named(panel, "editorMoveStopped"));
      return null;
    });
  }

  private void open() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site sample {}\n");
    var site = DemoSite.openLocal(root);
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new EditorPanel(
              site,
              ignored -> {},
              ignored -> null,
              new SessionOperations(),
              new UnavailableLanguageServer());
        });
  }

  private static AbstractButton dismiss(Component banner) {
    var buttons = new ArrayList<AbstractButton>();
    collect(banner, buttons);
    return buttons.stream()
        .filter(button -> "Dismiss".equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  private static void collect(Component component, List<AbstractButton> buttons) {
    if (component instanceof AbstractButton button) buttons.add(button);
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, buttons);
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T edt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
