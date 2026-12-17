package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The two views of a review show the same thing: the same camera, framed on what changed, and the
/// same layers, whether or not the engine has the cells yet.
class ReviewComparisonTest {
  private static final int SIDE_WIDTH = 300;
  private static final int SIDE_HEIGHT = 320;
  private static final Path CHANGES =
      Path.of(System.getProperty("studio.root", "."), "demo/changes/neotrains-east");

  private static final SceneSource WORLD =
      new SceneSource() {
        @Override
        public TextureAtlas atlas() {
          return null;
        }

        @Override
        public List<TileMesh> meshes() {
          return List.of();
        }

        @Override
        public void onChange(Runnable listener) {}
      };

  private static Review review(
      String note, Optional<DesignCellsFile> before, Optional<DesignCellsFile> after) {
    return new Review(
        1, Instant.EPOCH, List.of(), Optional.empty(), note, before, after, List.of());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void captionsCoverStaleFramesAcrossThemeChanges(Theme theme) throws Exception {
    var comparison = openComparison(theme.isDark() ? Theme.LIGHT : Theme.DARK);
    try {
      var before = FramePublisher.attach(comparison, "reviewBeforeCanvas");
      var after = FramePublisher.attach(comparison, "reviewAfterCanvas");
      var darkFrame = terrainFrame(Color.BLACK);
      var lightFrame = terrainFrame(Color.WHITE);
      before.sink().frame(darkFrame);
      after.sink().frame(lightFrame);
      SwingUtilities.invokeAndWait(() -> {
        comparison.showReview(
            review(Review.CELLS_UNREAD, Optional.empty(), Optional.empty())
                .withUnread(
                    Optional.empty(),
                    Optional.of(new Review.Unread("No block list is chosen.", "No block list."))),
            List.of(),
            ReviewMarks.NONE,
            null,
            false);
        openCaptionDetails(after.side());
        layoutSide(before.side());
        layoutSide(after.side());
        var beforeBounds = caption(before.side()).getBounds();
        var afterBounds = caption(after.side()).getBounds();

        StudioTheme.switchTo(theme);
        StudioTheme.refreshTree(comparison);

        var camera = comparison.camera();
        assertEquals(beforeBounds, assertFramedCaption(before.side(), darkFrame, camera));
        assertEquals(afterBounds, assertFramedCaption(after.side(), lightFrame, camera));
        assertSame(camera, comparison.camera());
      });
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  private static Frame terrainFrame(Color ground) throws ReflectiveOperationException {
    var image = new BufferedImage(SIDE_WIDTH, SIDE_HEIGHT, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setColor(ground);
      graphics.fillRect(0, 0, SIDE_WIDTH, SIDE_HEIGHT);
      graphics.setColor(Color.GREEN);
      graphics.fillPolygon(new int[] {20, 108, 280, 156}, new int[] {245, 5, 250, 295}, 4);
    } finally {
      graphics.dispose();
    }
    // A readback with exact pixels lets this test exercise Swing without a graphics driver.
    var frame = new Frame();
    var pixels = Frame.class.getDeclaredField("image");
    pixels.setAccessible(true);
    pixels.set(frame, image);
    return frame;
  }

  private static void openCaptionDetails(ReviewComparison.Side side) {
    var details = assertInstanceOf(JToggleButton.class, named(side, "reviewAfterCellsDetails"));
    layoutSide(side);
    var point =
        SwingUtilities.convertPoint(details, details.getWidth() / 2, details.getHeight() / 2, side);
    assertSame(details, SwingUtilities.getDeepestComponentAt(side, point.x, point.y));
    assertTrue(details.isFocusable());
    details.doClick(0);
    assertTrue(details.isSelected());
  }

  private static Rectangle assertFramedCaption(
      ReviewComparison.Side side, Frame frame, Camera camera) {
    assertSame(frame, side.frame, "the original frame is still being presented");
    // The synthetic producer owns the mailbox. Record the paint request it represents so this
    // paint cannot start a second producer.
    side.lastBackground = side.getBackground();
    side.lastParams =
        new RenderThread.Params(
            camera, RenderThread.NO_CUT, SIDE_WIDTH, SIDE_HEIGHT, 1, 0, 0, 0, 0, List.of());
    var image = paintSide(side);
    var caption = caption(side);
    var bounds = caption.getBounds();
    assertEquals(
        StudioTheme.color("surface-header").getRGB(),
        image.getRGB(bounds.x, bounds.y),
        "the caption uses the current theme even when the frame still shows the previous one");
    assertArrayEquals(
        pixels(paintWithoutFrame(side), bounds),
        pixels(image, bounds),
        "the complete caption paints the same with or without terrain underneath");
    var stack = (Container) caption.getComponent(0);
    var title = assertInstanceOf(JLabel.class, stack.getComponent(0));
    assertEquals(side.getAccessibleContext().getAccessibleName(), title.getText());
    assertPaintedContrast(side, image, title);
    assertPaintedContrast(side, image, side.explanation);
    if (side.details.isVisible()) {
      for (var suffix : List.of("", "Output", "Copy")) {
        assertPaintedContrast(side, image, named(side, "reviewAfterCellsDetails" + suffix));
      }
    }
    int bottom = bounds.y + bounds.height;
    var visibleScene = new Rectangle(0, bottom, image.getWidth(), image.getHeight() - bottom);
    assertArrayEquals(
        pixels(frame.image(), visibleScene),
        pixels(image, visibleScene),
        "every pixel below the caption keeps its rendered position and color");
    return bounds;
  }

  private static int[] pixels(BufferedImage image, Rectangle bounds) {
    return image.getRGB(bounds.x, bounds.y, bounds.width, bounds.height, null, 0, bounds.width);
  }

  private static Container caption(ReviewComparison.Side side) {
    var layout = (BorderLayout) side.getLayout();
    return (Container) layout.getLayoutComponent(BorderLayout.NORTH);
  }

  private static void assertPaintedContrast(
      ReviewComparison.Side side, BufferedImage image, Component text) {
    var bounds = SwingUtilities.convertRectangle(text.getParent(), text.getBounds(), side);
    double surface = luminance(image.getRGB(0, bounds.y));
    // Antialiasing blends glyph edges into the surface, so measure the strongest painted pixel.
    double strongest = 1;
    for (int y = bounds.y; y < bounds.y + bounds.height; y++) {
      for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
        double pixel = luminance(image.getRGB(x, y));
        double contrast = (Math.max(surface, pixel) + 0.05) / (Math.min(surface, pixel) + 0.05);
        strongest = Math.max(strongest, contrast);
      }
    }
    assertTrue(strongest >= 4.5, "painted contrast at " + bounds + ": " + strongest);
  }

  private static double luminance(int rgb) {
    var color = new Color(rgb);
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(int channel) {
    double srgb = channel / 255.0;
    return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
  }

  private static ReviewMarks moved() {
    return new ReviewMarks(List.of(span(96)), List.of(span(97)));
  }

  private static Span span(int x) {
    return new Span(new Point(x, 63, -38), new Point(x + 10, 63, -30));
  }

  private static void onEdt(Runnable body) throws Exception {
    var failure = new Throwable[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        body.run();
      } catch (Throwable thrown) {
        failure[0] = thrown;
      }
    });
    if (failure[0] instanceof Exception e) throw e;
    if (failure[0] instanceof Error e) throw e;
  }

  @Test
  void bothViewsMarkTheChangedAddressAndFrameItWithoutAnyDesignCells() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        comparison.showReview(
            review(Review.CELLS_UNREAD, Optional.empty(), Optional.empty()),
            List.of(),
            moved(),
            null,
            false);

        // Neither view is empty beside the other: both draw, and each says what it lacks.
        assertTrue(comparison.bothAvailable());
        assertEquals(1, comparison.beforeMarks().size());
        assertEquals(96, comparison.beforeMarks().getFirst().min().x());
        assertEquals(97, comparison.afterMarks().getFirst().min().x());
        assertEquals(
            "Studio couldn’t read the cells when this checkpoint was saved.",
            comparison.beforeSays());
        assertEquals(Review.CELLS_UNREAD, comparison.afterSays());
        // The camera both share is on the changed area, not where the live view was.
        assertEquals(102.5, comparison.camera().x(), 1.0);
        assertEquals(-33.5, comparison.camera().z(), 1.0);
      } finally {
        comparison.close();
      }
    });
  }

  @Test
  void eachSideKeepsOnlyTheNewestPendingFrameAndReturnsItsFramesOnClose() throws Exception {
    var comparison = openComparison(Theme.DARK);
    var beforeFrames = List.of(new Frame(), new Frame(), new Frame());
    var afterFrames = List.of(new Frame(), new Frame(), new Frame());
    var beforePending = new Frame();
    var afterPending = new Frame();
    var beforeLate = new Frame();
    var afterLate = new Frame();
    try {
      var before = FramePublisher.attach(comparison, "reviewBeforeCanvas");
      var after = FramePublisher.attach(comparison, "reviewAfterCanvas");
      SwingUtilities.invokeAndWait(() -> {
        publishWhileEdtIsBusy(() -> {
          beforeFrames.forEach(before.sink()::frame);
          afterFrames.forEach(after.sink()::frame);
        });
        assertNull(before.side().frame);
        assertNull(after.side().frame);
        assertEquals(beforeFrames.subList(0, 2), before.returned());
        assertEquals(afterFrames.subList(0, 2), after.returned());
      });
      SwingUtilities.invokeAndWait(() -> {
        assertSame(beforeFrames.getLast(), before.side().frame);
        assertSame(afterFrames.getLast(), after.side().frame);
        publishWhileEdtIsBusy(() -> {
          before.sink().frame(beforePending);
          after.sink().frame(afterPending);
        });
        comparison.close();
        publishWhileEdtIsBusy(() -> {
          before.sink().frame(beforeLate);
          after.sink().frame(afterLate);
        });
        assertEquals(
            List.of(
                beforeFrames.get(0),
                beforeFrames.get(1),
                beforePending,
                beforeFrames.getLast(),
                beforeLate),
            before.returned());
        assertEquals(
            List.of(
                afterFrames.get(0),
                afterFrames.get(1),
                afterPending,
                afterFrames.getLast(),
                afterLate),
            after.returned());
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(before.side().frame);
        assertNull(after.side().frame);
      });
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void graphicsFailureRetiresOnlyItsSideAndSurvivesCellRefresh(Theme theme) throws Exception {
    var file = Optional.of(DesignCellsFile.readAt(CHANGES.resolve("after.json")));
    var read = review("", file, file);
    var comparison = openComparison(theme);
    var shown = new Frame();
    var pending = new Frame();
    var late = new Frame();
    var checkpoint = new Frame();
    var updatedCheckpoint = new Frame();
    var failure = new IllegalStateException("Cannot draw a frame");
    try {
      var before = FramePublisher.attach(comparison, "reviewBeforeCanvas");
      var after = FramePublisher.attach(comparison, "reviewAfterCanvas");
      SwingUtilities.invokeAndWait(
          () -> comparison.showReview(read, List.of(), moved(), null, false));
      before.sink().frame(checkpoint);
      after.sink().frame(shown);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(comparison.drawn());
        assertSame(shown, after.side().frame);
        assertEquals("", comparison.afterSays(), "a clean read has no cell explanation");
        // Queue failure before the pending frame's presentation, so both frames are owned at
        // failure.
        publishWhileEdtIsBusy(() -> {
          after.sink().failed(failure);
          after.sink().frame(pending);
        });
      });
      var paintRefresh =
          new FutureTask<>(() -> {
            assertNull(after.side().frame, "failure must retire the displayed frame");
            assertEquals(List.of(pending, shown), after.returned());
            assertSame(checkpoint, before.side().frame);
            assertGraphicsNotice(after.side(), failure);
            return paintDuringCellRefresh(comparison, after.side(), read, failure);
          });
      SwingUtilities.invokeAndWait(paintRefresh);
      var image = paintRefresh.get();

      after.sink().frame(late);
      before.sink().frame(updatedCheckpoint);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(after.side().frame, "a late frame must not reappear after refresh");
        assertSame(updatedCheckpoint, before.side().frame);
        assertEquals(List.of(checkpoint), before.returned());
        assertFalse(named(before.side(), "reviewBeforeGraphicsNotice").isVisible());
        comparison.close();
        comparison.close();
        assertEquals(List.of(pending, shown, late), after.returned());
        assertEquals(List.of(checkpoint, updatedCheckpoint), before.returned());
      });
      View3dPaneTest.write(image, "review-graphics-failure-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  private static BufferedImage paintDuringCellRefresh(
      ReviewComparison comparison, ReviewComparison.Side after, Review read, Throwable failure) {
    var refreshed = new ReviewMarks(List.of(span(96)), List.of(span(115)));
    comparison.showReview(read, List.of(), refreshed, null, true);
    assertEquals("Some cells are from the last solve.", comparison.afterSays());
    assertGraphicsNotice(after, failure);

    var unread =
        review(Review.CELLS_UNREAD, read.before(), Optional.empty())
            .withUnread(
                Optional.empty(),
                Optional.of(
                    new Review.Unread("No block list is chosen.", "ae/scene/designCells: no")));
    comparison.showReview(unread, List.of(), refreshed, null, false);
    assertEquals(Review.CELLS_UNREAD + " No block list is chosen.", comparison.afterSays());
    assertEquals("ae/scene/designCells: no", comparison.afterDetails());
    assertGraphicsNotice(after, failure);
    // Painting the refreshed side would try to attach to the sealed mailbox if it could restart.
    var image = paintSide(after);
    assertPaintedContrast(after, image, named(after, "reviewAfterGraphicsNotice"));

    comparison.showReview(read, List.of(), refreshed, null, false);
    assertEquals("", comparison.afterSays());
    assertGraphicsNotice(after, failure);
    return image;
  }

  private static BufferedImage paintSide(ReviewComparison.Side side) {
    layoutSide(side);
    var image = new BufferedImage(side.getWidth(), side.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      side.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static BufferedImage paintWithoutFrame(ReviewComparison.Side side) {
    // Keep the same Swing paint path for both images so glyph rasterization is identical. Frame
    // presentation and recycling cannot interleave with this reference paint on the event thread.
    var frame = side.frame;
    side.frame = null;
    try {
      return paintSide(side);
    } finally {
      side.frame = frame;
    }
  }

  private static void layoutSide(ReviewComparison.Side side) {
    side.setSize(SIDE_WIDTH, SIDE_HEIGHT);
    for (int pass = 0; pass < 3; pass++) layout(side);
  }

  private static void assertGraphicsNotice(ReviewComparison.Side after, Throwable failure) {
    var notice = assertInstanceOf(Prose.class, named(after, "reviewAfterGraphicsNotice"));
    assertTrue(notice.isVisible());
    assertEquals("3D view unavailable. Leave Review and return to try again.", notice.getText());
    assertEquals(failure.toString(), notice.getToolTipText());
  }

  @Test
  void queuedGraphicsFailureLeavesAClosedComparisonUntouched() throws Exception {
    var comparison = openComparison(Theme.DARK);
    try {
      var after = FramePublisher.attach(comparison, "reviewAfterCanvas");
      SwingUtilities.invokeAndWait(() -> {
        comparison.showReview(
            review(Review.CELLS_UNREAD, Optional.empty(), Optional.empty()),
            List.of(),
            moved(),
            null,
            false);
        publishWhileEdtIsBusy(
            () -> after.sink().failed(new IllegalStateException("Renderer stopped")));
        comparison.close();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Review.CELLS_UNREAD, comparison.afterSays());
        assertFalse(named(after.side(), "reviewAfterGraphicsNotice").isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  private static ReviewComparison openComparison(Theme theme) throws Exception {
    var open =
        new FutureTask<>(() -> {
          StudioTheme.install(theme);
          return new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
        });
    SwingUtilities.invokeAndWait(open);
    return open.get();
  }

  private record FramePublisher(
      ReviewComparison.Side side, RenderThread.Sink sink, List<Frame> returned) {
    static FramePublisher attach(ReviewComparison comparison, String name) throws Exception {
      var attach =
          new FutureTask<>(() -> {
            var side = (ReviewComparison.Side) named(comparison, name);
            var returned = new ArrayList<Frame>();
            return new FramePublisher(side, side.attachFrameSink(returned::add), returned);
          });
      SwingUtilities.invokeAndWait(attach);
      return attach.get();
    }
  }

  private static void publishWhileEdtIsBusy(Runnable publish) {
    var task = new FutureTask<Void>(publish, null);
    Thread.ofVirtual().start(task);
    assertDoesNotThrow(() -> task.get(5, TimeUnit.SECONDS));
  }

  @Test
  void sceneClaimsStayWithTheSingle3dViewAcrossModesAndComparison() throws Exception {
    var opened = new AtomicReference<View3dPane>();
    var picks = new ArrayList<Ray>();
    onEdt(() -> {
      var pane = new View3dPane(new TestScene(), ignored -> {});
      pane.onPickClaim(picks::add);
      pane.setSize(800, 520);
      View3dPaneTest.layoutAfresh(pane);
      opened.set(pane);
    });
    var pane = opened.get();
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      onEdt(() -> {
        sceneMouse(pane, MouseEvent.MOUSE_PRESSED);
        sceneMouse(pane, MouseEvent.MOUSE_RELEASED);
        assertEquals(1, picks.size());

        for (var mode :
            List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.PROFILE, ViewMode.RENDER)) {
          pane.setMode(ViewMode.SCENE);
          sceneMouse(pane, MouseEvent.MOUSE_PRESSED);
          pane.setMode(mode);
          sceneMouse(pane, MouseEvent.MOUSE_RELEASED);
          assertEquals(1, picks.size(), mode.toString());
          assertFalse(pane.canPickSceneCells(), mode.toString());
        }

        pane.setMode(ViewMode.SCENE);
        sceneMouse(pane, MouseEvent.MOUSE_PRESSED);
        pane.compareReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        View3dPaneTest.layoutAfresh(pane);
        sceneMouse(pane, MouseEvent.MOUSE_RELEASED);
        assertFalse(pane.canPickSceneCells());
        for (var name : List.of("reviewBeforeCanvas", "reviewAfterCanvas")) {
          var side = named(pane, name);
          sceneMouse(side, MouseEvent.MOUSE_PRESSED);
          sceneMouse(side, MouseEvent.MOUSE_RELEASED);
        }
        assertEquals(1, picks.size(), "the comparison sides own their mouse events");

        pane.compareReview(null, List.of(), ReviewMarks.NONE, null, false);
        View3dPaneTest.layoutAfresh(pane);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      onEdt(() -> {
        sceneMouse(pane, MouseEvent.MOUSE_PRESSED);
        sceneMouse(pane, MouseEvent.MOUSE_RELEASED);
        assertEquals(2, picks.size());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  private static void sceneMouse(Component view, int type) {
    int modifiers = type == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0;
    view.dispatchEvent(
        new MouseEvent(
            view,
            type,
            0,
            modifiers,
            view.getWidth() / 2,
            view.getHeight() / 2,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  /// A failed read leaves the current cells unknown and offers Retry. The comparison removes Retry
  /// once it has read those cells.
  @Test
  void unreadCellsAreSaidAndRetryReadsThemAgain() throws Exception {
    var after = DesignCellsFile.readAt(CHANGES.resolve("after.json"));
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      var retried = new int[1];
      comparison.onRetry(() -> retried[0]++);
      try {
        comparison.showReview(
            review(Review.CELLS_UNREAD, Optional.empty(), Optional.empty()),
            List.of(),
            moved(),
            null,
            false);
        var retry = (JButton) named(comparison, "reviewCellsRetry");
        assertTrue(retry.isVisible());
        assertEquals("Retry", retry.getText());
        assertEquals("proposal.refresh", retry.getClientProperty("studio.actionId"));
        retry.doClick(0);
        assertEquals(1, retried[0]);

        comparison.showReview(
            review("", Optional.empty(), Optional.of(after)), List.of(), moved(), null, false);
        assertFalse(retry.isVisible(), "today’s cells were read");
        assertEquals("", comparison.afterSays());
      } finally {
        comparison.close();
      }
    });
  }

  /// The camera uses each side's own aspect ratio so the whole changed area fits a narrow side.
  @Test
  void aNarrowSideFramesTheWholeChangedArea() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        int width = 200, height = 800;
        var image = comparison.outlinesForTest(false, width, height);
        int left = width, right = -1;
        for (int x = 0; x < width; x++)
          for (int y = 0; y < height; y++)
            if ((image.getRGB(x, y) & 0xffffff) != 0) {
              left = Math.min(left, x);
              right = Math.max(right, x);
            }
        assertTrue(right >= 0, "the outline is drawn");
        assertTrue(left > 0 && right < width - 1, "the outline fits: " + left + ".." + right);
      } finally {
        comparison.close();
      }
    });
  }

  private static java.awt.Component named(java.awt.Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof java.awt.Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void aCautionAboutTheCellsNeverHidesThem() throws Exception {
    var before = DesignCellsFile.readAt(CHANGES.resolve("before.json"));
    var after = DesignCellsFile.readAt(CHANGES.resolve("after.json"));
    var caution = "These cells may not include your latest edits.";
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        comparison.showReview(
            review(caution, Optional.of(before), Optional.of(after)),
            List.of(),
            moved(),
            null,
            false);

        assertEquals(caution, comparison.afterSays());
        assertEquals("", comparison.beforeSays());
        assertFalse(comparison.afterCells().isEmpty(), "the cells are drawn under the caution");
        assertFalse(comparison.beforeCells().isEmpty());
      } finally {
        comparison.close();
      }
    });
  }

  /// Where the shape was is a dashed outline and where it is is a solid one, both in the accent
  /// color, so the two are told apart by pattern and never by hue alone (red against green fails
  /// the most common color blindness and makes an ordinary move look like an error).
  @Test
  void theOldPositionIsDashedAndTheNewOneSolidSoTheyDifferWithoutColor() throws Exception {
    var same = new ReviewMarks(List.of(span(96)), List.of(span(96)));
    for (var theme : Theme.values())
      onEdt(() -> {
        StudioTheme.install(theme);
        var comparison =
            new ReviewComparison(
                WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
        try {
          comparison.showReview(
              review("", Optional.empty(), Optional.empty()), List.of(), same, null, false);
          var was = ReviewComparison.markStroke(true);
          var is = ReviewComparison.markStroke(false);
          assertTrue(was.getDashArray() != null && was.getDashArray().length >= 2);
          assertEquals(null, is.getDashArray());
          assertEquals(was.getLineWidth(), is.getLineWidth(), 0f, "one width, so pattern differs");

          // The same outline in the two strokes: the dashed one has gaps the solid one lacks.
          var dashed = comparison.outlinesForTest(true, 480, 360);
          var solid = comparison.outlinesForTest(false, 480, 360);
          int litDashed = lit(dashed), litSolid = lit(solid);
          assertTrue(litDashed > 0 && litSolid > 0, "both outlines are drawn in " + theme);
          assertTrue(
              litDashed < litSolid * 0.85,
              "dashed " + litDashed + " lit pixels against solid " + litSolid + " in " + theme);
          // Both are the accent color: it is the only color either one is drawn in.
          var accent = StudioTheme.color("accent");
          for (var image : List.of(dashed, solid)) {
            var brightest = brightest(image);
            assertTrue(
                Math.abs(brightest.getRed() - accent.getRed()) < 16
                    && Math.abs(brightest.getGreen() - accent.getGreen()) < 16
                    && Math.abs(brightest.getBlue() - accent.getBlue()) < 16,
                "the outline is the accent color in " + theme + ": " + brightest);
          }
        } finally {
          comparison.close();
        }
      });
  }

  /// The key under the views names the two outlines in the words of the Before and After tabs and
  /// shows each in its own stroke.
  @Test
  void theKeyNamesBeforeAndAfterWithTheirStrokes() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        var beforeKey = (javax.swing.JLabel) named(comparison, "reviewKeyBefore");
        var afterKey = (javax.swing.JLabel) named(comparison, "reviewKeyAfter");
        assertFalse(beforeKey.isVisible() || afterKey.isVisible(), "no key without marks");
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        assertTrue(beforeKey.isVisible() && afterKey.isVisible());
        assertEquals("Before", beforeKey.getText());
        assertEquals("After", afterKey.getText());
        var icon = beforeKey.getIcon();
        var dashed =
            new java.awt.image.BufferedImage(
                icon.getIconWidth() * 2,
                icon.getIconHeight(),
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        var solid =
            new java.awt.image.BufferedImage(
                icon.getIconWidth() * 2,
                icon.getIconHeight(),
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g = dashed.createGraphics();
        beforeKey.getIcon().paintIcon(beforeKey, g, 0, 0);
        g.dispose();
        g = solid.createGraphics();
        afterKey.getIcon().paintIcon(afterKey, g, 0, 0);
        g.dispose();
        assertTrue(lit(dashed) < lit(solid), "the key shows the dashed stroke for Before");
      } finally {
        comparison.close();
      }
    });
  }

  @Test
  void selectedAddressIsPaintedOnEachSideWhereItsOutlineExists() throws Exception {
    onEdt(() -> {
      try (var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5))) {
        var next = review("", Optional.empty(), Optional.empty());
        var marks = new ReviewMarks(List.of(span(96)), List.of(span(97), span(100)));
        var area =
            new AddressChanges.Change(
                "gate",
                null,
                "Area 1",
                "Area 1 moved",
                AddressChanges.Kind.CHANGED,
                Optional.of(span(96)),
                Optional.of(span(97)));
        var pad =
            new AddressChanges.Change(
                "gate",
                null,
                "Pad 1",
                "Pad 1 added",
                AddressChanges.Kind.ADDED,
                Optional.empty(),
                Optional.of(span(100)));
        comparison.showReview(next, List.of(), marks, null, false);
        var beforeCanvas = named(comparison, "reviewBeforeCanvas");
        var afterCanvas = named(comparison, "reviewAfterCanvas");
        int beforeOutlinePixels = lit(comparison.outlinesForTest(true, 480, 360));
        int afterOutlinePixels = lit(comparison.outlinesForTest(false, 480, 360));
        comparison.showReview(next, List.of(), marks, area, false);
        assertEquals("Area 1", beforeCanvas.getAccessibleContext().getAccessibleDescription());
        assertEquals("Area 1", afterCanvas.getAccessibleContext().getAccessibleDescription());
        assertNotEquals(beforeOutlinePixels, lit(comparison.outlinesForTest(true, 480, 360)));
        assertNotEquals(afterOutlinePixels, lit(comparison.outlinesForTest(false, 480, 360)));
        comparison.showReview(next, List.of(), marks, pad, false);
        assertEquals(null, beforeCanvas.getAccessibleContext().getAccessibleDescription());
        assertEquals("Pad 1", afterCanvas.getAccessibleContext().getAccessibleDescription());
        assertEquals(beforeOutlinePixels, lit(comparison.outlinesForTest(true, 480, 360)));
      }
    });
  }

  private static int lit(java.awt.image.BufferedImage image) {
    int count = 0;
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) & 0xffffff) != 0) count++;
    return count;
  }

  private static java.awt.Color brightest(java.awt.image.BufferedImage image) {
    java.awt.Color best = java.awt.Color.BLACK;
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) {
        var c = new java.awt.Color(image.getRGB(x, y));
        if (c.getRed() + c.getGreen() + c.getBlue()
            > best.getRed() + best.getGreen() + best.getBlue()) best = c;
      }
    return best;
  }

  /// Why cells are missing is said on each side with the sentence that they are, and the exact
  /// answer is under Details there. Cells read again from the checkpoint's files say so.
  @Test
  void eachSideSaysWhyItsCellsAreMissingWithDetails() throws Exception {
    var after = DesignCellsFile.readAt(CHANGES.resolve("after.json"));
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      comparison.onRetry(() -> {});
      try {
        var why = new Review.Unread("No block list is chosen.", "ae/scene/designCells: no");
        comparison.showReview(
            review(Review.CELLS_UNREAD, Optional.empty(), Optional.empty())
                .withUnread(Optional.of(why), Optional.of(why)),
            List.of(),
            moved(),
            null,
            false);
        assertEquals(
            "Studio couldn’t read the cells when this checkpoint was saved. No block list is"
                + " chosen.",
            comparison.beforeSays());
        assertEquals(Review.CELLS_UNREAD + " No block list is chosen.", comparison.afterSays());
        assertEquals("ae/scene/designCells: no", comparison.beforeDetails());
        assertEquals("ae/scene/designCells: no", comparison.afterDetails());
        assertTrue(named(comparison, "reviewBeforeCellsDetails").isVisible());
        assertTrue(named(comparison, "reviewCellsRetry").isVisible(), "Retry stays");

        var empty = new DesignCellsFile(after.region(), List.of());
        comparison.showReview(
            review("", Optional.empty(), Optional.of(after))
                .withUnread(Optional.of(why), Optional.empty())
                .withBeforeReadAgain(
                    empty,
                    Optional.of(
                        org.assemblyengine.studio.review.DesignChanges.compare(empty, after))),
            List.of(),
            moved(),
            null,
            false);
        assertEquals(
            "Read from the checkpoint’s files with the world snapshot and block list chosen"
                + " now.",
            comparison.beforeSays());
        assertEquals("", comparison.beforeDetails());
        assertEquals("", comparison.afterDetails());
        assertFalse(named(comparison, "reviewCellsRetry").isVisible());
      } finally {
        comparison.close();
      }
    });
  }

  /// Once the inputs chosen now allow the checkpoint's cells to be read again, Before says how that
  /// read stands, not why the checkpoint kept none: that reason is no longer what is wrong.
  @Test
  void beforeSaysHowReadingTheCheckpointsCellsAgainStands() throws Exception {
    var after = DesignCellsFile.readAt(CHANGES.resolve("after.json"));
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      comparison.onRetry(() -> {});
      try {
        var saved = new Review.Unread("No block list is chosen.", "ae/scene/designCells: no");
        var base =
            review("", Optional.empty(), Optional.of(after))
                .withUnread(Optional.of(saved), Optional.empty());
        comparison.showReview(
            base.withBeforeAgain(
                Optional.of(new Review.Again("Reading the checkpoint’s cells again…", "", false))),
            List.of(),
            moved(),
            null,
            false);
        assertEquals("Reading the checkpoint’s cells again…", comparison.beforeSays());
        assertEquals("", comparison.beforeDetails());
        assertFalse(named(comparison, "reviewCellsRetry").isVisible());

        comparison.showReview(
            base.withBeforeAgain(
                Optional.of(
                    new Review.Again(
                        "Studio couldn’t read the checkpoint’s cells again.",
                        "ae/scene/designCells: Compile stopped",
                        true))),
            List.of(),
            moved(),
            null,
            false);
        assertEquals("Studio couldn’t read the checkpoint’s cells again.", comparison.beforeSays());
        assertEquals("ae/scene/designCells: Compile stopped", comparison.beforeDetails());
        assertTrue(named(comparison, "reviewCellsRetry").isVisible(), "a failed read retries");

        comparison.showReview(
            base.withBeforeAgain(
                Optional.of(
                    new Review.Again(
                        "Data files changed too, so the checkpoint’s cells can’t be rebuilt"
                            + " from its files.",
                        "",
                        false))),
            List.of(),
            moved(),
            null,
            false);
        assertTrue(comparison.beforeSays().startsWith("Data files changed too"));
        assertFalse(named(comparison, "reviewCellsRetry").isVisible());
      } finally {
        comparison.close();
      }
    });
  }

  /// An element the change removed has no place today, so selecting it frames where it was, or else
  /// the address marks.
  @Test
  void aRemovedElementIsFramedWhereItWas() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        var gone = new ReviewLayer.Box("gone", 0, ReviewLayer.Kind.REMOVED, 400, 70, 400, 9, 1);
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()),
            List.of(gone),
            ReviewMarks.NONE,
            null,
            false);
        comparison.moveCamera(
            Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
        assertTrue(comparison.frameElement("gone"));
        assertEquals(404.5, comparison.camera().x(), 1.0);
        assertFalse(comparison.frameElement("never"), "nothing to frame for an unknown name");

        var change =
            new AddressChanges.Change(
                "area",
                null,
                "Area 1",
                "Area 1 removed",
                AddressChanges.Kind.REMOVED,
                Optional.of(span(96)),
                Optional.empty());
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()),
            List.of(),
            ReviewMarks.NONE,
            change,
            false);
        assertFalse(comparison.frameElement("other"), "another element's address is not it");
        assertTrue(comparison.frameElement("area"), "the address marks stand in");
        assertEquals(101, comparison.camera().x(), 1.0);
      } finally {
        comparison.close();
      }
    });
  }

  /// With no change to frame yet, the views frame today's cells rather than stay where the scene
  /// was.
  @Test
  void todaysCellsAreFramedWhenNoChangeCanBeMeasured() throws Exception {
    var after = DesignCellsFile.readAt(CHANGES.resolve("after.json"));
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD,
              Camera.framing(new double[] {5000, 0, 5000}, new double[] {5001, 1, 5001}, 0.5, 0.5));
      try {
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()),
            List.of(),
            ReviewMarks.NONE,
            null,
            false);
        assertEquals(5000.5, comparison.camera().x(), 1.0, "nothing to frame yet");
        comparison.showReview(
            review("", Optional.empty(), Optional.of(after)),
            List.of(),
            ReviewMarks.NONE,
            null,
            false);
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (var run : after.runs()) {
          low = Math.min(low, run.x());
          high = Math.max(high, run.lastX());
        }
        assertEquals((low + high) / 2, comparison.camera().x(), 1.0);
      } finally {
        comparison.close();
      }
    });
  }

  /// Both views answer the pointer as the 3D view does: a drag with the secondary button orbits, a
  /// drag pans and the shortcut with scroll zooms. They share one camera, so they move together.
  @Test
  void bothViewsOrbitAndPanTheCameraTheyShare() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        comparison.setSize(800, 400);
        layout(comparison);
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        var after = named(comparison, "reviewAfterCanvas");
        var before = named(comparison, "reviewBeforeCanvas");
        var start = comparison.camera();
        drag(after, java.awt.event.InputEvent.BUTTON3_DOWN_MASK, 100, 0);
        var orbited = comparison.camera();
        assertNotEquals(start.yaw(), orbited.yaw(), "a secondary drag on After orbits");
        assertEquals(start.distance(), orbited.distance(), 1e-9);

        drag(before, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, 40, 0);
        var panned = comparison.camera();
        assertNotEquals(orbited.x(), panned.x(), "a drag on Before pans the same camera");
        assertEquals(orbited.yaw(), panned.yaw(), 1e-9);

      } finally {
        comparison.close();
      }
    });
  }

  private static void layout(java.awt.Container root) {
    root.doLayout();
    for (var child : root.getComponents())
      if (child instanceof java.awt.Container nested) layout(nested);
  }

  private static void drag(java.awt.Component side, int button, int dx, int dy) {
    int x = 100, y = 100;
    int id = java.awt.event.MouseEvent.MOUSE_PRESSED;
    int which =
        button == java.awt.event.InputEvent.BUTTON3_DOWN_MASK
            ? java.awt.event.MouseEvent.BUTTON3
            : java.awt.event.MouseEvent.BUTTON1;
    for (var listener : side.getMouseListeners())
      listener.mousePressed(
          new java.awt.event.MouseEvent(side, id, 0, button, x, y, 1, false, which));
    for (int step = 1; step <= 5; step++)
      for (var listener : side.getMouseMotionListeners())
        listener.mouseDragged(
            new java.awt.event.MouseEvent(
                side,
                java.awt.event.MouseEvent.MOUSE_DRAGGED,
                0,
                button,
                x + dx * step / 5,
                y + dy * step / 5,
                0,
                false,
                which));
    for (var listener : side.getMouseListeners())
      listener.mouseReleased(
          new java.awt.event.MouseEvent(
              side,
              java.awt.event.MouseEvent.MOUSE_RELEASED,
              0,
              0,
              x + dx,
              y + dy,
              1,
              false,
              which));
  }

  private static java.awt.Component named(java.awt.Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof java.awt.Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
