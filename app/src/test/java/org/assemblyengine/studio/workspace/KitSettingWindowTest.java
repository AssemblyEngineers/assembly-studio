package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.DataFileField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A kit setting of the test extension in the window, against the engine Studio is pinned to.
class KitSettingWindowTest {
  private static final Path DESIGN = Path.of("deck.ae");
  private static final String YARD =
      """
      kit yard {
        version = 1
        roles = { stone = "minecraft:stone" }
        legend = { s = stone }
      }

      section low {
        bay = 1
        at = [0, 0]
        rows = [ "sss" ]
      }
      """;

  @TempDir Path temporary;

  // Plant: a choice that writes nothing, writes the path unquoted or has no way from the keyboard,
  // or an Open that leaves the kit as text.
  @Test
  void aKitChosenFromTheListIsWrittenAndOpensInTheKitEditor() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var ae = LinkSite.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var open = open(ae);
    var view = open.view();
    var frame = show(view);
    try {
      edt(() -> {
        view.dockHost().showPane("inspector");
        return null;
      });
      until(
          "the deck's kit setting",
          () -> {
            view.reveal("yard_deck");
            return named(view, "field-kit") != null;
          });
      until("the default kit", () -> note(view).equals("Default kit plain"));

      // The form is rebuilt as replies arrive, so the keys are asked for until they stay.
      until(
          "the keys on the setting",
          () -> {
            var field = (JTextField) named(view, "field-kit");
            if (!field.isFocusOwner()) field.requestFocusInWindow();
            return field.isFocusOwner();
          });
      chooseYardFromTheList(view);
      var written = "test_deck yard_deck {\n  kit = \"kits/yard.aekit\"\n}\n";
      // An Inspector edit is in the design's open text, as a typed one is, until it is saved.
      until("the design to take the path", () -> written.equals(text(open)));
      until("the kit's name", () -> note(view).equals("Kit yard"));

      edt(() -> {
        ((AbstractButton) named(view, "open-field-kit")).doClick(0);
        return null;
      });
      until("the kit editor on the file", () -> paneOpen(view, "Kit yard.aekit"));
      changeTheSavedPathAndUndo(open, written);
      typeWhatBrowseWouldRefuse(open, written);

      // One undo takes the choice back, as it does a typed value.
      edt(() -> {
        view.run("edit.undo");
        return null;
      });
      until("the choice to be undone", () -> !text(open).contains("kit ="));
    } finally {
      SwingUtilities.invokeAndWait(frame::dispose);
    }
  }

  private static void chooseYardFromTheList(WorkspaceView view) throws Exception {
    // The keys themselves, so another binding of Alt and Down would be noticed.
    SwingUtilities.invokeLater(() -> {
      var field = (JTextField) named(view, "field-kit");
      field.dispatchEvent(
          new KeyEvent(
              field,
              KeyEvent.KEY_PRESSED,
              System.currentTimeMillis(),
              InputEvent.ALT_DOWN_MASK,
              KeyEvent.VK_DOWN,
              KeyEvent.CHAR_UNDEFINED));
    });
    until("the kits and their names", () -> rows() == 3 && listed("yard"));
    // The row in hand is the file the setting names, here the default, and not Browse.
    until("the default's row", () -> selected().contains("fixture.test:kits/plain.aekit"));
    edt(() -> {
      var search = (JTextField) named(list(), "dataFileSearch");
      search.setText("yard");
      search
          .getActionMap()
          .get("choose")
          .actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, ""));
      return null;
    });
  }

  /// The line and Open are the new file's, and after an undo the old one's again.
  private static void changeTheSavedPathAndUndo(ExtensionUiFixture.Open open, String written)
      throws Exception {
    var view = open.view();
    typeAndWait(open, "kits/other.aekit");
    until("the new kit's name", () -> note(view).equals("Kit other"));
    edt(() -> {
      ((AbstractButton) named(view, "open-field-kit")).doClick(0);
      return null;
    });
    until("the kit editor on the new file", () -> paneOpen(view, "Kit other.aekit"));
    edt(() -> {
      view.run("edit.undo");
      return null;
    });
    until("the old path back", () -> written.equals(text(open)));
    until("the old kit's name", () -> note(view).equals("Kit yard"));
  }

  /// The design is left alone, and the form stays editable.
  private static void typeWhatBrowseWouldRefuse(ExtensionUiFixture.Open open, String written)
      throws Exception {
    var view = open.view();
    var refused =
        Map.of(
            "tables/rows.csv",
            "A kit setting takes only a .aekit file.",
            "kits/gone.aekit",
            "No file at this path.");
    for (var entry : refused.entrySet()) {
      type(view, entry.getKey());
      until(entry.getValue(), () -> note(view).equals(entry.getValue()));
      edt(() -> {
        var field = (JTextField) named(view, "field-kit");
        assertEquals(entry.getKey(), field.getText());
        assertTrue(field.isEditable());
        assertEquals(written, text(open));
        return null;
      });
    }
  }

  private static String text(ExtensionUiFixture.Open open) {
    return open.site().lsp().buffer(DESIGN).orElse("");
  }

  private ExtensionUiFixture.Open open(Path ae) throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("yard.aekit"), YARD);
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("other.aekit"),
        YARD.replace("kit yard", "kit other"));
    Files.writeString(
        Files.createDirectories(site.resolve("data/tables")).resolve("rows.csv"), "a\n");
    Files.writeString(site.resolve(DESIGN), "test_deck yard_deck {\n}\n");
    var state = temporary.resolve("state");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setEnginePath(ae);
    ExtensionUiFixture.rememberConsent(site, state);
    return ExtensionUiFixture.openSite(site, preferences, Theme.DARK, ae, new StandIns());
  }

  private static JFrame show(WorkspaceView view) throws Exception {
    return edt(() -> {
      var window = new JFrame("Kit setting");
      window.setContentPane(view);
      window.setSize(1440, 900);
      window.setVisible(true);
      window.toFront();
      return window;
    });
  }

  /// What the setting says of its kit, or an empty string.
  private static String note(WorkspaceView view) {
    var control = (DataFileField) named(view, "file-field-kit");
    return control == null ? "" : line(control);
  }

  private static String line(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof Prose prose) return prose.getParent().isVisible() ? prose.getText() : "";
      if (child instanceof Container nested) {
        var found = line(nested);
        if (!found.isEmpty()) return found;
      }
    }
    return "";
  }

  private static void type(WorkspaceView view, String path) throws Exception {
    edt(() -> {
      var field = (JTextField) named(view, "field-kit");
      field.setText(path);
      field.postActionEvent();
      return null;
    });
  }

  /// Types `path` and waits for the design to take it. Opening a kit makes the Engine check the
  /// design again, and an edit offered meanwhile is turned down with the text left in the field.
  /// Enter is pressed again for that answer, and any other answer fails the test.
  private static void typeAndWait(ExtensionUiFixture.Open open, String path) throws Exception {
    var view = open.view();
    type(view, path);
    until(
        "the design to take " + path,
        () -> {
          if (text(open).contains(path)) return true;
          var answer = answer(view);
          if (!answer.isEmpty()) {
            assertEquals("Kit wasn’t updated because the design changed.", answer);
            var field = (JTextField) named(view, "field-kit");
            assertEquals(path, field.getText(), "the typed text stays after that answer");
            field.postActionEvent();
          }
          return false;
        });
  }

  /// What the Inspector says of an edit it turned down, or an empty string.
  private static String answer(Component component) {
    if (component.getClass().getSimpleName().equals("EditNotice"))
      return named(component, "designMessageText") instanceof Prose message
          ? message.getText()
          : "";
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = answer(child);
        if (!found.isEmpty()) return found;
      }
    return "";
  }

  /// The title also says how many elements use the kit, once the engine has counted them.
  private static boolean paneOpen(WorkspaceView view, String title) {
    return view.extensionPanes().panes().stream()
        .map(pane -> pane.title())
        .anyMatch(found -> found.equals(title) || found.equals(title + " · 1 element"));
  }

  private static JDialog list() {
    for (var window : Window.getWindows())
      if (window instanceof JDialog dialog
          && dialog.isShowing()
          && named(dialog.getContentPane(), "dataFileList") != null) return dialog;
    return null;
  }

  private static int rows() {
    var list = list();
    return list == null ? 0 : ((JList<?>) named(list, "dataFileList")).getModel().getSize() - 1;
  }

  private static String selected() {
    var row = ((JList<?>) named(list(), "dataFileList")).getSelectedValue();
    return row == null ? "" : row.toString();
  }

  private static boolean listed(String name) {
    var list = (JList<?>) named(list(), "dataFileList");
    for (int index = 0; index < list.getModel().getSize(); index++)
      if (list.getModel().getElementAt(index).toString().contains(name + "]")) return true;
    return false;
  }

  private static void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!edt(condition)) {
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
      Thread.sleep(50);
    }
  }
}
