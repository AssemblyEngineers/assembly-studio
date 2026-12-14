package org.assemblyengine.studio.editor;

import java.awt.Graphics;
import java.awt.image.BufferedImage;
import javax.swing.Action;
import javax.swing.JMenuItem;
import org.assemblyengine.studio.actions.Actions;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

/// An RSyntaxTextArea that can paint without a window.
///
/// RSyntaxTextArea asks for its own `Graphics` while it paints, to set rendering hints. A text area
/// with no window has none, so this one hands out a scratch context instead, which lets the
/// screenshot tests paint the editor offscreen. In a real window the scratch context is never used.
public class OffscreenTextArea extends RSyntaxTextArea {
  private static final BufferedImage SCRATCH = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);

  /// A text area holding the given text.
  @SuppressWarnings("this-escape")
  public OffscreenTextArea(String text) {
    super(text);
    // RTextArea shows its caret as it is built, which starts the caret's repeating blink timer.
    // The shared timer queue then holds the caret and so the whole window until the area loses
    // focus, which an area that was never focused, or never shown, never does. The caret shows
    // again by itself when the area gains focus.
    getCaret().setVisible(false);
  }

  @Override
  protected JMenuItem createPopupMenuItem(Action action) {
    var item = super.createPopupMenuItem(action);
    if (action == getAction(UNDO_ACTION) || action == getAction(REDO_ACTION)) {
      var id = action == getAction(UNDO_ACTION) ? "edit.undo" : "edit.redo";
      item.setHideActionText(true);
      item.setText(Actions.get(id).name());
    }
    return item;
  }

  @Override
  public Graphics getGraphics() {
    var graphics = super.getGraphics();
    return graphics != null ? graphics : SCRATCH.createGraphics();
  }
}
