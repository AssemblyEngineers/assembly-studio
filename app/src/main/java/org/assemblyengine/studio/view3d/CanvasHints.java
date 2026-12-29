package org.assemblyengine.studio.view3d;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import javax.swing.JLayeredPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The two one-line hints that float at the bottom of the 3D canvas: how to use the grips, and how
/// to turn and zoom the view. At most one shows, and the grip hint wins, since it describes what
/// the pointer does now.
///
/// The hints sit on the canvas's palette layer and take no pointer events. Whether either is wanted
/// is the pane's decision. This class owns their look, their place and the camera hint's question
/// of whether the builder still needs it.
final class CanvasHints {
  // Each hint has shorter forms for a canvas too narrow for its whole line. They drop the
  // alternatives first, which the Help dialog lists, then the move a builder finds by trying.
  private static final List<String> GRIP =
      List.of("Drag a grip, or press Tab to edit with keys", "Drag a grip, or press Tab");
  private static final List<String> SCENE_SHORT =
      List.of(
          "Drag to pan. Right-drag to orbit. Scroll to zoom.",
          "Right-drag to orbit. Scroll to zoom.");
  private static final List<String> WALK_SHORT =
      List.of("Drag to look. Scroll to move. Escape to stop.", "Scroll to move. Escape to stop.");

  private final Hint grip = new Hint(GRIP, "previewGripHint");
  private final Hint camera = new Hint(sceneForms(), "previewCameraHint");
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
    camera.forms(on ? walkForms() : sceneForms());
  }

  private static List<String> sceneForms() {
    return withShortForms(ViewControls.sceneHint(), SCENE_SHORT);
  }

  private static List<String> walkForms() {
    return withShortForms(ViewControls.walkHint(), WALK_SHORT);
  }

  private static List<String> withShortForms(String whole, List<String> shorter) {
    var forms = new ArrayList<String>();
    forms.add(whole);
    forms.addAll(shorter);
    return forms;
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

  /// Leaves the camera hint undrawn while a canvas menu is open over it, and draws it again when
  /// the menu closes. The menu opens at the pointer and can reach down over the pill. The hint
  /// stays visible to Swing, so a screen reader can still read it and the layout does not move.
  void coverCamera(boolean covered) {
    camera.covered(covered);
  }

  boolean cameraCovered() {
    return camera.covered;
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

  private @Nullable Hint visible() {
    if (grip.isVisible()) return grip;
    return camera.isVisible() ? camera : null;
  }

  /// Places the visible hint centered below `top` in the room right of `left`, above the canvas
  /// floor. A pill that wrapped read as a notice and drifted off the room's middle, so a narrow
  /// room takes the hint's shorter form on one line. A room too narrow for every one-line form,
  /// such as a narrow pane beside a labeled tool rail, wraps the shortest form rather than losing
  /// the hint, and a room narrower than that form's longest word shows none.
  ///
  /// @param floorReserve height at the bottom of the canvas that a slice's notice takes
  void layout(JLayeredPane canvas, int left, int top, int gap, int floorReserve) {
    var hint = visible();
    if (hint == null) return;
    int room = canvas.getWidth() - left - 2 * gap;
    int bottom = canvas.getHeight() - gap - floorReserve;
    int width = hint.fit(room);
    if (width <= 0) {
      hint.setBounds(0, 0, 0, 0);
      return;
    }
    hint.setSize(width, Short.MAX_VALUE);
    int height = hint.getPreferredSize().height;
    // A short canvas can have room for the controls but nowhere to show the whole hint.
    if (height > bottom - top) hint.setBounds(0, 0, 0, 0);
    else
      hint.setBounds(left + (canvas.getWidth() - left - width) / 2, bottom - height, width, height);
  }

  /// The visible hint's bounds in `surface`, or none, for outline labels to keep clear of.
  @Nullable Rectangle boundsIn(JLayeredPane canvas, Component surface) {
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
    private List<String> forms;
    private boolean covered;

    Hint(List<String> forms, String name) {
      super(forms.getFirst());
      this.forms = List.copyOf(forms);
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
      // A text area's accessible context reads the area's place on screen when it is created. Made
      // during layout, while the canvas is joining or leaving a window, that read can fail inside
      // AWT, so the context is made here, before the hint is ever shown.
      getAccessibleContext();
    }

    /// Words the hint with `next`, longest first, starting from the whole form.
    void forms(List<String> next) {
      forms = List.copyOf(next);
      setText(forms.getFirst());
      // A shortened hint still offers every control to a screen reader.
      getAccessibleContext().setAccessibleDescription(null);
    }

    /// Takes the longest form that fits `room` on one line, or else the shortest form wrapped to
    /// `room`, and returns the pill's width. Returns 0 when even a word of the shortest form does
    /// not fit.
    int fit(int room) {
      var metrics = getFontMetrics(getFont());
      int frame = frame();
      for (var form : forms) {
        int width = metrics.stringWidth(form) + frame;
        if (width <= room) return use(form, width);
      }
      var shortest = forms.getLast();
      int word = 0;
      for (var part : shortest.split(" ")) word = Math.max(word, metrics.stringWidth(part));
      return word + frame <= room ? use(shortest, room) : 0;
    }

    /// The pill's width beyond its text. The text area lays a line out a little wider than the
    /// string, so it would wrap at the string's exact width.
    private int frame() {
      var insets = getInsets();
      return insets.left + insets.right + StudioTheme.px("space-4");
    }

    private int use(String form, int width) {
      if (!form.equals(getText())) setText(form);
      getAccessibleContext()
          .setAccessibleDescription(form.equals(forms.getFirst()) ? null : forms.getFirst());
      return width;
    }

    void covered(boolean next) {
      if (covered == next) return;
      covered = next;
      repaint();
    }

    @Override
    public void paint(Graphics graphics) {
      if (!covered) super.paint(graphics);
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
