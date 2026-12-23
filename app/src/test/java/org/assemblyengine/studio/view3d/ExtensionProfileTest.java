package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ExtensionProfileTest {
  @Test
  void lineCopiesItsPointsAndRejectsMalformedInputs() {
    var start = new Point(20, -8);
    var end = new Point(20, 0);
    var points = new ArrayList<>(List.of(start, end));
    var line = new Line("Vertical cut", points);
    points.clear();
    assertEquals(List.of(start, end), line.points());
    assertThrows(UnsupportedOperationException.class, () -> line.points().clear());
    assertThrows(IllegalArgumentException.class, () -> new Point(-1, 0));
    assertThrows(IllegalArgumentException.class, () -> new Point(Double.NaN, 0));
    assertThrows(IllegalArgumentException.class, () -> new Point(0, Double.POSITIVE_INFINITY));
    assertThrows(IllegalArgumentException.class, () -> new Line(null, line.points()));
    assertThrows(IllegalArgumentException.class, () -> new Line(" ", line.points()));
    assertThrows(IllegalArgumentException.class, () -> new Line("Short", List.of(start)));
    assertThrows(NullPointerException.class, () -> new Line("Missing", Arrays.asList(start, null)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Line("Backwards", List.of(start, new Point(19, 0))));
  }

  @Test
  void registrationAggregatesInOrderAndUnregistersIndependently() throws Exception {
    var pane = pane(Theme.DARK);
    var demo = new Feed(line("Demo"));
    var first = new Feed(line("First"));
    var second = new Feed(line("Second"));
    var replacement = new Feed(line("Replacement"));
    try {
      assertThrows(IllegalStateException.class, () -> pane.extensionProfile("first", first));
      SwingUtilities.invokeAndWait(() -> {
        pane.useProfile(demo);
        assertFalse(pane.hasExtensionProfiles());
        var registration = pane.extensionProfile("first", first);
        var stillOwned = pane.extensionProfile("second", second);
        assertTrue(pane.hasExtensionProfiles());
        assertEquals(List.of("Demo", "First", "Second"), labels(pane));
        assertThrows(IllegalArgumentException.class, () -> pane.extensionProfile("first", first));
        assertThrows(IllegalArgumentException.class, () -> pane.extensionProfile(" ", first));

        registration.close();
        registration.close();
        assertEquals(1, first.unsubscriptions);
        assertEquals(List.of("Demo", "Second"), labels(pane));
        pane.extensionProfile("first", replacement);
        assertEquals(List.of("Demo", "Second", "Replacement"), labels(pane));
        pane.useProfile(null);
        assertEquals(1, demo.unsubscriptions);
        assertEquals(List.of("Second", "Replacement"), labels(pane));

        pane.useProfile(demo);
        pane.close();
        stillOwned.close();
        assertFalse(pane.hasExtensionProfiles());
        assertTrue(pane.profileView().showsEmpty());
        assertNull(second.changed);
        assertNull(replacement.changed);
        assertEquals(1, second.unsubscriptions);
        assertEquals(1, replacement.unsubscriptions);
        assertEquals(2, demo.unsubscriptions);
        assertThrows(IllegalStateException.class, () -> pane.extensionProfile("first", first));
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void matchingLabelsShareASeriesWithinOneSourceWithoutJoiningRuns() throws Exception {
    var pane = pane(Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var first = new Line("Ground", List.of(new Point(0, 10), new Point(20, 10)));
        var target = new Line("Target", List.of(new Point(0, 12), new Point(100, 12)));
        var last = new Line("Ground", List.of(new Point(80, 10), new Point(100, 10)));
        var other = new Line("Ground", List.of(new Point(0, 14), new Point(100, 14)));
        pane.extensionProfile("cut", new Feed(first, target, last));
        pane.extensionProfile("fill", new Feed(other));
        pane.setMode(ViewMode.PROFILE);
        pane.setSize(800, 480);
        layout(pane);

        var view = pane.profileView();
        assertEquals(
            "Ground, Target, Ground", view.getAccessibleContext().getAccessibleDescription());
        assertEquals(
            List.of(List.of(first, last), List.of(target), List.of(other)),
            view.series().stream().map(ProfileView.Series::runs).toList());

        var image =
            new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
          view.paint(g);
        } finally {
          g.dispose();
        }
        int ground = StudioTheme.color("accent-text").getRGB();
        int otherGround = StudioTheme.color("cad-plan-adopt").getRGB();
        int mid = image.getWidth() / 2;
        boolean leftRun = false;
        boolean rightRun = false;
        boolean separateSource = false;
        for (int y = 36; y < image.getHeight() - 28; y++) {
          leftRun |= image.getRGB(100, y) == ground;
          rightRun |= image.getRGB(image.getWidth() - 80, y) == ground;
          separateSource |= image.getRGB(mid, y) == otherGround;
          assertTrue(image.getRGB(mid, y) != ground, "No line may bridge the gap");
        }
        assertTrue(leftRun && rightRun, "The disjoint runs use the same color");
        assertTrue(separateSource, "The other source receives its own color");
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void workerSignalsRefreshTheReadoutOnTheEventThreadAndQueuedSignalsDieOnRemoval()
      throws Exception {
    var pane = pane(Theme.DARK);
    var source = new Feed();
    var registration = new Registration[1];
    try {
      SwingUtilities.invokeAndWait(() -> {
        registration[0] = pane.extensionProfile("section", source);
        pane.setMode(ViewMode.PROFILE);
        assertTrue(pane.hasExtensionProfiles(), "registered sources may be empty");
        assertTrue(pane.profileView().showsEmpty());
        assertTrue(pane.readoutText().contains("No profile lines"));
        assertEquals(4, pane.headerDragArea().getComponentCount());
      });

      source.publish(line("New ground"), line("New target"));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("New ground", "New target"), labels(pane));
        pane.setSize(420, 350);
        assertTrue(pane.readoutText().contains("2 profile lines"));
        InspectorViewTest.layout(pane);
        assertEquals(5, pane.headerDragArea().getComponentCount());
        var tab = (javax.swing.JToggleButton) pane.headerDragArea().getComponent(4);
        assertEquals("Profile", tab.getText());
        assertTrue(tab.isVisible());
        assertTrue(tab.isSelected());
        pane.setMode(ViewMode.SCENE);
        InspectorViewTest.layout(pane);
        assertTrue(tab.isVisible(), "a published profile remains available in the strip");
        assertFalse(tab.isSelected());
        pane.setMode(ViewMode.PROFILE);
        assertEquals(2, source.reads);
        source.publish(line("Already queued"));
        registration[0].close();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(2, source.reads, "the queued signal must not read the removed source");
        assertTrue(pane.profileView().showsEmpty());
        assertTrue(pane.readoutText().contains("No profile lines"));
        assertFalse(pane.hasExtensionProfiles());
        assertEquals(4, pane.headerDragArea().getComponentCount());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  // A finding or a marker can set the camera while the chart is showing, and the 3D view that shows
  // the result has the palette back over its leading edge.
  @Test
  void aCameraSetFromTheChartStillKeepsClearOfThePalette() throws Exception {
    var pane = pane(Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var palette = new JPanel();
        palette.setPreferredSize(new Dimension(240, 400));
        pane.previewTools(palette);
        pane.extensionProfile("earthworks", new Feed(line("Ground")));
        pane.setSize(900, 600);
        layout(pane);
        var cells = new SliceSource.Extent(0, 0, 0, 40, 8, 40);
        var home = pane.camera();
        pane.frameFinding(cells);
        var inView = pane.camera();
        pane.moveTo(home);
        pane.setMode(ViewMode.PROFILE);
        layout(pane);
        pane.frameFinding(cells);
        assertEquals(inView, pane.camera());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void contributedSectionAndLegendPaintInEveryTheme(Theme theme) throws Exception {
    var pane = pane(theme);
    var shot = new BufferedImage(960, 600, BufferedImage.TYPE_INT_RGB);
    try {
      SwingUtilities.invokeAndWait(() -> {
        pane.extensionProfile(
            "earthworks",
            new Feed(
                new Line(
                    "Intact ground",
                    List.of(
                        new Point(0, 70),
                        new Point(20, 73),
                        new Point(38, 81),
                        new Point(55, 85),
                        new Point(74, 83),
                        new Point(93, 77),
                        new Point(120, 72))),
                new Line(
                    "Target",
                    List.of(
                        new Point(0, 69),
                        new Point(24, 71),
                        new Point(42, 74),
                        new Point(88, 74),
                        new Point(105, 73),
                        new Point(120, 72)))));
        pane.setMode(ViewMode.PROFILE);
        pane.setSize(shot.getWidth(), shot.getHeight());
        layout(pane);
        var graphics = shot.createGraphics();
        try {
          pane.paint(graphics);
        } finally {
          graphics.dispose();
        }
        var profile = pane.profileView();
        assertEquals(
            "Intact ground, Target", profile.getAccessibleContext().getAccessibleDescription());
        var origin = SwingUtilities.convertPoint(profile, 0, 0, pane);
        int ground = StudioTheme.color("accent-text").getRGB();
        int target = StudioTheme.color("cad-plan-write").getRGB();
        int legendTop = origin.y;
        int plotTop = origin.y + 36;
        int plotEnd = origin.y + profile.getHeight() - 28;
        assertTrue(contains(shot, ground, legendTop, plotTop), "ground legend swatch");
        assertTrue(contains(shot, target, legendTop, plotTop), "target legend swatch");
        assertTrue(contains(shot, ground, plotTop, plotEnd), "ground plotted below the legend");
        assertTrue(contains(shot, target, plotTop, plotEnd), "target plotted below the legend");
        assertTrue(containsLegendText(shot, origin, ground, target), "legend labels are painted");
      });
      View3dPaneTest.write(shot, "extension-profile-" + theme.name().toLowerCase(Locale.ROOT));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static boolean contains(BufferedImage image, int color, int fromY, int toY) {
    for (int y = fromY; y < toY; y++)
      for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) == color) return true;
    return false;
  }

  private static boolean containsLegendText(
      BufferedImage image, java.awt.Point origin, int ground, int target) {
    int canvas = StudioTheme.color("surface-canvas").getRGB();
    for (int y = origin.y + 8; y < origin.y + 30; y++) {
      for (int x = origin.x + 64; x < origin.x + 260; x++) {
        int pixel = image.getRGB(x, y);
        if (pixel != canvas && pixel != ground && pixel != target) return true;
      }
    }
    return false;
  }

  private static List<String> labels(View3dPane pane) {
    return pane.profileView().series().stream().map(ProfileView.Series::label).toList();
  }

  private static Line line(String label) {
    return new Line(label, List.of(new Point(0, 8), new Point(20, 10)));
  }

  private static View3dPane pane(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(new TestScene(), text -> {});
    });
    return pane[0];
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static final class Feed implements ProfileSource {
    private volatile List<Line> snapshot;
    private volatile Runnable changed;
    private int reads;
    private int unsubscriptions;

    Feed(Line... lines) {
      snapshot = List.of(lines);
    }

    void publish(Line... lines) {
      snapshot = List.of(lines);
      var listener = changed;
      if (listener != null) listener.run();
    }

    @Override
    public List<Line> lines() {
      assertTrue(SwingUtilities.isEventDispatchThread());
      reads++;
      return snapshot;
    }

    @Override
    public Registration listen(Runnable changed) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      assertNull(this.changed);
      this.changed = changed;
      return () -> {
        assertTrue(SwingUtilities.isEventDispatchThread());
        assertEquals(changed, this.changed);
        this.changed = null;
        unsubscriptions++;
      };
    }
  }
}
