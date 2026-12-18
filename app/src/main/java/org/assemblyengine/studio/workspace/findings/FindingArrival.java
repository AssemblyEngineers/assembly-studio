package org.assemblyengine.studio.workspace.findings;

import java.awt.Window;
import java.nio.file.Path;
import java.util.function.Supplier;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.preview.SceneMarks;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// What the window shows once a jump to a finding has its answer from the editor.
///
/// A jump that cannot open its file says why in the status bar and changes nothing else. One that
/// opened it clears the status bar, marks the finding as visited in the preview, brings the editor
/// forward, opens the finding's card when it was asked for and the engine still reports the
/// finding, moves the Inspector to the element at the caret, and gives keyboard focus to the card
/// or the caret, across windows when the jump came from a floating pane.
public final class FindingArrival {
  /// Where a jump puts the builder: on the source line, or on the finding's card beside it.
  enum Presentation {
    SOURCE,
    INLINE
  }

  private final EditorPanel editor;
  private final LanguageServer lsp;
  private final StatusBar status;
  private final SceneMarks marks;
  private final DockHost dock;
  private final InlineFindings inline;
  private final ElementSelection selection;
  private final Runnable leavePlan;
  private final Supplier<Window> window;

  /// Each part is one thing a jump updates, so the list is as long as what a jump changes.
  ///
  /// @param marks the preview's finding marks, told which finding's source was opened
  /// @param leavePlan returns the preview to the design when it shows a plan
  /// @param window the window that holds the editor, or null while it is not in one
  public FindingArrival(
      EditorPanel editor,
      LanguageServer lsp,
      StatusBar status,
      SceneMarks marks,
      DockHost dock,
      InlineFindings inline,
      ElementSelection selection,
      Runnable leavePlan,
      Supplier<Window> window) {
    this.editor = editor;
    this.lsp = lsp;
    this.status = status;
    this.marks = marks;
    this.dock = dock;
    this.inline = inline;
    this.selection = selection;
    this.leavePlan = leavePlan;
    this.window = window;
  }

  /// Shows the editor's answer to a jump to `finding`, which is null for a bare diagnostic.
  void arrived(
      EditorPanel.DiagnosticNavigation result,
      Findings.Finding finding,
      Presentation presentation) {
    switch (result) {
      case INVALID -> status.message("This finding has no usable location in a design file.");
      case UNAVAILABLE ->
          status.message(
              "Studio couldn’t go to the finding because its design file is unavailable.");
      case OPENED -> opened(finding, presentation);
    }
  }

  private void opened(Findings.Finding finding, Presentation presentation) {
    status.message(null);
    if (finding != null) marks.sourceOpened(finding);
    dock.revealEditor();
    var holder = window.get();
    if (holder != null) holder.validate();
    var card =
        presentation == Presentation.INLINE && lsp.diagnostics().contains(finding.diagnostic())
            ? inline.show(finding)
            : null;
    var focus = card == null ? editor.revealDiagnosticCaret() : card;
    // Opening a finding is a pick, so a held Inspector moves to the element it is in.
    editor
        .editorElementAtAction()
        .ifPresent(element -> {
          leavePlan.run();
          selection.select(element.name(), Path.of(element.path()), ElementSelection.Origin.PICKED);
        });
    if (holder != null && !holder.isFocused()) {
      // A source link in a floating pane must return keyboard focus across windows.
      holder.toFront();
      focus.requestFocus();
    } else FocusReturn.request(focus);
  }
}
