package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FormLayoutTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void labelsHintsAndFieldOutlinesShareOneLeftEdgeAndGapsAreSingleValues(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var servers = new JTextField("servers.json");
      var server = new JComboBox<>(new String[] {"sandbox"});
      var chunkX = new JTextField("0");
      var chunkZ = new JTextField("0");
      var along = new JTextField("100");
      var alongZ = new JTextField("100");
      var form =
          FormLayout.form()
              .field("Servers file", FormLayout.inline(servers, Buttons.secondary("Choose…")))
              .field("Server", server, "The server the command reaches.")
              .pair("Chunk x", chunkX, "Chunk z", chunkZ)
              .pair("Chunks along x", along, "Chunks along z", alongZ);
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY).body(form);
      Layouts.settle(scaffold);

      int edge = DialogScaffold.inset();
      // Every label, and the outline of every field, starts on the content column.
      for (int row = 0; row < 4; row++) {
        var label = form.labelAt(row, 0);
        var field = form.fieldAt(row, 0);
        assertEquals(edge, Layouts.in(scaffold, label).x, "label " + row);
        assertEquals(
            edge, Layouts.in(scaffold, field).x + Focus.bleed(field), "field outline " + row);
      }
      var hint = form.hintAt(1, 0);
      assertEquals(edge, Layouts.in(scaffold, hint).x);

      // One label to field gap, measured to the outline.
      int labelGap = FormLayout.Form.labelGap();
      for (int row = 0; row < 4; row++) {
        for (int column = 0; column < (row >= 2 ? 2 : 1); column++) {
          var label = Layouts.in(scaffold, form.labelAt(row, column));
          var field = form.fieldAt(row, column);
          var bounds = Layouts.in(scaffold, field);
          assertEquals(
              labelGap,
              bounds.y + Focus.bleed(field) - (label.y + label.height),
              "label gap " + row);
        }
      }
      // One row gap, measured from the outline of a field, or the end of its hint, to the next
      // label.
      int rowGap = FormLayout.Form.rowGap();
      for (int row = 0; row < 3; row++) {
        var field = form.fieldAt(row, 0);
        var bounds = Layouts.in(scaffold, field);
        int bottom = bounds.y + bounds.height - Focus.bleed(field);
        if (form.hintAt(row, 0) != null) {
          var hintBounds = Layouts.in(scaffold, form.hintAt(row, 0));
          assertEquals(labelGap, hintBounds.y - bottom, "hint gap");
          bottom = hintBounds.y + hintBounds.height;
        }
        var next = Layouts.in(scaffold, form.labelAt(row + 1, 0));
        assertEquals(rowGap, next.y - bottom, "row gap after " + row);
      }
      // Two columns are equal and the columns are one row gap apart.
      var left = Layouts.in(scaffold, form.fieldAt(2, 0));
      var right = Layouts.in(scaffold, form.fieldAt(2, 1));
      assertEquals(left.width, right.width, 1);
      assertEquals(
          rowGap,
          (right.x + Focus.bleed(form.fieldAt(2, 1)))
              - (left.x + left.width - Focus.bleed(form.fieldAt(2, 0))),
          1);
      // The inline control ends on the right edge of the column, as every field does.
      var choose = (JButton) ((FormLayout.Inline) form.fieldAt(0, 0)).getComponent(1);
      var chooseBounds = Layouts.in(scaffold, choose);
      assertEquals(
          scaffold.getWidth() - edge, chooseBounds.x + chooseBounds.width - Focus.bleed(choose));
      Layouts.paint(scaffold, "form-" + theme.id());
    });
  }

  @org.junit.jupiter.api.Test
  void aFormTakesItsHeightFromItsRowsAndNothingElse() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var one = FormLayout.form().field("Name", new JTextField());
      var two = FormLayout.form().field("Name", new JTextField()).field("Place", new JTextField());
      Layouts.settle(one, 400);
      Layouts.settle(two, 400);
      assertTrue(two.getHeight() > one.getHeight());
      int row = one.getHeight() - 2 * one.bleed();
      assertEquals(
          one.getHeight() + FormLayout.Form.rowGap() + row - 2 * one.bleed() + 2 * one.bleed(),
          two.getHeight() + 0,
          2);
    });
  }

  @org.junit.jupiter.api.Test
  void aHiddenHintTakesNoSpaceAndAnInlineCaptionFollowsItsControl() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var input = new JTextField();
      var replacement = new JTextField();
      var slot = FormLayout.slot(input);
      var form =
          FormLayout.form()
              .field("File", FormLayout.inline(slot, Buttons.secondary("Choose…")), "Example")
              .field("Name", new JTextField());
      assertEquals(input, form.labelAt(0, 0).getLabelFor());
      slot.set(replacement);
      assertEquals(replacement, form.labelAt(0, 0).getLabelFor());
      Layouts.settle(form, DialogScaffold.Width.COMPACT.pixels());
      int shown = form.getHeight();
      var hint = form.hintAt(0, 0);
      int removed = hint.getHeight() + FormLayout.labelGap();
      hint.setVisible(false);
      Layouts.settle(form, DialogScaffold.Width.COMPACT.pixels());
      assertEquals(shown - removed, form.getHeight());
      hint.setVisible(true);
      Layouts.settle(form, DialogScaffold.Width.COMPACT.pixels());
      assertEquals(shown, form.getHeight());
    });
  }
}
