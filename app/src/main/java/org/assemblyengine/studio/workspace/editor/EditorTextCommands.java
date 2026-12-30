package org.assemblyengine.studio.workspace.editor;

import java.awt.HeadlessException;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.util.Objects;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit;
import org.jspecify.annotations.Nullable;

/// The text commands that act on the selected tab's text or step between tabs: undo and redo of
/// typing, the clipboard, toggling a comment and the next or previous tab. Each answers whether it
/// can run now and runs only then. All calls are made on the event thread.
public final class EditorTextCommands {
  private final OpenFiles files;
  private final EditorGate gate;
  private final DesignHistory history;
  private final EditorComparison comparison;
  private final SourceMenu.MenuSource menus;
  private final JComponent editor;

  /// @param menus the source menu dispatching a command now, whose text the clipboard uses
  /// @param editor the editor's component: a focused text field inside it is the clipboard's target
  EditorTextCommands(
      OpenFiles files,
      EditorGate gate,
      DesignHistory history,
      EditorComparison comparison,
      SourceMenu.MenuSource menus,
      JComponent editor) {
    this.files = files;
    this.gate = gate;
    this.history = history;
    this.comparison = comparison;
    this.menus = menus;
    this.editor = editor;
  }

  public boolean undo() {
    return step(files.current(), false);
  }

  public boolean redo() {
    return step(files.current(), true);
  }

  /// Undoes or redoes in the text of one tab, the one in front or not.
  public boolean step(EditorPanel.@Nullable Tab tab, boolean redo) {
    if (tab == null || !canStep(tab, redo)) return false;
    var area = tab.editor.area();
    if (redo) area.redoLastAction();
    else area.undoLastAction();
    return true;
  }

  public boolean canUndo() {
    return canStep(files.current(), false);
  }

  public boolean canRedo() {
    return canStep(files.current(), true);
  }

  public boolean canStep(EditorPanel.@Nullable Tab tab, boolean redo) {
    return tab != null
        && !history.replaying()
        && gate.canEdit(tab)
        && ((redo ? tab.editor.area().canRedo() : tab.editor.area().canUndo()) || painting(tab));
  }

  /// Why `tab` takes no undo or redo now, whatever its history holds, or null when it takes them.
  public @Nullable String stepRefusal(EditorPanel.Tab tab) {
    if (!history.replaying() && gate.canEdit(tab)) return null;
    if (gate.restoreReason() != null) return gate.restoreReason();
    if (tab.readOnlyReason() != null) return tab.readOnlyReason();
    if (comparison.comparing()) return "Leave the comparison first.";
    return history.replaying() || gate.busy()
        ? "Wait for the current file operation."
        : "This file takes no edits now.";
  }

  // Painted cells on their way are a step that the text's history does not hold yet.
  private static boolean painting(EditorPanel.Tab tab) {
    return tab.kit != null && tab.kit.pending();
  }

  public boolean nextTab() {
    return stepTab(1);
  }

  public boolean previousTab() {
    return stepTab(-1);
  }

  /// Selects the neighbouring file, wrapping at the ends. A step out of a comparison that covers
  /// the files only leaves it.
  private boolean stepTab(int step) {
    if (!canNextTab()) return false;
    var tabs = files.strip();
    if (comparison.leaveBeforeNextTab(tabs.getTabCount())) return true;
    tabs.setSelectedIndex(Math.floorMod(tabs.getSelectedIndex() + step, tabs.getTabCount()));
    return true;
  }

  public boolean canNextTab() {
    return !gate.closed() && files.strip().getTabCount() >= (comparison.comparing() ? 1 : 2);
  }

  public boolean canToggleComment() {
    var tab = files.current();
    if (tab == null || !tab.editor.isDesignFile() || !gate.canEdit(tab)) return false;
    var action =
        tab.editor.area().getActionMap().get(RSyntaxTextAreaEditorKit.rstaToggleCommentAction);
    return action != null && action.isEnabled();
  }

  public boolean toggleComment() {
    if (!canToggleComment()) return false;
    var tab = Objects.requireNonNull(files.current()); // canToggleComment found one.
    var action =
        tab.editor.area().getActionMap().get(RSyntaxTextAreaEditorKit.rstaToggleCommentAction);
    action.actionPerformed(new ActionEvent(tab.editor.area(), ActionEvent.ACTION_PERFORMED, ""));
    return true;
  }

  private @Nullable JTextComponent clipboardTarget() {
    var menu = menus.active();
    if (menu != null) return menu.editor().area();
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (focus instanceof JTextComponent text && SwingUtilities.isDescendingFrom(text, editor))
      return text;
    if (comparison.comparing()) return comparison.text();
    var tab = files.current();
    return tab == null ? null : tab.editor.area();
  }

  public @Nullable String clipboardUnavailableReason(String id) {
    var target = clipboardTarget();
    if (target == null || !target.isEnabled()) return "Focus a text field or open a file.";
    if ((id.equals("edit.cut") || id.equals("edit.paste") || id.equals("edit.delete"))
        && !clipboardEditable(target)) return "This text cannot be edited.";
    if ((id.equals("edit.cut") || id.equals("edit.copy") || id.equals("edit.delete"))
        && target.getSelectionStart() == target.getSelectionEnd()) return "Select text first.";
    if (id.equals("edit.paste")) {
      try {
        if (!Toolkit.getDefaultToolkit()
            .getSystemClipboard()
            .isDataFlavorAvailable(DataFlavor.stringFlavor))
          return "There is no text on the clipboard.";
      } catch (HeadlessException | IllegalStateException | SecurityException unavailable) {
        return "The clipboard is not available.";
      }
    }
    return null;
  }

  /// The selected file can be write-locked even when its Swing text component is editable.
  private boolean clipboardEditable(JTextComponent target) {
    if (!target.isEditable()) return false;
    var tab = files.current();
    return tab == null || target != tab.editor.area() || gate.canEdit(tab);
  }

  public void clipboardAction(String id) {
    var target = clipboardTarget();
    if (target == null) return;
    switch (id) {
      case "edit.cut" -> target.cut();
      case "edit.copy" -> target.copy();
      case "edit.paste" -> target.paste();
      case "edit.delete" -> target.replaceSelection("");
      case "edit.select-all" -> target.selectAll();
      default -> throw new IllegalArgumentException(id);
    }
  }
}
