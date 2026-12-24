package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SplitterTest {
  private static final int GLIDE_MILLIS = 200;
  private static final int WIDTH = 1000;
  private static final int DISTANCE = 300;

  @AfterEach
  void motionOff() throws Exception {
    SwingUtilities.invokeAndWait(() -> Motion.enable(false));
  }

  /// Tests and the Reduce motion setting see the end of a show or hide in the same call.
  @Test
  void withMotionOffHidingAPaneClosesTheGapAtOnce() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var split = placed(new AtomicLong());
      split.getRightComponent().setVisible(false);
      split.place(DISTANCE);
      assertFalse(split.gliding());
      assertEquals(WIDTH, split.getLeftComponent().getWidth());
      assertEquals(0, split.getDividerSize());
    });
  }

  @Test
  void withMotionOnTheDividerEasesOutAndLandsWhereMotionOffWould() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Motion.enable(true);
      var clock = new AtomicLong();
      var split = placed(clock);
      split.getRightComponent().setVisible(false);
      var widths = steps(split, clock, 12);
      assertEquals(DISTANCE, widths.getFirst(), "the first frame starts where the divider was");
      for (int index = 1; index < widths.size(); index++)
        assertTrue(widths.get(index) >= widths.get(index - 1), "monotonic: " + widths);
      assertTrue(
          widths.stream().anyMatch(width -> width > DISTANCE && width < WIDTH),
          "passes between: " + widths);
      assertFalse(split.gliding());
      assertEquals(WIDTH, split.getLeftComponent().getWidth());
      assertEquals(0, split.getDividerSize());
    });
  }

  /// The glide's steps lay out the split alone, so an owner that fitted a pane to the split's width
  /// while it moved has to be told when to fit it again. Without that the workspace's editor came
  /// back narrower after the Site column was hidden and shown.
  @Test
  void theOwnerHearsOnceWhenAGlideTakesItsLastStep() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Motion.enable(true);
      var clock = new AtomicLong();
      var split = placed(clock);
      var ended = new AtomicLong();
      split.whenGlideEnds(ended::incrementAndGet);
      split.getRightComponent().setVisible(false);
      split.place(DISTANCE);
      clock.addAndGet(GLIDE_MILLIS / 2 * 1_000_000L);
      split.stepGlide();
      assertEquals(0, ended.get(), "nothing is heard midway");
      clock.addAndGet(GLIDE_MILLIS * 1_000_000L);
      split.stepGlide();
      assertEquals(1, ended.get(), "the last step is heard");
    });
  }

  @Test
  void aPaneThatReturnsMidwayTurnsTheGlideAroundWithoutAJump() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Motion.enable(true);
      var clock = new AtomicLong();
      var split = placed(clock);
      var right = split.getRightComponent();
      right.setVisible(false);
      split.place(DISTANCE);
      advance(split, clock, GLIDE_MILLIS / 4);
      int midway = split.getLeftComponent().getWidth();
      assertTrue(midway > DISTANCE && midway < WIDTH, "midway " + midway);
      right.setVisible(true);
      split.place(DISTANCE);
      assertEquals(midway, split.getLeftComponent().getWidth(), "no jump when turning");
      // The returning pane keeps its settled size and slides in behind the divider.
      assertEquals(WIDTH - DISTANCE - split.rest(), right.getWidth());
      var widths = steps(split, clock, 12);
      for (int index = 1; index < widths.size(); index++)
        assertTrue(widths.get(index) <= widths.get(index - 1), "monotonic: " + widths);
      assertFalse(split.gliding());
      assertEquals(DISTANCE, split.getLeftComponent().getWidth());
      assertEquals(DISTANCE + split.rest(), right.getX());
      assertEquals(split.rest(), split.getDividerSize());
    });
  }

  @Test
  void aPaneThatAppearsBesideAStayingOneSlidesInWhileTheOtherShrinks() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var clock = new AtomicLong();
      var split = new Splitter(JSplitPane.VERTICAL_SPLIT, new JPanel(), new JPanel(), 1);
      split.glideWith(GLIDE_MILLIS, () -> true, clock::get);
      split.setSize(800, WIDTH);
      split.getLeftComponent().setVisible(false);
      split.place(DISTANCE);
      Motion.enable(true);
      split.getLeftComponent().setVisible(true);
      split.place(DISTANCE);
      advance(split, clock, GLIDE_MILLIS / 4);
      var staying = split.getRightComponent();
      int edge = split.getLeftComponent().getY() + split.getLeftComponent().getHeight();
      assertEquals(DISTANCE, split.getLeftComponent().getHeight());
      assertEquals(edge + split.rest(), staying.getY());
      assertEquals(WIDTH, staying.getY() + staying.getHeight(), "the staying pane fills the rest");
      steps(split, clock, 12);
      assertEquals(DISTANCE, split.getLeftComponent().getHeight());
      assertEquals(0, split.getLeftComponent().getY());
    });
  }

  /// A pane that arrived in one glide stays put in the next: it grows into the room the other pane
  /// leaves instead of keeping the size it arrived at.
  @Test
  void aPaneThatArrivedEarlierReflowsWhenTheOtherLeaves() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Motion.enable(true);
      var clock = new AtomicLong();
      var split = placed(clock);
      var right = split.getRightComponent();
      right.setVisible(false);
      steps(split, clock, 12);
      right.setVisible(true);
      split.place(DISTANCE);
      // The last steps of a glide can be drawn without the owner placing the split again.
      for (int step = 0; step < 12; step++) {
        clock.addAndGet(GLIDE_MILLIS / 10 * 1_000_000L);
        split.stepGlide();
        split.doLayout();
      }
      split.getLeftComponent().setVisible(false);
      split.place(DISTANCE);
      advance(split, clock, GLIDE_MILLIS / 4);
      assertEquals(WIDTH, right.getX() + right.getWidth(), "the staying pane fills the rest");
      assertTrue(right.getWidth() > WIDTH - DISTANCE - split.rest(), "grew: " + right.getWidth());
      steps(split, clock, 12);
      assertEquals(0, right.getX());
      assertEquals(WIDTH, right.getWidth());
    });
  }

  /// A split at rest with its divider at [#DISTANCE], whose glide reads `clock`.
  private static Splitter placed(AtomicLong clock) {
    var split = new Splitter(JSplitPane.HORIZONTAL_SPLIT, new JPanel(), new JPanel(), 0);
    split.glideWith(GLIDE_MILLIS, () -> true, clock::get);
    split.setSize(WIDTH, 600);
    split.place(DISTANCE);
    return split;
  }

  /// Places the split, then steps its clock in even parts past the glide's end, recording the first
  /// pane's width at each step. The owner's layout calls place on every pass, as this does.
  private static List<Integer> steps(Splitter split, AtomicLong clock, int count) {
    var widths = new ArrayList<Integer>();
    split.place(DISTANCE);
    widths.add(size(split));
    for (int step = 0; step < count; step++) {
      advance(split, clock, GLIDE_MILLIS / (count - 2));
      widths.add(size(split));
    }
    return widths;
  }

  private static int size(Splitter split) {
    var first = split.getLeftComponent();
    return split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
        ? first.getWidth()
        : first.getHeight();
  }

  private static void advance(Splitter split, AtomicLong clock, int millis) {
    clock.addAndGet(millis * 1_000_000L);
    split.stepGlide();
    split.place(DISTANCE);
  }

  /// Swing stores the divider's place on each layout only once the split has painted, so a grab
  /// area counted as part of that place moves the panes a few pixels every time.
  @Test
  void theDividerStaysWhereItWasPutOverRepeatedLayouts() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (int orientation : new int[] {JSplitPane.HORIZONTAL_SPLIT, JSplitPane.VERTICAL_SPLIT}) {
        var split = split(orientation);
        for (int pass = 0; pass < 10; pass++) {
          split.doLayout();
          paint(split);
        }
        assertEquals(240, split.getDividerLocation());
        assertEquals(240, split.getUI().getDividerLocation(split));
      }
    });
  }

  @Test
  void theLineIsThinAndItsGripIsWide() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var split = split(JSplitPane.HORIZONTAL_SPLIT);
      var grip = split.grip();
      assertEquals(240, split.getLeftComponent().getWidth());
      assertEquals(240 + StudioTheme.px("pane-gap"), split.getRightComponent().getX());
      assertEquals(StudioTheme.px("pane-grab"), grip.getWidth());
      assertTrue(grip.getX() < 240 && grip.getX() + grip.getWidth() > 241);
      assertEquals(0, split.getComponentZOrder(grip));
    });
  }

  /// The grip reaches past the hairline, which neither a release nor a pane's minimum may show.
  @Test
  void aDragStopsAtAPanesMinimumAndItsReleaseMovesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (int orientation : new int[] {JSplitPane.HORIZONTAL_SPLIT, JSplitPane.VERTICAL_SPLIT}) {
        var split = split(orientation);
        split.getLeftComponent().setMinimumSize(new Dimension(200, 200));
        for (var drag : new int[][] {{-20, 220}, {-100, 200}, {60, 300}}) {
          int grabbed =
              orientation == JSplitPane.HORIZONTAL_SPLIT ? gripAt(split) : gripDown(split);
          pointer(split, MouseEvent.MOUSE_PRESSED, 2);
          pointer(split, MouseEvent.MOUSE_DRAGGED, 2 + drag[0]);
          assertEquals(drag[1], split.getDividerLocation(), "dragged by " + drag[0]);
          split.doLayout();
          int moved =
              (orientation == JSplitPane.HORIZONTAL_SPLIT ? gripAt(split) : gripDown(split))
                  - grabbed;
          pointer(split, MouseEvent.MOUSE_RELEASED, 2 + drag[0] - moved);
          split.doLayout();
          assertEquals(drag[1], split.getDividerLocation(), "released after " + drag[0]);
          split.setDividerLocation(240);
          split.doLayout();
        }
      }
    });
  }

  private static int gripAt(Splitter split) {
    return split.grip().getX();
  }

  private static int gripDown(Splitter split) {
    return split.grip().getY();
  }

  private static void pointer(Splitter split, int id, int at) {
    var grip = split.grip();
    boolean across = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
    grip.dispatchEvent(
        new MouseEvent(
            grip,
            id,
            System.currentTimeMillis(),
            InputEvent.BUTTON1_DOWN_MASK,
            across ? at : 50,
            across ? 50 : at,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  private static Splitter split(int orientation) {
    var split = new Splitter(orientation, new JPanel(), new JPanel(), 0);
    split.setSize(1000, 600);
    split.setDividerLocation(240);
    split.doLayout();
    paint(split);
    split.doLayout();
    return split;
  }

  private static void paint(Splitter split) {
    var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    split.paint(graphics);
    graphics.dispose();
  }
}
