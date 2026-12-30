package org.assemblyengine.studio.workspace.setup;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Component;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// One screen of the way from a server to a site. The dialog shows a step's panel and asks it
/// whether the person may go on, what the button that goes on says, and to do what going on does.
public interface WizardStep {
  /// The step's title, in sentence case.
  String title();

  /// A sentence or two that say what this step is for.
  String explanation();

  /// The step's panel.
  JComponent panel();

  /// Called each time the step is shown.
  default void enter() {}

  /// Why going on is not possible now, in a sentence that says what to do, or null when it is. The
  /// dialog blocks its button with this reason rather than disabling it, so a keyboard user still
  /// reaches the button and hears why.
  @Nullable String blocker();

  /// Whether going on is possible now.
  default boolean ready() {
    return blocker() == null;
  }

  /// The label of the button that goes on.
  String nextLabel();

  /// Does what going on does, then asks the dialog to move to the next step when it is done. A step
  /// that runs a command or asks for a confirmation returns at once and moves on later.
  void next();

  /// Whether the person may go back to the step before. False once the step before has done what
  /// cannot be taken back.
  default boolean mayGoBack() {
    return true;
  }

  /// Whether the step runs commands, so the dialog shows the Run pane with it.
  default boolean showsRuns() {
    return false;
  }

  /// A wrapped, read-only note that takes its color from a token and takes no room while it is
  /// empty, so a step shows only the notes it has something to say in.
  static JTextArea text(String name, String token) {
    var note = Prose.of("", token);
    note.setName(name);
    // Notes come and go as text is set, so the accessible name is the text itself.
    note.getAccessibleContext().setAccessibleName(null);
    note.setBorder(Ui.pad(FormLayout.rowGap(), 0, 0, 0));
    note.setVisible(false);
    note.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                changed();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                changed();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                changed();
              }

              private void changed() {
                note.setVisible(note.getDocument().getLength() > 0);
                // The text's view updates after this listener, so the dialog fits what is there
                // then.
                SwingUtilities.invokeLater(() -> DialogScaffold.refit(note));
              }
            });
    return note;
  }

  /// A text field with a name for tests and accessibility.
  static JTextField field(String name, int columns, String accessibleName) {
    var field = new JTextField(columns);
    field.setName(name);
    field.getAccessibleContext().setAccessibleName(accessibleName);
    return field;
  }

  /// A step's panel: its parts from the top, each at its own height.
  ///
  /// A form lays its fields out by their outlines and so sits the width of a focus ring inside its
  /// bounds; a note is inset by the same amount so one left edge runs down the step.
  static JPanel page(JComponent... parts) {
    var column = new StudioPanel();
    column.setOpaque(false);
    column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
    int ring = UIScale.scale(StudioTheme.px("stroke-focus"));
    for (var part : parts) {
      part.setAlignmentX(Component.LEFT_ALIGNMENT);
      if (part instanceof Prose prose) {
        int top = prose.getBorder() == null ? 0 : prose.getBorder().getBorderInsets(prose).top;
        prose.setBorder(Ui.pad(top, ring, 0, ring));
      }
      column.add(part);
    }
    var page = new StudioPanel(new BorderLayout());
    page.setOpaque(false);
    page.add(column, BorderLayout.NORTH);
    return page;
  }
}
