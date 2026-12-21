package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import javax.swing.JLayeredPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Ui;

/// The two one-line hints that float at the bottom of the 3D canvas: how to use the grips, and how
/// to turn and zoom the view. At most one shows, and the grip hint wins, since it describes what
/// the pointer does now.
///
/// The hints sit on the canvas's palette layer and take no pointer events. Whether either is wanted
/// is the pane's decision. This class owns their look, their place and the camera hint's question
/// of whether the builder still needs it.
final class CanvasHints {
  private final JTextArea grip =
      new Hint("Drag a grip, or press Tab to edit with keys", "previewGripHint");
  private final JTextArea camera = new Hint(ViewControls.sceneHint(), "previewCameraHint");
  private BooleanSupplier cameraWanted = () -> false;
  private Runnable cameraUsed = () -> {};

  void mountOn(JLayeredPane canvas) {
    canvas.add(grip, JLayeredPane.PALETTE_LAYER);
    canvas.add(camera, JLayeredPane.PALETTE_LAYER);
  }

  /// Shows the camera hint while `wanted` says the builder has not yet turned or zoomed, and runs
  /// `used` the first time they do. `wanted` is asked again at each change.
  void cameraHint(BooleanSupplier wanted, Runnable used) {
    cameraWanted = Objects.requireNonNull(wanted);
    cameraUsed = Objects.requireNonNull(used);
  }

  /// Words the camera hint for walking or for orbiting.
  void walking(boolean on) {
    camera.setText(on ? ViewControls.walkHint() : ViewControls.sceneHint());
  }

  boolean cameraWanted() {
    return cameraWanted.getAsBoolean();
  }

  void cameraUsed() {
    cameraUsed.run();
  }

  boolean gripVisible() {
    return grip.isVisible();
  }

  boolean cameraVisible() {
    return camera.isVisible();
  }

  /// Returns whether the grip hint's visibility changed.
  boolean showGrip(boolean show) {
    if (grip.isVisible() == show) return false;
    grip.setVisible(show);
    return true;
  }

  /// Returns whether the camera hint's visibility changed.
  boolean showCamera(boolean show) {
    if (camera.isVisible() == show) return false;
    camera.setVisible(show);
    return true;
  }

  private JTextArea visible() {
    if (grip.isVisible()) return grip;
    return camera.isVisible() ? camera : null;
  }

  /// Places the visible hint centered below `top`, to the right of `left`, above the canvas floor.
  ///
  /// @param floorReserve height at the bottom of the canvas that a slice's notice takes
  void layout(JLayeredPane canvas, int left, int top, int gap, int floorReserve) {
    var hint = visible();
    if (hint == null) return;
    var insets = hint.getInsets();
    int room = canvas.getWidth() - left - 2 * gap;
    int bottom = canvas.getHeight() - gap - floorReserve;
    if (room <= insets.left + insets.right) {
      hint.setBounds(0, 0, 0, 0);
      return;
    }
    var metrics = hint.getFontMetrics(hint.getFont());
    int width =
        Math.min(
            room,
            metrics.stringWidth(hint.getText())
                + insets.left
                + insets.right
                + StudioTheme.px("space-4"));
    hint.setSize(width, Short.MAX_VALUE);
    int height = hint.getPreferredSize().height;
    // A short canvas can have room for the controls but nowhere to show the whole hint.
    if (height > bottom - top) hint.setBounds(0, 0, 0, 0);
    else
      hint.setBounds(left + (canvas.getWidth() - left - width) / 2, bottom - height, width, height);
  }

  /// The visible hint's bounds in `surface`, or none, for outline labels to keep clear of.
  Rectangle boundsIn(JLayeredPane canvas, Component surface) {
    var hint = visible();
    if (hint == null || hint.getBounds().isEmpty()) return null;
    return SwingUtilities.convertRectangle(canvas, hint.getBounds(), surface);
  }

  /// Adds the bounds, in `surface`, of each visible hint to `into`.
  void addFloatingBounds(JLayeredPane canvas, Component surface, List<Rectangle> into) {
    if (grip.getParent() == canvas && grip.isVisible())
      into.add(SwingUtilities.convertRectangle(canvas, grip.getBounds(), surface));
    if (camera.isVisible())
      into.add(SwingUtilities.convertRectangle(canvas, camera.getBounds(), surface));
  }

  private static final class Hint extends JTextArea {
    Hint(String text, String name) {
      super(text);
      setName(name);
      setEditable(false);
      setFocusable(false);
      setLineWrap(true);
      setWrapStyleWord(true);
      setFont(StudioTheme.font("ui-small"));
      StudioTheme.fg(this, "text-secondary");
      setBorder(
          Ui.pad(
              StudioTheme.px("space-4"),
              StudioTheme.px("space-8"),
              StudioTheme.px("space-4"),
              StudioTheme.px("space-8")));
      // A pill like the outline's label, so everything that floats over the scene is one family.
      setOpaque(false);
      setVisible(false);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      float arc = Math.min(getHeight(), StudioTheme.px("radius-pane") * 2f);
      var pill = new RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
      g.setColor(StudioTheme.color("surface-raised"));
      g.fill(pill);
      g.setColor(StudioTheme.color("border-subtle"));
      g.draw(pill);
      g.dispose();
      super.paintComponent(graphics);
    }

    @Override
    public boolean contains(int x, int y) {
      return false;
    }
  }
}
