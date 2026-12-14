package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;

/// A notice row whose sentence wraps to a second line before any button is hidden or clipped.
///
/// The buttons keep their own width at the trailing edge and the sentence takes what is left, so a
/// narrow preview grows the row in height and never pushes Cancel loading or Retry out of sight.
final class WrappingNoticeRow extends StudioPanel {
  private final Prose text;
  private final JComponent actions;
  private final int gap = StudioTheme.px("space-6");
  private int settledHeight;

  WrappingNoticeRow(Prose text, JComponent actions) {
    super(null);
    setOpaque(false);
    this.text = text;
    this.actions = actions;
    add(text);
    add(actions);
  }

  @Override
  public Dimension getPreferredSize() {
    int width = availableWidth();
    var buttons = actions.getPreferredSize();
    if (width <= 0) {
      // Before the first layout there is no width to wrap to: ask for one line.
      text.setWidthHint(0);
      var one = text.getPreferredSize();
      return new Dimension(one.width + gap + buttons.width, Math.max(one.height, buttons.height));
    }
    int height = heightAt(width, buttons);
    settledHeight = height;
    return new Dimension(width, height);
  }

  private int availableWidth() {
    int inset = 0;
    for (var parent = getParent(); parent != null; parent = parent.getParent()) {
      var border = parent.getInsets();
      inset += border.left + border.right;
      if (parent instanceof View3dPane && parent.getWidth() > 0)
        return Math.max(1, parent.getWidth() - inset);
    }
    return getWidth();
  }

  private int heightAt(int width, Dimension buttons) {
    int room = Math.max(1, width - (buttons.width > 0 ? buttons.width + gap : 0));
    text.setWidthHint(room);
    return Math.max(text.getPreferredSize().height, buttons.height);
  }

  @Override
  public void doLayout() {
    var buttons = actions.getPreferredSize();
    int width = getWidth();
    int room = Math.max(1, width - (buttons.width > 0 ? buttons.width + gap : 0));
    text.setWidthHint(room);
    int textHeight = text.getPreferredSize().height;
    int height = Math.max(textHeight, buttons.height);
    text.setBounds(0, (height - textHeight) / 2, room, textHeight);
    actions.setBounds(
        width - buttons.width, (height - buttons.height) / 2, buttons.width, buttons.height);
    // A sentence that wrapped differently after a resize needs a different row height.
    if (height != settledHeight && getParent() != null) {
      settledHeight = height;
      revalidate();
    }
  }
}
