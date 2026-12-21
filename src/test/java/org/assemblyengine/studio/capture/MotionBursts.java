package org.assemblyengine.studio.capture;

import java.awt.Color;
import java.awt.Component;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Motion;
import org.assemblyengine.studio.workspace.WorkspaceFrame;

/// Frames across transitions with motion on.
///
/// Each burst starts a transition on the event dispatch thread and then paints the window every few
/// milliseconds until the motion tokens' longest duration has passed. The frames are painted
/// offscreen on the event dispatch thread, so they show what Swing would draw at that instant. They
/// cannot show tearing or flicker the window server adds.
final class MotionBursts {
  private static final int FRAMES = 16;
  private static final long INTERVAL_MILLIS = 20;

  private MotionBursts() {}

  static void record(Walkthroughs walks, WalkFocus focus) throws Exception {
    var preferences = walks.preferences();
    var site = walks.checkout().resolve("demo/sites/neotrains-east");
    JFrame frame =
        CaptureStage.ask(() ->
            new WorkspaceFrame(
                DemoSite.open(site), path -> {}, StudioTheme::switchTo, null, null, preferences));
    var stage = walks.workspace(frame);
    var walk = new Walk(walks.output("motion", "steps"), focus, stage);
    try {
      walk.focusOn(frame.getRootPane());
      walk.note("motion enabled at start: " + CaptureStage.ask(Motion::enabled));
      var root = frame.getRootPane();
      var left = new Rectangle(0, 0, 820, 900);
      burst(walks, stage, "pane-collapse", left, () -> walk.press("view.site"));
      burst(walks, stage, "pane-expand", left, () -> walk.press("view.site"));
      regionBursts(walks, stage, walk);
      var modes = modeBar(walk);
      burst(walks, stage, "mode-tab", around(modes, root, 8), () -> walk.press("scene.mode-plan"));
      var layout = walk.button("Layout");
      burst(
          walks,
          stage,
          "hover-fill",
          around(layout, root, 6),
          () -> walk.hover(layout, Walk.centre(layout)));
      burst(walks, stage, "hover-leave", around(layout, root, 6), () -> walk.leave(layout));
      walk.action("app.reduce-motion");
      walk.note("motion enabled after Reduce motion: " + CaptureStage.ask(Motion::enabled));
      burst(
          walks,
          stage,
          "reduced-mode-tab",
          around(modes, root, 8),
          () -> walk.press("scene.mode-elevation"));
      burst(
          walks,
          stage,
          "reduced-hover-fill",
          around(layout, root, 6),
          () -> walk.hover(layout, Walk.centre(layout)));
      burst(walks, stage, "reduced-pane-collapse", left, () -> walk.press("view.site"));
      burst(walks, stage, "reduced-pane-expand", left, () -> walk.press("view.site"));
      walk.action("app.reduce-motion");
      walk.note("motion enabled after turning it back on: " + CaptureStage.ask(Motion::enabled));
    } finally {
      Walkthroughs.close(frame);
    }
  }

  /// Showing, expanding, restoring and closing the bottom drawer, and expanding the preview and
  /// restoring it. Each frame is the whole window, since these move every card at once.
  private static void regionBursts(Walkthroughs walks, CaptureStage stage, Walk walk)
      throws Exception {
    var window = new Rectangle(0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
    String[][] steps = {
      {"drawer-open", "view.runs"},
      {"drawer-expand", "studio.expand-drawer"},
      {"drawer-restore", "studio.expand-drawer"},
      {"drawer-close", "studio.close-drawer"},
      {"preview-expand", "studio.preview"},
      {"preview-restore", "studio.preview"},
    };
    for (var step : steps) {
      String refusal = walk.refusal(step[1]);
      if (refusal != null) {
        walk.note(step[0] + " skipped, " + step[1] + " unavailable: " + refusal);
        continue;
      }
      burst(walks, stage, step[0], window, () -> run(walk, step[1]));
    }
  }

  /// Runs a command through the registry later, so the burst's clock starts with it.
  private static void run(Walk walk, String id) {
    EventQueue.invokeLater(() -> walk.workspace().run(id));
  }

  /// A transition the burst starts. It runs on the walk's thread and only queues work on the event
  /// dispatch thread, so the burst's clock starts with the transition.
  interface Trigger {
    void start() throws Exception;
  }

  private static void burst(
      Walkthroughs walks, CaptureStage stage, String name, Rectangle crop, Trigger trigger)
      throws Exception {
    var folder = Files.createDirectories(walks.output("motion", name));
    var frames = new ArrayList<BufferedImage>();
    var times = new ArrayList<Long>();
    CaptureStage.settle();
    frames.add(crop(stage.paintFrame(), crop));
    times.add(0L);
    long start = System.nanoTime();
    trigger.start();
    for (int frame = 1; frame <= FRAMES; frame++) {
      long due = start + frame * INTERVAL_MILLIS * 1_000_000;
      long wait = (due - System.nanoTime()) / 1_000_000;
      if (wait > 0) Thread.sleep(wait);
      frames.add(crop(stage.paintFrame(), crop));
      times.add((System.nanoTime() - start) / 1_000_000);
    }
    for (int index = 0; index < frames.size(); index++)
      ImageIO.write(
          frames.get(index),
          "png",
          folder.resolve(String.format(Locale.ROOT, "frame-%02d.png", index)).toFile());
    ImageIO.write(strip(frames, times), "png", folder.resolve("strip.png").toFile());
    Files.writeString(folder.resolve("times.txt"), times + "\n");
    CaptureStage.settle();
  }

  /// The frames side by side in rows of four, each labelled with its time after the trigger.
  private static BufferedImage strip(List<BufferedImage> frames, List<Long> times) {
    int columns = 4;
    int width = frames.getFirst().getWidth();
    int height = frames.getFirst().getHeight();
    int label = 18;
    int rows = (frames.size() + columns - 1) / columns;
    var strip =
        new BufferedImage(
            columns * (width + 4), rows * (height + label + 4), BufferedImage.TYPE_INT_RGB);
    var g = strip.createGraphics();
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setColor(Color.DARK_GRAY);
    g.fillRect(0, 0, strip.getWidth(), strip.getHeight());
    g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
    for (int index = 0; index < frames.size(); index++) {
      int x = (index % columns) * (width + 4);
      int y = (index / columns) * (height + label + 4);
      g.setColor(Color.WHITE);
      g.drawString(
          String.format(Locale.ROOT, "#%02d %d ms", index, times.get(index)), x + 4, y + 13);
      g.drawImage(frames.get(index), x, y + label, null);
    }
    g.dispose();
    return strip;
  }

  private static BufferedImage crop(BufferedImage image, Rectangle crop) {
    var area = crop.intersection(new Rectangle(0, 0, image.getWidth(), image.getHeight()));
    var copy = new BufferedImage(area.width, area.height, BufferedImage.TYPE_INT_RGB);
    var g = copy.createGraphics();
    g.drawImage(image, -area.x, -area.y, null);
    g.dispose();
    return copy;
  }

  private static Rectangle around(Component component, JComponent root, int margin)
      throws Exception {
    return CaptureStage.ask(() -> {
      var bounds =
          SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
      bounds.grow(margin, margin);
      return bounds;
    });
  }

  private static Component modeBar(Walk walk) throws Exception {
    var bar = walk.first(JComponent.class, c -> c.getClass().getSimpleName().equals("ModeBar"));
    if (bar != null) return bar;
    var tab = walk.first(AbstractButton.class, b -> "Top".equals(b.getText()));
    if (tab == null) throw new IllegalStateException("No view mode bar is showing.");
    return tab.getParent();
  }
}
