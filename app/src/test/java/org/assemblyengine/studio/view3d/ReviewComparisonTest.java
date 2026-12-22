package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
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
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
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
  private static final int WIDTH = 300;
  private static final int HEIGHT = 320;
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

  private static void assertPaintedContrast(Component root, BufferedImage image, Component text) {
    var bounds = SwingUtilities.convertRectangle(text.getParent(), text.getBounds(), root);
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
  void bothSidesMarkTheChangedAddressAndFrameItWithoutAnyDesignCells() throws Exception {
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

        // Neither side is empty beside the other: both are marked, and each says what it lacks.
        assertEquals(1, comparison.beforeMarks().size());
        assertEquals(96, comparison.beforeMarks().getFirst().min().x());
        assertEquals(97, comparison.afterMarks().getFirst().min().x());
        assertEquals(
            "Studio couldn’t read the cells when this checkpoint was saved.",
            comparison.beforeSays());
        assertEquals(Review.CELLS_UNREAD, comparison.afterSays());
        // The camera is on the changed area, not where the live view was.
        assertEquals(102.5, comparison.camera().x(), 1.0);
        assertEquals(-33.5, comparison.camera().z(), 1.0);
      } finally {
        comparison.close();
      }
    });
  }

  @Test
  void theViewKeepsOnlyTheNewestPendingFrameAndReturnsItsFramesOnClose() throws Exception {
    var comparison = openComparison(Theme.DARK);
    var frames = List.of(new Frame(), new Frame(), new Frame());
    var pending = new Frame();
    var late = new Frame();
    try {
      var drawing = FramePublisher.attach(comparison);
      SwingUtilities.invokeAndWait(() -> {
        publishWhileEdtIsBusy(() -> frames.forEach(drawing.sink()::frame));
        assertNull(drawing.canvas().frame);
        assertEquals(frames.subList(0, 2), drawing.returned());
      });
      SwingUtilities.invokeAndWait(() -> {
        assertSame(frames.getLast(), drawing.canvas().frame);
        publishWhileEdtIsBusy(() -> drawing.sink().frame(pending));
        comparison.close();
        publishWhileEdtIsBusy(() -> drawing.sink().frame(late));
        assertEquals(
            List.of(frames.get(0), frames.get(1), pending, frames.getLast(), late),
            drawing.returned());
      });
      SwingUtilities.invokeAndWait(() -> assertNull(drawing.canvas().frame));
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aGraphicsFailureIsSaidAndSurvivesACellRefresh(Theme theme) throws Exception {
    var file = Optional.of(DesignCellsFile.readAt(CHANGES.resolve("after.json")));
    var read = review("", file, file);
    var comparison = openComparison(theme);
    var shown = new Frame();
    var pending = new Frame();
    var late = new Frame();
    var failure = new IllegalStateException("Cannot draw a frame");
    try {
      var drawing = FramePublisher.attach(comparison);
      SwingUtilities.invokeAndWait(
          () -> comparison.showReview(read, List.of(), moved(), null, false));
      drawing.sink().frame(shown);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(comparison.drawn());
        // Queue failure before the pending frame's presentation, so both frames are owned at
        // failure.
        publishWhileEdtIsBusy(() -> {
          drawing.sink().failed(failure);
          drawing.sink().frame(pending);
        });
      });
      var paint =
          new FutureTask<>(() -> {
            assertNull(drawing.canvas().frame, "failure must retire the displayed frame");
            assertEquals(List.of(pending, shown), drawing.returned());
            var unread =
                review(Review.CELLS_UNREAD, read.before(), Optional.empty())
                    .withUnread(
                        Optional.empty(),
                        Optional.of(
                            new Review.Unread(
                                "No block list is chosen.", "ae/scene/designCells: no")));
            comparison.showReview(unread, List.of(), moved(), null, false);
            assertEquals(Review.CELLS_UNREAD + " No block list is chosen.", comparison.afterSays());
            assertGraphicsNotice(comparison, failure);
            comparison.setSize(WIDTH, HEIGHT);
            for (int pass = 0; pass < 3; pass++) layout(comparison);
            // Painting would try to attach to the sealed mailbox if it could restart.
            var image = paint(comparison);
            assertPaintedContrast(comparison, image, named(comparison, "reviewGraphicsNotice"));
            return image;
          });
      SwingUtilities.invokeAndWait(paint);

      drawing.sink().frame(late);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(drawing.canvas().frame, "a late frame must not reappear after refresh");
        comparison.close();
        comparison.close();
        assertEquals(List.of(pending, shown, late), drawing.returned());
      });
      View3dPaneTest.write(paint.get(), "review-graphics-failure-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  private static BufferedImage paint(Component root) {
    var image = new BufferedImage(root.getWidth(), root.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      root.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void assertGraphicsNotice(ReviewComparison comparison, Throwable failure) {
    var notice = assertInstanceOf(Prose.class, named(comparison, "reviewGraphicsNotice"));
    assertTrue(notice.isVisible());
    assertEquals("3D view unavailable. Leave Review and return to try again.", notice.getText());
    assertEquals(failure.toString(), notice.getToolTipText());
  }

  @Test
  void queuedGraphicsFailureLeavesAClosedComparisonUntouched() throws Exception {
    var comparison = openComparison(Theme.DARK);
    try {
      var drawing = FramePublisher.attach(comparison);
      SwingUtilities.invokeAndWait(() -> {
        publishWhileEdtIsBusy(
            () -> drawing.sink().failed(new IllegalStateException("Renderer stopped")));
        comparison.close();
      });
      SwingUtilities.invokeAndWait(
          () -> assertFalse(named(comparison, "reviewGraphicsNotice").isVisible()));
    } finally {
      SwingUtilities.invokeAndWait(comparison::close);
    }
  }

  private static void await(String what, BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (System.nanoTime() < deadline) {
      var now = new FutureTask<>(ready::getAsBoolean);
      SwingUtilities.invokeAndWait(now);
      if (now.get()) return;
      Thread.sleep(5);
    }
    throw new AssertionError("Timed out waiting for " + what);
  }

  /// A review has the bar of an open plan. It opens split, since where a shape was and where it is
  /// are outlined on their own sides.
  @Test
  void aReviewOpensSplitAndStepsThroughItsChanges() throws Exception {
    var comparison = openComparison(Theme.DARK);
    try {
      var gone = new ReviewLayer.Box("gone", 0, ReviewLayer.Kind.REMOVED, 400, 70, 400, 9, 1);
      var made = new ReviewLayer.Box("made", 0, ReviewLayer.Kind.ADDED, 100, 70, 100, 4, 2);
      SwingUtilities.invokeAndWait(() -> {
        var changes = comparison.changes();
        assertEquals(PlanChangesView.Side.SPLIT, changes.side());
        assertNull(changes.unavailable());
        assertTrue(named(comparison, "planChangesBar").isVisible());
        assertNotNull(changes.stepUnavailable(), "nothing has changed yet");
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()),
            List.of(gone, made),
            ReviewMarks.NONE,
            null,
            false);
      });
      await("the changed cells", () -> comparison.changes().groups().size() == 2);
      SwingUtilities.invokeAndWait(() -> {
        var changes = comparison.changes();
        assertNull(changes.stepUnavailable());
        changes.next();
        assertEquals(404.5, comparison.camera().x(), 1.0);
        changes.next();
        assertEquals(102, comparison.camera().x(), 1.0);

        // A check that comes in while the reviewer looks at one side leaves them there.
        changes.choose(PlanChangesView.Side.BEFORE);
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()),
            List.of(made),
            ReviewMarks.NONE,
            null,
            false);
      });
      await("the next check", () -> comparison.changes().groups().size() == 1);
      SwingUtilities.invokeAndWait(
          () -> assertEquals(PlanChangesView.Side.BEFORE, comparison.changes().side()));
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

  private record FramePublisher(ReviewCanvas canvas, RenderThread.Sink sink, List<Frame> returned) {
    static FramePublisher attach(ReviewComparison comparison) throws Exception {
      var attach =
          new FutureTask<>(() -> {
            var canvas = (ReviewCanvas) named(comparison, "reviewCanvas");
            var returned = new ArrayList<Frame>();
            return new FramePublisher(canvas, canvas.attachFrameSink(returned::add), returned);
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
        var canvas = named(pane, "reviewCanvas");
        sceneMouse(canvas, MouseEvent.MOUSE_PRESSED);
        sceneMouse(canvas, MouseEvent.MOUSE_RELEASED);
        assertEquals(1, picks.size(), "the review owns its mouse events");
        assertNotSame(pane.planChanges(), pane.comparedChanges(), "commands act on the review");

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

  /// The camera uses the view's own aspect ratio so the whole changed area fits a narrow one.
  @Test
  void aNarrowViewFramesTheWholeChangedArea() throws Exception {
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

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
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
          var was = ReviewCanvas.markStroke(true);
          var is = ReviewCanvas.markStroke(false);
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
        var beforeKey = (JLabel) named(comparison, "reviewKeyBefore");
        var afterKey = (JLabel) named(comparison, "reviewKeyAfter");
        assertFalse(beforeKey.isVisible() || afterKey.isVisible(), "no key without marks");
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        assertTrue(beforeKey.isVisible() && afterKey.isVisible());
        assertEquals("Before", beforeKey.getText());
        assertEquals("After", afterKey.getText());
        var icon = beforeKey.getIcon();
        var dashed =
            new BufferedImage(
                icon.getIconWidth() * 2, icon.getIconHeight(), BufferedImage.TYPE_INT_RGB);
        var solid =
            new BufferedImage(
                icon.getIconWidth() * 2, icon.getIconHeight(), BufferedImage.TYPE_INT_RGB);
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
        var canvas = named(comparison, "reviewCanvas").getAccessibleContext();
        int beforeOutlinePixels = lit(comparison.outlinesForTest(true, 480, 360));
        int afterOutlinePixels = lit(comparison.outlinesForTest(false, 480, 360));
        comparison.showReview(next, List.of(), marks, area, false);
        assertEquals("Area 1", canvas.getAccessibleDescription());
        assertNotEquals(beforeOutlinePixels, lit(comparison.outlinesForTest(true, 480, 360)));
        assertNotEquals(afterOutlinePixels, lit(comparison.outlinesForTest(false, 480, 360)));
        comparison.showReview(next, List.of(), marks, pad, false);
        assertEquals("Pad 1", canvas.getAccessibleDescription());
        assertEquals(beforeOutlinePixels, lit(comparison.outlinesForTest(true, 480, 360)));
      }
    });
  }

  private static int lit(BufferedImage image) {
    int count = 0;
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) & 0xffffff) != 0) count++;
    return count;
  }

  private static Color brightest(BufferedImage image) {
    Color best = Color.BLACK;
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) {
        var c = new Color(image.getRGB(x, y));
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
                .withBeforeReadAgain(empty, Optional.of(DesignChanges.compare(empty, after))),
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
        comparison.frame(new double[] {0, 0, 0}, new double[] {1, 1, 1});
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

  /// The view answers the pointer as the 3D view does: a drag with the secondary button orbits and
  /// a drag pans, on either side of the divider.
  @Test
  void eitherSideOrbitsAndPansTheOneCamera() throws Exception {
    onEdt(() -> {
      var comparison =
          new ReviewComparison(
              WORLD, Camera.framing(new double[] {0, 0, 0}, new double[] {1, 1, 1}, 0.5, 0.5));
      try {
        comparison.setSize(800, 400);
        layout(comparison);
        comparison.showReview(
            review("", Optional.empty(), Optional.empty()), List.of(), moved(), null, false);
        var canvas = named(comparison, "reviewCanvas");
        var start = comparison.camera();
        drag(canvas, InputEvent.BUTTON3_DOWN_MASK, 100, 0);
        var orbited = comparison.camera();
        assertNotEquals(start.yaw(), orbited.yaw(), "a secondary drag orbits");
        assertEquals(start.distance(), orbited.distance(), 1e-9);

        drag(canvas, InputEvent.BUTTON1_DOWN_MASK, 40, 0);
        var panned = comparison.camera();
        assertNotEquals(orbited.x(), panned.x(), "a drag pans");
        assertEquals(orbited.yaw(), panned.yaw(), 1e-9);
      } finally {
        comparison.close();
      }
    });
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static void drag(Component side, int button, int dx, int dy) {
    int x = 100, y = 100;
    int id = MouseEvent.MOUSE_PRESSED;
    int which = button == InputEvent.BUTTON3_DOWN_MASK ? MouseEvent.BUTTON3 : MouseEvent.BUTTON1;
    for (var listener : side.getMouseListeners())
      listener.mousePressed(new MouseEvent(side, id, 0, button, x, y, 1, false, which));
    for (int step = 1; step <= 5; step++)
      for (var listener : side.getMouseMotionListeners())
        listener.mouseDragged(
            new MouseEvent(
                side,
                MouseEvent.MOUSE_DRAGGED,
                0,
                button,
                x + dx * step / 5,
                y + dy * step / 5,
                0,
                false,
                which));
    for (var listener : side.getMouseListeners())
      listener.mouseReleased(
          new MouseEvent(side, MouseEvent.MOUSE_RELEASED, 0, 0, x + dx, y + dy, 1, false, which));
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
