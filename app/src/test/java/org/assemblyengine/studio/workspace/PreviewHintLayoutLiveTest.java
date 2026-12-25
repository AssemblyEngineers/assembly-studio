package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JLayeredPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PreviewHintLayoutLiveTest {
  private static final Dimension NARROW = new Dimension(250, 520);
  private static final Dimension MEDIUM = new Dimension(320, 520);
  private static final Dimension SHORT_WORKSPACE = new Dimension(960, 640);
  private static final Dimension FULL_WORKSPACE = new Dimension(1440, 900);
  private static final ShapeId POINTS = new ShapeId("points", -1, null);

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void landformHintAndCaptionFitBesideBothToolRails(Theme theme) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(theme, model);
    try {
      openLandform(fixture, engine, view);
      for (boolean labeled : List.of(false, true)) {
        checkLandformControls(view, theme, labeled);
      }
      captureCameraHintWithLabeledRail(view, theme);
      checkAssetControls(view, theme);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void checkLandformControls(WorkspaceView view, Theme theme, boolean labeled)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> view.workspaceToolbar().previewLabels(labeled));
    String name = labeled ? "landform-hint-labeled-rail" : "landform-hint-icon-rail";
    var preview = view.view3dPane();
    var image = captureCut(name, theme, preview, preview, NARROW, 0);
    onEdt(() -> {
      checkNarrowPreview(view, image, labeled);
      if (labeled) checkShortPreview(view);
      assertPickerCancelFits(view);
      return null;
    });
    captureCut(name + "-320", theme, preview, preview, MEDIUM, 0);
    captureCut(name + "-short-workspace", theme, view, preview, SHORT_WORKSPACE, 0);
    captureCut(name + "-full-workspace", theme, view, preview, FULL_WORKSPACE, 0);
    if (labeled) captureLongCut(view, theme, name);
  }

  private static void captureLongCut(WorkspaceView view, Theme theme, String name)
      throws Exception {
    var preview = view.view3dPane();
    var slice = preview.sliceView();
    int longCut = -1234567890;
    var drawing =
        onEdt(() -> {
          preview.setSize(NARROW);
          layout(preview);
          var bounds = slice.drawingBounds();
          slice.setLayerY(longCut);
          return bounds;
        });
    try {
      captureCut(name + "-long-value", theme, preview, preview, NARROW, longCut);
      onEdt(() -> {
        assertEquals(drawing, slice.drawingBounds());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> slice.setLayerY(0));
    }
  }

  private static BufferedImage captureCut(
      String name, Theme theme, Container root, View3dPane preview, Dimension size, int cut)
      throws Exception {
    // The slider UI positions its thumb on the resize event queued by this layout.
    SwingUtilities.invokeAndWait(() -> {
      root.setSize(size);
      layout(root);
    });
    var image =
        onEdt(() -> {
          var capture = ReviewScreenshotTest.capture(root, size, () -> {});
          PreviewControlPaintChecks.cut(root, preview, capture, cut);
          return capture;
        });
    ReviewScreenshotTest.writeCapture(name, theme, image);
    return image;
  }

  private static void checkAssetControls(WorkspaceView view, Theme theme) throws Exception {
    var preview = view.view3dPane();
    awaitState(() -> named(preview, "previewBannerText") != null, "the asset status");
    for (boolean labeled : List.of(false, true)) {
      SwingUtilities.invokeAndWait(() -> view.workspaceToolbar().previewLabels(labeled));
      String name = labeled ? "asset-status-labeled-rail" : "asset-status-icon-rail";
      captureAssets(name, theme, preview, preview, NARROW);
      captureAssets(name + "-320", theme, preview, preview, MEDIUM);
      captureAssets(name + "-short-workspace", theme, view, preview, SHORT_WORKSPACE);
      captureAssets(name + "-full-workspace", theme, view, preview, FULL_WORKSPACE);
    }
  }

  private static void captureAssets(
      String name, Theme theme, Container root, View3dPane preview, Dimension size)
      throws Exception {
    var image =
        onEdt(() -> {
          var capture = ReviewScreenshotTest.capture(root, size, () -> {});
          PreviewControlPaintChecks.assets(root, preview, capture);
          return capture;
        });
    ReviewScreenshotTest.writeCapture(name, theme, image);
  }

  private static void openLandform(
      EarthworksWorkspaceFixture fixture, LanguageServerSession engine, WorkspaceView view)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(FULL_WORKSPACE);
      layout(view);
      view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN);
      view.dockHost().showPane("inspector");
    });
    awaitState(
        () ->
            EarthworksWorkspaceFixture.DESIGN.equals(view.editorPanel().currentFile())
                && !view.editorPanel().isBusy(),
        "the open design file");
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("berm");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    awaitState(view.view3dPane()::topCutChosenForTest, "the first cut Studio picks");
    SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(0));
    awaitState(
        () ->
            "berm".equals(InspectorTestHooks.shownElement(view.elementInspector()))
                && view.shapesForTest()
                    .currentShape()
                    .filter(shape -> POINTS.equals(shape.id()))
                    .isPresent(),
        "the selected landform points");
    awaitState(() -> hint(view).isVisible(), "the landform grip hint");
    awaitState(
        () -> named(view.view3dPane(), "previewGoToSolvingElement") != null,
        "the landform’s solve owner in the footer");
  }

  private static void checkNarrowPreview(WorkspaceView view, BufferedImage image, boolean labeled)
      throws Exception {
    var preview = view.view3dPane();
    var slice = preview.sliceView();
    var drawing = SwingUtilities.convertRectangle(slice, slice.drawingBounds(), preview);
    var hint = hint(view);
    var bubble = SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), preview);
    assertTrue(drawing.contains(bubble), bubble + " in " + drawing);
    assertEquals(new Rectangle(hint.getSize()), hint.getVisibleRect());
    assertTrue(hint.getHeight() >= hint.getPreferredSize().height);
    var last = hint.modelToView2D(hint.getText().length() - 1).getBounds();
    assertTrue(new Rectangle(hint.getSize()).contains(last), last.toString());
    assertFalse(hint.contains(hint.getWidth() / 2, hint.getHeight() / 2));
    // The hint is a filled pill over the scene. Its corners are rounded away, so the fill is read
    // inside its top padding, above the text.
    int fillY = bubble.y + StudioTheme.px("space-4") / 2;
    assertEquals(
        StudioTheme.color("surface-raised").getRGB(),
        image.getRGB((int) bubble.getCenterX(), fillY));

    var caption = caption(view);
    var inset = new Rectangle(drawing);
    int edge = StudioTheme.px("space-4");
    inset.grow(-edge, -edge);
    assertTrue(!caption.isEmpty() && inset.contains(caption), caption + " in " + inset);
    assertFalse(caption.intersects(bubble));
    // The tool rail floats over the canvas. The hint and the caption keep clear of it.
    var rail = palette(view);
    assertFalse(rail.intersects(bubble), bubble + " under the tool rail " + rail);
    assertFalse(rail.intersects(caption), caption + " under the tool rail " + rail);
    if (labeled)
      assertTrue(caption.height > hint.getFontMetrics(hint.getFont()).getHeight() + 2 * edge);
    assertCaptionHit(view, caption);
    assertSelectCancelsDrawing(view, labeled);
  }

  /// The selected shape's caption as last painted, in the preview's coordinates.
  private static Rectangle caption(WorkspaceView view) {
    var preview = view.view3dPane();
    var painted = preview.selectionCaptionForTest();
    assertNotNull(painted, "the selected shape's caption");
    return SwingUtilities.convertRectangle(preview.sliceView(), painted, preview);
  }

  /// The tool rail's bounds in the preview, from the layer it floats on over the canvas.
  private static Rectangle palette(WorkspaceView view) {
    var preview = view.view3dPane();
    Component rail = named(preview, "extension-action-tools.select");
    while (!(rail.getParent() instanceof JLayeredPane)) rail = rail.getParent();
    return SwingUtilities.convertRectangle(rail.getParent(), rail.getBounds(), preview);
  }

  private static void assertCaptionHit(WorkspaceView view, Rectangle caption) {
    var preview = view.view3dPane();
    var slice = preview.sliceView();
    var at =
        SwingUtilities.convertPoint(
            preview, (int) caption.getCenterX(), (int) caption.getCenterY(), slice);
    slice.dispatchEvent(new MouseEvent(slice, MouseEvent.MOUSE_MOVED, 0, 0, at.x, at.y, 0, false));
    assertEquals(POINTS, view.shapesForTest().hovered().orElseThrow());
    slice.dispatchEvent(new MouseEvent(slice, MouseEvent.MOUSE_EXITED, 0, 0, -1, -1, 0, false));
  }

  private static void assertSelectCancelsDrawing(WorkspaceView view, boolean labeled) {
    var preview = view.view3dPane();
    var select =
        assertInstanceOf(AbstractButton.class, named(preview, "extension-action-tools.select"));
    assertEquals(labeled ? "Select" : "", select.getText());
    assertNull(view.unavailableReason("inspector.addPoint"));
    view.run("inspector.addPoint");
    assertFalse(hint(view).isVisible());
    var at =
        SwingUtilities.convertPoint(select, select.getWidth() / 2, select.getHeight() / 2, preview);
    assertEquals(select, SwingUtilities.getDeepestComponentAt(preview, at.x, at.y));
    select.doClick(0);
    assertTrue(select.isSelected());
    assertTrue(hint(view).isVisible());
  }

  private static void checkShortPreview(WorkspaceView view) {
    var preview = view.view3dPane();
    var slice = preview.sliceView();
    var hint = hint(view);
    int chrome = preview.getHeight() - slice.drawingBounds().height;
    int line = hint.getFontMetrics(hint.getFont()).getHeight();
    preview.setSize(NARROW.width, chrome + line);
    layout(preview);
    assertTrue(slice.drawingBounds().height > 0, "the drawing still has room");
    assertTrue(hint.getBounds().isEmpty(), "there is no room for the whole hint");
    preview.setSize(NARROW);
    layout(preview);
    assertFalse(hint.getBounds().isEmpty(), "the hint returns after resizing");
  }

  private static void assertPickerCancelFits(WorkspaceView view) {
    var preview = view.view3dPane();
    var cancelled = new AtomicBoolean();
    var pick =
        preview.pickElement(
            "Pick a landform.", name -> true, name -> {}, () -> cancelled.set(true));
    try {
      layout(preview);
      var banner = named(preview, "elementPickBanner");
      var cancel = WorkspaceTestSupport.component(banner, JButton.class);
      assertEquals(new Rectangle(cancel.getSize()), cancel.getVisibleRect());
      assertFalse(cancel.getBounds().isEmpty());
      var at =
          SwingUtilities.convertPoint(
              cancel, cancel.getWidth() / 2, cancel.getHeight() / 2, preview);
      assertEquals(cancel, SwingUtilities.getDeepestComponentAt(preview, at.x, at.y));
      cancel.doClick(0);
      assertTrue(cancelled.get());
    } finally {
      pick.close();
    }
  }

  private static void captureCameraHintWithLabeledRail(WorkspaceView view, Theme theme)
      throws Exception {
    var preview = view.view3dPane();
    var used = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest(null);
      preview.setMode(ViewMode.SCENE);
      preview.cameraHint(() -> !used.get(), () -> used.set(true));
    });
    var hint = onEdt(() -> assertInstanceOf(JTextArea.class, named(preview, "previewCameraHint")));
    awaitState(hint::isVisible, "the camera hint in 3D");
    ReviewScreenshotTest.shoot(
        "camera-hint-labeled-rail",
        theme,
        preview,
        NARROW,
        () -> {
          var box = SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), preview);
          assertTrue(preview.editBounds().contains(box), box + " in " + preview.editBounds());
          assertEquals(new Rectangle(hint.getSize()), hint.getVisibleRect());
          assertEquals(hint.getPreferredSize().height, hint.getHeight());
          assertFalse(hint.contains(hint.getWidth() / 2, hint.getHeight() / 2));
        });
    SwingUtilities.invokeAndWait(() -> {
      preview.orbitSteps(1, 0);
      assertTrue(used.get());
      assertFalse(hint.isVisible());
    });
  }

  private static JTextArea hint(WorkspaceView view) {
    return assertInstanceOf(JTextArea.class, named(view.view3dPane(), "previewGripHint"));
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }
}
