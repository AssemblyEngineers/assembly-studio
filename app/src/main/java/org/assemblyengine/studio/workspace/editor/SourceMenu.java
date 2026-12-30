package org.assemblyengine.studio.workspace.editor;

import java.util.function.Supplier;
import javax.swing.JPopupMenu;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.workspace.editor.EditorLanguageActions.PositionalAction;
import org.jspecify.annotations.Nullable;

/// An editor's context menu. Dispatch through this menu uses the clicked position, even if the
/// caret is at the other end of a selection. Keyboard and palette commands retain their normal
/// source.
final class SourceMenu extends JPopupMenu implements ActionContext, PopupMenuListener {
  /// The menu whose command is being dispatched, which editor commands read in place of the
  /// selected editor's caret. Read and written on the event thread.
  static final class MenuSource {
    private @Nullable SourceMenu active;

    /// The menu dispatching or checking a command now, or null.
    @Nullable SourceMenu active() {
      return active;
    }

    /// Runs `work` with `menu` as the source, then restores the one before it.
    <T extends @Nullable Object> T during(SourceMenu menu, Supplier<T> work) {
      var previous = active;
      active = menu;
      try {
        return work.get();
      } finally {
        active = previous;
      }
    }
  }

  private static final String STALE = "The editor has changed. Open the menu again.";

  /// The window's Apply finding fix acts on the open finding card. Here it acts on the clicked
  /// line's finding, which need not be open.
  private static final String FIX = "finding.fix";

  private final AeEditor editor;
  private final int offset;
  private final EditorLanguageActions.@Nullable Menu query;
  private final Supplier<ActionContext> actions;
  private final MenuSource source;
  private final Supplier<@Nullable String> stale;
  private final @Nullable Runnable fix;

  /// @param query the clicked position's language queries, or null outside a design file
  /// @param onElement whether an element is at the clicked position
  /// @param stale why the menu no longer matches the editor, or null while it does
  /// @param fix applies the engine's fix for the finding on the clicked line, or null when that
  ///   line has no finding with a fix
  SourceMenu(
      AeEditor editor,
      int offset,
      EditorLanguageActions.@Nullable Menu query,
      boolean onElement,
      Supplier<ActionContext> actions,
      MenuSource source,
      Supplier<@Nullable String> stale,
      @Nullable Runnable fix) {
    this.editor = editor;
    this.offset = offset;
    this.query = query;
    this.actions = actions;
    this.source = source;
    this.stale = stale;
    this.fix = fix;
    addPopupMenuListener(this);
    group("edit.undo", "edit.redo");
    group("edit.cut", "edit.copy", "edit.paste", "edit.select-all");
    if (!editor.isDesignFile()) return;
    group("go.definition", "go.references", "go.hover");
    group("edit.toggle-comment", "edit.format-document");
    if (editor.hasFindingAt(line(editor, offset))) {
      if (fix == null) group("finding.open-line", "go.next-finding", "go.prev-finding");
      else group("finding.open-line", FIX, "go.next-finding", "go.prev-finding");
    }
    if (onElement) group("go.select-element-in-preview", "edit.rename-element");
  }

  /// The line that holds `offset`.
  static int line(AeEditor editor, int offset) {
    return editor.area().getDocument().getDefaultRootElement().getElementIndex(offset);
  }

  AeEditor editor() {
    return editor;
  }

  int offset() {
    return offset;
  }

  EditorLanguageActions.@Nullable Menu query() {
    return query;
  }

  private void group(String... ids) {
    if (getComponentCount() > 0) addSeparator();
    for (var id : ids) {
      var item = MenuBars.contextItem(id, this, editor.area());
      add(item);
      var action = PositionalAction.fromId(id);
      if (item.isEnabled() && query != null && action != null) query.probe(action, item);
    }
  }

  @Override
  public @Nullable String unavailableReason(String id) {
    var changed = stale.get();
    if (changed != null) return changed;
    if (id.equals(FIX) && fix != null) return null;
    var action = PositionalAction.fromId(id);
    if (query != null && action != null) {
      var reason = query.unavailableReason(action);
      if (reason != null) return reason;
    }
    return source.during(
        this,
        () -> {
          var reason = actions.get().unavailableReason(id);
          return reason == null && action != null && query == null ? STALE : reason;
        });
  }

  @Override
  public void run(String id) {
    if (id.equals(FIX) && fix != null) {
      fix.run();
      return;
    }
    source.during(
        this,
        () -> {
          actions.get().run(id);
          return null;
        });
  }

  @Override
  public @Nullable String commandLine(String id) {
    return actions.get().commandLine(id);
  }

  @Override
  public void status(String text) {
    actions.get().status(text);
  }

  @Override
  public void popupMenuWillBecomeVisible(PopupMenuEvent event) {}

  @Override
  public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
    if (query != null) query.dismiss();
  }

  @Override
  public void popupMenuCanceled(PopupMenuEvent event) {
    if (query != null) query.cancel();
  }
}
