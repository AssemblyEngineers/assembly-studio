package org.assemblyengine.studio.workspace.annotations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AnnotationFormTest {
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          ''                                | Enter a whole number for %s, such as 64.
          '   '                             | Enter a whole number for %s, such as 64.
          west                              | Enter a whole number for %s, such as 64.
          +                                 | Enter a whole number for %s, such as 64.
          -                                 | Enter a whole number for %s, such as 64.
          -64.5                             | Enter a whole number for %s, such as 64.
          64.0                              | Enter a whole number for %s, such as 64.
          2,147,483,647                     | Enter a whole number for %s, such as 64.
          999999999999999999999999999999.5   | Enter a whole number for %s, such as 64.
          +2147483648                       | %s is too high. The maximum is 2,147,483,647.
          -2147483649                       | %s is too low. The minimum is -2,147,483,648.
          999999999999999999999999999999     | %s is too high. The maximum is 2,147,483,647.
          -999999999999999999999999999999    | %s is too low. The minimum is -2,147,483,648.
          -٢١٤٧٤٨٣٦٤٩                       | %s is too low. The minimum is -2,147,483,648.
          """)
  void eachAxisExplainsInvalidInputAndPreservesTheDraft(String input, String message)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var axes = List.of("X", "Y", "Z");
      var valid = List.of("\u2003-0000000000002147483648\u2003", "+٢١٤٧٤٨٣٦٤٧", "-00064");
      var fields = valid.stream().map(JTextField::new).toList();
      var drafts = new ArrayList<AnnotationForm.Draft>();
      var note = new JTextArea("Check the corner.");
      var dialog =
          new AnnotationForm(
                  fields,
                  note,
                  false,
                  "",
                  true,
                  () -> true,
                  draft -> {
                    drafts.add(draft);
                    return CompletableFuture.completedFuture(null);
                  })
              .scaffold();
      var form = WorkspaceTestSupport.component(dialog, FormLayout.Form.class);
      for (int axis = 0; axis < axes.size(); axis++) {
        var field = fields.get(axis);
        var axisName = axes.get(axis);
        assertEquals(axisName, form.labelAt(axis, 0).getText());
        assertSame(field, form.labelAt(axis, 0).getLabelFor());
        field.setText(input);
        dialog.primaryButton().doClick(0);
        assertFalse(dialog.dismissed());
        assertTrue(drafts.isEmpty());
        for (int row = 0; row < axes.size(); row++) {
          assertEquals(row == axis ? input : valid.get(row), fields.get(row).getText());
          assertCoordinateFeedback(form, row, row == axis ? message.formatted(axisName) : null);
        }
        assertEquals("Check the corner.", note.getText());
        field.setText(valid.get(axis));
      }

      dialog.primaryButton().doClick(0);
      assertTrue(dialog.dismissed());
      for (int row = 0; row < axes.size(); row++) assertCoordinateFeedback(form, row, null);
      assertEquals(
          List.of(
              new AnnotationForm.Draft(
                  Optional.of(new Annotation.Position(Integer.MIN_VALUE, Integer.MAX_VALUE, -64)),
                  "Check the corner.")),
          drafts);
    });
  }

  private static void assertCoordinateFeedback(FormLayout.Form form, int row, String error) {
    var field = form.fieldAt(row, 0);
    var hint = form.hintAt(row, 0);
    assertEquals(error == null ? null : "error", field.getClientProperty("JComponent.outline"));
    assertEquals(error, field.getAccessibleContext().getAccessibleDescription());
    assertEquals(error == null ? "Whole number, for example 64." : error, hint.getText());
    assertEquals(hint.getText(), hint.getAccessibleContext().getAccessibleName());
  }

  @Test
  void defaultSubmitRequestsFocusInCoordinateOrderThenTheNote() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var focusRequests = new ArrayList<Component>();
      var x = new FocusField("west", focusRequests);
      var y = new FocusField("", focusRequests);
      var z = new FocusField("-1.5", focusRequests);
      var note =
          new JTextArea() {
            @Override
            public boolean requestFocusInWindow() {
              return focusRequests.add(this);
            }
          };
      var dialog =
          new AnnotationForm(
                  List.of(x, y, z),
                  note,
                  false,
                  "",
                  true,
                  () -> true,
                  draft -> fail("The note is still missing."))
              .scaffold();
      var submit = dialog.defaultButton();
      assertSame(dialog.primaryButton(), submit);
      submit.doClick(0);
      x.setText("-1");
      submit.doClick(0);
      y.setText("-2");
      submit.doClick(0);
      z.setText("-3");
      submit.doClick(0);
      assertEquals(List.of(x, y, z, note), focusRequests);
      assertFalse(dialog.dismissed());
    });
  }

  private static final class FocusField extends JTextField {
    private final List<Component> focusRequests;

    FocusField(String text, List<Component> focusRequests) {
      super(text);
      this.focusRequests = focusRequests;
    }

    @Override
    public boolean requestFocusInWindow() {
      return focusRequests.add(this);
    }
  }

  @Test
  void aFailedSaveKeepsTheDraftEditableAndRetryUsesItsCurrentValues() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var x = new JTextField(" -2147483648 ");
      var note = new JTextArea("Original draft");
      var first = new CompletableFuture<Void>();
      var second = new CompletableFuture<Void>();
      var attempts = new ArrayDeque<>(List.of(first, second));
      var drafts = new ArrayList<AnnotationForm.Draft>();
      var dialog =
          new AnnotationForm(
                  List.of(x, new JTextField("64"), new JTextField("32")),
                  note,
                  false,
                  "",
                  true,
                  () -> true,
                  draft -> {
                    drafts.add(draft);
                    return attempts.removeFirst();
                  })
              .scaffold();
      var primary = dialog.primaryButton();

      primary.doClick(0);
      assertFalse(primary.isEnabled());
      assertFalse(dialog.closeButton().isEnabled());
      assertFalse(x.isEnabled());
      assertFalse(note.isEditable());

      first.completeExceptionally(new IOException("Save failed"));
      assertFalse(dialog.dismissed());
      assertEquals("Retry", primary.getText());
      assertTrue(primary.isEnabled());
      assertTrue(dialog.closeButton().isEnabled());
      assertTrue(x.isEnabled());
      assertTrue(note.isEditable());

      x.setText("5");
      note.setText("Revised draft");
      primary.doClick(0);
      assertEquals(
          List.of(
              new AnnotationForm.Draft(
                  Optional.of(new Annotation.Position(Integer.MIN_VALUE, 64, 32)),
                  "Original draft"),
              new AnnotationForm.Draft(
                  Optional.of(new Annotation.Position(5, 64, 32)), "Revised draft")),
          drafts);
      second.complete(null);
      assertTrue(dialog.dismissed());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLateFailureLeavesADismissedFormOrClosedSiteAlone(boolean dismissForm) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pending = new CompletableFuture<Void>();
      var open = new AtomicBoolean(true);
      var dialog =
          new AnnotationForm(
                  List.of(),
                  new JTextArea("A note without a location"),
                  true,
                  "",
                  false,
                  open::get,
                  draft -> {
                    assertTrue(draft.position().isEmpty());
                    return pending;
                  })
              .scaffold();
      var primary = dialog.primaryButton();
      primary.doClick(0);
      assertFalse(primary.isEnabled());
      if (dismissForm) dialog.dismiss();
      else open.set(false);

      pending.completeExceptionally(new IOException("Save failed"));

      assertEquals(dismissForm, dialog.dismissed());
      assertEquals("Save changes", primary.getText());
      assertFalse(primary.isEnabled());
    });
  }

  /// Escape, Cancel and the close box share one path, so each asks before a typed note is lost.
  @Test
  void escapeAsksBeforeDiscardingATypedNoteAndKeepsItWhenTheyStay() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var note = new JTextArea();
      var form =
          new AnnotationForm(
              List.of(new JTextField("1"), new JTextField("2"), new JTextField("3")),
              note,
              false,
              "",
              false,
              () -> true,
              draft -> CompletableFuture.completedFuture(null));
      var asked = new ArrayList<Boolean>();
      var answer = new AtomicBoolean(false);
      form.discardQuestionForTest(() -> {
        asked.add(true);
        return answer.get();
      });
      var dialog = form.scaffold();
      var escape = dialog.getActionMap().get(DialogScaffold.DISMISS);

      note.setText("Drainage runs under the platform here.");
      escape.actionPerformed(new ActionEvent(dialog, 0, ""));
      assertEquals(1, asked.size());
      assertFalse(dialog.dismissed(), "staying keeps the form open");
      assertEquals("Drainage runs under the platform here.", note.getText());

      answer.set(true);
      dialog.closeButton().doClick(0);
      assertEquals(2, asked.size());
      assertTrue(dialog.dismissed());
    });
  }

  @Test
  void anUntouchedOrSavedNoteClosesWithoutAsking() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (boolean save : new boolean[] {false, true}) {
        var note = new JTextArea("Existing note");
        var form =
            new AnnotationForm(
                List.of(),
                note,
                true,
                "",
                false,
                () -> true,
                draft -> CompletableFuture.completedFuture(null));
        form.discardQuestionForTest(() -> fail("nothing typed would be lost"));
        var dialog = form.scaffold();
        if (save) {
          note.setText("Changed and saved");
          dialog.primaryButton().doClick(0);
        } else dialog.closeButton().doClick(0);
        assertTrue(dialog.dismissed());
      }
    });
  }

  @Test
  void boxFormValidatesMinDoesNotExceedMaxAndSubmitsBoxDraft() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fields =
          List.of(
              new JTextField("10"),
              new JTextField("64"),
              new JTextField("-20"),
              new JTextField("5"),
              new JTextField("70"),
              new JTextField("-10"));
      var note = new JTextArea("Build the depot here.");
      var drafts = new ArrayList<AnnotationForm.Draft>();
      var dialog =
          new AnnotationForm(
                  fields,
                  note,
                  true,
                  "",
                  false,
                  () -> true,
                  draft -> {
                    drafts.add(draft);
                    return CompletableFuture.completedFuture(null);
                  })
              .scaffold();
      dialog.primaryButton().doClick(0);
      assertFalse(dialog.dismissed(), "min X > max X must be refused");
      assertTrue(drafts.isEmpty());
      assertEquals("error", fields.get(3).getClientProperty("JComponent.outline"));

      fields.get(3).setText("24");
      dialog.primaryButton().doClick(0);
      assertTrue(dialog.dismissed());
      assertEquals(
          List.of(
              new AnnotationForm.Draft(
                  Optional.empty(),
                  Optional.of(
                      new Annotation.Box(
                          new Annotation.Position(10, 64, -20),
                          new Annotation.Position(24, 70, -10))),
                  "Build the depot here.")),
          drafts);
    });
  }
}
