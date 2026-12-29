package org.assemblyengine.studio.ui;

import java.awt.Dialog;
import java.awt.Graphics;
import java.awt.GraphicsConfiguration;
import java.awt.Window;
import javax.swing.JDialog;
import org.jspecify.annotations.Nullable;

/// A dialog that can be see-through without flashing what is behind it.
///
/// Nothing inside a see-through card is opaque, so Swing sends every repaint in it, such as each
/// step of a progress rail, up to the window. A see-through [Window] paints by first filling the
/// area with clear pixels on the screen itself. Until its content is drawn again, the person sees
/// through that hole to the window behind, such as the colors of the 3D view.
class SeeThroughDialog extends JDialog {
  SeeThroughDialog(@Nullable Window owner, String title, Dialog.ModalityType modality) {
    super(owner, title, modality);
  }

  SeeThroughDialog(
      @Nullable Window owner,
      String title,
      Dialog.ModalityType modality,
      @Nullable GraphicsConfiguration configuration) {
    super(owner, title, modality, configuration);
  }

  /// Leaves out the clearing step of a see-through window. The root pane covers the whole window
  /// and is drawn in a cleared buffer that replaces the pixels on the screen, clear ones included,
  /// so the step has no use here.
  @Override
  public void paint(Graphics graphics) {
    if (isOpaque()) {
      super.paint(graphics);
      return;
    }
    var root = getRootPane();
    var content = graphics.create(root.getX(), root.getY(), root.getWidth(), root.getHeight());
    try {
      root.paint(content);
    } finally {
      content.dispose();
    }
  }
}
