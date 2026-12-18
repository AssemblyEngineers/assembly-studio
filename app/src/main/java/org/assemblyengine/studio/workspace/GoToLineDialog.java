package org.assemblyengine.studio.workspace;

import java.awt.Component;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.editor.EditorPanel;

/// Asks for a line, or line:column, in the open file and moves the caret there.
///
/// Input the editor can't use stays in the field with the reason beside it, so it can be corrected.
/// The last line gone to is offered again next time. A file changed while the dialog was open is
/// not moved in.
final class GoToLineDialog {
  private final EditorPanel editor;
  private final Component parent;
  private String last = "";

  /// @param parent the component whose window the dialog sits over
  GoToLineDialog(EditorPanel editor, Component parent) {
    this.editor = editor;
    this.parent = parent;
  }

  void show() {
    var target = editor.currentFile();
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
          target.equals(editor.currentFile())
              ? editor.goToLine(field.getText())
              : "The active design file changed.";
      if (problem == null) {
        last = field.getText().strip();
        dialog.dismiss();
        SwingUtilities.invokeLater(editor::focusText);
      } else {
        var hint = form.hintAt(0, 0);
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
