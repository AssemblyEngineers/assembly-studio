package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.swing.JComponent;
import javax.swing.JSplitPane;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// The divider of a [Splitter] easing to where showing or hiding one of its panes puts it.
///
/// Whoever shows or hides the pane has already changed its visibility, focus and sizes, so only the
/// drawing of the split follows, over `motion-standard` on the ease-out curve. A pane that arrives
/// keeps the size it will settle at and slides in behind the moving divider, so its content does
/// not lay out again on every frame. A pane that leaves is already hidden, so a picture of its last
/// frame slides out in its place. The pane that stays fills the rest at each step.
///
/// The edge is where the first pane ends along the split's axis. With only the first pane showing
/// it is the far end. With only the second showing it is one gap before the start, so the second
/// pane begins at zero. Every edge between those is an arrangement the split could hold, which is
/// what lets a glide turn around from wherever it is.
///
/// A glide starts only when exactly one pane appears or disappears. Swapping one pane for the
/// other, as the compact source and preview switch does, stays instant.
final class DividerGlide {
  private final Splitter split;
  private final BooleanSupplier live;
  private final Motion.Value progress;
  private int distance;
  private int from;
  private int edge;
  private boolean known;
  private boolean firstShown;
  private boolean secondShown;
  private boolean firstArriving;
  private boolean secondArriving;
  private boolean gliding;
  private @Nullable Ghost firstGhost;
  private @Nullable Ghost secondGhost;
  private @Nullable Ghost heldFirst;
  private @Nullable Ghost heldSecond;

  DividerGlide(Splitter split) {
    this(split, Tokens.get().millis(Motion.STANDARD), split::isShowing, System::nanoTime);
  }

  DividerGlide(Splitter split, int millis, BooleanSupplier live, LongSupplier clock) {
    this.split = split;
    this.live = live;
    progress = new Motion.Value(split, millis, 1f, live, clock);
    // A step moves panes, so the whole arrangement lays out again rather than only repainting.
    progress.whenTicked(() -> {
      split.revalidate();
      if (!progress.running()) split.glideEnded();
    });
  }

  /// Notes the panes the coming layout shows and `distance`, the divider's place when both show.
  /// Starts, turns or ends a glide, and returns whether the split is gliding.
  boolean prepare(boolean first, boolean second, int distance) {
    this.distance = distance;
    int extent = extent();
    // A glide that has reached its end is over before the next change is looked at.
    if (gliding && !progress.running() && progress.get() >= 1f) stop();
    if (known && (first != firstShown || second != secondShown)) change(first, second);
    firstShown = first;
    secondShown = second;
    known = extent > 0;
    heldFirst = heldSecond = null;
    if (gliding && !progress.running() && progress.get() >= 1f) stop();
    return gliding;
  }

  private void change(boolean first, boolean second) {
    boolean firstChanged = first != firstShown;
    boolean secondChanged = second != secondShown;
    if (firstChanged == secondChanged || !Motion.enabled() || !live.getAsBoolean()) {
      stop();
      return;
    }
    // Only the pane that changed arrives or leaves. The other one, staying, reflows into the
    // room left over, whatever the previous glide did with it.
    firstArriving = firstChanged && first;
    secondArriving = secondChanged && second;
    if (firstChanged) {
      firstGhost = first ? null : held(heldFirst, split.getLeftComponent());
    }
    if (secondChanged) {
      secondGhost = second ? null : held(heldSecond, split.getRightComponent());
    }
    // From the edge last drawn, so a second change during a glide turns it without a jump.
    from = edge;
    gliding = true;
    progress.jump(0f);
    progress.animateTo(1f);
  }

  private static @Nullable Ghost held(@Nullable Ghost picture, Component pane) {
    return picture != null ? picture : Ghost.of(pane);
  }

  /// Takes the picture of a pane that is about to be hidden, before anything inside it is hidden
  /// too. A pane whose own content is hidden first would otherwise leave as an empty card.
  void hold(boolean first) {
    if (!Motion.enabled() || !known || !live.getAsBoolean()) return;
    if (first) heldFirst = Ghost.of(split.getLeftComponent());
    else heldSecond = Ghost.of(split.getRightComponent());
  }

  /// Records where a split at rest drew its edge, for the next glide to start from.
  void settle(boolean first, boolean second) {
    var left = split.getLeftComponent();
    edge = first && second ? along(left.getWidth(), left.getHeight()) : restingEdge(first, second);
  }

  private int restingEdge(boolean first, boolean second) {
    if (first && second) return distance;
    return first || !second ? extent() : -split.rest();
  }

  /// Forgets the panes shown, for a split that is hidden and will not be drawn until shown again.
  void forget() {
    stop();
    known = false;
  }

  boolean gliding() {
    return gliding;
  }

  /// Whether the edge has yet to arrive. A glide that has arrived still counts as gliding until the
  /// split is next placed.
  boolean moving() {
    return gliding && (progress.running() || progress.get() < 1f);
  }

  /// One step of the glide, for a test that keeps its own clock.
  void step() {
    progress.tick();
  }

  private void stop() {
    gliding = false;
    firstArriving = secondArriving = false;
    firstGhost = secondGhost = null;
    progress.jump(1f);
  }

  /// Places both panes and the divider for the current step.
  void layout() {
    int extent = extent();
    int gap = split.rest();
    edge = Math.round(from + (restingEdge(firstShown, secondShown) - from) * progress.get());
    if (firstShown) {
      int size = firstArriving ? settledFirst(extent) : edge;
      place(split.getLeftComponent(), edge - size, size);
    }
    if (secondShown) {
      int size = secondArriving ? settledSecond(extent) : extent - edge - gap;
      place(split.getRightComponent(), edge + gap, size);
    }
    place(((BasicSplitPaneUI) split.getUI()).getDivider(), edge, gap);
  }

  private int settledFirst(int extent) {
    return secondShown ? distance : extent;
  }

  private int settledSecond(int extent) {
    return firstShown ? extent - distance - split.rest() : extent;
  }

  /// How much larger the second pane is now than it will be once the glide ends.
  int secondLag() {
    if (!gliding || !secondShown) return 0;
    var right = split.getRightComponent();
    return along(right.getWidth(), right.getHeight()) - settledSecond(extent());
  }

  /// Draws the picture of a pane that is leaving, beside the edge it leaves through.
  void paint(Graphics graphics) {
    if (!gliding) return;
    if (firstGhost != null) {
      int size = along(firstGhost.width(), firstGhost.height());
      firstGhost.paint(graphics, horizontal(), edge - size);
    }
    if (secondGhost != null) secondGhost.paint(graphics, horizontal(), edge + split.rest());
  }

  private void place(Component component, int start, int size) {
    int length = Math.max(0, size);
    if (horizontal()) component.setBounds(start, 0, length, split.getHeight());
    else component.setBounds(0, start, split.getWidth(), length);
  }

  private boolean horizontal() {
    return split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
  }

  private int extent() {
    return along(split.getWidth(), split.getHeight());
  }

  private int along(int width, int height) {
    return horizontal() ? width : height;
  }

  /// The last frame of a pane, kept at the display's scale so it stays sharp while it slides out.
  private record Ghost(BufferedImage image, int width, int height) {
    static @Nullable Ghost of(Component component) {
      int width = component.getWidth();
      int height = component.getHeight();
      if (!(component instanceof JComponent pane) || width <= 0 || height <= 0) return null;
      var configuration = pane.getGraphicsConfiguration();
      var scale = configuration == null ? null : configuration.getDefaultTransform();
      double sx = scale == null ? 1 : scale.getScaleX();
      double sy = scale == null ? 1 : scale.getScaleY();
      var image =
          new BufferedImage(
              (int) Math.ceil(width * sx),
              (int) Math.ceil(height * sy),
              BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      g.scale(sx, sy);
      // A hidden pane still paints: only its own visibility changed, and its children keep the
      // bounds of the last layout.
      pane.paint(g);
      g.dispose();
      return new Ghost(image, width, height);
    }

    void paint(Graphics graphics, boolean horizontal, int start) {
      var g = (Graphics2D) graphics;
      if (horizontal) g.drawImage(image, start, 0, width, height, null);
      else g.drawImage(image, 0, start, width, height, null);
    }
  }
}
