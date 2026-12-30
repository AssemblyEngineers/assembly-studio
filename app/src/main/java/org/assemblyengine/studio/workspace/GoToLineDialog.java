package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.jspecify.annotations.Nullable;

/// Asks for a line, or line:column, in the open file and moves the caret there.
///
/// Input the editor can't use stays in the field with the reason beside it, so it can be corrected.
/// The last line gone to is offered again next time. A file changed while the dialog was open is
/// not moved in.
final class GoToLineDialog {
  private final Supplier<Path> currentFile;
  private final Function<String, @Nullable String> goToLine;
  private final Runnable focusText;
  private final Component parent;
  private String last = "";

  /// @param currentFile the file open in the editor now
  /// @param goToLine moves the editor's caret to the line or line:column typed, or says why not
  /// @param focusText gives the editor's text keyboard focus
  /// @param parent the component whose window the dialog sits over
  GoToLineDialog(
      Supplier<Path> currentFile,
      Function<String, @Nullable String> goToLine,
      Runnable focusText,
      Component parent) {
    this.currentFile = currentFile;
    this.goToLine = goToLine;
    this.focusText = focusText;
    this.parent = parent;
  }

  void show() {
    var target = currentFile.get();
    var field = new JTextField(last);
    field.setName("messageInput");
    field.selectAll();
    var form = FormLayout.form().field("Line or line:column", field, "For example: 12 or 12:4.");
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("Which line in " + target + "?")
            .body(form)
            .closeLabel("Cancel")
            .initialFocus(field);
    var go = dialog.primary("Go to line");
    go.setActionCommand("go.line");
    go.addActionListener(event -> {
      var problem =
          target.equals(currentFile.get())
              ? goToLine.apply(field.getText())
              : "The active design file changed.";
      if (problem == null) {
        last = field.getText().strip();
        dialog.dismiss();
        SwingUtilities.invokeLater(focusText);
      } else {
        // The one field is laid out with a hint.
        var hint = requireNonNull(form.hintAt(0, 0));
        hint.setText(problem);
        StudioTheme.fg(hint, "danger-text");
        field.getAccessibleContext().setAccessibleDescription(problem);
        dialog.fit();
        field.requestFocusInWindow();
      }
    });
    dialog.showModal(parent, "Go to line");
  }
}
