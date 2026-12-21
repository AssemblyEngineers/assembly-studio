package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class DrawingViewportTest {
  // Preview bounds from the wide and compact workspaces with the tool labels visible.
  private static final Dimension WIDE = new Dimension(518, 776);
  private static final Dimension COMPACT = new Dimension(540, 478);
  private static final int TOOL_COLUMN = 106;
  private static final int TOOL_RAIL_HEIGHT = 240;
  private static final String INCOMPLETE =
      "Enter whole numbers for X, Y and Z within the coordinate range.";

  @ParameterizedTest
  @EnumSource(Theme.class)
  void sceneOverlaysStopAtThePreviewControlsAndDrawingPrompt(Theme theme) throws Exception {
    var fixture = new AtomicReference<Drawing>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var drawing = new Drawing(new Camera(6, 3, 6, 0, 0, 18));
      fixture.set(drawing);
      drawing.pane.moveTo(drawing.pane.camera());
      drawing.begin();
      drawing.session.drawingError(INCOMPLETE);
      drawing.resize(COMPACT);
      View3dPaneTest.startHeadless(drawing.pane);
    });
    var drawing = fixture.get();
    try {
      View3dPaneTest.awaitFrame(drawing.pane);
      var sample = new AtomicReference<OverlaySample>();
      SwingUtilities.invokeAndWait(() -> sample.set(sampleOverlay(drawing)));
      var images = sample.get();
      View3dPaneTest.write(images.overlay(), "drawing-viewport-compact-" + theme.id());
      assertTrue(changes(images, images.visible()) > 0, "the overlay reaches the scene");
      assertEquals(
          0, changes(images, images.prompt()), "world geometry must stop above the drawing prompt");
      assertEquals(
          0, changes(images, images.header()), "world geometry must start below the controls");
    } finally {
      SwingUtilities.invokeAndWait(drawing::close);
    }
  }

  @ParameterizedTest(name = "Design present: {0}")
  @ValueSource(booleans = {false, true})
  void resizeAndValidationKeepTheAutomaticDrawingFrame(boolean design) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      try (var drawing = new Drawing(new Camera(6, 3, 6, 2.5, .5, 18))) {
        var pane = drawing.pane;
        if (design) showDesign(pane);
        else pane.frameCamera(pane.camera(), 0, false, new SliceSource.Extent(0, 0, 0, 12, 0, 12));
        var fitted = pane.camera();
        assertFalse(pane.cameraMoved());
        drawing.begin();
        drawing.session.drawingError(INCOMPLETE);
        drawing.resize(new Dimension(0, COMPACT.height));
        drawing.resize(sliver());
        drawing.resize(COMPACT);
        assertEquals(fitted, pane.camera(), "an intermediate aperture must not shrink the model");
        assertEquals(INCOMPLETE, drawing.session.drawingError());
        assertTrue(drawing.session.drawing().isEmpty());

        var manual = fitted.pan(.1, -.1).orbit(.25, .1).zoom(1.25);
        pane.moveTo(manual);
        var corner = new Point(2, 0, 3);
        drawing.session.addCell(corner);
        drawing.resize(WIDE);
        drawing.resize(COMPACT);
        assertEquals(manual, pane.camera());
        assertEquals(List.of(corner), drawing.session.drawing());
        pane.zoomFit();
        assertEquals(fitted, pane.camera(), "the reset pose was preserved too");
      }
    });
  }

  @Test
  void aDividerSliverDoesNotReplaceAnIdleSiteFrame() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var initial = new Camera(6, 3, 6, 2.5, .5, 18);
      try (var drawing = new Drawing(initial)) {
        var pane = drawing.pane;
        showDesign(pane);
        var fitted = pane.camera();
        assertNotEquals(initial, fitted);
        drawing.resize(sliver());
        assertEquals(fitted, pane.camera());
        drawing.resize(WIDE);
        pane.zoomFit();
        assertEquals(fitted, pane.camera());
      }
    });
  }

  @Test
  void clippedPixelsCannotPlaceAPointAfterResize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var camera = new Camera(6, 0, 6, 2.5, .5, 18);
      try (var drawing = new Drawing(camera)) {
        // Placed by hand, so the drawing palette does not refit it as a recorded home.
        drawing.pane.moveTo(camera);
        drawing.begin();
        drawing.resize(COMPACT);
        var area = drawing.pane.editBounds();
        int centerX = COMPACT.width / 2;
        click(drawing.pane, centerX, area.y - 1);
        click(drawing.pane, centerX, area.y + area.height);
        assertTrue(drawing.session.drawing().isEmpty());
        click(drawing.pane, centerX, COMPACT.height / 2);
        assertEquals(List.of(new Point(6, 0, 6)), drawing.session.drawing());
      }
    });
  }

  /// A canvas a divider squeezed until the room on each side of the optical center is no wider than
  /// the framing padding. The tool palette floats over the canvas and leaves the GL viewport the
  /// whole of it. Framing keeps its subject clear of the palette, so a sliver this narrow has no
  /// clear room at all and keeps the pose it had.
  private static Dimension sliver() {
    return new Dimension(4 * StudioTheme.px("space-8"), WIDE.height);
  }

  /// Fit to site and the opening frame fit the site into the part of the canvas the floating tool
  /// palette leaves clear, while the projection still spans the whole canvas. Before, both centered
  /// the site on the whole canvas and the palette covered its left side.
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void framingKeepsTheSiteClearOfTheToolPalette(int compact) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var drawing = new Drawing(new Camera(6, 3, 6, 2.5, .5, 18))) {
        var pane = drawing.pane;
        drawing.resize(compact == 1 ? COMPACT : WIDE);
        showDesign(pane);
        View3dPaneTest.layoutAfresh(pane);
        assertClearOfPalette(drawing, "the opening frame");
        pane.moveTo(pane.camera().pan(-.3, 0));
        pane.zoomFit();
        assertClearOfPalette(drawing, "Fit to site");
      }
    });
  }

  private static void assertClearOfPalette(Drawing drawing, String framing) {
    var pane = drawing.pane;
    var palette =
        SwingUtilities.convertRectangle(drawing.tools.getParent(), drawing.tools.getBounds(), pane);
    assertFalse(palette.isEmpty(), "the palette floats over the canvas");
    var whole = new Rectangle(0, 0, pane.getWidth(), pane.getHeight());
    var site =
        new SceneProjection(pane.camera(), pane.getWidth(), pane.getHeight(), whole)
            .screenBounds(pane.outlinesExtent());
    assertFalse(site.intersects(palette), framing + " puts " + site + " under " + palette);
    assertTrue(whole.contains(site), framing + " keeps the site on the canvas");
  }

  private static void showDesign(View3dPane pane) {
    var shapes = TypedHandlesTest.shapes(DesignOutlineScreenshotTest.earthwork());
    pane.useOutlines(List.of(new OutlineLayer.Declaration(null, "earthwork_1", shapes.shapes())));
  }

  private static void click(View3dPane pane, int x, int y) {
    for (int event : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
      pane.dispatchEvent(new MouseEvent(pane, event, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static OverlaySample sampleOverlay(Drawing drawing) {
    var pane = drawing.pane;
    var prompt = WorkspaceTestSupport.component(pane, DrawingPrompt.class);
    var promptBounds =
        SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), pane);
    var visible = pane.editBounds();
    var controls = new Rectangle(visible.x, 0, visible.width, visible.y);
    var base = paint(pane);
    // A projected line crosses the top and bottom edges at the viewport's horizontal center.
    var line =
        new Viewport.Line(
            new Workspace.Point(6, -20, 6),
            new Workspace.Point(6, 20, 6),
            "cad-selection",
            "stroke-selection");
    var overlay = pane.extensionOverlay("frame", new Viewport.Overlay(List.of(line), List.of()));
    try {
      return new OverlaySample(base, paint(pane), visible, promptBounds, controls);
    } finally {
      overlay.close();
    }
  }

  private static BufferedImage paint(View3dPane pane) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      pane.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static int changes(OverlaySample sample, Rectangle area) {
    int changed = 0;
    for (int y = area.y; y < area.y + area.height; y++)
      for (int x = area.x; x < area.x + area.width; x++)
        if (sample.base().getRGB(x, y) != sample.overlay().getRGB(x, y)) changed++;
    return changed;
  }

  private record OverlaySample(
      BufferedImage base,
      BufferedImage overlay,
      Rectangle visible,
      Rectangle prompt,
      Rectangle header) {}

  private static final class Drawing implements AutoCloseable {
    private final View3dPane pane;
    private final ToolSession session = ToolLayerTest.overlaySession(List.of());
    private final JPanel tools = new JPanel();

    Drawing(Camera camera) {
      pane = new View3dPane(new TestScene(), ignored -> {}, camera);
      pane.attachActions(
          new ActionContext() {
            @Override
            public void run(String id) {}

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}
          });
      // A palette with a height, as the tool rail has, so framing has something to clear.
      tools.setPreferredSize(new Dimension(TOOL_COLUMN, TOOL_RAIL_HEIGHT));
      pane.previewTools(tools);
      var layer = new ToolLayer(pane, session);
      layer.title("Area");
      resize(WIDE);
    }

    void begin() {
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Add area",
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {
                throw new AssertionError("The draft must stay local");
              }));
    }

    void resize(Dimension size) {
      pane.setSize(size);
      View3dPaneTest.layoutAfresh(pane);
      View3dPaneTest.layoutAfresh(pane);
    }

    @Override
    public void close() {
      session.close();
      pane.close();
    }
  }
}
