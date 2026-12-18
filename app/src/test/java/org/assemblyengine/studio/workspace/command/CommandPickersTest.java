package org.assemblyengine.studio.workspace.command;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FormLayout;
import org.junit.jupiter.api.Test;

class CommandPickersTest {
  @Test
  void fileChoiceExposesOnlyTheLabelAndChooseAction() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new JTextField();
      field.setName("archive");
      var row = CommandPickers.fileField(field, "Asset archive");
      var form = FormLayout.form().field("Asset archive", row);
      var slot = (FormLayout.Slot) row.field();
      var display = (JLabel) slot.content();
      var label = display.getAccessibleContext();
      assertSame(display, form.labelAt(0, 0).getLabelFor());
      assertEquals(1, slot.getAccessibleContext().getAccessibleChildrenCount());
      assertSame(display, slot.getAccessibleContext().getAccessibleChild(0));
      assertNull(label.getAccessibleEditableText());
      assertNull(label.getAccessibleText());
      assertEquals(AccessibleRole.LABEL, label.getAccessibleRole());
      assertFalse(display.isFocusable());
      assertFalse(field.isVisible());
      assertEquals("No file chosen", display.getText());
      assertFalse(
          SwingUtilities.processKeyBindings(
              new KeyEvent(display, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, 'a')));
      assertEquals("", field.getText());
      assertEquals("Asset archive: No file chosen", label.getAccessibleName());
      return null;
    });
  }

  @Test
  void keyboardAndAccessibilityChooseTheSameExactFile() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new JTextField();
      field.setName("archive");
      var row = CommandPickers.fileField(field, "Asset archive");
      FormLayout.form().field("Asset archive", row);
      var display = (JLabel) ((FormLayout.Slot) row.field()).content();
      var path = Path.of("Game assets", "Builder's textures.zip").toAbsolutePath();
      var selected = new ArrayList<Path>();
      var choose =
          CommandPickers.file(
              field,
              "Choose asset archive",
              "Use asset archive",
              "zip",
              () -> choosing(path),
              selected::add);
      assertTrue(choose.isVisible() && choose.isFocusable() && choose.isEnabled());
      assertFalse(choose.isDefaultCapable());
      assertEquals(AccessibleRole.PUSH_BUTTON, choose.getAccessibleContext().getAccessibleRole());
      assertEquals("Choose asset archive", choose.getAccessibleContext().getAccessibleName());
      press(choose, KeyEvent.VK_SPACE, ' ');
      press(choose, KeyEvent.VK_ENTER, '\n');
      assertTrue(choose.getAccessibleContext().getAccessibleAction().doAccessibleAction(0));
      assertEquals(List.of(path, path, path), selected);
      assertEquals(path.toString(), field.getText());
      assertEquals(path.getFileName().toString(), display.getText());
      assertEquals(path.toString(), display.getToolTipText());
      assertEquals("Asset archive: " + path, display.getAccessibleContext().getAccessibleName());
      assertEquals(path.toString(), choose.getAccessibleContext().getAccessibleDescription());
      field.setEnabled(false);
      assertFalse(choose.isEnabled());
      choose.doClick(0);
      assertEquals(3, selected.size());
      field.setEnabled(true);
      assertTrue(choose.isEnabled());

      // A stored path still goes through the same projection, including literal line breaks.
      field.setText("Game assets/Textures\nfor building.zip");
      assertEquals("Game assets/Textures\nfor building.zip", field.getText());
      assertEquals(
          "Asset archive: " + field.getText(), display.getAccessibleContext().getAccessibleName());
      return null;
    });
  }

  private static FileBrowser choosing(Path path) {
    return new FileBrowser() {
      public Optional<Path> folder(Component parent, String title, String result, Path start) {
        return fail("A file choice must open a file chooser");
      }

      public Optional<Path> file(
          Component parent, String title, String result, Path start, String extension) {
        return Optional.of(path);
      }
    };
  }

  private static void press(JComponent control, int key, char typed) {
    for (int event : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED}) {
      assertTrue(SwingUtilities.processKeyBindings(new KeyEvent(control, event, 0, 0, key, typed)));
    }
  }
}
