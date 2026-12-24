package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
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
      // Alt and Down, on the field.
      SwingUtilities.invokeLater(() -> {
        var field = (JTextField) named(view, "field-kit");
        field
            .getActionMap()
            .get("chooseDataFile")
            .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, ""));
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

      var written = "test_deck yard_deck {\n  kit = \"kits/yard.aekit\"\n}\n";
      // An Inspector edit is in the design's open text, as a typed one is, until it is saved.
      until("the design to take the path", () -> written.equals(text(open)));
      until("the kit's name", () -> note(view).equals("Kit yard"));

      edt(() -> {
        ((AbstractButton) named(view, "open-field-kit")).doClick(0);
        return null;
      });
      until(
          "the kit editor on the file",
          () ->
              view.extensionPanes().panes().stream()
                  .anyMatch(pane -> pane.title().equals("Kit yard.aekit")));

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
    var described = control == null ? null : control.input().getAccessibleContext();
    if (described == null || described.getAccessibleDescription() == null) return "";
    var text = described.getAccessibleDescription();
    for (var note : new String[] {"Default kit plain", "Kit yard"})
      if (text.endsWith(note)) return note;
    return text;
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
