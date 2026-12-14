package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.extensions.SpanTypesFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The span profile: a hand-written structure type, read by a test extension's Studio module and
/// drawn side on through the existing profile source.
class SpanProfileTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void drawsAHandWrittenStructureTypeSideOn(Theme theme) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var pane = new View3dPane[1];
      var shot = new BufferedImage(960, 600, BufferedImage.TYPE_INT_RGB);
      try {
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          pane[0] = new View3dPane(new TestScene(), text -> {});
          pane[0].extensionProfile("span", fixture.context.profiles().get("span"));
          pane[0].setMode(ViewMode.PROFILE);
          pane[0].setSize(shot.getWidth(), shot.getHeight());
          layout(pane[0]);
          var g = shot.createGraphics();
          try {
            pane[0].paint(g);
          } finally {
            g.dispose();
          }
          var view = pane[0].profileView();
          assertTrue(view.sideOn(), "the module asks for a side on drawing");
          assertEquals(
              List.of("Outline", "Supports", "Repeats"),
              view.series().stream().map(ProfileView.Series::label).toList());
          var supports = view.series().get(1).runs();
          assertEquals(4, supports.size(), "three bays stand on four supports");
          // stacked_aqueduct: a 12 block span, 2 block supports, its crown 2 below the deck.
          assertEquals(12, supports.get(1).points().getFirst().distance());
          assertEquals(2, supports.get(0).points().get(2).distance());
          var outline = view.series().getFirst().runs();
          double deck = outline.getFirst().points().getFirst().height();
          double crown = outline.get(1).points().get(8).height();
          assertEquals(deck - 1 - 2, crown, 1e-9);
          var scales = view.paintedScales();
          assertEquals(scales[0], scales[1], 1e-9, "one block along is one block up");
          assertTrue(contains(shot, StudioTheme.color("cad-role-4").getRGB()), "supports drawn");
          assertTrue(contains(shot, StudioTheme.color("cad-dimension").getRGB()), "repeats drawn");
        });
        View3dPaneTest.write(shot, "span-profile-" + theme.name().toLowerCase(Locale.ROOT));
      } finally {
        SwingUtilities.invokeAndWait(() -> pane[0].close());
      }
    }
  }

  @Test
  void selectingAnotherTypeRedrawsItAndAMixedChartFillsBothAxes() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var pane = new View3dPane[1];
      try {
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(Theme.DARK);
          pane[0] = new View3dPane(new TestScene(), text -> {});
          pane[0].extensionProfile("span", fixture.context.profiles().get("span"));
        });
        fixture.select("flat_beam");
        // The change signal is coalesced onto the event queue; one more turn reads it.
        SwingUtilities.invokeAndWait(() -> {});
        SwingUtilities.invokeAndWait(() -> {
          var supports = pane[0].profileView().series().get(1).runs();
          assertEquals(10, supports.get(1).points().getFirst().distance());
          pane[0].extensionProfile(
              "ground",
              new ProfileSource() {
                @Override
                public List<Line> lines() {
                  return List.of(new Line("Ground", List.of(new Point(0, 0), new Point(30, 0))));
                }

                @Override
                public org.assemblyengine.studio.api.Registration listen(Runnable changed) {
                  return () -> {};
                }
              });
          assertFalse(pane[0].profileView().sideOn(), "a chart source keeps its own axes");
          pane[0].setMode(ViewMode.PROFILE);
          pane[0].setSize(960, 600);
          layout(pane[0]);
          var shot = new BufferedImage(960, 600, BufferedImage.TYPE_INT_RGB);
          var g = shot.createGraphics();
          try {
            pane[0].paint(g);
          } finally {
            g.dispose();
          }
          var scales = pane[0].profileView().paintedScales();
          assertTrue(scales[0] > 0 && scales[1] > 0, "the mixed chart is painted");
          assertNotEquals(
              scales[0], scales[1], 1e-6, "each axis fills the chart, at its own scale");
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> pane[0].close());
      }
    }
  }

  private static boolean contains(BufferedImage image, int color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) == color) return true;
    return false;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
