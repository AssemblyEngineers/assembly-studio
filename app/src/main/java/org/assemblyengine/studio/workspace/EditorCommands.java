package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTextCommands;
import org.assemblyengine.studio.workspace.site.CommandBindings;

/// Text editing and navigation use the active buffer. Cross-file history and kit saves are resolved
/// separately because they follow the workspace's keyboard focus.
record EditorCommands(
    EditorPanel editor, EditorTextCommands text, LanguageServer lsp, boolean demo) {
  void bind(CommandBindings commands, DocumentActions documents) {
    commands.bind("file.save-all", () -> documents.saveAll(() -> {}), this::fileReason);
    commands.bind("file.reload", documents::reloadCurrent, this::fileReason);
    commands.bind("file.close-tab", documents::closeTab, this::fileReason);
    editor.onCloseRequested(documents::closeTab);
    commands.bind(
        "file.move-tab-left", () -> editor.moveCurrentTab(-1), () -> editor.moveTabReason(-1));
    commands.bind(
        "file.move-tab-right", () -> editor.moveCurrentTab(1), () -> editor.moveTabReason(1));
    commands.bind(
        EditorPanel.COMPARE_WITH_DISK, editor::compareObservedDisk, editor::diskComparisonReason);
    commands.bind(EditorPanel.RELOAD_FROM_DISK, documents::reloadFromDisk, this::conflictReason);
    commands.bind(EditorPanel.KEEP_MY_VERSION, documents::keepMyVersion, this::conflictReason);
    commands.bind(
        "file.next-tab",
        text::nextTab,
        () -> text.canNextTab() ? null : "Open another file first.");
    commands.bind(
        "file.previous-tab",
        text::previousTab,
        () -> text.canNextTab() ? null : "Open another file first.");
    commands.bind(
        "edit.undo", text::undo, () -> text.canUndo() ? null : "No edit is available to undo.");
    commands.bind(
        "edit.redo", text::redo, () -> text.canRedo() ? null : "No edit is available to redo.");
    commands.delegate(
        text::clipboardAction,
        text::clipboardUnavailableReason,
        "edit.cut",
        "edit.copy",
        "edit.paste",
        "edit.delete",
        "edit.select-all");
    commands.bind(
        "edit.toggle-comment",
        text::toggleComment,
        () -> text.canToggleComment() ? null : "Open an editable design file first.");
    commands.bind("edit.find", editor::showFind, this::searchReason);
    commands.bind("edit.replace", editor::showReplace, this::searchReason);
    commands.bind(
        "go.back",
        editor::goBack,
        () -> editor.canGoBack() ? null : "No previous editor location.");
    commands.bind(
        "go.forward",
        editor::goForward,
        () -> editor.canGoForward() ? null : "No next editor location.");
    commands.bind(
        "go.source-change", editor::revealSourceChange, editor::sourceChangeUnavailableReason);
    commands.bind(
        "finding.open-line",
        editor::openFindingAtAction,
        () -> {
          var busy = editor.busyReason();
          if (busy != null) return busy;
          return editor.hasFindingAtAction() ? null : "There is no finding on this line.";
        });
    service(commands, "edit.complete", editor::complete);
    service(commands, "edit.format-document", editor::formatDocument);
    service(commands, "go.definition", editor::definition);
    service(commands, "go.references", editor::references);
    service(commands, "go.hover", editor::hover);
  }

  private void service(CommandBindings commands, String id, Runnable action) {
    commands.bind(id, action, () -> editorServiceReason(id));
  }

  String fileReason() {
    var busy = editor.busyReason();
    if (busy != null) return busy;
    return editor.currentFile() == null ? "Open a file first." : null;
  }

  private String conflictReason() {
    var busy = editor.busyReason();
    if (busy != null) return busy;
    return editor.currentChangedOnDisk() ? null : "The open file has not changed on disk.";
  }

  private String searchReason() {
    return editor.canSearch() ? null : "Open an editable file first.";
  }

  private String editorServiceReason(String id) {
    if (!editor.currentIsDesignFile()) return "Open a design file first.";
    if (demo) return "The demo does not include this engine action.";
    if (!(lsp instanceof LanguageServerSession session) || !session.connected())
      return "Start the engine to use this action.";
    if (lsp.state() == LanguageServer.State.STOPPED)
      return "The engine stopped. Restart it to use this action.";
    if (lsp.state() == LanguageServer.State.UNAVAILABLE) return "The engine is starting.";
    var busy = editor.busyReason();
    if (busy != null) return busy;
    if (id.equals("edit.format-document") && !editor.canFormatDocument())
      return "Open an editable design file first.";
    return null;
  }
}
