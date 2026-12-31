package org.assemblyengine.studio;

import static org.assemblyengine.studio.WelcomeActionsTest.awaitOnEdt;
import static org.assemblyengine.studio.WelcomeActionsTest.button;
import static org.assemblyengine.studio.WelcomeActionsTest.dialogSaying;
import static org.assemblyengine.studio.WelcomeActionsTest.openWorkspace;
import static org.assemblyengine.studio.WelcomeActionsTest.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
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
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shell.NewWorldDialog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Run in the window VM with -PworldWindows. Use the pinned Engine for the refusal case and the
/// format 2 Engine for the remaining cases. All changes stay inside the test's own folder.
@Timeout(60)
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
    quit(screens, exited);
  }

  static void quit(Screens screens, CompletableFuture<Void> exited) throws Exception {
    // Cancel releases the review on its worker. Quit must wait for publication back on the EDT.
    awaitOnEdt(() -> {
      for (var window : Window.getWindows()) {
        if (!(window instanceof JDialog dialog) || !dialog.isShowing()) continue;
        var close = button(dialog, "dialogClose");
        if (close == null) close = button(dialog, "messageClose");
        if (close != null) close.doClick();
        else dialog.dispose();
        return false;
      }
      return !screens.quitBlockedByWork();
    });
    CompletableFuture.runAsync(screens::requestQuit, SwingUtilities::invokeLater)
        .get(15, TimeUnit.SECONDS);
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
    // The opening check temporarily blocks writes before the action's own refusal applies.
    awaitOnEdt(() ->
        "Studio can’t format an assembly in a world yet."
            .equals(first.unavailableReason("edit.format")));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("World", first.actionName(Actions.get("view.site")));
      assertEquals("Format assembly…", first.paletteActionName(Actions.get("edit.format")));
      assertEquals(
          "Studio can’t check formatting in a world yet.",
          first.unavailableReason("edit.check-format"));
      assertEquals(
          "Save assembly settings",
          first.actionName(Actions.get("inspector.saveRequiredSiteSettings")));
    });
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
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Site", legacy.actionName(Actions.get("view.site")));
      assertEquals("Format site…", legacy.paletteActionName(Actions.get("edit.format")));
    });
    preview(legacy, root, false);
    var reopened = workspace("file.convert-world");
    assertEquals(header, Files.readString(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve("world.ae")));
    preview(reopened, root, true);
    var converted =
        workspace(
            "file.undo-conversion",
            new Message("Convert site", root.toRealPath().toString(), "converted"),
            CONVERTED);
    assertFalse(Files.exists(root.resolve("site.ae")));
    assertTrue(Files.isRegularFile(root.resolve("bay/assembly.ae")));
    SwingUtilities.invokeLater(() -> converted.run("file.undo-conversion"));
    click(
        "Restore original files",
        "Undo conversion?",
        review -> checkReview(review, root, "undo-conversion"));
    workspace(
        "file.convert-world",
        new Message("Undo conversion", root.toRealPath().toString(), "restored"));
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
        confirm ? "Convert files" : "Cancel",
        "Convert site?",
        review -> {
          checkReview(review, root, "convert");
          assertTrue(Files.exists(root.resolve("site.ae")));
          assertFalse(Files.exists(root.resolve("world.ae")));
        });
  }

  private static void checkReview(JDialog dialog, Path root, String operation) {
    var details = text(dialog);
    assertTrue(details.contains(root.toString()), details);
    assertTrue(details.contains("Assembly bay"), details);
    var command =
        find(
                dialog,
                JTextComponent.class,
                field -> "worldConversionCommandPreview".equals(field.getName()))
            .getText();
    assertTrue(command.contains("\"world\"\n\"" + operation + "\""), command);
    assertTrue(command.matches("(?s).*\"--confirm\"\n\"sha256:[0-9a-f]{64}\".*"), command);
  }

  private record Message(String title, String heading, String firstLine) {
    static Message read(JDialog dialog) {
      var panel = (DialogScaffold) dialog.getContentPane();
      var intro = panel.introText();
      var firstLine = intro == null ? "" : intro.getText().lines().findFirst().orElse("");
      return new Message(dialog.getTitle(), panel.headingText(), firstLine);
    }
  }

  private static final Message CONVERTED =
      new Message(
          "Converted world",
          "Undo conversion ends at the first change, including a design edit. "
              + "Studio keeps the old site’s checkpoints and window settings for use after undo.",
          "");

  static void dismissConvertedWorld() throws Exception {
    awaitOnEdt(() -> {
      var dialog = dialogSaying(CONVERTED.heading());
      if (dialog == null) return false;
      assertEquals(CONVERTED, Message.read(dialog));
      assertTrue(DisplayWatchdog.visibleDialogTitles().contains(CONVERTED.title()));
      button(dialog, "messageClose").doClick();
      return true;
    });
  }

  private static WorkspaceView workspace(String action, Message... expected) throws Exception {
    var pending = new HashSet<>(List.of(expected));
    var messages = new StringBuilder();
    try {
      awaitOnEdt(() -> {
        boolean loading = false;
        for (var window : Window.getWindows()) {
          if (!(window instanceof JDialog dialog) || !dialog.isShowing()) continue;
          var title = heading(dialog);
          if (title.equals("Creating world") || title.equals("Studio is opening this folder.")) {
            loading = true;
            continue;
          }
          messages.append(dialog.getTitle()).append('\n').append(text(dialog).strip()).append('\n');
          var close = button(dialog, "messageClose");
          if (close == null || !pending.remove(Message.read(dialog)))
            throw new AssertionError("Unexpected dialog\n" + messages);
          close.doClick();
          return false;
        }
        return !loading && openWorkspace() != null;
      });
    } catch (AssertionError timeout) {
      throw new AssertionError(
          "Waiting for " + action + " and " + pending + "\n" + messages, timeout);
    }
    assertTrue(pending.isEmpty(), () -> "Missing " + pending + "\n" + messages);
    var view = (WorkspaceView) openWorkspace().getContentPane();
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(
        () -> assertTrue(view.siteActions().has(action), messages::toString));
    return view;
  }

  private static void click(String label, String heading, Consumer<JDialog> check)
      throws Exception {
    var target = new AtomicReference<JDialog>();
    awaitOnEdt(() -> {
      for (var window : Window.getWindows()) {
        if (!(window instanceof JDialog dialog) || !dialog.isShowing()) continue;
        var title = heading(dialog);
        if (heading.equals(title) || title.endsWith(" unavailable")) {
          target.set(dialog);
          return true;
        }
      }
      return false;
    });
    SwingUtilities.invokeAndWait(() -> {
      var dialog = target.get();
      assertEquals(heading, heading(dialog), text(dialog));
      var action = find(dialog, JButton.class, button -> label.equals(button.getText()));
      assertNotNull(action, () -> "Missing " + label + " in " + text(dialog));
      check.accept(dialog);
      action.doClick();
    });
  }

  private static String heading(JDialog dialog) {
    var title =
        find(dialog, JTextComponent.class, field -> "dialogHeading".equals(field.getName()));
    return title == null ? "" : title.getText();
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
