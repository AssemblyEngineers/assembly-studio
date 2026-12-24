package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTextCommands;
import org.assemblyengine.studio.workspace.site.CommandBindings;

/// Text editing and navigation use the active buffer. Cross-file history and the save of one kit
/// are resolved separately because they follow the workspace's keyboard focus.
record EditorCommands(
    EditorPanel editor, EditorTextCommands text, LanguageServer lsp, boolean demo) {
  /// @param kits the window's kit panes, or null from it while there are none
  void bind(CommandBindings commands, DocumentActions documents, Supplier<KitPanes> kits) {
    commands.bind("file.save-all", () -> saveAll(documents, kits), () -> saveAllReason(kits));
    commands.bind("file.reload", documents::reloadCurrent, this::fileReason);
    commands.bind("file.close-tab", documents::closeTab, this::fileReason);
    commands.bind(
        "file.close-other-tabs",
        () -> closeEach(documents, otherTabs(false)),
        () -> tabsReason(otherTabs(false), "No other file is open."));
    commands.bind(
        "file.close-tabs-right",
        () -> closeEach(documents, otherTabs(true)),
        () -> tabsReason(otherTabs(true), "No file is open to the right of this one."));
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
        () -> text.canToggleComment() ? null : editableReason());
    commands.bind("edit.find", editor::showFind, this::searchReason);
    commands.bind("edit.replace", editor::showReplace, this::replaceReason);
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

  /// Saves the design files and then the kits, in the order closing a site does.
  private static void saveAll(DocumentActions documents, Supplier<KitPanes> kits) {
    documents.saveAll(() -> {
      var panes = kits.get();
      if (panes != null) panes.saveAll(saved -> {});
    });
  }

  private String saveAllReason(Supplier<KitPanes> kits) {
    var panes = kits.get();
    if (panes != null && panes.savingAll()) return "Wait for the kits to finish saving.";
    // A painted kit can be saved with no design file open.
    if (editor.busyReason() == null && panes != null && panes.unsaved()) return null;
    return fileReason();
  }

  private void service(CommandBindings commands, String id, Runnable action) {
    commands.bind(id, action, () -> editorServiceReason(id));
  }

  /// The open files other than the active one, or only those after it.
  private List<EditorPanel.Tab> otherTabs(boolean rightOnly) {
    var all = editor.openTabs();
    int current = all.indexOf(editor.current());
    if (current < 0) return List.of();
    var others = new ArrayList<>(all.subList(current + 1, all.size()));
    if (!rightOnly) others.addAll(0, all.subList(0, current));
    return others;
  }

  /// Closes each file in turn. A file with unsaved edits asks first, and Cancel keeps only that one
  /// open, as closing it by its own tab would.
  private static void closeEach(DocumentActions documents, List<EditorPanel.Tab> tabs) {
    for (var tab : List.copyOf(tabs)) documents.closeTab(tab);
  }

  private String tabsReason(List<EditorPanel.Tab> tabs, String none) {
    var reason = fileReason();
    if (reason != null) return reason;
    if (editor.comparing()) return "Leave the comparison first.";
    return tabs.isEmpty() ? none : null;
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

  private String replaceReason() {
    var reason = searchReason();
    return reason != null ? reason : editor.currentReadOnlyReason();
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
    if (id.equals("edit.format-document") && !editor.canFormatDocument()) return editableReason();
    return null;
  }

  private String editableReason() {
    var file = editor.currentFile();
    return file != null && KitFiles.isKit(file)
        ? "Open an editable kit first."
        : "Open an editable design file first.";
  }
}
