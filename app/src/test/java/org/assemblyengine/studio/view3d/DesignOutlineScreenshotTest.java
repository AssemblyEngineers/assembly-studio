package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DesignOutlineScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void padCaptionsStayNearTheirOwnOutlinesWhenGripsBlockOneSide(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var image = new BufferedImage(500, 400, BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      try {
        graphics.setFont(StudioTheme.font("ui-caption"));
        var clip = new Rectangle(0, 0, 500, 400);
        var first =
            OutlineLayer.label(
                graphics,
                "Pad 1",
                List.of(new java.awt.geom.Line2D.Double(60, 180, 90, 180)),
                clip,
                StudioTheme.color("cad-dimension"),
                false,
                List.of());
        var second =
            OutlineLayer.label(
                graphics,
                "Pad 2",
                List.of(new java.awt.geom.Line2D.Double(250, 200, 280, 200)),
                clip,
                StudioTheme.color("cad-dimension"),
                true,
                List.of(first, new Rectangle(250, 80, 55, 240)));
        assertTrue(Math.abs(first.x - 60) < 80 && Math.abs(first.y - 180) < 80);
        assertTrue(Math.abs(second.x - 250) < 80 && Math.abs(second.y - 200) < 80);
        assertTrue(second.x > first.x + first.width);
      } finally {
        graphics.dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anUnselectedEarthworkWithAFindingShowsIn3dAndTop(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] =
          new View3dPane(
              new SwitchingScene(null),
              ignored -> {},
              new Camera(12.5, 3.5, 8.5, Math.toRadians(145), Math.toRadians(30), 30));
      pane[0].setSize(560, 460);
      pane[0].designCheck(State.PAUSED, true, false);
      pane[0].slicePane().onFindingAction(() -> {}, "scene.open-blocking-finding");
      pane[0].useOutlines(declarations());
      layout(pane[0]);
      assertFalse(pane[0].showsEmptyState());
    });
    try {
      var scene = View3dPaneTest.paint(pane[0]);
      assertTrue(outlinePixels(scene) > 100, "the 3D wire box reaches the canvas without cells");
      View3dPaneTest.write(scene, "preview-outlines-finding-3d-" + theme.id());
      SwingUtilities.invokeAndWait(
          () -> pane[0].drawnElements(() -> Set.of("earthwork_1", "landform_1")));
      assertEquals(
          0, outlinePixels(View3dPaneTest.paint(pane[0])), "blocks on show need no outline");
      SwingUtilities.invokeAndWait(() -> pane[0].drawnElements(() -> Set.of("another")));
      assertTrue(outlinePixels(View3dPaneTest.paint(pane[0])) > 100);
      SwingUtilities.invokeAndWait(() -> {
        pane[0].setMode(ViewMode.PLAN);
        layout(pane[0]);
        assertFalse(pane[0].slicePane().showsEmpty());
        assertTrue(visibleText(pane[0], "No cells to show yet"));
        assertTrue(visibleText(pane[0], "A finding blocks the design preview."));
        assertTrue(visibleText(pane[0], "Open finding"));
        assertFalse(visibleText(pane[0], "Engine settings"));
        assertFalse(visibleText(pane[0], "Cells from before your last change"));
      });
      var top = View3dPaneTest.paint(pane[0]);
      assertTrue(outlinePixels(top) > 100, "the Top wire box reaches the canvas without cells");
      View3dPaneTest.write(top, "preview-outlines-finding-top-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void areaAndCurrentPadAreLabelledInEveryProjection(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var shapes = new ElementShapes();
    var members = earthwork();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] =
          new View3dPane(
              new SwitchingScene(null),
              text -> {},
              new Camera(9.5, 3, 8.5, Math.toRadians(145), Math.toRadians(30), 29));
      pane[0].setSize(420, 350);
      var declaration = OutlineLayer.fromMembers(Path.of("ground.ae"), members);
      pane[0].useOutlines(List.of(declaration));
      pane[0].selectElement(members.element().name());
      var limits = workLimits(declaration);
      pane[0].extensionOverlay("work-limits", () -> limits);
      layout(pane[0]);
    });
    try {
      assertTrue(shapes.current().isEmpty());
      var selected = View3dPaneTest.paint(pane[0]);
      assertWires(selected, ViewMode.SCENE, pane[0]);
      View3dPaneTest.write(selected, "shape-roles-scene-element-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        var layer =
            new HandleLayer(
                pane[0],
                shapes,
                ElementShapes::fallbackName,
                ignored -> "earthwork",
                (member, value, guard, done) -> {
                  throw new AssertionError();
                });
        layer.show(new WorkspaceClient.ElementTarget("ground.ae", range().start()), members, false);
        shapes.select(shapes.shapes().get(1).id(), this);
        assertEquals(
            List.of("Area 1", "Pad 1"),
            shapes.shapes().stream().map(ElementShapes.Shape::name).toList());
        layout(pane[0]);
      });
      for (var mode : List.of(ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION)) {
        SwingUtilities.invokeAndWait(() -> {
          pane[0].setMode(mode);
          layout(pane[0]);
        });
        var image = View3dPaneTest.paint(pane[0]);
        View3dPaneTest.write(
            image,
            "shape-roles-" + mode.name().toLowerCase(java.util.Locale.ROOT) + "-" + theme.id());
        assertWires(image, mode, pane[0]);
        if (mode != ViewMode.SCENE)
          SwingUtilities.invokeAndWait(() -> assertParentOutlineFits(pane[0], mode));
      }
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void assertParentOutlineFits(View3dPane pane, ViewMode mode) {
    var view = pane.sliceView();
    var bounds = view.drawingBounds();
    bounds.grow(-StudioTheme.px("space-8"), -StudioTheme.px("space-8"));
    for (int x : new int[] {2, 16}) {
      for (int edge = 0; edge < 2; edge++) {
        var point =
            mode == ViewMode.PLAN
                ? view.shapePixel(x, view.layerY(), edge == 0 ? 2 : 14)
                : view.shapePixel(x, edge == 0 ? 0 : 7, view.sectionZ());
        assertTrue(
            bounds.contains(point[0], point[1]),
            mode + " keeps the enclosing area away from the edge");
      }
    }
  }

  private static void assertWires(BufferedImage image, ViewMode mode, View3dPane pane)
      throws Exception {
    // Count only the lower half of the wires: neither role's label/underline can pass this check.
    var bounds = new Rectangle(0, image.getHeight() / 2, image.getWidth(), image.getHeight() / 4);
    if (mode == ViewMode.SCENE) {
      bounds.grow(-image.getWidth() / 4, 0);
    } else {
      var drawing = new Rectangle();
      SwingUtilities.invokeAndWait(() -> {
        var slice = pane.sliceView();
        drawing.setBounds(SwingUtilities.convertRectangle(slice, slice.drawingBounds(), pane));
      });
      bounds = bounds.intersection(drawing);
    }
    for (int role = 1; role <= 2; role++) {
      var ink = StudioTheme.color("cad-role-" + role);
      int pixels = 0;
      for (int y = bounds.y; y < bounds.y + bounds.height; y++)
        for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
          int rgb = image.getRGB(x, y);
          if (Math.abs((rgb >> 16 & 255) - ink.getRed()) < 45
              && Math.abs((rgb >> 8 & 255) - ink.getGreen()) < 45
              && Math.abs((rgb & 255) - ink.getBlue()) < 45) pixels++;
        }
      assertTrue(pixels > 8, mode + " role " + role + ": " + pixels);
    }
    if (mode != ViewMode.SCENE) return;
    int selection = StudioTheme.color("cad-selection").getRGB();
    int labelSurface = StudioTheme.color("surface-raised").getRGB();
    // The current shape's label leads with a dot of selection ink inside the chip, so ink up to the
    // dot's width from the chip's surface is the label's own.
    int radius = StudioTheme.px("space-6");
    for (int y = image.getHeight() / 4; y < 3 * image.getHeight() / 4; y++)
      for (int x = image.getWidth() / 4; x < 3 * image.getWidth() / 4; x++)
        if (image.getRGB(x, y) == selection)
          assertTrue(
              nearSurface(image, x, y, labelSurface, radius),
              "Selection ink outside opaque labels is not work-limit wire.");
  }

  private static boolean nearSurface(BufferedImage image, int x, int y, int surface, int radius) {
    for (int dy = -radius; dy <= radius; dy++)
      for (int dx = -radius; dx <= radius; dx++) {
        int px = x + dx;
        int py = y + dy;
        if (px >= 0
            && px < image.getWidth()
            && py >= 0
            && py < image.getHeight()
            && image.getRGB(px, py) == surface) return true;
      }
    return false;
  }

  private static Viewport.Overlay workLimits(OutlineLayer.Declaration declaration) {
    var primitives = new ArrayList<Viewport.Primitive>();
    primitives.add(
        new Viewport.ShadedColumn(
            new Workspace.Point(7, 2, 6), new Workspace.Point(10, 3, 8), "earth-fill"));
    for (var shape : declaration.values()) {
      var box = ((MemberValue.BoxValue) shape.value()).span();
      var corners = new Workspace.Point[8];
      for (int i = 0; i < corners.length; i++)
        corners[i] =
            new Workspace.Point(
                (i & 1) == 0 ? box.min().x() : box.max().x() + 1,
                (i & 2) == 0 ? box.min().y() : box.max().y() + 1,
                (i & 4) == 0 ? box.min().z() : box.max().z() + 1);
      for (int i = 0; i < corners.length; i++)
        for (int axis = 1; axis <= 4; axis <<= 1)
          if ((i & axis) == 0)
            primitives.add(
                new Viewport.Line(
                    corners[i], corners[i | axis], "cad-selection", "stroke-selection"));
    }
    return new Viewport.Overlay(
        primitives,
        List.of(
            new Viewport.LegendEntry("Cut", "earth-cut"),
            new Viewport.LegendEntry("Fill", "earth-fill")));
  }

  static WorkspaceClient.Members earthwork() {
    var area = new MemberValue.BoxValue(new Span(new Point(2, 0, 2), new Point(15, 6, 13)));
    var pad = new MemberValue.BoxValue(new Span(new Point(6, 2, 5), new Point(11, 4, 9)));
    var box = new Member.Field("box", MemberType.BOX, true, List.of());
    var level = new Member.Field("level", MemberType.INTEGER, true, List.of());
    return new WorkspaceClient.Members(
        new Retained(2, "a".repeat(64), Map.of("ground.ae", 2), false),
        new WorkspaceClient.ElementRef("earthwork_1", "earthwork", "earthworks"),
        List.of(
            new Member(
                "areas",
                MemberType.RECORDS,
                true,
                List.of(),
                List.of(box),
                Optional.of(
                    new Member.Written(
                        new MemberValue.RecordsValue(List.of(Map.of("box", area))), range()))),
            new Member(
                "pads",
                MemberType.RECORDS,
                false,
                List.of(),
                List.of(box, level),
                Optional.of(
                    new Member.Written(
                        new MemberValue.RecordsValue(
                            List.of(Map.of("box", pad, "level", new MemberValue.IntegerValue(3)))),
                        range())))),
        Map.of(),
        Map.of(),
        List.of());
  }

  private static List<OutlineLayer.Declaration> declarations() {
    var box = new MemberValue.BoxValue(new Span(new Point(4, 0, 4), new Point(14, 6, 13)));
    var areas = new MemberValue.RecordsValue(List.of(Map.of("box", box)));
    var areaMember =
        new Member(
            "areas",
            MemberType.RECORDS,
            false,
            List.of(),
            List.of(new Member.Field("box", MemberType.BOX, true, List.of())),
            Optional.of(new Member.Written(areas, range())));
    var path =
        new MemberValue.PositionsValue(
            List.of(new Point(15, 3, 5), new Point(19, 3, 7), new Point(23, 3, 12)));
    var pathMember =
        new Member(
            "points",
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            Optional.of(new Member.Written(path, range())));
    var retained = new Retained(2, "a".repeat(64), Map.of("ground.ae", 2), true);
    var file = Path.of("ground.ae");
    return List.of(
        OutlineLayer.fromMembers(
            file,
            new WorkspaceClient.Members(
                retained,
                new WorkspaceClient.ElementRef("earthwork_1", "earthwork", "earthworks"),
                List.of(areaMember),
                Map.of("solved", SolveState.ABSENT),
                Map.of(),
                List.of())),
        OutlineLayer.fromMembers(
            file,
            new WorkspaceClient.Members(
                retained,
                new WorkspaceClient.ElementRef("landform_1", "landform", "earthworks"),
                List.of(pathMember),
                Map.of(),
                Map.of(),
                List.of())));
  }

  private static WorkspaceEdit.Range range() {
    return new WorkspaceEdit.Range(
        new WorkspaceEdit.Position(1, 10), new WorkspaceEdit.Position(1, 24));
  }

  private static boolean visibleText(Component component, String text) {
    if (!component.isVisible()) return false;
    if (component instanceof JLabel label && text.equals(label.getText())) return true;
    if (component instanceof AbstractButton button && text.equals(button.getText())) return true;
    if (component instanceof Container container)
      for (var child : container.getComponents()) if (visibleText(child, text)) return true;
    return false;
  }

  private static int outlinePixels(BufferedImage image) {
    int count = 0;
    var ink = StudioTheme.color("cad-dimension");
    for (int y = image.getHeight() / 4; y < image.getHeight() * 3 / 4; y++)
      for (int x = image.getWidth() / 4; x < image.getWidth() * 3 / 4; x++) {
        int color = image.getRGB(x, y);
        if (Math.abs((color >> 16 & 255) - ink.getRed()) < 42
            && Math.abs((color >> 8 & 255) - ink.getGreen()) < 42
            && Math.abs((color & 255) - ink.getBlue()) < 42) count++;
      }
    return count;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
