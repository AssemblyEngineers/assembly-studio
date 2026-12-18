package org.assemblyengine.studio.ui.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class FormRowNumberTest {
  @Test
  void changingBoundsKeepsTheFocusedDraftAndRefreshesItsHelp() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Height", 1, "blocks");
      field.setRange(1, Integer.MAX_VALUE);
      var row = new FormRow("Height", field);
      var submissions = new ArrayList<Long>();
      field.onCommit(submissions::add);
      compactLayout(row);
      assertHint(row, "At least 1");
      assertRangeHelp(field, "1 to 2147483647");

      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new OffscreenFocus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        var input = field.input();
        focus.assign(input);
        assertTrue(input.isFocusOwner());
        input.setText("0");
        input.selectAll();
        input.postActionEvent();
        assertEquals("Enter a value from 1 to 2147483647.", field.invalidMessage());

        field.setRange(-62, -60);
        compactLayout(row);
        assertHint(row, "-62 to -60");
        assertRangeHelp(field, "-62 to -60");
        assertEquals("Enter a value from -62 to -60.", field.invalidMessage());
        assertTrue(input.isFocusOwner());
        assertEquals("0", input.getSelectedText());
        assertTrue(submissions.isEmpty());

        field.setRange(-62, Long.MAX_VALUE);
        compactLayout(row);
        assertHint(row, "At least -62");
        assertNull(field.invalidMessage());
        assertTrue(input.isFocusOwner());
        assertEquals("0", input.getSelectedText());
        input.postActionEvent();
        assertEquals(List.of(0L), submissions);
      } finally {
        focus.assign(null);
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  /// The label and the range hint read on the same line as the value typed in the taller field,
  /// rather than at the field's top edge, in every theme and for a row of coordinates.
  @Test
  void theLabelAndRangeHintShareTheFieldsBaseline() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var field = new NumberField("Pad level", -59, "blocks");
        field.setRange(-62, -60);
        var level = new FormRow("Pad level", field);
        compactLayout(level);
        int text = baseline(field.input(), level);
        assertEquals(text, baseline(level.label(), level), theme + " label");
        assertEquals(text, baseline(findLabel(level, "-62 to -60"), level), theme + " range");

        var corner = new CoordinateField("Pad Min", 6, -64, 6);
        var min = new FormRow("Min", corner);
        compactLayout(min);
        assertEquals(
            baseline(corner.axis(0).input(), min), baseline(min.label(), min), theme + " corner");
      }
    });
  }

  private static int baseline(javax.swing.JComponent component, Container row) {
    int own = component.getBaseline(component.getWidth(), component.getHeight());
    return SwingUtilities.convertPoint(component, 0, own, row).y;
  }

  @Test
  void compactRowsFitTheEditorWithTechnicalAndLongFiniteIntegerBounds() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Offset from the source", -61, "blocks");
      var row = new FormRow("Offset from the source", field);
      field.setRange(Integer.MIN_VALUE, Integer.MAX_VALUE);
      compactLayout(row);
      assertHint(row, "Limits apply");
      assertRangeHelp(field, "-2147483648 to 2147483647");
      assertEditorFits(row, field);

      field.setRange(Long.MIN_VALUE, -60);
      compactLayout(row);
      assertHint(row, "At most -60");

      field.setRange(-9_000_000_000_000_000_000L, 8_000_000_000_000_000_000L);
      String exact = "-9000000000000000000 to 8000000000000000000";
      assertRangeHelp(field, exact);
      compactLayout(row);
      assertHint(row, "Limits apply");
      assertEditorFits(row, field);
      field.input().setText("8000000000000000001");
      field.input().postActionEvent();
      assertEquals("Enter a value from " + exact + ".", field.invalidMessage());
      field.restore();

      layoutAt(row, StudioTheme.px("dialog-width-wide"));
      assertHint(row, exact);
      compactLayout(row);
      assertHint(row, "Limits apply");
      assertNull(findLabel(row, exact));

      field.setDisabledReason("Wait until the current edit is saved.");
      assertTrue(field.input().getToolTipText().contains(field.disabledReason()));
      field.clearRange();
      compactLayout(row);
      assertNull(findLabel(row, "Limits apply"));
      assertEquals("Wait until the current edit is saved.", field.disabledReason());
      assertEquals(field.disabledReason(), field.input().getToolTipText());
      field.setDisabledReason(null);
      assertNull(field.input().getToolTipText());
    });
  }

  @Test
  void longRatioBoundsKeepTheirPrecisionAndLeaveRoomToEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = NumberField.ratio("Slope at the outer edge", "1", "rise/run");
      var row = new FormRow("Slope at the outer edge", field);
      var submissions = new ArrayList<String>();
      field.onRatioCommit(submissions::add);
      String minimum = "9000000000000000000/9000000000000000001";
      String maximum = "9000000000000000001/9000000000000000001";
      String exact = minimum + " to " + maximum;
      field.setRatioRange(minimum, maximum);
      compactLayout(row);
      assertHint(row, "Limits apply");
      assertEditorFits(row, field);
      assertEquals(exact, field.rangeText());
      assertTrue(field.input().getToolTipText().contains(minimum));
      assertTrue(field.input().getToolTipText().contains(maximum));
      assertTrue(field.input().getAccessibleContext().getAccessibleDescription().contains(exact));

      field.input().setText("9000000000000000002/9000000000000000001");
      field.input().postActionEvent();
      assertEquals("Enter a value from " + exact + ".", field.invalidMessage());
      assertTrue(submissions.isEmpty());
      compactLayout(row);
      assertEditorFits(row, field);

      field.input().setText(maximum);
      field.input().postActionEvent();
      assertEquals(List.of(maximum), submissions);
      field.setPending(true);
      compactLayout(row);
      var saving = findLabel(row, "Saving…");
      assertNotNull(saving);
      assertTrue(saving.getHeight() >= saving.getPreferredSize().height);
      assertTrue(saving.getWidth() >= saving.getPreferredSize().width);
      assertFalse(field.input().isEditable());
      assertEditorFits(row, field);
    });
  }

  private static void compactLayout(FormRow row) {
    layoutAt(row, StudioTheme.px("dock-properties-min-width"));
  }

  private static void layoutAt(FormRow row, int width) {
    row.setSize(width, row.getPreferredSize().height);
    layout(row);
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static void assertHint(FormRow row, String text) {
    var hint = findLabel(row, text);
    assertNotNull(hint, text);
    assertTrue(hint.isVisible());
    assertEquals(hint.getPreferredSize().width, hint.getWidth());
  }

  private static JLabel findLabel(Component component, String text) {
    if (component instanceof JLabel label && text.equals(label.getText())) return label;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var label = findLabel(child, text);
        if (label != null) return label;
      }
    return null;
  }

  private static void assertRangeHelp(NumberField field, String range) {
    assertEquals(range, field.rangeText());
    assertTrue(field.input().getToolTipText().contains(range));
    assertTrue(field.input().getAccessibleContext().getAccessibleDescription().contains(range));
  }

  private static void assertEditorFits(FormRow row, NumberField field) {
    assertTrue(field.getWidth() >= field.getPreferredSize().width);
    assertTrue(field.getX() >= 0 && field.getX() + field.getWidth() <= row.getWidth());
  }

  private static final class OffscreenFocus extends DefaultKeyboardFocusManager {
    void assign(Component component) {
      setGlobalFocusOwner(component);
    }
  }
}
