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
  private final boolean stackWhenCrowded;
  private final int gap = StudioTheme.px("space-6");
  private int settledHeight;

  WrappingNoticeRow(Prose text, JComponent actions) {
    this(text, actions, false);
  }

  WrappingNoticeRow(Prose text, JComponent actions, boolean stackWhenCrowded) {
    super(null);
    setOpaque(false);
    this.text = text;
    this.actions = actions;
    this.stackWhenCrowded = stackWhenCrowded;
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
    boolean stacked = stacked(width, buttons);
    int height = rowHeight(textHeight(textWidth(width, buttons, stacked)), buttons, stacked);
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

  private boolean stacked(int width, Dimension buttons) {
    if (!stackWhenCrowded || buttons.width == 0) return false;
    // The selection notice has one action. Give its sentence the full width when both cannot
    // share a line, so a long action label never forces the sentence into a narrow column.
    int sentence = text.getFontMetrics(text.getFont()).stringWidth(text.getText());
    return sentence + gap + buttons.width > width;
  }

  private int textWidth(int width, Dimension buttons, boolean stacked) {
    return Math.max(1, stacked || buttons.width == 0 ? width : width - buttons.width - gap);
  }

  private int textHeight(int width) {
    text.setWidthHint(width);
    return text.getPreferredSize().height;
  }

  private int rowHeight(int textHeight, Dimension buttons, boolean stacked) {
    return stacked ? textHeight + gap + buttons.height : Math.max(textHeight, buttons.height);
  }

  @Override
  public void doLayout() {
    var buttons = actions.getPreferredSize();
    int width = getWidth();
    boolean stacked = stacked(width, buttons);
    int room = textWidth(width, buttons, stacked);
    int textHeight = textHeight(room);
    int height = rowHeight(textHeight, buttons, stacked);
    int buttonWidth = stacked ? Math.min(width, buttons.width) : buttons.width;
    text.setBounds(0, stacked ? 0 : (height - textHeight) / 2, room, textHeight);
    int buttonY = stacked ? textHeight + gap : (height - buttons.height) / 2;
    actions.setBounds(width - buttonWidth, buttonY, buttonWidth, buttons.height);
    // A sentence that wrapped differently after a resize needs a different row height.
    if (height != settledHeight && getParent() != null) {
      settledHeight = height;
      revalidate();
    }
  }
}
