package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AnnotationFormTest {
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
}
