package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Replays the site's selection once its source and Inspector members are ready. The selected
/// element may be different from the one under the restored caret.
final class RememberedSelection {
  private final EditorPanel editor;
  private final LanguageServer language;
  private final ElementSelection selection;
  private final ElementInspector inspector;
  private final ShapeNavigation shapes;
  private SiteState.@Nullable Selection pending;
  private SiteState.@Nullable OpenTab caret;

  RememberedSelection(
      EditorPanel editor,
      LanguageServer language,
      ElementSelection selection,
      ElementInspector inspector,
      ShapeNavigation shapes) {
    this.editor = editor;
    this.language = language;
    this.selection = selection;
    this.inspector = inspector;
    this.shapes = shapes;
  }

  void prepare(SiteState.@Nullable Selection saved, SiteState.Tabs tabs) {
    pending = saved;
    caret =
        tabs.open().stream()
            .filter(tab -> tab.file().equals(tabs.active()))
            .findFirst()
            .orElse(null);
  }

  boolean canFollowCaretOnRefresh() {
    return selection.current() == null && pending == null;
  }

  /// The restored caret is incidental. Moving it elsewhere is a new selection intent.
  boolean followsCaret(@Nullable Path file) {
    if (pending == null) return true;
    if (editor.restoring() || atSavedCaret(file)) return false;
    supersede();
    return true;
  }

  private boolean atSavedCaret(@Nullable Path file) {
    return caret != null
        && Path.of(caret.file()).equals(file)
        && caret.line() == editor.caretLine()
        && caret.column() == editor.caretColumn();
  }

  void selected(String name) {
    if (pending != null
        && (!pending.element().equals(name) || !Path.of(pending.file()).equals(selection.file())))
      supersede();
  }

  void supersede() {
    pending = null;
    caret = null;
  }

  void restoreElement() {
    var saved = pending;
    if (saved == null || editor.restoring() || editor.opening() || !language.designCurrent())
      return;
    if (language.elements().stream()
        .noneMatch(element ->
            element.name().equals(saved.element()) && element.path().equals(saved.file()))) {
      supersede();
      editor.refresh(selection.current() == null);
      return;
    }
    selection.select(saved.element(), Path.of(saved.file()));
    restoreAddress(inspector.currentMembers());
  }

  void restoreAddress(ElementInspector.@Nullable MemberSelection members) {
    var saved = pending;
    if (saved == null
        || members == null
        || !saved.element().equals(members.members().element().name())
        || !saved.file().equals(members.target().path())) return;
    supersede();
    var part =
        saved.member() == null ? null : new ShapeId(saved.member(), saved.row(), saved.field());
    shapes.restoreRememberedAddress(part);
  }

  SiteState.@Nullable Selection snapshot() {
    if (pending != null) return pending;
    var name = selection.current();
    if (name == null) return null;
    var file = sourceFile(name);
    if (file == null) return null;
    var part = inspector.currentAddress();
    try {
      return new SiteState.Selection(
          file,
          name,
          part == null ? null : part.member(),
          part == null ? -1 : part.row(),
          part == null ? null : part.field());
    } catch (IllegalArgumentException outsideSite) {
      return null;
    }
  }

  private @Nullable String sourceFile(String name) {
    var file = selection.file();
    if (file != null) return file.toString().replace(file.getFileSystem().getSeparator(), "/");
    return language.elements().stream()
        .filter(element -> name.equals(element.name()))
        .map(LanguageServer.Element::path)
        .findFirst()
        .orElse(null);
  }
}
