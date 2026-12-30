package org.assemblyengine.studio;

import static org.assemblyengine.studio.WelcomeActionsTest.awaitOnEdt;
import static org.assemblyengine.studio.WelcomeActionsTest.button;
import static org.assemblyengine.studio.WelcomeActionsTest.dialogSaying;
import static org.assemblyengine.studio.WelcomeActionsTest.openWorkspace;
import static org.assemblyengine.studio.WelcomeActionsTest.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.NewWorldDialog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Run in the window VM with -PworldWindows. Use the pinned Engine for the refusal case and the
/// format 2 Engine for the remaining cases. All changes stay inside the test's own folder.
final class WorldWindowTest {
  @TempDir Path temp;
  private final CompletableFuture<Void> exited = new CompletableFuture<>();
  private Screens screens;

  private void start(StudioPreferences preferences) throws Exception {
    screens = new Screens(TestEngine.projectRoot(), preferences, () -> exited.complete(null));
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @AfterEach
  void close() throws Exception {
    if (screens == null) return;
    SwingUtilities.invokeAndWait(() -> {
      for (var window : Window.getWindows())
        if (window instanceof JDialog dialog && dialog.isShowing()) dialog.dispose();
      screens.requestQuit();
    });
    exited.get(15, TimeUnit.SECONDS);
  }

  @Test
  void oldEngineRefusesOpenAndCreation() throws Exception {
    var folder = ConvertedWorld.convert(temp.toRealPath().resolve("original"));
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    preferences.setEnginePath(TestEngine.runtime().resolve("ae"));
    start(preferences);
    SwingUtilities.invokeAndWait(() -> screens.openWorkspace(folder, null));
    dismissProblem();
    assertEquals("world hall {\n  language = 1\n}\n", Files.readString(folder.resolve("world.ae")));
    assertFalse(Files.exists(folder.resolve(".ae-world")));
    create();
    dismissProblem();
    assertFalse(Files.exists(temp.resolve("hall")));
  }

  private void dismissProblem() throws Exception {
    awaitOnEdt(() -> dialogSaying("world format 2") != null);
    SwingUtilities.invokeAndWait(() -> {
      assertNull(openWorkspace());
      button(dialogSaying("world format 2"), "dialogClose").doClick();
    });
  }

  @Test
  void createAndOpenWorld() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("preferences.properties"));
    preferences.setEnginePath(TestEngine.runtime().resolve("ae"));
    start(preferences);
    var root = create();
    var first = workspace("file.undo-conversion");
    assertTrue(Files.isRegularFile(root.resolve("world.ae")));
    assertTrue(Files.isRegularFile(root.resolve("bay/assembly.ae")));
    assertTrue(Files.isRegularFile(root.resolve(".ae-world/format.json")));
    assertFalse(Files.exists(root.resolve("site.ae")));
    var welcome = new AtomicReference<JFrame>();
    SwingUtilities.invokeAndWait(() -> {
      welcome.set(screens.welcome());
      welcome.get().setVisible(true);
      screens.openWorkspace(root.resolve("bay"), welcome.get());
    });
    awaitOnEdt(() -> !welcome.get().isDisplayable());
    SwingUtilities.invokeAndWait(() -> assertEquals(first, openWorkspace().getContentPane()));
  }

  private Path create() throws Exception {
    var parent = temp.toRealPath();
    var root = parent.resolve("hall");
    var menu = new AtomicReference<JMenuItem>();
    SwingUtilities.invokeAndWait(() -> {
      var welcome = screens.welcome(owner -> Optional.of(parent));
      welcome.setVisible(true);
      var item =
          find(
              welcome.getJMenuBar(),
              JMenuItem.class,
              candidate ->
                  NewWorldDialog.ID.equals(candidate.getClientProperty("studio.actionId")));
      menu.set(item);
    });
    awaitOnEdt(() -> {
      var popup = (JPopupMenu) menu.get().getParent();
      var file = (JMenu) popup.getInvoker();
      file.setSelected(true);
      file.setSelected(false);
      return menu.get().isEnabled();
    });
    SwingUtilities.invokeLater(() -> menu.get().doClick());
    click(
        "Review files",
        "Name the world and its assembly",
        form -> {
          field(form, "Folder name").setText("hall");
          field(form, "World name").setText("hall");
          field(form, "Assembly name").setText("bay");
        });
    click(
        "Create world",
        "Create this world?",
        review -> {
          assertFalse(Files.exists(root));
          var files = text(review);
          for (var path : new String[] {".ae-world/format.json", "bay/assembly.ae", "world.ae"})
            assertTrue(files.contains(root.resolve(path).toString()), files);
        });
    return root;
  }

  @Test
  void previewCancelConfirmAndRestore() throws Exception {
    var fixture = EarthworksSite.copyRequiredTo(temp.resolve("site"));
    var root = fixture.site();
    var header = Files.readString(root.resolve("site.ae"));
    start(fixture.preferences(temp.resolve("state")));
    SwingUtilities.invokeAndWait(() -> screens.openWorkspace(root, null));
    var legacy = workspace("file.convert-world");
    preview(legacy, root, false);
    var reopened = workspace("file.convert-world");
    assertEquals(header, Files.readString(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve("world.ae")));
    preview(reopened, root, true);
    var converted = workspace("file.undo-conversion");
    assertFalse(Files.exists(root.resolve("site.ae")));
    assertTrue(Files.isRegularFile(root.resolve("bay/assembly.ae")));
    SwingUtilities.invokeLater(() -> converted.run("file.undo-conversion"));
    click(
        "Restore original files",
        "Undo conversion?",
        review -> checkReview(review, root, "undo-conversion"));
    workspace("file.convert-world");
    assertEquals(header, Files.readString(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve("world.ae")));
  }

  private void preview(WorkspaceView view, Path root, boolean confirm) throws Exception {
    SwingUtilities.invokeLater(() -> view.run("file.convert-world"));
    click(
        "Preview conversion",
        "Choose an assembly name",
        form -> field(form, "Assembly name").setText("bay"));
    click(
        "Convert files",
        "Convert site?",
        review -> {
          checkReview(review, root, "convert");
          assertTrue(Files.exists(root.resolve("site.ae")));
          assertFalse(Files.exists(root.resolve("world.ae")));
          if (!confirm) button(review, "dialogClose").doClick();
        });
  }

  private static void checkReview(JDialog dialog, Path root, String operation) {
    var details = text(dialog);
    assertTrue(details.contains(root.toString()), details);
    assertTrue(details.contains("Assembly bay"), details);
    assertTrue(details.contains("world " + operation), details);
    assertTrue(details.contains("--confirm"), details);
    assertTrue(details.contains("sha256:"), details);
  }

  private static WorkspaceView workspace(String action) throws Exception {
    awaitOnEdt(() -> {
      for (var window : Window.getWindows()) {
        if (window instanceof JDialog dialog && dialog.isShowing()) {
          var close = button(dialog, "messageClose");
          if (close != null) close.doClick();
          return false;
        }
      }
      return openWorkspace() != null;
    });
    var view = (WorkspaceView) openWorkspace().getContentPane();
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> assertTrue(view.siteActions().has(action)));
    return view;
  }

  private static void click(String label, String heading, Consumer<JDialog> check)
      throws Exception {
    var target = new AtomicReference<JButton>();
    awaitOnEdt(() -> {
      for (var window : Window.getWindows()) {
        if (!(window instanceof JDialog dialog) || !dialog.isShowing()) continue;
        var action = find(dialog, JButton.class, button -> label.equals(button.getText()));
        if (action != null) {
          target.set(action);
          return true;
        }
      }
      return false;
    });
    SwingUtilities.invokeAndWait(() -> {
      var action = target.get();
      var dialog = (JDialog) SwingUtilities.getWindowAncestor(action);
      var title =
          find(dialog, JTextComponent.class, field -> "dialogHeading".equals(field.getName()));
      assertEquals(heading, title.getText());
      check.accept(dialog);
      if (dialog.isShowing()) action.doClick();
    });
  }

  private static JTextField field(JDialog dialog, String name) {
    return find(
        dialog,
        JTextField.class,
        field -> name.equals(field.getAccessibleContext().getAccessibleName()));
  }

  private static <T extends Component> T find(Container root, Class<T> type, Predicate<T> matches) {
    var pending = new ArrayDeque<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var component = pending.removeFirst();
      if (type.isInstance(component) && matches.test(type.cast(component)))
        return type.cast(component);
      if (component instanceof JMenu menu)
        for (var child : menu.getMenuComponents()) pending.addLast(child);
      else if (component instanceof Container parent)
        for (var child : parent.getComponents()) pending.addLast(child);
    }
    return null;
  }
}
