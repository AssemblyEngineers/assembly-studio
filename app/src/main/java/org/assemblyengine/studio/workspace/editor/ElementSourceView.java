package org.assemblyengine.studio.workspace.editor;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import javax.swing.text.JTextComponent;
import org.jspecify.annotations.Nullable;

/// Keeps the picked declaration and its body in view across viewport layout. Scrolling away, moving
/// the caret or editing releases the reveal, so reflow leaves the builder's view alone.
public final class ElementSourceView implements DocumentListener {
  private final JTextComponent area;
  private final JViewport viewport;
  private Dimension extent = new Dimension();
  private Dimension viewSize = new Dimension();
  private @Nullable Rectangle declaration;
  private int shownBottom;
  private int lastLine;
  private boolean includeBody;
  private boolean pending;

  public ElementSourceView(JTextComponent area, JViewport viewport) {
    this.area = area;
    this.viewport = viewport;
    viewport.addChangeListener(event -> viewportChanged());
    area.addCaretListener(event -> clear());
    area.getDocument().addDocumentListener(this);
    area.addPropertyChangeListener(
        "document",
        event -> {
          clear();
          if (event.getOldValue() instanceof Document old) old.removeDocumentListener(this);
          if (event.getNewValue() instanceof Document next) next.addDocumentListener(this);
        });
  }

  /// The editor has already placed the caret at the declaration. It may not have a viewport size
  /// yet, as when the jump has just opened a tab or the source pane is hidden.
  public void reveal(int lastLine) {
    this.lastLine = lastLine;
    declaration = null;
    includeBody = true;
    extent = viewport.getExtentSize();
    viewSize = viewport.getViewSize();
    afterLayout();
  }

  void clear() {
    lastLine = 0;
  }

  private void viewportChanged() {
    if (lastLine == 0) return;
    var nextExtent = viewport.getExtentSize();
    var nextSize = viewport.getViewSize();
    if (!nextExtent.equals(extent) || !nextSize.equals(viewSize)) {
      extent = nextExtent;
      viewSize = nextSize;
      afterLayout();
    } else if (!pending && declaration != null) scrolled(viewport.getViewRect());
  }

  private void scrolled(Rectangle visible) {
    if (!visible.contains(declaration)) clear();
    // The builder can also choose to leave just the declaration in view.
    else if (visible.y + visible.height < shownBottom) includeBody = false;
  }

  private void afterLayout() {
    if (pending) return;
    pending = true;
    // A scroll pane can adjust both extent and position in one layout pass. Use the final text
    // geometry and let an ordinary scroll in unchanged geometry release the reveal.
    SwingUtilities.invokeLater(() -> {
      pending = false;
      if (lastLine != 0 && extent.width > 0 && extent.height > 0) keepInView();
    });
  }

  private void keepInView() {
    var document = area.getDocument();
    var root = document.getDefaultRootElement();
    var last = root.getElement(Math.min(lastLine, root.getElementCount()) - 1);
    try {
      var start = area.modelToView2D(area.getCaretPosition());
      var end = area.modelToView2D(Math.min(last.getEndOffset() - 1, document.getLength()));
      if (start == null || end == null) return;
      declaration = start.getBounds();
      declaration.width = 1;
      declaration.height = Math.min(declaration.height, extent.height);
      var bodyEnd = end.getBounds();
      var visible = viewport.getViewRect();
      // For a tall block keep its start and as many following rows as fit. A block already in
      // view keeps its position.
      shownBottom =
          includeBody
              ? Math.min(bodyEnd.y + bodyEnd.height, declaration.y + extent.height)
              : declaration.y + declaration.height;
      int y = Math.clamp(visible.y, shownBottom - extent.height, declaration.y);
      int x = Math.clamp(visible.x, declaration.x - extent.width + 1, declaration.x);
      if (x != visible.x || y != visible.y) viewport.setViewPosition(new Point(x, y));
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  @Override
  public void insertUpdate(DocumentEvent event) {
    clear();
  }

  @Override
  public void removeUpdate(DocumentEvent event) {
    clear();
  }

  @Override
  public void changedUpdate(DocumentEvent event) {
    clear();
  }
}
