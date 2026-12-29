package org.assemblyengine.studio.ui;

import java.awt.AlphaComposite;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.event.HierarchyEvent;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// Short transitions for a control answering the pointer, or a selection moving within one control.
///
/// Motion is off until the application turns it on with [#enable], so tests, screenshot captures
/// and any other code that builds components without starting Studio paint the final state of every
/// change at once. `-Dstudio.reducedMotion=true` keeps it off in a running Studio as well.
///
/// Durations and the curve come from the `motion` group of `tokens.json`. See [Value].
public final class Motion {
  /// The system property that keeps every transition instant.
  public static final String REDUCED = "studio.reducedMotion";

  /// The fast duration token, for hover, press and a popup fading in.
  public static final String FAST = "motion-fast";

  /// The standard duration token, for a selection sliding within a control.
  public static final String STANDARD = "motion-standard";

  // Sixty frames a second. A tick only repaints one control, so a shorter period buys nothing a
  // display can show.
  private static final int FRAME_MILLIS = 1000 / 60;

  // Read on the event dispatch thread only, like every component this class animates.
  private static boolean enabled;

  private static float @Nullable [] curve;

  private Motion() {}

  /// Turns transitions on or off. Only the Reduce motion preference, which Studio's main entry
  /// point applies at startup, should call this.
  public static void enable(boolean on) {
    enabled = on;
  }

  /// Whether a change animates rather than jumping to its end.
  public static boolean enabled() {
    return enabled && !Boolean.getBoolean(REDUCED);
  }

  /// The eased progress for a linear one, on the `motion-ease-out` curve.
  static float ease(float linear) {
    if (linear <= 0f) return 0f;
    if (linear >= 1f) return 1f;
    if (curve == null) curve = Tokens.get().curve("motion-ease-out");
    return bezier(curve, linear);
  }

  /// Solves a CSS `cubic-bezier` for the curve parameter whose x is `x`, then returns its y.
  static float bezier(float[] points, float x) {
    float low = 0f;
    float high = 1f;
    float t = x;
    // Bisection always converges, and eighteen halvings leave an error far below one pixel or one
    // step of alpha.
    for (int step = 0; step < 18; step++) {
      float at = cubic(points[0], points[2], t);
      if (Math.abs(at - x) < 1e-4f) break;
      if (at < x) low = t;
      else high = t;
      t = (low + high) / 2f;
    }
    return cubic(points[1], points[3], t);
  }

  private static float cubic(float first, float second, float t) {
    float rest = 1f - t;
    return 3f * rest * rest * t * first + 3f * rest * t * t * second + t * t * t;
  }

  /// A level that follows a button's pointer state: 0 at rest, 1 under the pointer and 2 pressed.
  ///
  /// A press shows at once, since a press that lags reads as a missed click. Hover and release ease
  /// over `motion-fast`. A disabled button rests.
  public static Value pointer(AbstractButton button) {
    var level = new Value(button, FAST, pointerLevel(button));
    button.addChangeListener(event -> {
      float target = pointerLevel(button);
      if (target >= 2f) level.jump(target);
      else level.animateTo(target);
    });
    return level;
  }

  private static float pointerLevel(AbstractButton button) {
    if (!button.isEnabled()) return 0f;
    var model = button.getModel();
    if (model.isPressed()) return 2f;
    return model.isRollover() ? 1f : 0f;
  }

  /// Fills a shape for a [#pointer] level: `surface-hover` faded in up to 1, then `surface-pressed`
  /// faded in over it up to 2. With `pressOnly`, for a control whose resting fill is already a
  /// selection, only the press shows.
  public static void fill(Graphics2D g, float level, Shape shape, boolean pressOnly) {
    if (level <= 0f) return;
    Composite was = g.getComposite();
    try {
      if (!pressOnly) {
        g.setComposite(AlphaComposite.SrcOver.derive(Math.min(1f, level)));
        g.setColor(StudioTheme.color("surface-hover"));
        g.fill(shape);
      }
      if (level > 1f) {
        g.setComposite(AlphaComposite.SrcOver.derive(Math.min(1f, level - 1f)));
        g.setColor(StudioTheme.color("surface-pressed"));
        g.fill(shape);
      }
    } finally {
      g.setComposite(was);
    }
  }

  /// A float that eases toward a target on the event dispatch thread and repaints its owner.
  ///
  /// Asking for a new target while moving starts from where the value is, so a pointer passing
  /// quickly over a row of buttons never snaps. The value jumps instead of moving when motion is
  /// off or the owner is not showing: a component painted to an image, or one a test checks right
  /// after a change, always sees the end state. The timer stops when the value arrives and when the
  /// owner leaves the screen, since a running Swing timer keeps the application alive.
  public static final class Value {
    private final JComponent owner;
    private final int millis;
    private final BooleanSupplier live;
    private final LongSupplier clock;
    private final Timer timer;
    private Runnable ticked = () -> {};
    private float from;
    private float to;
    private float value;
    private long start;

    /// A value over a duration token, such as [#FAST] or [#STANDARD].
    public Value(JComponent owner, String durationToken, float initial) {
      this(owner, Tokens.get().millis(durationToken), initial, owner::isShowing);
    }

    Value(JComponent owner, int millis, float initial, BooleanSupplier live) {
      this(owner, millis, initial, live, System::nanoTime);
    }

    /// A value read against `clock`, in nanoseconds, so a test can step time itself.
    Value(JComponent owner, int millis, float initial, BooleanSupplier live, LongSupplier clock) {
      this.owner = owner;
      this.millis = millis;
      this.live = live;
      this.clock = clock;
      from = to = value = initial;
      timer = new Timer(FRAME_MILLIS, event -> tick());
      timer.setCoalesce(true);
      owner.addHierarchyListener(event -> {
        if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !live.getAsBoolean())
          jump(to);
      });
    }

    /// The current value.
    public float get() {
      return value;
    }

    /// Where the value is going, or where it is when it is still.
    public float target() {
      return to;
    }

    /// Whether the value is moving.
    public boolean running() {
      return timer.isRunning();
    }

    /// Moves toward a target, or jumps to it when motion is off or the owner is not showing.
    public void animateTo(float target) {
      if (target == to && (timer.isRunning() || value == target)) return;
      if (!enabled() || millis <= 0 || !live.getAsBoolean()) {
        jump(target);
        return;
      }
      from = value;
      to = target;
      start = clock.getAsLong();
      if (!timer.isRunning()) timer.start();
    }

    /// Runs `listener` after each step of a movement, for an owner that must lay out again rather
    /// than only repaint. A jump does not run it, since the code that jumps already knows.
    void whenTicked(Runnable listener) {
      ticked = listener;
    }

    /// Sets the value at once and stops any movement.
    public void jump(float target) {
      timer.stop();
      boolean changed = value != target;
      from = to = value = target;
      if (changed) owner.repaint();
    }

    /// One step of a movement. The timer calls it every frame; a test with its own clock may too.
    void tick() {
      if (!live.getAsBoolean()) {
        jump(to);
        return;
      }
      float linear = (clock.getAsLong() - start) / 1_000_000f / millis;
      if (linear >= 1f) {
        timer.stop();
        value = to;
      } else {
        value = from + (to - from) * ease(linear);
      }
      owner.repaint();
      ticked.run();
    }
  }
}
