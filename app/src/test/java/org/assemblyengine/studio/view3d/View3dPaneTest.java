package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.InputMap;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ViewControls;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The pane with a real render thread. These need an accelerated OpenGL context, which the macOS
/// test JVM gets with no window and no display session; where it cannot, they skip and say why.
public class View3dPaneTest {
  // Only bounds a wait for something that must happen. Drawing in software on a busy machine takes
  // many times as long as on graphics hardware.
  static final long WAIT_MILLIS = 60_000;
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  @TempDir Path temp;

  @Test
  void firstSceneFitsFootprintsAtTheirLevelAndNeverOverridesBuilderMovement() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        var span = new Span(new Point(-20, -100, -10), new Point(30, 100, 20));
        var shape =
            new ElementShapes.Shape(
                new ElementShapes.ShapeId("area", -1, null),
                "Grade",
                0,
                new MemberValue.BoxValue(span),
                false,
                true,
                -60,
                true);
        var declarations = List.of(new OutlineLayer.Declaration(null, "grade", List.of(shape)));
        pane.siteBounds(span);
        pane.setSize(800, 600);
        layoutAll(pane);
        pane.useOutlines(declarations);
        var fitted = pane.camera();
        assertEquals(-59.5, fitted.y(), 1e-9);
        assertTrue(fitted.distance() < 150);
        pane.frameCamera(fitted, -90, true);
        fitted = pane.camera();
        assertEquals(-74.5, fitted.y(), 1e-9);
        var m = fitted.viewProjection(800.0 / 600, false);
        double depth = m[3] * 5 + m[7] * -90 + m[11] * 5 + m[15];
        double projectedY = (m[1] * 5 + m[5] * -90 + m[9] * 5 + m[13]) / depth;
        assertTrue(depth > 0 && Math.abs(projectedY) < 1);
        var moved = fitted.pan(0.2, 0.1);
        pane.moveTo(moved);
        pane.frameCamera(fitted, -120, true);
        pane.useOutlines(declarations);
        layoutAll(pane);
        pane.setMode(ViewMode.PLAN);
        pane.setMode(ViewMode.SCENE);
        assertEquals(moved, pane.camera());
      } finally {
        pane.close();
      }
    });
  }

  /// A site framed on its world before it had a design brings the builder's first element into view
  /// once, and never moves a camera the builder placed.
  @Test
  void theFirstElementOfAnEmptyDesignIsFramedOnce() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(800, 600);
        layoutAll(pane);
        // The design's first scene, the berm, was framed once already, and then every element
        // went: the framing of a first scene does not come again, which is how a new element
        // was left out of view.
        var fixture = OutlineFramingTest.fixtureDeclarations();
        pane.useOutlines(fixture.subList(1, 2));
        pane.useOutlines(List.of());
        var before = pane.camera();
        pane.designHasNoElements();
        pane.useOutlines(fixture.subList(0, 1));
        var framed = pane.camera();
        assertNotEquals(before, framed, "the first element is brought into view");
        assertFalse(pane.cameraMoved(), "framing is not a move by the builder");

        // Once: a later change of the design leaves the camera where it is.
        pane.useOutlines(List.of());
        pane.useOutlines(fixture.subList(1, 2));
        assertEquals(framed, pane.camera());

        // A camera the builder placed stays, even for a first element.
        pane.useOutlines(List.of());
        var placed = framed.pan(0.1, 0.1);
        pane.moveTo(placed);
        pane.designHasNoElements();
        pane.useOutlines(fixture.subList(0, 1));
        assertEquals(placed, pane.camera());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void theFirstSceneOfTheFixtureFillsTheViewWhateverHeightItsOutlineWrites() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        // The preview's tall, narrow slot beside the editor and the Inspector.
        int width = 400, height = 820;
        var area = new SliceSource.Extent(4, -64, 4, 10, -56, 10);
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(width, height);
        layoutAll(pane);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        assertFilled(pane, width, height, area, "before the ground arrives");
        pane.frameCamera(Camera.initial(), -61, true);
        assertFilled(pane, width, height, area, "once the ground has arrived");
        assertTrue(
            pane.camera().y() >= -64 && pane.camera().y() <= -55,
            "the camera looks at the work, not at the sky above it: " + pane.camera());
      } finally {
        pane.close();
      }
    });
  }

  /// A snapshot arriving before the outlines keeps the opening state until the design can be
  /// framed.
  @Test
  void theFirstFrameWaitsForTheDesignsOutlines() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        int width = 400, height = 820;
        var area = new SliceSource.Extent(4, -64, 4, 10, -56, 10);
        var taken = new ArrayList<Camera>();
        pane.onCameraChange(taken::add);
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(width, height);
        layoutAll(pane);
        pane.siteOpening("site", false, 0, 0);
        pane.frameCamera(new Camera(7.5, -61, 7.5, 2.5, 0.5, 33), -61, true);
        assertFalse(pane.cameraFramed(), "framed before the outlines came");
        assertEquals(List.of(), taken);
        // The world has loaded: the opening stays until there is a frame to show.
        pane.siteOpening(null, false, 0, 0);
        assertTrue(pane.isOpeningShown(), "the world was drawn before the first frame");
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        assertTrue(pane.cameraFramed());
        assertFalse(pane.isOpeningShown());
        for (var camera : taken) assertFilled(pane, camera, width, height, area, "first");
      } finally {
        pane.close();
      }
    });
  }

  /// When outlines arrive before layout, the first frame waits for the fitted design view.
  @Test
  void theFirstFrameIsTheDesignsFittedOneWhenTheOutlinesComeBeforeTheLayout() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        int width = 400, height = 820;
        var area = new SliceSource.Extent(4, -64, 4, 10, -56, 10);
        var taken = new ArrayList<Camera>();
        pane.onCameraChange(taken::add);
        var world = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
        pane.siteBounds(OutlineFramingTest.SITE);
        // Not laid out yet, so there is no room to fit the design in.
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        pane.frameCamera(world, -61, true);
        pane.frameCamera(world, -61, false);
        assertEquals(List.of(), taken, "a frame was placed with no room to fit the design");
        assertFalse(pane.cameraFramed());
        pane.setSize(width, height);
        layoutAll(pane);
        assertTrue(pane.cameraFramed());
        assertEquals(List.of(pane.camera()), taken);
        assertNotEquals(world, pane.camera(), "the world's frame was placed");
        assertFilled(pane, width, height, area, "first");
      } finally {
        pane.close();
      }
    });
  }

  /// A restored selection cannot replace the full design as the source of the initial frame.
  @Test
  void theFirstFrameIsTheWholeDesignBesideTheToolColumnWhenTheSelectionIsReadFirst()
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = toolColumnPane();
      try {
        var shapes = TypedHandlesTest.shapes(DesignOutlineScreenshotTest.earthwork());
        pane.bindShapes(shapes);
        pane.selectElement("earthwork_1");
        pane.setSize(300, 820);
        layoutAll(pane);
        pane.frameCamera(new Camera(8, 0, 8, 2.5, 0.5, 40), 0, true);
        layoutAll(pane);
        assertFalse(pane.cameraFramed(), "the selection was framed before the design came");
        var east = new SliceSource.Extent(35, 0, 2, 43, 0, 10);
        pane.useOutlines(
            List.of(
                new OutlineLayer.Declaration(null, "earthwork_1", shapes.shapes()),
                new OutlineLayer.Declaration(null, "east", List.of(box("east", east)))));
        assertTrue(pane.cameraFramed());
        assertShown(pane, new SliceSource.Extent(2, 0, 2, 15, 6, 13), "the selection");
        assertShown(pane, east, "the rest of the design");
      } finally {
        pane.close();
      }
    });
  }

  /// A narrower layout refits the original design only while the camera is still untouched.
  @Test
  void theFirstFrameIsFittedAgainOnlyWhenThePaneBecomesTooSmallForIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = toolColumnPane();
      try {
        var design = new SliceSource.Extent(0, 0, 0, 40, 4, 8);
        var declarations =
            List.of(new OutlineLayer.Declaration(null, "long", List.of(box("long", design))));
        pane.setSize(900, 820);
        layoutAll(pane);
        pane.useOutlines(declarations);
        var first = pane.camera();
        assertShown(pane, design, "first");
        pane.setSize(1000, 820);
        layoutAll(pane);
        assertEquals(first, pane.camera(), "a wider pane moved the first frame");
        pane.setSize(360, 820);
        layoutAll(pane);
        assertNotEquals(first, pane.camera(), "the first frame was not fitted again");
        assertShown(pane, design, "in a narrower pane");
        var refitted = pane.camera();
        pane.useOutlines(
            List.of(
                declarations.getFirst(),
                new OutlineLayer.Declaration(
                    null,
                    "far",
                    List.of(box("far", new SliceSource.Extent(400, 0, 0, 404, 4, 4))))));
        pane.setSize(320, 820);
        layoutAll(pane);
        assertEquals(refitted, pane.camera(), "the view chased a changed design");
        pane.useOutlines(declarations);
        var moved = refitted.pan(0.1, 0);
        pane.moveTo(moved);
        pane.setSize(280, 820);
        layoutAll(pane);
        assertEquals(moved, pane.camera(), "a camera the builder moved was fitted again");
      } finally {
        pane.close();
      }
    });
  }

  /// Layout fits the ground beside the tool column even if the initial frame predates layout.
  @Test
  void theFirstFrameOfASiteWithNoDesignFitsItsGroundInANarrowPane() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var region = new SliceSource.Extent(0, 64, 0, 255, 64, 255);
      // The frame the workspace works out from the region's span, before this fit.
      var rough = new Camera(128, 64, 128, Math.toRadians(145), Math.toRadians(30), 230);
      var pane = toolColumnPane();
      try {
        pane.setSize(440, 760);
        layoutAll(pane);
        pane.frameCamera(rough, 64, false, region);
        assertTrue(pane.cameraFramed());
        assertFalse(pane.cameraMoved(), "the first view was placed as a move");
        assertShown(pane, region, "the region");
        var first = pane.camera();
        pane.moveTo(first.pan(0.4, 0));
        pane.resetCamera();
        assertEquals(first, pane.camera(), "Fit to site went elsewhere");
      } finally {
        pane.close();
      }
      var early = toolColumnPane();
      try {
        early.frameCamera(rough, 64, false, region);
        early.setSize(440, 760);
        layoutAll(early);
        assertShown(early, region, "the region framed before the pane had a size");
      } finally {
        early.close();
      }
    });
  }

  /// Later updates preserve a fitted ground frame for Fit to site.
  @Test
  void fitToSiteShowsTheWholeRegionAfterALaterFrameOfASiteWithNoDesign() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var region = new SliceSource.Extent(0, 64, 0, 255, 64, 255);
      var rough = new Camera(128, 64, 128, Math.toRadians(145), Math.toRadians(30), 230);
      var pane = toolColumnPane();
      try {
        pane.setSize(440, 760);
        layoutAll(pane);
        pane.frameCamera(rough, 64, false, region);
        var first = pane.camera();
        pane.frameCameraHome(rough, region);
        assertEquals(first, pane.camera(), "a later frame moved the camera");
        pane.moveTo(first.pan(0.4, 0));
        pane.resetCamera();
        assertShown(pane, region, "the region after Fit to site");
        assertEquals(first, pane.camera(), "Fit to site went elsewhere");
      } finally {
        pane.close();
      }
    });
  }

  /// The same for a design: a later frame of the design keeps Fit to site to the fitted design.
  @Test
  void fitToSiteShowsTheWholeDesignAfterALaterFrameOfIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = toolColumnPane();
      try {
        int width = 400, height = 820;
        var area = new SliceSource.Extent(4, -64, 4, 10, -56, 10);
        var world = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(width, height);
        layoutAll(pane);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        pane.frameCamera(world, -61, false);
        assertTrue(pane.cameraFramed());
        assertShown(pane, area, "the design's first frame");
        // Worked out from the design's span, too close to show all of it.
        var rough = new Camera(7.5, -61, 7.5, 2.5, 0.5, 8);
        pane.frameCameraHome(rough, null);
        pane.moveTo(pane.camera().pan(0.4, 0));
        pane.resetCamera();
        assertShown(pane, area, "the design after Fit to site");
      } finally {
        pane.close();
      }
    });
  }

  /// A pane with a tool column at its left edge, as the workspace gives it.
  private static View3dPane toolColumnPane() {
    var pane = new View3dPane(new EmptyScene(), ignored -> {});
    var column = new JPanel();
    // As wide as the workspace's column of preview tools.
    column.setPreferredSize(
        new Dimension(StudioTheme.px("toolbar-button") + StudioTheme.px("space-12"), 1));
    pane.previewTools(column);
    return pane;
  }

  private static ElementShapes.Shape box(String name, SliceSource.Extent extent) {
    return new ElementShapes.Shape(
        new ElementShapes.ShapeId("box", -1, null),
        name,
        0,
        new MemberValue.BoxValue(
            new Span(
                new Point(extent.minX(), extent.minY(), extent.minZ()),
                new Point(extent.maxX(), extent.maxY(), extent.maxZ()))),
        false,
        false,
        0,
        false);
  }

  /// Every block of `box` inside the part of the pane that shows the scene, with room to spare.
  private static void assertShown(View3dPane pane, SliceSource.Extent box, String what) {
    var pixels =
        OutlineFramingTest.projected(pane.camera(), pane.getWidth(), pane.getHeight(), box);
    assertNotNull(pixels, what + " is behind the camera");
    var shown = pane.editBounds();
    int margin = StudioTheme.px("space-8");
    assertTrue(
        pixels[0] >= shown.x + margin
            && pixels[1] <= shown.getMaxX() - margin
            && pixels[2] >= shown.y + margin
            && pixels[3] <= shown.getMaxY() - margin,
        what + " is cut off: " + Arrays.toString(pixels) + " in " + shown + " at " + pane.camera());
  }

  /// A refresh that lands after the design's first frame, with the view in another mode or with no
  /// room, never replaces that frame with a rougher one: only the builder or a fitted frame of the
  /// same design does.
  @Test
  void aLateFrameNeverReplacesTheDesignsFirstFrame() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        int width = 400, height = 820;
        var area = new SliceSource.Extent(4, -64, 4, 10, -56, 10);
        var world = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(width, height);
        layoutAll(pane);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        pane.frameCamera(world, -61, true);
        var first = pane.camera();
        assertFilled(pane, width, height, area, "first");
        var taken = new ArrayList<Camera>();
        pane.onCameraChange(taken::add);

        // The same frame again, as a second refresh of a laid out 3D view places.
        pane.frameCamera(world, -61, true);
        assertEquals(first, pane.camera());

        pane.setMode(ViewMode.PLAN);
        pane.frameCamera(world, -61, true);
        assertEquals(first, pane.camera(), "a late frame in Plan replaced the first frame");
        pane.setMode(ViewMode.SCENE);
        assertEquals(first, pane.camera());

        pane.setSize(0, 0);
        layoutAll(pane);
        pane.frameCamera(world, -61, true);
        assertEquals(first, pane.camera(), "a late frame with no room replaced the first frame");
        pane.setSize(width, height);
        layoutAll(pane);
        assertEquals(first, pane.camera());
        for (var camera : taken) assertFilled(pane, camera, width, height, area, "late");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aDeferredDesignRefitStillProtectsThePlacedCameraFromRoughSuggestions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        var world = new Camera(700, -90, 700, 2.5, 0.5, 1200);
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(400, 820);
        layoutAll(pane);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        var design = pane.camera();

        pane.setMode(ViewMode.RENDER);
        pane.frameCamera(world, -90, true);
        assertFalse(pane.frameCamera(world));
        assertEquals(design, pane.camera());

        pane.setMode(ViewMode.SCENE);
        layoutAll(pane);
        assertEquals(-72.5, pane.camera().y(), 1e-9);
        assertEquals(design.x(), pane.camera().x());
        assertEquals(design.z(), pane.camera().z());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void choosingAFrameSurvivesLateInputsDuringAComparison() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(400, 820);
        layoutAll(pane);
        var world = new Camera(700, -90, 700, 2.5, 0.5, 1200);
        pane.frameCamera(world, -90, true);
        pane.frameFinding(new SliceSource.Extent(100, -30, 150, 105, -25, 160));
        var chosen = pane.camera();
        assertTrue(pane.cameraMoved());

        var review =
            new Review(
                1,
                Instant.EPOCH,
                List.of(),
                Optional.empty(),
                "",
                Optional.empty(),
                Optional.empty(),
                List.of());
        pane.compareReview(review, List.of(), ReviewMarks.NONE, null, false);
        pane.frameReview(new double[] {30, 0, 30}, new double[] {40, 10, 40});
        var pair = pane.reviewCameraForTest();
        assertNotEquals(chosen, pair);
        pane.useOutlines(OutlineFramingTest.fixtureDeclarations());
        pane.frameCameraHome(world);
        assertEquals(pair, pane.reviewCameraForTest());

        pane.compareReview(null, List.of(), ReviewMarks.NONE, null, false);
        layoutAll(pane);
        assertEquals(chosen, pane.camera());
        pane.resetCamera();
        assertEquals(7.5, pane.camera().x());
        assertEquals(-72.5, pane.camera().y());
      } finally {
        pane.close();
      }
    });
  }

  /// Outlines that never come do not leave the view on its opening: the held frame is placed.
  @Test
  void aHeldFirstFrameIsPlacedWhenTheOutlinesNeverCome() throws Exception {
    var pane = new View3dPane[1];
    var framing = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(new EmptyScene(), ignored -> {});
      pane[0].siteBounds(OutlineFramingTest.SITE);
      pane[0].setSize(400, 820);
      layoutAll(pane[0]);
      pane[0].heldFrameDeadline(1);
      pane[0].siteOpening("site", false, 0, 0);
      pane[0].frameCamera(framing, -61, true);
      pane[0].siteOpening(null, false, 0, 0);
      assertFalse(pane[0].cameraFramed());
    });
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      var framed = new AtomicBoolean();
      while (!framed.get() && System.nanoTime() < deadline)
        SwingUtilities.invokeAndWait(() -> framed.set(pane[0].cameraFramed()));
      assertTrue(framed.get(), "the held frame was never placed");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(framing, pane[0].camera());
        assertFalse(pane[0].isOpeningShown());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// Outlines that come with no cells to frame end the wait at once: the held frame of the world is
  /// placed then, not at the deadline.
  @Test
  void aHeldFirstFrameIsPlacedAsOutlinesWithNoExtentCome() throws Exception {
    var framing = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(400, 820);
        layoutAll(pane);
        pane.siteOpening("site", false, 0, 0);
        pane.frameCamera(framing, -61, true);
        pane.siteOpening(null, false, 0, 0);
        assertFalse(pane.cameraFramed());
        pane.useOutlines(
            List.of(new OutlineLayer.Declaration(Path.of("marker.ae"), "marker", List.of())));
        assertTrue(pane.cameraFramed(), "the held frame waits for nothing");
        assertEquals(framing, pane.camera());
        assertFalse(pane.isOpeningShown());
      } finally {
        pane.close();
      }
    });
  }

  /// The render thread, and with it the graphics driver, starts only when the pane is shown, and
  /// never after the pane closed or graphics failed.
  @Test
  void theRenderThreadStartsOnlyForAShownLivePane() throws Exception {
    var failing = new View3dPane[1];
    var sink = new RenderThread.Sink[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var hidden = new View3dPane(new TestScene(), ignored -> {});
      try {
        hidden.setSize(420, 280);
        layoutAll(hidden);
        assertFalse(hidden.isRendering(), "a pane laid out but never shown starts no renderer");
        assertEquals(0, hidden.framesDrawn());
      } finally {
        hidden.close();
      }

      var closed = new View3dPane(new TestScene(), ignored -> {});
      closed.setSize(420, 280);
      layoutAll(closed);
      closed.close();
      closed.startForTest();
      assertFalse(closed.isRendering(), "a closed pane starts no renderer");
      assertEquals(0, closed.framesDrawn());

      failing[0] = new View3dPane(new TestScene(), ignored -> {});
      failing[0].setSize(420, 280);
      layoutAll(failing[0]);
      sink[0] = failing[0].attachFrameSinkForTest(frame -> {});
    });
    try {
      sink[0].failed(new IllegalStateException("fixture graphics failure"));
      SwingUtilities.invokeAndWait(() -> {
        var failure = failing[0].failure();
        assertNotNull(failure);
        failing[0].startForTest();
        assertFalse(failing[0].isRendering(), "a failed pane starts no second renderer");
        assertEquals(failure, failing[0].failure());
      });
    } finally {
      SwingUtilities.invokeAndWait(failing[0]::close);
    }
  }

  /// The scene can outlive the pane, so closing the pane takes back the listener it gave the scene.
  /// Other parts of the pane may still listen.
  @Test
  void closingThePaneStopsListeningToItsScene() throws Exception {
    var listeners = new CopyOnWriteArrayList<Runnable>();
    var scene =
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
          public void onChange(Runnable listener) {
            listeners.add(listener);
          }

          @Override
          public void removeChangeListener(Runnable listener) {
            listeners.remove(listener);
          }
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(scene, ignored -> {});
      assertFalse(listeners.isEmpty(), "the pane listens to its scene");
      pane.close();
      // The pane and its world slices each listen, and each takes its listener back.
      assertTrue(listeners.isEmpty(), "close takes back every listener of the pane");
    });
  }

  /// Finishing the opening ends the wait for outlines, so nothing is left to place the held frame
  /// at a deadline afterwards.
  @Test
  void finishingTheOpeningDuringAHeldWaitStopsItsDeadline() throws Exception {
    var framing = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.siteBounds(OutlineFramingTest.SITE);
        pane.setSize(400, 820);
        layoutAll(pane);
        pane.siteOpening("site", false, 0, 0);
        pane.frameCamera(framing, -61, true);
        assertTrue(pane.heldFrameDeadlinePending(), "the held frame waits for its outlines");
        pane.finishSceneOpening();
        assertFalse(pane.heldFrameDeadlinePending());
      } finally {
        pane.close();
      }
    });
  }

  /// A world that arrives after close, from a load already under way, frames nothing and starts no
  /// wait for outlines on the closed pane.
  @Test
  void aWorldArrivingAfterCloseStartsNoHeldFrameDeadline() throws Exception {
    var framing = new Camera(7.5, -61, 7.5, 2.5, 0.5, 33);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      pane.siteBounds(OutlineFramingTest.SITE);
      pane.setSize(400, 820);
      layoutAll(pane);
      pane.siteOpening("site", false, 0, 0);
      pane.close();
      pane.frameCamera(framing, -61, true);
      assertFalse(pane.heldFrameDeadlinePending(), "a closed pane waits for outlines");
    });
  }

  @Test
  void findingFramesFitCellsAndContextWithinTheUsableViewport() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        var boxes =
            List.of(
                new SliceSource.Extent(2, 0, 2, 2, 0, 2),
                new SliceSource.Extent(2, 0, 2, 3, 0, 3),
                new SliceSource.Extent(-40, -20, -30, 80, 50, 70));
        for (var size : List.of(new int[] {360, 800}, new int[] {800, 360})) {
          pane.setSize(size[0], size[1]);
          layoutAll(pane);
          for (var box : boxes) {
            pane.frameFinding(box);
            var pixels = OutlineFramingTest.projected(pane.camera(), size[0], size[1], box);
            assertNotNull(pixels);
            var usable = pane.editBounds();
            int margin = StudioTheme.px("space-8");
            assertTrue(
                pixels[0] >= usable.x + margin
                    && pixels[1] <= usable.getMaxX() - margin
                    && pixels[2] >= usable.y + margin
                    && pixels[3] <= usable.getMaxY() - margin,
                box + " is clipped: " + Arrays.toString(pixels) + " in " + usable);
            if (box.maxX() - box.minX() <= 1)
              assertTrue(pane.camera().distance() >= 6, "Tiny findings need context");
          }
        }
      } finally {
        pane.close();
      }
    });
  }

  private static void assertFilled(
      View3dPane pane, int width, int height, SliceSource.Extent box, String when) {
    assertFilled(pane, pane.camera(), width, height, box, when);
  }

  private static void assertFilled(
      View3dPane pane, Camera camera, int width, int height, SliceSource.Extent box, String when) {
    var pixels = OutlineFramingTest.projected(camera, width, height, box);
    assertNotNull(pixels, "The work is behind the camera " + when);
    assertTrue(
        pixels[0] >= 0 && pixels[1] <= width && pixels[2] >= 0 && pixels[3] <= height,
        "The work is clipped " + when + ": " + Arrays.toString(pixels));
    double fill = Math.max((pixels[1] - pixels[0]) / width, (pixels[3] - pixels[2]) / height);
    assertTrue(fill >= 0.6, "The work fills " + fill + " of the view " + when);
  }

  @Test
  void realSiteRejectsTheRecordedProfileAndEmptySlicesOpenEngineSettings() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      var runs = new ArrayList<String>();
      try {
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                runs.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        pane.setMode(ViewMode.PROFILE);
        assertEquals(ViewMode.SCENE, pane.mode());
        find(pane, JButton.class, "Show Top").doClick();
        assertEquals(ViewMode.PLAN, pane.mode());
        var engine = find(pane.slicePane(), JButton.class, "Engine settings");
        assertTrue(engine.isVisible());
        engine.doClick();
        assertEquals(List.of("engine.settings"), runs);
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void theSlowEngineLinkOpensEngineDetailsFromAllDesignViews() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      var runs = new ArrayList<String>();
      try {
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                runs.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        var unavailable = new UnavailableLanguageServer();
        var slow =
            (LanguageServer)
                Proxy.newProxyInstance(
                    LanguageServer.class.getClassLoader(),
                    new Class<?>[] {LanguageServer.class},
                    (proxy, method, args) ->
                        switch (method.getName()) {
                          case "state" -> LanguageServer.State.RELOADING;
                          case "startingSlowly" -> true;
                          default -> method.invoke(unavailable, args);
                        });
        pane.waitingForScene(true);
        pane.refreshDesign(slow, temp, List.of());
        for (var mode : List.of(ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION)) {
          pane.setMode(mode);
          var link =
              find(
                  mode == ViewMode.SCENE ? pane : pane.slicePane(),
                  JButton.class,
                  "Engine is starting slowly");
          for (Component at = link; at != pane; at = at.getParent())
            assertTrue(at.isVisible(), mode.toString());
          assertEquals("engine.details", link.getClientProperty("studio.actionId"));
          link.doClick(0);
        }
        assertEquals(List.of("engine.details", "engine.details", "engine.details"), runs);
      } finally {
        pane.close();
      }
    });
  }

  /// The first design error with a position blocks the preview, and its finding is the one opened.
  /// An error with no position cannot be opened from the preview, though Top and Side still hear
  /// that the design has findings.
  @Test
  void theFirstPositionedDesignErrorBlocksThePreview() throws Exception {
    var unpositioned = designError("site.ae", false);
    var first = designError("first.ae", true);
    var second = designError("second.ae", true);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      var opened = new ArrayList<LanguageServer.Diagnostic>();
      try {
        pane.onBlockingFinding(opened::add);
        pane.refreshDesign(checked(List.of(unpositioned, first, second)), temp, List.of());
        assertNull(pane.blockingFindingUnavailable());
        pane.openBlockingFinding();
        assertEquals(List.of(first), opened);
        assertTrue(pane.slicePane().heardFindings());

        pane.refreshDesign(checked(List.of(unpositioned)), temp, List.of());
        assertNotNull(pane.blockingFindingUnavailable());
        assertTrue(pane.slicePane().heardFindings());
        pane.openBlockingFinding();
        assertEquals(List.of(first), opened);
      } finally {
        pane.close();
      }
    });
  }

  /// The declaration reader answers on the event thread after the engine replies. A reply that
  /// comes after the pane closed draws no outline; one before it does.
  @Test
  void aDeclarationReadAnsweringAfterCloseDrawsNoOutline() throws Exception {
    for (boolean closeFirst : List.of(false, true)) {
      var members = new CompletableFuture<Object>();
      var pane = new View3dPane[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        pane[0] = new View3dPane(new EmptyScene(), ignored -> {});
        pane[0].refreshDesign(declaring(members), temp, List.of(Path.of("design.ae")));
        if (closeFirst) pane[0].close();
      });
      try {
        members.complete(membersReply());
        SwingUtilities.invokeAndWait(() -> {});
        SwingUtilities.invokeAndWait(() -> {
          if (closeFirst) assertNull(pane[0].outlinesExtent(), "a closed pane drew an outline");
          else assertNotNull(pane[0].outlinesExtent(), "the reply should draw the outline");
        });
      } finally {
        SwingUtilities.invokeAndWait(pane[0]::close);
      }
    }
  }

  private static LanguageServer.Diagnostic designError(String file, boolean positioned) {
    return new LanguageServer.Diagnostic(
        file,
        2,
        0,
        5,
        1,
        "AE2002",
        "platform",
        "not_accepted",
        "Wrong.",
        null,
        "",
        "",
        null,
        positioned,
        null,
        null);
  }

  private static LanguageServer checked(List<LanguageServer.Diagnostic> findings) {
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "diagnostics" -> findings;
                  case "completedDesignCheck" ->
                      Optional.of(new LanguageServer.DesignCheck(1, true));
                  default -> method.invoke(unavailable, args);
                });
  }

  private static final String DECLARED_SNAPSHOT = "c".repeat(64);

  static LanguageServer declaring(CompletableFuture<Object> members) {
    var elements =
        List.of(
            new LanguageServer.Element(
                "platform",
                "volume",
                "example",
                "design.ae",
                3,
                5,
                new LanguageServer.Box(4, -61, 4, 10, -58, 10)));
    var versions = Map.of("design.ae", 1);
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "completedDesignCheck" ->
                      Optional.of(new LanguageServer.DesignCheck(1, true));
                  case "elements", "shownElements" -> elements;
                  case "elementVersions", "fileVersions" -> versions;
                  case "elementsSnapshot" -> Optional.of(DECLARED_SNAPSHOT);
                  case "request", "backgroundRequest" ->
                      "ae/workspace/members".equals(args[0])
                          ? members
                          : CompletableFuture.failedFuture(
                              new UnsupportedOperationException((String) args[0]));
                  default -> method.invoke(unavailable, args);
                });
  }

  static Map<String, Object> membersReply() {
    var member = new HashMap<String, Object>();
    member.put("name", "region");
    member.put("type", "BOX");
    member.put("presence", "required");
    member.put("words", null);
    member.put("fields", null);
    member.put(
        "range",
        Map.of(
            "start", Map.of("line", 4L, "character", 11L),
            "end", Map.of("line", 4L, "character", 54L)));
    member.put(
        "value",
        new MemberValue.BoxValue(new Span(new Point(4, -61, 4), new Point(10, -58, 10))).toJson());
    return Map.of(
        "compile",
        1L,
        "snapshot",
        DECLARED_SNAPSHOT,
        "stale",
        false,
        "versions",
        Map.of("design.ae", 1L),
        "element",
        Map.of("name", "platform", "kind", "volume", "component", "example"),
        "members",
        List.of(member));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void narrowPreviewShowsOnlyTheCompleteActiveModeLabel(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var pane = new View3dPane(new EmptyScene(), ignored -> {});
      try {
        pane.setSize(120, 320);
        pane.setMode(ViewMode.ELEVATION);
        layoutAll(pane);
        var active = find(pane, JToggleButton.class, "Side");
        var other = find(pane, JToggleButton.class, "Top");
        assertTrue(active.isVisible());
        assertTrue(active.getWidth() >= active.getPreferredSize().width);
        assertFalse(other.isVisible());
        pane.setSize(640, 320);
        layoutAll(pane);
        assertTrue(other.isVisible());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void compactModeBarAndArchiveBannerStayInsideTheDefaultPreviewWidth(Theme theme)
      throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(new EmptyScene(), text -> {});
      pane[0].showEmpty("Loading the world…", "Engine compiling. Waiting for world tiles.");
      pane[0].waitingForScene(true);
      pane[0].assetHint(true, () -> {}, () -> {});
      pane[0].setSize(415, 480);
      layoutAll(pane[0]);
      var bar =
          (Container) ((BorderLayout) pane[0].getLayout()).getLayoutComponent(BorderLayout.NORTH);
      var modes = find(bar, Tabs.Strip.class, "Preview modes");
      assertNotNull(modes);
      var buttons =
          Arrays.stream(modes.getComponents())
              .filter(JToggleButton.class::isInstance)
              .map(JToggleButton.class::cast)
              .toList();
      assertEquals(
          List.of("3D", "Top", "Side", "Render"),
          buttons.stream().map(JToggleButton::getText).toList());
      assertTrue(buttons.getFirst().isSelected());
      assertTabsShareOneRow(modes, buttons);
      pane[0].setMode(ViewMode.PROFILE);
      assertTrue(buttons.stream().noneMatch(JToggleButton::isSelected));
      pane[0].setMode(ViewMode.SCENE);
      var archive = find(pane[0], JButton.class, "Choose asset archive…");
      var label = find(pane[0], JLabel.class, "Untextured preview");
      assertNotNull(archive);
      assertNotNull(label);
      assertTrue(archive.getParent().isVisible());
      var bounds =
          SwingUtilities.convertRectangle(archive.getParent(), archive.getBounds(), pane[0]);
      assertTrue(bounds.y + bounds.height <= pane[0].getHeight());
      assertTrue(bounds.x + bounds.width <= pane[0].getWidth());
      assertTrue(label.getWidth() >= label.getPreferredSize().width);
    });
    try {
      write(paint(pane[0]), "view3d-compact-loading-" + theme.name().toLowerCase(Locale.ROOT));
      SwingUtilities.invokeAndWait(() -> {
        var archive = find(pane[0], JButton.class, "Choose asset archive…");
        pane[0].assetHint(false, () -> {}, () -> {});
        assertFalse(archive.isVisible(), "The archive action hides with the banner");
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void assertTabsShareOneRow(Container modes, List<JToggleButton> buttons) {
    int previousRight = 0;
    for (var button : buttons) {
      assertTrue(button.getWidth() >= button.getPreferredSize().width, button.getText());
      assertTrue(button.getX() >= previousRight);
      assertEquals(button.getText(), button.getAccessibleContext().getAccessibleName());
      assertTrue(button.getX() + button.getWidth() <= modes.getWidth());
      assertTrue(button.getY() >= 0 && button.getY() + button.getHeight() <= modes.getHeight());
      previousRight = button.getX() + button.getWidth();
    }
  }

  @Test
  void aDockedReadoutKeepsThePickAccountAheadOfStandingNotesAndCameraNumbers() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new EmptyScene(), text -> {});
      try {
        var pick = "Conflict at 10310, 70, 5180. Selected road, also claimed by wall, yard.";
        pane.setSize(420, 350);
        pane.pickNote(pick);
        var label = find(pane, JLabel.class, pick);
        assertNotNull(label, "publish the pick even before the dock measures its children");
        pane.layerNote("453 written, 140 cleared.");
        layoutAll(pane);
        assertTrue(label.getText().startsWith(pick), label.getText());
        assertTrue(label.getPreferredSize().width <= label.getWidth());
        pane.pickNote("");
        layoutAll(pane);
        assertEquals("453 written, 140 cleared.", label.getText());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void checkedSceneShowsAxisReadoutAndDistanceInEachTheme(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(new TestScene(), new Camera(16.5, 2.5, 6.5, 2.6, 0.7, 26));
    });
    try {
      awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        pane[0].setSize(460, 480);
        layoutAll(pane[0]);
        assertEquals("3D X 16.5 Y 2.5 Z 6.5   Distance 26", pane[0].readoutText());
        assertFalse(named(pane[0], "previewOlderBar").isVisible());
        String note =
            "Checking designs, world tiles and the selected plan. ".repeat(3).stripTrailing();
        pane[0].notice(note);
        pane[0].assetHint(true, () -> {}, () -> {});
        layoutAll(pane[0]);
        var status = find(pane[0], JLabel.class, "Details");
        var archive = find(pane[0], JButton.class, "Choose asset archive…");
        var banner = find(pane[0], JLabel.class, "Untextured preview");
        var distance = find(pane[0], JLabel.class, "Distance 26");
        var coordinates = find(pane[0], JLabel.class, "3D");
        int edge = PaneContent.inset();
        assertEquals(edge, SwingUtilities.convertPoint(banner, 0, 0, pane[0]).x);
        assertEquals(edge, SwingUtilities.convertPoint(coordinates, 0, 0, pane[0]).x);
        assertTrue(
            SwingUtilities.convertPoint(archive, archive.getWidth(), 0, pane[0]).x
                < pane[0].getWidth() - edge);
        assertEquals(
            pane[0].getWidth() - edge,
            SwingUtilities.convertPoint(distance, distance.getWidth(), 0, pane[0]).x);
        assertTrue(status.getWidth() >= status.getPreferredSize().width);
        int textWidth = status.getFontMetrics(status.getFont()).stringWidth(status.getText());
        assertTrue(
            SwingUtilities.convertPoint(status, textWidth, 0, pane[0]).x
                < SwingUtilities.convertPoint(distance, 0, 0, pane[0]).x,
            "The visible status text remains separate from the camera distance");
        assertTrue(status.getToolTipText().contains(note));
      });
      write(paint(pane[0]), "preview-checked-design-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @Test
  void loadingRemainsOverNonemptyFramesUntilWorldTilesArrive() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
      pane[0].showEmpty("Loading the world…", "Engine compiling. Waiting for world tiles.");
      pane[0].waitingForScene(true);
    });
    try {
      awaitFrame(pane[0]);
      paint(pane[0]);
      assertTrue(pane[0].showsEmptyState());
      SwingUtilities.invokeAndWait(() -> pane[0].waitingForScene(false));
      assertFalse(pane[0].showsEmptyState());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @Test
  void recompilingKeepsThePaintedWorldWhenTheRendererDeliversAnEmptyFrame() throws Exception {
    var source = new ChangingScene();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(source);
    });
    try {
      awaitFrame(pane[0]);
      var before = paint(pane[0]);
      long drawn = pane[0].framesDrawn();
      SwingUtilities.invokeAndWait(() -> {
        pane[0].updating(true);
        assertTrue(find(pane[0], JLabel.class, "Updating").isVisible());
        source.meshes = List.of();
        source.listener.run();
      });
      awaitFrames(pane[0], drawn + 1);
      var held = paint(pane[0]);
      // Compare the canvas, not the live badge or readout.
      for (int y = 100; y < 400; y += 5)
        for (int x = 50; x < 750; x += 5) assertEquals(before.getRGB(x, y), held.getRGB(x, y));
      assertFalse(pane[0].showsEmptyState());
      SwingUtilities.invokeAndWait(() -> pane[0].updating(false));
      paint(pane[0]);
      assertTrue(pane[0].showsEmptyState());
      assertFalse(find(pane[0], JLabel.class, "Updating").isVisible());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @Test
  void sceneMeshesUseDirectLittleEndianQuadBuffersAndSupplyBounds() {
    var scene = new TestScene();
    assertFalse(scene.meshes().isEmpty());
    for (var mesh : scene.meshes()) {
      assertTrue(mesh.vertices().isDirect());
      assertEquals(ByteOrder.LITTLE_ENDIAN, mesh.vertices().order());
      assertEquals(mesh.quadCount() * 4 * TileMesh.VERTEX_BYTES, mesh.vertices().remaining());
      assertTrue(mesh.bounds().maxY() > mesh.bounds().minY());
    }
    assertEquals(32 * 32 * 4, scene.atlas().rgba().remaining());
  }

  @Test
  void meshRejectsABufferThatIsTooSmallOrNotDirect() {
    var bounds = new Bounds(0, 0, 0, 1);
    Assertions.assertThrows(
        IllegalArgumentException.class,
        () -> new TileMesh("k", 0, ByteBuffer.allocate(64), 1, bounds));
    Assertions.assertThrows(
        IllegalArgumentException.class,
        () -> new TileMesh("k", 0, ByteBuffer.allocateDirect(63), 1, bounds));
  }

  @Test
  void coordinateNavigationBacksOutOfCellScaleAndLooksDownAtTheDestination() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        pane.moveTo(new Camera(0, 0, 0, 1, -0.2, 2));
        pane.goTo(new Coordinates(800, 70.0, 800));
        assertEquals(800, pane.camera().x());
        assertEquals(70, pane.camera().y());
        assertEquals(800, pane.camera().z());
        assertEquals(24, pane.camera().distance());
        assertTrue(pane.camera().eye()[1] >= 82 - 1e-9);
        pane.moveTo(new Camera(0, 0, 0, 1, 0.8, 500));
        pane.goTo(new Coordinates(800, 70.0, 800));
        assertEquals(500, pane.camera().distance(), "navigation preserves a wider framing");
        assertEquals(0.8, pane.camera().pitch());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void initialFramingBecomesResetHomeWithoutOverridingRestoredOrUserCamera() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = new View3dPane(new TestScene(), text -> {});
      assertFalse(pane.cameraFramed());
      try {
        var framed = new Camera(400, 75, 500, 1, 0.6, 200);
        assertTrue(pane.frameCamera(framed));
        assertTrue(pane.cameraFramed());
        assertFalse(pane.cameraMoved());
        pane.panSteps(1, 0);
        pane.resetCamera();
        assertEquals(framed, pane.camera());
        var restored = new Camera(800, 90, 900, 2, 0.4, 100);
        pane.moveTo(restored);
        var newFrame = new Camera(100, 70, 200, 1, 0.5, 300);
        assertFalse(pane.frameCamera(newFrame));
        assertEquals(restored, pane.camera());
        pane.resetCamera();
        assertEquals(newFrame, pane.camera());
        assertFalse(pane.cameraMoved());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void resetBeforeTerrainArrivesTakesTheFrameWhenItBecomesAvailable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        pane.moveTo(new Camera(800.9, 68, 800.4, 1, 0.5, 19));
        pane.resetCamera();
        assertFalse(pane.cameraMoved());
        var framed = new Camera(820, 75, 830, 1, 0.6, 200);
        assertTrue(pane.frameCamera(framed));
        assertEquals(framed, pane.camera());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void provisionalHomeDoesNotPinTheDefaultCameraButResetCanUseIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        var framed = new Camera(820, 75, 830, 2, 0.6, 200);
        pane.frameCameraHome(framed);
        assertEquals(Camera.initial(), pane.camera());
        assertFalse(pane.cameraFramed());
        assertFalse(pane.cameraMoved());
        pane.resetCamera();
        assertEquals(framed, pane.camera());
        assertTrue(pane.cameraFramed());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void previewSourceStateKeepsOneLineAndDisclosesTheFullReason() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        var reason = "Inspection refused because the plan exceeds the cell limit.";
        pane.showPlanCells(List.of());
        pane.showPlanState("Plan p-12345678", reason, View3dPane.SliceNotice.DETAILS);
        pane.setMode(ViewMode.PLAN);
        var state = find(pane, JLabel.class, "Plan p-12345678");
        assertNotNull(state);
        assertEquals(reason, state.getAccessibleContext().getAccessibleDescription());
        assertTrue(state.getToolTipText().contains(reason));
        assertTrue(find(pane, JButton.class, "Preview details").isFocusable());
        assertNull(SwingUtilities.getAncestorOfClass(JScrollPane.class, state));
        pane.setMode(ViewMode.ELEVATION);
        assertEquals("Plan p-12345678", state.getText());
        var actions = new ArrayList<String>();
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                actions.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        pane.showPlanState(
            "p-12345678 · Design changed", reason, View3dPane.SliceNotice.PLAN_AGAIN);
        find(pane, JButton.class, "Create plan…").doClick();
        assertEquals(List.of("plan.again"), actions);
        pane.clearPlanCells();
        assertEquals("", state.getText());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void untexturedMissingModelsUseTheNeutralThemeToken(Theme theme) throws Exception {
    var atlas = new AtlasBuilder(AtlasBuilder.NO_ARCHIVE, Optional.empty());
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                "world",
                null,
                0,
                0,
                0,
                List.of(),
                List.of(TestTiles.flat(0, 0, -1, 0xff00ff, 0, 0, 0, 16 * 64))));
    var mesh = MeshBuilder.build("world", tile, atlas).mesh();
    var source =
        new SceneSource() {
          @Override
          public TextureAtlas atlas() {
            return atlas.atlas();
          }

          @Override
          public List<TileMesh> meshes() {
            return List.of(mesh);
          }

          @Override
          public void onChange(Runnable listener) {}
        };
    var pane = new View3dPane[1];
    var neutral = new int[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      neutral[0] = StudioTheme.color("text-muted").getRGB() & 0xffffff;
      pane[0] = sized(source, new Camera(8, 0, 8, 0, 1, 30));
    });
    try {
      awaitFrame(pane[0]);
      var image = paint(pane[0]);
      int neutralPixels = 0;
      int magentaPixels = 0;
      for (int y = image.getHeight() / 3; y < image.getHeight() * 2 / 3; y++) {
        for (int x = image.getWidth() / 3; x < image.getWidth() * 2 / 3; x++) {
          int rgb = image.getRGB(x, y) & 0xffffff;
          if (rgb == neutral[0]) neutralPixels++;
          if (rgb == 0xff00ff) magentaPixels++;
        }
      }
      assertTrue(neutralPixels > 100, "untextured geometry uses the neutral token");
      assertEquals(0, magentaPixels);
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsTheTestSceneInEachTheme(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      // The empty state goes in an event posted after the frame is there.
      SwingTestSignals.awaitState(() -> !pane[0].showsEmptyState(), "the empty state to go");
      var image = paint(pane[0]);
      write(image, "view3d-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(distinctColors(image) > 40, "the scene has more than a flat color in it");
      assertFalse(pane[0].showsEmptyState());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
    assertFalse(pane[0].isRendering(), "closing the pane ends its render thread");
  }

  /// The demo's recorded world, framed on the demo design, in each theme. The scene is flat gray
  /// here whatever archive the machine has, so the pictures do not depend on it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsTheRecordedDemoWorldInEachTheme(Theme theme) throws Exception {
    var site = Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");
    var serve = new RecordedServe(DemoScene.recordings(site));
    var scene =
        new RecordedScene(
            new SceneClient(serve), serve.siteRoot(), DemoScene.requests(), Optional.empty());
    scene.loaded().get(60, TimeUnit.SECONDS);
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(scene, DemoScene.home());
    });
    try {
      awaitFrame(pane[0]);
      // The empty state goes in an event posted after the frame is there.
      SwingTestSignals.awaitState(() -> !pane[0].showsEmptyState(), "the empty state to go");
      var image = paint(pane[0]);
      write(image, "view3d-demo-" + theme.name().toLowerCase(Locale.ROOT));
      assertTrue(distinctColors(image) > 40, "the terrain has more than a flat color in it");
      assertFalse(pane[0].showsEmptyState());
      assertEquals(DemoScene.home(), pane[0].camera());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void emptyPreviewModesFitInEveryTheme(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(new EmptyScene());
    });
    try {
      awaitFrame(pane[0]);
      var image = paint(pane[0]);
      write(image, "view3d-empty-" + theme.id());
      assertTrue(pane[0].showsEmptyState());
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.RENDER)) {
        SwingUtilities.invokeAndWait(() -> {
          pane[0].setSize(300, 440);
          pane[0].setMode(mode);
          layoutAll(pane[0]);
          if (mode != ViewMode.RENDER) {
            var empty = find(pane[0], JLabel.class, "No cells to show yet");
            assertNotNull(empty);
            assertTrue(empty.getWidth() >= empty.getPreferredSize().width);
          }
        });
        write(
            paint(pane[0]),
            "preview-empty-" + mode.name().toLowerCase(Locale.ROOT) + "-" + theme.id());
      }
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// The workspace's counts can be a report behind the pane's own check. Counts that still name
  /// only a finding about the finished plan must not unsay a finding that refuses a solve.
  @Test
  void aBlockingFindingOutranksCountsThatNameOnlyThePlans() throws Exception {
    var plan =
        new LanguageServer.Diagnostic("yard.ae", 0, 0, 1, 1, "AE5004", null, "cause", "Refused.");
    var counts = DesignState.of(new UnavailableLanguageServer(), List.of(plan));
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new EmptyScene());
      pane[0].setMode(ViewMode.PLAN);
      pane[0].designCheck(LanguageServer.State.READY, true, false);
      pane[0].designFacts(counts);
      layoutAll(pane[0]);
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var sentence =
            find(pane[0].slicePane(), JLabel.class, "A finding blocks the design preview.");
        assertNotNull(sentence);
        assertTrue(shows(sentence, pane[0]));
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// The empty view only names drawing tools if the site supplies them.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEmptyTopOrSideNamesDrawingToolsOnlyWhenTheSiteHasThem(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var runs = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(new EmptyScene());
      pane[0].attachActions(
          new ActionContext() {
            public void run(String id) {
              runs.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
      pane[0].designCheck(LanguageServer.State.READY, false, false);
    });
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        SwingUtilities.invokeAndWait(() -> {
          pane[0].setSize(300, 440);
          pane[0].setMode(mode);
          pane[0].designFacts(DesignState.Facts.empty());
          layoutAll(pane[0]);
          var slices = pane[0].slicePane();
          var sentence =
              find(slices, JLabel.class, "Add an element to a design file to see its cells.");
          assertNotNull(sentence, "a site with no tools is told to write an element");
          assertTrue(shows(sentence, pane[0]));
          assertTrue(
              sentence.getWidth() >= sentence.getPreferredSize().width,
              "the sentence is not cut short in a narrow preview");
          assertNull(find(slices, JLabel.class, "Draw with the tools on the left."));
          var step = find(slices, JButton.class, "New design file…");
          assertNotNull(step, "the next step has its button beside the sentence");
          assertTrue(shows(step, pane[0]));
          assertEquals("file.new-design", step.getClientProperty("studio.actionId"));
          runs.clear();
          step.doClick(0);
          assertEquals(List.of("file.new-design"), runs);
        });
        write(
            paint(pane[0]),
            "preview-empty-" + mode.name().toLowerCase(Locale.ROOT) + "-no-tools-" + theme.id());
        SwingUtilities.invokeAndWait(() -> {
          pane[0].designFacts(DesignState.Facts.empty().withDrawingTools(true));
          layoutAll(pane[0]);
          var slices = pane[0].slicePane();
          var sentence = find(slices, JLabel.class, "Draw with the tools on the left.");
          assertNotNull(sentence, "a site with drawing tools is told to draw");
          assertTrue(shows(sentence, pane[0]));
          var step = find(slices, JButton.class, "New design file…");
          assertTrue(
              step == null || !shows(step, pane[0]),
              "drawing is the next step, so no other button stands beside it");
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// Whether a component and every container up to `root` is visible.
  private static boolean shows(Component component, Component root) {
    for (Component at = component; at != null && at != root; at = at.getParent())
      if (!at.isVisible()) return false;
    return true;
  }

  /// Scroll keeps the ground point under the pointer and stops the camera short of that point.
  @Test
  void scrollZoomsTowardTheGroundUnderThePointerAndStopsShortOfIt() throws Exception {
    double top = 65;
    var terrain =
        PickMeshes.tile(
            "zoom-ground",
            0,
            0,
            List.of(
                new PickMeshes.Box(
                    -256 * 64, 64 * 64, -256 * 64, 256 * 64, 65 * 64, 256 * 64, 0x556655)));
    var camera = new Camera(20, 40, 20, Math.toRadians(145), Math.toRadians(35), 230);
    var opened = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(
        () -> opened.set(sized(PickMeshes.scene(List.of(terrain)), camera)));
    var pane = opened.get();
    try {
      awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        pane.pointerCells(ray ->
            cancelled -> {
              double t = (top - ray.origin()[1]) / ray.direction()[1];
              if (!(t > 0)) return Optional.empty();
              long x = (long) Math.floor(ray.origin()[0] + ray.direction()[0] * t);
              long z = (long) Math.floor(ray.origin()[2] + ray.direction()[2] * t);
              return Optional.of(new View3dPane.Pointed(new Point(x, 64, z), null));
            });
        int px = 560;
        int py = 380;
        assertTrue(pane.editBounds().contains(px, py), pane.editBounds().toString());
        pane.dispatchEvent(
            new MouseEvent(
                pane, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, px, py, 0, false, 0));
        pane.restPointerForTest();
        double ndcX = 2 * (px + 0.5) / pane.getWidth() - 1;
        double ndcY = 1 - 2 * (py + 0.5) / pane.getHeight();
        double aspect = (double) pane.getWidth() / pane.getHeight();
        double[] ground = groundUnder(pane.camera(), ndcX, ndcY, aspect, top);
        double before = pane.camera().distance();
        for (int notch = 0; notch < 300; notch++) {
          pane.dispatchEvent(
              new MouseWheelEvent(
                  pane,
                  MouseEvent.MOUSE_WHEEL,
                  System.currentTimeMillis(),
                  0,
                  px,
                  py,
                  px,
                  py,
                  0,
                  false,
                  MouseWheelEvent.WHEEL_UNIT_SCROLL,
                  1,
                  -1,
                  -1.0));
          var zoomed = pane.camera();
          assertTrue(zoomed.eye()[1] > top, "the camera stays above the ground: " + zoomed);
          double[] under = groundUnder(zoomed, ndcX, ndcY, aspect, top);
          for (int i = 0; i < 3; i++)
            assertEquals(ground[i], under[i], 1e-6, "the ground stays under the pointer");
        }
        assertTrue(pane.camera().distance() < before);
        assertEquals(Camera.MIN_DISTANCE, pane.camera().distance(), 1e-9);
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// Where the ray through a spot of the view meets the plane y = `top`.
  private static double[] groundUnder(
      Camera camera, double ndcX, double ndcY, double aspect, double top) {
    var ray = camera.rayThrough(ndcX, ndcY, aspect);
    double t = (top - ray.origin()[1]) / ray.direction()[1];
    double[] point = new double[3];
    for (int i = 0; i < 3; i++) point[i] = ray.origin()[i] + ray.direction()[i] * t;
    return point;
  }

  /// Show the orbit and zoom hint until the builder uses either gesture.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void the3dViewSaysHowToOrbitAndZoomUntilTheBuilderHasDoneEither(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    var used = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = sized(new TestScene());
      pane[0].cameraHint(() -> used.get() == 0, used::incrementAndGet);
    });
    try {
      awaitFrame(pane[0]);
      paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        layoutAll(pane[0]);
        var hint = hint(pane[0]);
        assertTrue(shows(hint, pane[0]), "a drawn 3D scene shows the hint");
        assertEquals(ViewControls.sceneHint(), hint.getText());
        var canvas = hint.getParent();
        assertTrue(
            new Rectangle(canvas.getSize()).contains(hint.getBounds()),
            hint.getBounds() + " in " + canvas.getSize());
        assertFalse(hint.isFocusable(), "the hint takes no key from the view");
        assertFalse(hint.contains(1, 1), "and no click or drag: the pointer goes through it");
      });
      write(paint(pane[0]), "view3d-camera-hint-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        checkCameraHintAtShortAndNarrowSizes(pane[0]);
      });
      write(paint(pane[0]), "view3d-camera-hint-narrow-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        // Panning is what a drag already does, so it teaches nothing and the hint stays.
        pane[0].pan(30, 10);
        pane[0].panSteps(1, 0);
        assertTrue(shows(hint(pane[0]), pane[0]));
        assertEquals(0, used.get());
        // Top and Side have their own controls, and the hint is the 3D view's.
        pane[0].setMode(ViewMode.PLAN);
        assertFalse(hint(pane[0]).isVisible());
        pane[0].setMode(ViewMode.SCENE);
        assertTrue(hint(pane[0]).isVisible());

        pane[0].orbit(0.2, 0);
        assertFalse(hint(pane[0]).isVisible(), "an orbit ends the hint");
        assertEquals(1, used.get());
        pane[0].zoom(1.1);
        pane[0].orbitSteps(1, 0);
        assertEquals(1, used.get(), "it is told once");
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// The one-time orbit hint is gone for good once dismissed, but the walk hint shows on every
  /// entry to walking, since walking is a different set of controls.
  @Test
  void theWalkHintShowsOnEachEntryToWalkingAfterTheOrbitHintWasDismissed() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
      pane[0].cameraHint(() -> false, () -> {});
    });
    try {
      awaitFrame(pane[0]);
      paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        layoutAll(pane[0]);
        assertFalse(hint(pane[0]).isVisible(), "the dismissed orbit hint stays away");
        for (int visit = 0; visit < 2; visit++) {
          pane[0].walkFromHere();
          assertTrue(pane[0].isWalking());
          assertTrue(shows(hint(pane[0]), pane[0]), "walk visit " + visit);
          assertEquals(ViewControls.walkHint(), hint(pane[0]).getText());
          pane[0].orbit(0.1, 0);
          assertTrue(shows(hint(pane[0]), pane[0]), "a look does not dismiss the walk hint");
          pane[0].leaveWalk();
          assertFalse(hint(pane[0]).isVisible(), "the orbit hint does not come back");
          assertEquals(ViewControls.sceneHint(), hint(pane[0]).getText());
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void checkCameraHintAtShortAndNarrowSizes(View3dPane pane) {
    var hint = hint(pane);
    var narrow = new Dimension(250, 440);
    pane.setSize(narrow);
    layoutAll(pane);
    int line = hint.getFontMetrics(hint.getFont()).getHeight();
    // A narrow canvas takes a shorter form of the hint on one line, not a wrapped pill.
    assertTrue(hint.getHeight() < 2 * line, "it keeps to one line: " + hint.getBounds());
    assertNotEquals(ViewControls.sceneHint(), hint.getText());
    assertCameraHintFits(pane);
    int chrome = pane.getHeight() - pane.editBounds().height;
    pane.setSize(narrow.width, chrome + line);
    layoutAll(pane);
    assertTrue(hint.getBounds().isEmpty(), "a short canvas has no place for a complete hint");
    pane.setSize(narrow);
    layoutAll(pane);
    assertCameraHintFits(pane);
  }

  private static void assertCameraHintFits(View3dPane pane) {
    var hint = hint(pane);
    var box = SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), pane);
    assertTrue(pane.editBounds().contains(box), box + " in " + pane.editBounds());
    assertEquals(new Rectangle(hint.getSize()), hint.getVisibleRect());
    assertEquals(hint.getPreferredSize().height, hint.getHeight());
  }

  @Test
  void aZoomOrAKeyOrbitEndsTheHintAndAnEmptyOrUnaskedViewNeverShowsIt() throws Exception {
    for (String move : List.of("zoom", "zoom-in", "orbit-key")) {
      var pane = new View3dPane[1];
      var used = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        pane[0] = sized(new TestScene());
        pane[0].cameraHint(() -> used.get() == 0, used::incrementAndGet);
      });
      try {
        awaitFrame(pane[0]);
        paint(pane[0]);
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(hint(pane[0]).isVisible(), move);
          switch (move) {
            case "zoom" -> pane[0].zoom(1.1);
            case "zoom-in" -> pane[0].zoomIn();
            default -> pane[0].orbitSteps(1, 0);
          }
          assertFalse(hint(pane[0]).isVisible(), move);
          assertEquals(1, used.get(), move);
        });
      } finally {
        SwingUtilities.invokeAndWait(pane[0]::close);
      }
    }
    var pane = new View3dPane[2];
    SwingUtilities.invokeAndWait(() -> {
      pane[0] = sized(new EmptyScene());
      pane[0].cameraHint(() -> true, () -> {});
      // A pane nobody asked, as in a window with no preferences to remember the answer in.
      pane[1] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      awaitFrame(pane[1]);
      paint(pane[0]);
      paint(pane[1]);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(hint(pane[0]).isVisible(), "an empty view has nothing to turn");
        assertFalse(hint(pane[1]).isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
      SwingUtilities.invokeAndWait(pane[1]::close);
    }
  }

  /// A view with tiles left out says so in the row under the picture, and stays a drawn view whose
  /// camera the builder may not know how to turn. The hint is over the picture, so the two show
  /// together and neither covers the other.
  @Test
  void aNoteThatTilesAreLeftOutAndTheCameraHintDoNotCoverEachOther() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
      pane[0].cameraHint(() -> true, () -> {});
    });
    try {
      awaitFrame(pane[0]);
      paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        pane[0].showPreviewProblem(
            "left-out",
            new TileStreamer.PreviewProgress(
                "Part of this view is not drawn", 0, 0, "3 of 9 tiles", null, null));
        pane[0].validate();
        layoutAll(pane[0]);
        var hint = hint(pane[0]);
        var note = text(pane[0], "previewLoadingText");
        assertTrue(shows(hint, pane[0]), "the view is still one to turn");
        assertTrue(shows(note, pane[0]), "and the note is said");
        var hintAt = SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), pane[0]);
        var noteAt = SwingUtilities.convertRectangle(note.getParent(), note.getBounds(), pane[0]);
        assertFalse(hintAt.isEmpty(), hintAt.toString());
        assertFalse(noteAt.isEmpty(), noteAt.toString());
        assertFalse(hintAt.intersects(noteAt), hintAt + " over " + noteAt);
        assertTrue(hintAt.y + hintAt.height <= noteAt.y, "the hint is above the note's row");
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static Component text(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = text(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static JTextArea hint(Component component) {
    if (component instanceof JTextArea area && "previewCameraHint".equals(area.getName()))
      return area;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = hint(child);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void drawsOnlyWhenSomethingChangesAndEndsWithThePane() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      long drawn = pane[0].framesDrawn();
      long turns = assertStill(pane[0], "a still view draws nothing");

      SwingUtilities.invokeAndWait(() -> pane[0].orbitSteps(1, 0));
      long afterTurns = assertStill(pane[0], "it goes still again after the move");
      assertTrue(afterTurns > turns, "the move was drawn");
      assertTrue(pane[0].framesDrawn() > drawn, "the move's frame arrived");
      long afterMove = pane[0].framesDrawn();

      SwingUtilities.invokeAndWait(() -> pane[0].stepCut(2));
      awaitFrames(pane[0], afterMove + 1);
      assertEquals(
          CutRegion.above((int) Math.floor(pane[0].camera().y()) + 2), pane[0].cutRegion());
      SwingUtilities.invokeAndWait(() -> pane[0].cutAbove(null));
      assertNull(pane[0].cutRegion());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
    assertFalse(pane[0].isRendering());
  }

  @Test
  void aSourceChangeRedrawsAndTwoPanesGetTheirOwnContext() throws Exception {
    var source = new ChangingScene();
    var first = new View3dPane[1];
    var second = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      first[0] = sized(source);
      second[0] = sized(new TestScene());
    });
    try {
      awaitFrame(first[0]);
      awaitFrame(second[0]);
      long drawn = first[0].framesDrawn();
      source.change();
      awaitFrames(first[0], drawn + 1);
      assertTrue(first[0].isRendering() && second[0].isRendering());
    } finally {
      SwingUtilities.invokeAndWait(first[0]::close);
      assertTrue(second[0].isRendering(), "closing one pane leaves the other's context alone");
      SwingUtilities.invokeAndWait(second[0]::close);
    }
    assertFalse(first[0].isRendering());
    assertFalse(second[0].isRendering());
  }

  @Test
  void acceptedScenePickDoesNotChangeWorkspaceSelection() throws Exception {
    var pane = openReferencePane();
    try {
      awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        var selection = new AtomicReference<>("existing");
        var picked = new AtomicReference<String>();
        var cancelled = new AtomicInteger();
        var cell = new DesignLayer.Picked(1, 2, 3, List.of("blocked", "grade"), null, false, false);
        pane.onScenePick((ray, keepSelection) -> selection.set("changed"));
        pane.elementPickSource(() -> List.of("blocked", "grade"), ray -> Optional.of(cell));

        var registration =
            pane.pickElement(
                "Pick a landform.",
                name -> name.equals("grade"),
                picked::set,
                cancelled::incrementAndGet);
        moveToPickTarget(pane);
        var target = find(pane, JLabel.class, "Current element");
        assertTrue(target.isVisible());
        assertEquals(
            "Current element grade", target.getAccessibleContext().getAccessibleDescription());
        for (int event : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED))
          pane.dispatchEvent(
              new MouseEvent(pane, event, 0, 0, 400, 260, 1, false, MouseEvent.BUTTON1));

        assertEquals("grade", picked.get());
        assertEquals("existing", selection.get());
        assertEquals(0, cancelled.get());
        registration.close();
        assertEquals(0, cancelled.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void arrowKeysCycleAcceptedSceneElementsAndEnterPicks() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = referencePane();
      try {
        var selection = new AtomicReference<>("existing");
        var picked = new AtomicReference<String>();
        var cell = new DesignLayer.Picked(1, 2, 3, List.of("bank"), null, false, false);
        pane.onScenePick((ray, keepSelection) -> selection.set("changed"));
        pane.elementPickSource(() -> List.of("blocked", "grade", "bank"), ray -> Optional.of(cell));

        pane.pickElement(
            "Pick a landform.", name -> !name.equals("blocked"), picked::set, () -> {});
        firePickKey(pane, "DOWN");
        firePickKey(pane, "DOWN");
        firePickKey(pane, "ENTER");

        assertEquals("bank", picked.get());
        assertEquals("existing", selection.get());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void escapeAndClosingRegistrationCancelPickWithoutChangingSelection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = referencePane();
      try {
        var selection = new AtomicReference<>("existing");
        var picked = new AtomicReference<String>();
        var cancelled = new AtomicInteger();
        pane.onScenePick((ray, keepSelection) -> selection.set("changed"));
        pane.elementPickSource(List::of, ray -> Optional.empty());

        pane.pickElement("Pick a landform.", name -> true, picked::set, cancelled::incrementAndGet);
        firePickKey(pane, "ESCAPE");
        assertEquals(1, cancelled.get());
        assertNull(picked.get());

        var registration =
            pane.pickElement(
                "Pick a landform.", name -> true, picked::set, cancelled::incrementAndGet);
        registration.close();
        assertEquals(2, cancelled.get());
        assertEquals("existing", selection.get());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void cutLayerAndSubjectChangesRetireTheTargetWithoutEndingThePick() throws Exception {
    var pane = openReferencePane();
    var picked = new AtomicReference<String>();
    var cancelled = new AtomicInteger();
    try {
      awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        var cell = new DesignLayer.Picked(1, 2, 3, List.of("grade"), null, false, false);
        pane.elementPickSource(() -> List.of("grade"), ray -> Optional.of(cell));
        pane.pickElement("Pick a landform.", name -> true, picked::set, cancelled::incrementAndGet);

        assertTargetRetired(pane, () -> pane.cutAbove(1));
        pane.cutAbove(null);
        assertTargetRetired(pane, () -> pane.designLayerShown(false));
        pane.designLayerShown(true);
        assertTargetRetired(pane, () -> pane.selectElement("bank"));
        assertTargetRetired(pane, pane::pointerSceneChanged);
      });
      awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        assertTargetRetired(pane, () -> pane.setMode(ViewMode.PLAN));
        assertNull(picked.get());
        assertEquals(0, cancelled.get());

        pane.setMode(ViewMode.SCENE);
        firePickKey(pane, "DOWN");
        firePickKey(pane, "ENTER");
        assertEquals("grade", picked.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void enterChecksTheHoveredCellAgainstTheCurrentScene() throws Exception {
    var pane = openReferencePane();
    try {
      awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> {
        var cell =
            new AtomicReference<>(
                new DesignLayer.Picked(1, 2, 3, List.of("grade"), null, false, false));
        var picked = new AtomicReference<String>();
        pane.elementPickSource(() -> List.of("grade"), ray -> Optional.of(cell.get()));
        pane.pickElement("Pick a landform.", name -> true, picked::set, () -> {});
        moveToPickTarget(pane);

        // The source can finish publishing new cells before the notification reaches Swing.
        cell.set(new DesignLayer.Picked(1, 0, 3, List.of("grade"), null, false, false));
        firePickKey(pane, "ENTER");
        assertNull(picked.get());
        assertFalse(find(pane, JLabel.class, "Current element").isVisible());
        moveToPickTarget(pane);
        firePickKey(pane, "ENTER");
        assertEquals("grade", picked.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void pickDismissalRestoresLocalAndInheritedBindingsAndRetiresOldActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = referencePane();
      try {
        var enter = KeyStroke.getKeyStroke("ENTER");
        var focused = pane.getInputMap(JComponent.WHEN_FOCUSED);
        focused.put(enter, "existing-enter");
        var sliceKeys = pane.sliceView().getInputMap(JComponent.WHEN_FOCUSED);
        var parentKeys = new InputMap();
        sliceKeys.setParent(parentKeys);
        sliceKeys.remove(enter);
        parentKeys.put(enter, "first-parent-enter");
        var previous =
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {}
            };
        pane.getActionMap().put("viewport-pick-choose", previous);
        var cancelled = new AtomicInteger();
        var registration =
            pane.pickElement(
                "Pick a landform.", name -> true, ignored -> {}, cancelled::incrementAndGet);
        var oldEscape = pickKey(pane, "ESCAPE");
        assertEquals("viewport-pick-choose", sliceKeys.get(enter));
        firePickKey(pane, "ESCAPE");
        parentKeys.put(enter, "new-parent-enter");
        assertEquals("existing-enter", focused.get(enter));
        assertSame(previous, pane.getActionMap().get("viewport-pick-choose"));
        assertEquals("new-parent-enter", sliceKeys.get(enter));

        pane.pickElement(
            "Pick a landform.", name -> true, ignored -> {}, cancelled::incrementAndGet);
        registration.close();
        oldEscape.actionPerformed(new ActionEvent(pane, ActionEvent.ACTION_PERFORMED, "ESCAPE"));
        assertEquals(1, cancelled.get());
        pane.close();
        assertEquals(2, cancelled.get());
        assertEquals("existing-enter", focused.get(enter));
        assertEquals("new-parent-enter", sliceKeys.get(enter));
      } finally {
        pane.close();
      }
    });
  }

  private static View3dPane referencePane() {
    StudioTheme.install(Theme.DARK);
    var pane = new View3dPane(new TestScene(), ignored -> {});
    pane.setSize(800, 520);
    layoutAll(pane);
    return pane;
  }

  private static View3dPane openReferencePane() throws Exception {
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> pane.set(referencePane()));
    return pane.get();
  }

  @Test
  void cancellationCallbackCanOpenAnotherPickWithoutLeavingKeysInstalled() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var pane = referencePane();
      try {
        var escape = KeyStroke.getKeyStroke("ESCAPE");
        var keys = pane.getInputMap(JComponent.WHEN_FOCUSED);
        var original = keys.get(escape);
        var picked = new AtomicReference<String>();
        var superseded = new AtomicInteger();
        pane.elementPickSource(() -> List.of("grade"), ray -> Optional.empty());
        pane.pickElement(
            "Pick a first element.",
            name -> true,
            ignored -> {},
            () -> pane.pickElement("Pick a landform.", name -> true, picked::set, () -> {}));

        pane.pickElement(
            "Pick another element.", name -> true, ignored -> {}, superseded::incrementAndGet);
        assertEquals(1, superseded.get());
        firePickKey(pane, "DOWN");
        firePickKey(pane, "ENTER");
        assertEquals("grade", picked.get());
        assertEquals(original, keys.get(escape));
      } finally {
        pane.close();
      }
    });
  }

  private static void assertTargetRetired(View3dPane pane, Runnable change) {
    moveToPickTarget(pane);
    var target = find(pane, JLabel.class, "Current element");
    assertTrue(target.isVisible());
    change.run();
    assertFalse(target.isVisible());
    firePickKey(pane, "ENTER");
  }

  private static void moveToPickTarget(View3dPane pane) {
    assertTrue(pane.editBounds().contains(400, 260), pane.editBounds().toString());
    pane.dispatchEvent(new MouseEvent(pane, MouseEvent.MOUSE_MOVED, 0, 0, 400, 260, 0, false));
  }

  static void firePickKey(JComponent component, String key) {
    pickKey(component, key)
        .actionPerformed(new ActionEvent(component, ActionEvent.ACTION_PERFORMED, key));
  }

  private static Action pickKey(JComponent component, String key) {
    var id = component.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(key));
    assertNotNull(id);
    var action = component.getActionMap().get(id);
    assertNotNull(action);
    return action;
  }

  private static <T extends Component> T find(Component component, Class<T> type, String name) {
    if (type.isInstance(component)
        && name.equals(component.getAccessibleContext().getAccessibleName()))
      return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  // ---- helpers ----

  /// New elements marked during a proposal comparison are announced as the comparison closes.
  private static ElementDiscovery.Update newPosts(int east, int west) {
    var boxes = Map.of("east_post", postAt(east), "west_post", postAt(west));
    return new ElementDiscovery.Update(boxes, Set.of(), List.of("east_post", "west_post"), true);
  }

  private static SliceSource.Extent postAt(int z) {
    return new SliceSource.Extent(12, -64, z, 12, -62, z);
  }

  /// Before the scene is drawn the view cannot tell where new elements are, so the notice asks
  /// again on a short timer. It gives up after a bounded number of tries, and close stops it.
  @Test
  void theNewElementsRecheckIsBoundedAndCloseStopsIt() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(new EmptyScene(), ignored -> {});
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].elementsChecked(newPosts(2, 12));
      assertTrue(pane[0].newElementsRecheckPending(), "an unplaced view asks again");
      // A timer that has fired reads as stopped until the event thread runs it, so the next ones
      // are made short only after the first has been seen pending.
      pane[0].newElementsRecheckDelay(1);
    });
    try {
      // Stopped means stopped on several looks in a row, not between a firing and its restart.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      int stoppedLooks = 0;
      var pending = new AtomicBoolean();
      while (stoppedLooks < 5 && System.nanoTime() < deadline) {
        Thread.sleep(20);
        SwingUtilities.invokeAndWait(() -> pending.set(pane[0].newElementsRecheckPending()));
        stoppedLooks = pending.get() ? 0 : stoppedLooks + 1;
      }
      assertEquals(5, stoppedLooks, "the recheck never gave up");
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }

    SwingUtilities.invokeAndWait(() -> {
      var closing = new View3dPane(new EmptyScene(), ignored -> {});
      closing.setSize(800, 520);
      layoutAll(closing);
      closing.elementsChecked(newPosts(2, 12));
      assertTrue(closing.newElementsRecheckPending());
      closing.close();
      assertFalse(closing.newElementsRecheckPending(), "close leaves a recheck running");
    });
  }

  @Test
  void newElementsMarkedDuringAReviewAreNamedAsItCloses() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      var review =
          new Review(
              1,
              Instant.parse("2026-12-11T02:23:00Z"),
              List.of(
                  new Review.FileDiff(
                      "posts.ae",
                      FileChange.Kind.ADDED,
                      false,
                      true,
                      null,
                      "cells east_post {}\n")),
              Optional.empty(),
              "",
              Optional.empty(),
              Optional.empty(),
              List.of());
      SwingUtilities.invokeAndWait(() -> {
        var view = pane[0];
        view.moveTo(new Camera(3, -64, 3, 2, 0.5, 4000));
        view.compareReview(review, List.of(), ReviewMarks.NONE, null, false);
        view.elementsChecked(newPosts(2, 12));
        view.compareReview(null, List.of(), ReviewMarks.NONE, null, false);
        assertNull(
            view.newElementsUnavailable(), "the notice names nothing once the review closes");
        assertEquals("2 new elements are too far away to see", view.newElementsNotice());
        assertEquals(View3dPane.SHOW_NEW_ELEMENTS, view.showNewElementsName());

        // While the comparison covers the scene, its new-element actions are unavailable.
        var before = view.camera();
        view.compareReview(review, List.of(), ReviewMarks.NONE, null, false);
        assertEquals(View3dPane.NEW_ELEMENTS_AFTER_REVIEW, view.newElementsUnavailable());
        assertEquals(
            "Finish the open review to dismiss the new elements notice.",
            view.dismissNewElementsUnavailable());
        view.compareReview(null, List.of(), ReviewMarks.NONE, null, false);
        assertNull(view.newElementsUnavailable());
        assertNull(view.dismissNewElementsUnavailable());
        assertEquals(before, view.camera());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// An element the builder selected and took out of view themselves does not keep the agent's new
  /// elements from being named: nothing else says where those went. Its own notice comes back once
  /// they are shown.
  @Test
  void newElementsAreNamedWhateverIsSelected() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        var view = pane[0];
        view.moveTo(new Camera(3, -64, 3, 2, 0.5, 60));
        view.selectElement("platform", new LanguageServer.Box(400, -64, 400, 408, -64, 408));
        assertEquals(
            "platform is out of view", ((JTextArea) named(view, "previewOutOfView")).getText());
        view.elementsChecked(newPosts(2000, 2010));
        assertNull(view.newElementsUnavailable());
        assertEquals("2 new elements are out of view", view.newElementsNotice());
        // The builder's own selection is still said in the row under the view.
        assertEquals(
            "platform is out of view", ((JTextArea) named(view, "previewOutOfView")).getText());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// The overlaid notice owns its Show action. The selection action frames only the selection.
  @Test
  void newElementsAreNamedOverTheViewAndOnlyItsButtonFramesThem() throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = sized(new TestScene());
    });
    try {
      awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        var view = pane[0];
        view.moveTo(new Camera(3, -64, 3, 2, 0.5, 60));
        view.selectElement("platform", new LanguageServer.Box(400, -64, 400, 408, -64, 408));
        view.elementsChecked(
            new ElementDiscovery.Update(
                Map.of("east_post", postAt(2000)), Set.of(), List.of("east_post"), true));
        layoutAll(view);
        var notice = (Container) named(view, "previewNewElementsNotice");
        assertNotNull(notice);
        assertTrue(notice.isVisible());
        assertEquals("The new element east_post is out of view", view.newElementsNotice());
        // Over the view, at its top and centred in it: not in the row under it.
        assertFalse(
            SwingUtilities.isDescendingFrom(named(view, "previewOutOfView"), notice),
            "the selection's own row is another place");
        var bounds = SwingUtilities.convertRectangle(notice.getParent(), notice.getBounds(), view);
        assertTrue(bounds.y < view.getHeight() / 3, "the notice is at the top: " + bounds);
        int middle = bounds.x + bounds.width / 2;
        var canvas =
            SwingUtilities.convertRectangle(
                notice.getParent().getParent(), notice.getParent().getBounds(), view);
        assertTrue(
            Math.abs(middle - (canvas.x + canvas.width / 2)) <= 1,
            "the notice is centred: " + bounds + " in " + canvas);
        var show = (JButton) named(view, "previewShowNewElements");
        var dismiss = (JButton) named(view, "previewDismissNewElements");
        assertEquals(View3dPane.SHOW_NEW_ELEMENT, show.getText());
        assertEquals(show.getText(), view.showNewElementsName());
        assertEquals("view.show-new-elements", show.getClientProperty("studio.actionId"));
        assertTrue(show.isFocusable() && dismiss.isFocusable(), "the keyboard reaches both");
        assertEquals("view.dismiss-new-elements", dismiss.getClientProperty("studio.actionId"));

        // Show in view frames platform, and the new element is still named.
        var before = view.camera();
        view.showSelectionInView();
        assertNotEquals(before, view.camera());
        assertEquals("The new element east_post is out of view", view.newElementsNotice());

        // Escape in the notice closes it without moving the camera, and the post is new no
        // longer.
        var framed = view.camera();
        var key = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
        var binding =
            ((JComponent) notice)
                .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .get(key);
        assertNotNull(binding, "Escape closes the notice");
        ((JComponent) notice)
            .getActionMap()
            .get(binding)
            .actionPerformed(new ActionEvent(notice, 0, "escape"));
        assertNull(view.newElementsNotice());
        assertEquals(View3dPane.NO_NEW_ELEMENTS, view.newElementsUnavailable());
        assertEquals(framed, view.camera());

        // The button frames what the notice names.
        view.elementsChecked(
            new ElementDiscovery.Update(
                Map.of("west_post", postAt(3000)), Set.of(), List.of("west_post"), true));
        assertEquals("The new element west_post is out of view", view.newElementsNotice());
        show.doClick(0);
        assertNull(view.newElementsNotice());
        assertNotEquals(framed, view.camera());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  static View3dPane sized(SceneSource source) {
    return sized(source, Camera.initial());
  }

  private static View3dPane sized(SceneSource source, Camera home) {
    var pane = new View3dPane(source, text -> {}, home);
    pane.setSize(800, 520);
    layoutAll(pane);
    pane.startForTest();
    return pane;
  }

  /// Lays the pane out again from nothing, as a window does after a label's text changes. A pane in
  /// no window is never valid, so a label whose text grows does not reach the rows that hold it:
  /// they keep the sizes they worked out at the first layout, and the number is drawn cut short.
  public static void layoutAfresh(Component component) {
    // Every row forgets its sizes before any is laid out, since a row is sized from the rows in it.
    invalidateAll(component);
    layoutAll(component);
  }

  private static void invalidateAll(Component component) {
    component.invalidate();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) invalidateAll(child);
    }
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layoutAll(child);
    }
  }

  /// The labels of the status row that are shown and cut short, which are none when the row fits.
  static List<String> cutShort(View3dPane pane) {
    var cut = new ArrayList<String>();
    var coordinates = text(pane, "previewPointerCoordinates");
    collectCutShort(coordinates.getParent().getParent(), cut);
    return cut;
  }

  private static void collectCutShort(Component component, List<String> cut) {
    if (!component.isVisible()) return;
    if (component instanceof JLabel label
        && label.getText() != null
        && !label.getText().isEmpty()
        && (label.getWidth() < label.getPreferredSize().width || clipped(label)))
      cut.add(label.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collectCutShort(child, cut);
  }

  /// Whether a row that holds the component is too small to show all of it.
  private static boolean clipped(Component component) {
    var bounds = component.getBounds();
    for (var holder = component.getParent(); holder != null; holder = holder.getParent()) {
      if (!new Rectangle(holder.getSize()).contains(bounds)) return true;
      bounds.translate(holder.getX(), holder.getY());
    }
    return false;
  }

  public static void startHeadless(View3dPane pane) {
    pane.startForTest();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void worldSnapshotProjectionFailureKeepsRetryAndDetailsInTheAffectedSlice(Theme theme)
      throws Exception {
    var attempts = new AtomicInteger();
    var available = new AtomicBoolean();
    var world = new TestScene();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] =
          new View3dPane(
              new SceneSource() {
                @Override
                public TextureAtlas atlas() {
                  return world.atlas();
                }

                @Override
                public List<TileMesh> meshes() {
                  attempts.incrementAndGet();
                  if (!available.get()) throw new IllegalStateException("fixture projection error");
                  return world.meshes();
                }

                @Override
                public void onChange(Runnable listener) {}
              },
              ignored -> {});
      pane[0].setSize(420, 280);
      pane[0].setMode(ViewMode.PLAN);
      layoutAll(pane[0]);
    });
    try {
      awaitPreviewAction(pane[0], "scene.retry-loading", true);
      SwingUtilities.invokeAndWait(() -> {
        layoutAll(pane[0]);
        var notice =
            find(pane[0], JTextArea.class, "Studio couldn’t show the world snapshot in Top.");
        assertNotNull(notice, "The graphics diagnostic is not in the headline");
        assertTrue(notice.getWidth() > 0);
        assertNull(pane[0].previewProgressUnavailable("scene.loading-details"));
      });
      write(paint(pane[0]), "preview-top-world-load-failed-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        available.set(true);
        var retry = find(pane[0], JButton.class, "Retry");
        assertNotNull(retry);
        assertTrue(retry.isVisible() && retry.isFocusable());
        assertEquals("scene.retry-loading", retry.getClientProperty("studio.actionId"));
        retry.doClick();
      });
      awaitPreviewAction(pane[0], "scene.loading-details", false);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (attempts.get() < 2 && System.nanoTime() < deadline) Thread.sleep(20);
      assertTrue(attempts.get() >= 2, "Retry requested the projection again");
      SwingUtilities.invokeAndWait(() -> {
        pane[0].setMode(ViewMode.SCENE);
        assertNotNull(pane[0].previewProgressUnavailable("scene.loading-details"));
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void graphicsFailureKeepsShowTopAfterLateEmptySceneUpdates(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] =
          new View3dPane(
              new SceneSource() {
                @Override
                public TextureAtlas atlas() {
                  throw new IllegalStateException("fixture graphics failure");
                }

                @Override
                public List<TileMesh> meshes() {
                  return List.of();
                }

                @Override
                public void onChange(Runnable listener) {}
              },
              ignored -> {});
      pane[0].setSize(420, 280);
      layoutAll(pane[0]);
      pane[0].startForTest();
    });
    try {
      awaitPreviewAction(pane[0], "scene.loading-details", true);
      SwingUtilities.invokeAndWait(() -> {
        pane[0].showEmpty("No world", "An unrelated empty state.", "Fetch world…", () -> {});
        layoutAll(pane[0]);
        assertNotNull(find(pane[0], JTextArea.class, "Studio couldn’t start 3D graphics."));
        assertNotNull(find(pane[0], JLabel.class, "3D view unavailable"));
        var showTop = find(pane[0], JButton.class, "Show Top");
        assertNotNull(showTop);
        assertTrue(showTop.isVisible() && showTop.isFocusable());
        assertEquals("scene.mode-plan", showTop.getClientProperty("studio.actionId"));
      });
      write(paint(pane[0]), "preview-graphics-failed-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        find(pane[0], JButton.class, "Show Top").doClick();
        assertEquals(ViewMode.PLAN, pane[0].mode());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// With no world snapshot the empty card offers Fetch world, through its action id. A graphics
  /// failure that came first keeps its own card and its Show Top.
  @Test
  void noWorldSnapshotOffersFetchWorldUnlessGraphicsFailed() throws Exception {
    var pane = new View3dPane[1];
    var sink = new RenderThread.Sink[1];
    var fetched = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(new EmptyScene(), ignored -> {});
      pane[0].setSize(420, 280);
      layoutAll(pane[0]);
      pane[0].noWorldSnapshot("Fetch the world to see it.", () -> fetched.set(true));
      layoutAll(pane[0]);
      assertTrue(pane[0].showsEmptyState());
      assertNotNull(find(pane[0], JLabel.class, "No world snapshot yet"));
      var fetch = find(pane[0], JButton.class, "Fetch world…");
      assertNotNull(fetch);
      assertTrue(fetch.isVisible());
      assertEquals("server.fetch-world", fetch.getClientProperty("studio.actionId"));
      fetch.doClick();
      assertTrue(fetched.get());
      sink[0] = pane[0].attachFrameSinkForTest(frame -> {});
    });
    try {
      sink[0].failed(new IllegalStateException("fixture graphics failure"));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(pane[0].failure());
        pane[0].noWorldSnapshot("Fetch the world to see it.", () -> {});
        layoutAll(pane[0]);
        assertNull(find(pane[0], JButton.class, "Fetch world…"));
        assertNotNull(find(pane[0], JLabel.class, "3D view unavailable"));
        var showTop = find(pane[0], JButton.class, "Show Top");
        assertNotNull(showTop);
        assertTrue(showTop.isVisible());
        assertEquals("scene.mode-plan", showTop.getClientProperty("studio.actionId"));
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void graphicsFailureTakesTheLastFrameOffScreen(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] =
          new View3dPane(
              new SceneSource() {
                @Override
                public TextureAtlas atlas() {
                  throw new IllegalStateException("fixture graphics failure");
                }

                @Override
                public List<TileMesh> meshes() {
                  return List.of();
                }

                @Override
                public void onChange(Runnable listener) {}
              },
              ignored -> {});
      pane[0].setSize(420, 280);
      layoutAll(pane[0]);
      pane[0].startForTest();
      // The failure reaches the event thread after this block, so the frame is on screen first.
      pane[0].showFrameForTest(new RenderThread.Frame());
      assertTrue(pane[0].hasFrame());
    });
    try {
      awaitPreviewAction(pane[0], "scene.loading-details", true);
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(pane[0].failure());
        assertFalse(pane[0].hasFrame());
        assertTrue(pane[0].showsEmptyState());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void awaitPreviewAction(View3dPane pane, String action, boolean enabled)
      throws Exception {
    var matched = new AtomicBoolean();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    do {
      SwingUtilities.invokeAndWait(
          () -> matched.set((pane.previewProgressUnavailable(action) == null) == enabled));
      if (matched.get()) return;
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    assertTrue(matched.get(), action + " availability should be " + enabled);
  }

  /// Waits for a frame, or skips the test when the platform has no context to draw with.
  public static void awaitFrame(View3dPane pane) throws InterruptedException {
    long deadline = System.currentTimeMillis() + WAIT_MILLIS;
    while (!pane.hasFrame() && pane.failure() == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(20);
    }
    Assumptions.assumeTrue(
        pane.failure() == null, () -> "No OpenGL context in this JVM: " + pane.failure());
    assertTrue(pane.hasFrame(), "a frame arrived");
  }

  /// How often to draw a view before its pixels are compared. Apple's software renderer draws the
  /// first uses of a shader wrong, three to six of them where it was measured, and leaves out part
  /// of the ground grid for example. Graphics hardware must be right the first time.
  static final int DRAWS_BEFORE_COMPARING =
      "1".equals(System.getenv("STUDIO_SOFTWARE_OPENGL")) ? 12 : 0;

  /// Starts an unmounted pane and waits for the requested scene to reach the event thread.
  public static void awaitCurrentSceneFrame(View3dPane pane) throws Exception {
    SwingUtilities.invokeAndWait(pane::startForTest);
    long deadline = System.currentTimeMillis() + WAIT_MILLIS;
    var current = new AtomicBoolean();
    while (System.currentTimeMillis() < deadline) {
      long remaining = Math.max(1, deadline - System.currentTimeMillis());
      if (!pane.awaitRest(remaining)) break;
      SwingUtilities.invokeAndWait(() -> current.set(pane.hasCurrentSceneFrame()));
      if (current.get()) return;
      // A settled renderer can still be waiting for the streamer's tiles at the new pose.
      Thread.sleep(20);
    }
    fail("The current scene was not published: " + pane.readoutText() + " " + pane.failure());
  }

  /// Asserts the render thread comes to rest and then stays there, and returns how many turns it
  /// had drawn. Rest alone is not enough: a thread something keeps waking, a timer or a source that
  /// reports a change whenever it is read, rests between the wakes. The window is not a wait for
  /// anything to finish, which rest already says, but the span over which nothing may draw.
  static long assertStill(View3dPane pane, String what) throws InterruptedException {
    assertTrue(pane.awaitRest(WAIT_MILLIS), what + ": the thread did not come to rest");
    long turns = pane.renderTurns();
    Thread.sleep(400);
    assertEquals(turns, pane.renderTurns(), what);
    return turns;
  }

  static void awaitFrames(View3dPane pane, long count) throws InterruptedException {
    long deadline = System.currentTimeMillis() + WAIT_MILLIS;
    while (pane.framesDrawn() < count && System.currentTimeMillis() < deadline) Thread.sleep(10);
    assertTrue(pane.framesDrawn() >= count, "the render thread drew again");
  }

  public static BufferedImage paint(View3dPane pane) throws Exception {
    // Lets the empty state's visibility, posted when the first frame arrived, take effect.
    SwingUtilities.invokeAndWait(() -> {});
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      var g = image.createGraphics();
      pane.paint(g);
      g.dispose();
    });
    return image;
  }

  static int distinctColors(BufferedImage image) {
    var colors = new HashSet<Integer>();
    for (int y = 0; y < image.getHeight(); y += 3) {
      for (int x = 0; x < image.getWidth(); x += 3) colors.add(image.getRGB(x, y));
    }
    return colors.size();
  }

  static void write(BufferedImage image, String name) throws Exception {
    Files.createDirectories(OUT);
    ImageIO.write(image, "png", OUT.resolve(name + ".png").toFile());
  }

  private static final class EmptyScene implements SceneSource {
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
  }

  /// A scene that starts with a tile and changes its meshes on request.
  private static final class ChangingScene implements SceneSource {
    private final TestScene inner = new TestScene();
    private volatile List<TileMesh> meshes = inner.meshes();
    private final AtomicBoolean changed = new AtomicBoolean();
    private volatile Runnable listener = () -> {};

    @Override
    public TextureAtlas atlas() {
      return inner.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return meshes;
    }

    @Override
    public void onChange(Runnable listener) {
      this.listener = listener;
    }

    void change() {
      meshes = List.of(inner.meshes().getFirst());
      changed.set(true);
      listener.run();
    }
  }
}
