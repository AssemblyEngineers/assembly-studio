package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;

/// Each view frames the design on the first visit and returns to its own frame later.
class LiveCameraFramingTest extends LiveCameraSupport {
  @Test
  void aViewFramesTheDesignOnFirstArrivalAndMovingTheSliceKeepsItThere() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
        show(view, mode);
        var first = frame(view);
        // The first frame holds the design: the marks are on the drawing.
        SwingUtilities.invokeAndWait(() -> {
          var slice = view.view3dPane().sliceView();
          for (var pixel : first.pixels())
            assertTrue(
                slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]),
                mode + " opens on the design: " + Arrays.toString(pixel));
        });
        // The layer or section is the builder's to move; the grid stays.
        SwingUtilities.invokeAndWait(() -> {
          var slice = view.view3dPane().sliceView();
          if (mode == ViewMode.PLAN) slice.setLayerY(slice.layerY() - 2);
          else slice.setSectionZ(slice.sectionZ() + 2);
        });
        holds(view, first, "Moving the slice in " + mode);
      }
    } finally {
      live.close();
    }
  }

  @Test
  void fitIsTheOneWayBackToTheWholeDesign() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      var opened = frame(view);
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().sliceView().zoomIn();
        view.view3dPane().sliceView().zoomIn();
      });
      var zoomed = frame(view);
      assertNotEquals(opened.pixels().get(1)[0], zoomed.pixels().get(1)[0], "the builder zoomed");
      // Nothing but the builder moves a frame they made.
      pickMember(live, new ShapeId("pads", 0, "box"));
      holds(view, zoomed, "Another shape after a zoom");
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.unavailableReason("view.zoom-reset"));
        view.run("view.zoom-reset");
        // Fit installs the slice framing in the command's EDT turn.
        assertEquals(1.0, view.view3dPane().sliceView().zoom(), "Fit reset the slice zoom");
        layoutWorkspace(view);
      });
      var fitted = frame(view);
      assertNotEquals(zoomed.pixels().get(1)[0], fitted.pixels().get(1)[0], "Fit reframed");
      SwingUtilities.invokeAndWait(() -> {
        var slice = view.view3dPane().sliceView();
        for (var pixel : fitted.pixels())
          assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
      });
      holds(view, fitted, "After Fit");
    } finally {
      live.close();
    }
  }

  @Test
  void switchingViewsBringsEachBackToTheFrameItHad() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      show(view, ViewMode.PLAN);
      pickMember(live, new ShapeId("areas", 0, "box"));
      var top = frame(view);
      show(view, ViewMode.ELEVATION);
      var side = frame(view);
      show(view, ViewMode.SCENE);
      var scene = frame(view);
      show(view, ViewMode.PLAN);
      holds(view, top, "Back to Top");
      show(view, ViewMode.ELEVATION);
      holds(view, side, "Back to Side");
      show(view, ViewMode.SCENE);
      holds(view, scene, "Back to 3D");
      // A pick in the Inspector changes the current shape and nothing else.
      show(view, ViewMode.PLAN);
      pickMember(live, new ShapeId("pads", 0, "box"));
      holds(view, top, "Another shape in Top");
      show(view, ViewMode.SCENE);
      pickMember(live, new ShapeId("areas", 0, "box"));
      holds(view, scene, "Another shape in 3D");
    } finally {
      live.close();
    }
  }

  /// The initial camera fits the grade to the visible pane even when a berm has unbound points high
  /// above the surveyed ground.
  @Test
  void theFirst3DViewOfTheUntouchedFixtureFillsTheFrame() throws Exception {
    // Every camera the 3D view takes, from the moment the window is built, with whether the
    // design's outlines were there when it took it.
    var cameras = new CopyOnWriteArrayList<Camera>();
    var withoutOutlines = new CopyOnWriteArrayList<Camera>();
    var live =
        openWorkspace(
            Theme.DARK,
            fixture(),
            engine -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
            workspace ->
                workspace
                    .view3dPane()
                    .onCameraChange(camera -> {
                      cameras.add(camera);
                      if (workspace.view3dPane().outlinesExtent() == null)
                        withoutOutlines.add(camera);
                    }));
    var view = live.view();
    try {
      // Outlines may arrive before layout. Wait for that order so an early rough fit fails here.
      await(() -> edt(view.view3dPane()::outlinesExtent) != null);
      layoutWindow(view);
      assertEquals(ViewMode.SCENE, edt(view.view3dPane()::mode), "A new site opens on 3D");
      await(() -> edt(view.view3dPane()::cameraFramed));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      await(() -> edt(view.view3dPane()::outlinesExtent) != null);
      // A small snapshot can arrive first. With a design, every initial fit uses the outlines.
      assertEquals(List.of(), withoutOutlines, "the view was framed before the design's outlines");
      assertFalse(cameras.isEmpty(), "the view was never framed");
      for (var camera : cameras) assertAreaFilled(view, camera, "at " + camera);
      assertAreaFilled(view, "first");
      var first = edt(view.view3dPane()::camera);
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      await(() -> edt(() -> view.elementInspector().currentAddress() != null));
      layoutWindow(view);
      assertEquals(first, edt(view.view3dPane()::camera), "Selecting grade reframed the view");
      assertAreaFilled(view, "after selecting grade");
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-fresh-fixture", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void reopeningRestoresTheFirstAutomaticCameraWithoutAUserMove() throws Exception {
    var fixture = fixture();
    var initial = openWorkspace(Theme.DARK, fixture);
    Camera placed;
    try {
      var view = initial.view();
      layoutWindow(view);
      await(() -> edt(() -> previewReady(view, ViewMode.SCENE)));
      var pane = view.view3dPane();
      placed = edt(pane::camera);
      assertFalse(edt(pane::cameraMoved));
    } finally {
      initial.close();
    }
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);

    var reopened = openWorkspace(Theme.DARK, fixture);
    try {
      var pane = reopened.view().view3dPane();
      layoutWindow(reopened.view());
      assertTrue(edt(pane::cameraMoved), "the restored pose has builder authority");
      assertEquals(placed, edt(pane::camera));
    } finally {
      reopened.close();
    }
  }

  @Test
  void theFirst3DVisitFramesBothWorkAreas() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        var text = source.getText();
        int at = text.indexOf("} }\n  ]");
        assertTrue(at >= 0);
        source.replaceRange(SECOND_AREA, at, at + "} }\n  ]".length());
      });
      await(() -> edt(() -> named(view.elementInspector(), "shape-areas-1-box")) != null);
      show(view, ViewMode.SCENE);
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      assertBothAreasFramed(view);
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-whole-design", view, WINDOW);
      var framed = frame(view);
      show(view, ViewMode.PLAN);
      show(view, ViewMode.SCENE);
      holds(view, framed, "Returning does not reframe a 3D view the builder has seen");
    } finally {
      live.close();
    }
  }

  @Test
  void reopeningRestoresAllFramesBothCutsAndTheDesignAddress() throws Exception {
    var fixture = fixture();
    var file = FixtureSite.inAssembly(fixture.site(), "grade.ae");
    var text = Files.readString(file);
    assertTrue(text.contains("} }\n  ]"));
    Files.writeString(file, text.replace("} }\n  ]", SECOND_AREA));
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var pad = new ShapeId("pads", 0, "level");
    Frame scene;
    Frame top;
    Frame side;
    Camera camera;
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      await(() -> edt(() -> named(view.elementInspector(), "shape-areas-1-box")) != null);
      layoutWindow(view);
      assertEquals(ViewMode.SCENE, edt(view.view3dPane()::mode), "A new site opens on 3D");
      await(() -> edt(view.view3dPane()::cameraFramed));
      assertBothAreasFramed(view);
      pickMember(live, pad);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().caret(6, 13);
        view.run("camera.pan-right");
        view.run("camera.zoom-in");
      });
      camera = edt(view.view3dPane()::camera);
      scene = frame(view);
      show(view, ViewMode.PLAN);
      shapeSlice(view, "Layer Y", -56, 31, 16);
      top = frame(view);
      show(view, ViewMode.ELEVATION);
      shapeSlice(view, "Section Z", 8, -27, 12);
      side = frame(view);
      assertView(view, side, camera, -56, 8, pad, "Before closing");
    } finally {
      live.close();
    }
    SiteStateStore.flushWrites().get(5, TimeUnit.SECONDS);

    var reopened =
        openWorkspace(
            Theme.DARK,
            new Fixture(
                fixture.site(),
                new StudioPreferences(temporary.resolve("state/preferences.properties")),
                fixture.executable()));
    var restored = reopened.view();
    try {
      await(() -> pad.equals(edt(restored.elementInspector()::currentAddress)));
      layoutWindow(restored);
      assertView(restored, side, camera, -56, 8, pad, "Reopened in Side");
      assertEquals(
          "bay.grade",
          edt(() -> restored.elementInspector().currentMembers().members().element().name()));
      assertEquals(Path.of("bay/grade.ae"), edt(restored.editorPanel()::currentFile));
      assertEquals(6, edt(restored.editorPanel()::caretLine));
      assertEquals(11, edt(restored.editorPanel()::caretColumn));
      assertEquals(
          List.of("world.ae", "bay/grade.ae"),
          edt(() ->
              restored.editorPanel().places().open().stream().map(tab -> tab.file()).toList()));
      ReviewScreenshotTest.shootEveryTheme("view-reopened-side", restored, WINDOW);
      show(restored, ViewMode.PLAN);
      assertView(restored, top, camera, -56, 8, pad, "Reopened Top frame");
      show(restored, ViewMode.SCENE);
      assertView(restored, scene, camera, -56, 8, pad, "Reopened 3D frame");
    } finally {
      reopened.close();
    }
  }

  /// Restoring a selection without a saved camera fits the whole design inside the usable pane.
  @Test
  void aSelectionPutBackWithNoSavedCameraFramesTheWholeDesign() throws Exception {
    var fixture = siteFixture();
    Files.writeString(
        fixture.site().resolve("east.ae"),
        "cells east {\n  box = { min = [13, -60, 13] max = [15, -60, 15] }\n"
            + "  block = \"minecraft:stone\"\n}\n");
    var root = WorldServeFixture.convert(fixture.executable(), fixture.site());
    var scope =
        new SiteScope(
            fixture.site(), WorldServeFixture.scope(fixture.executable(), root).inspection());
    SiteStateStore.open(
            scope.windowSettings(fixture.preferences().siteStatesDirectory()), fixture.site())
        .save(
            SiteState.empty()
                .withView(
                    new SiteState.View(
                        null,
                        null,
                        ViewMode.SCENE.name(),
                        false,
                        null,
                        null,
                        null,
                        new SiteState.Selection("bay/east.ae", "bay.east", null, -1, null)))
                .withTabs(
                    new SiteState.Tabs(
                        List.of(new SiteState.OpenTab("bay/east.ae", 1, 1)), "bay/east.ae")));
    var narrow = new Dimension(1280, 900);
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.east")),
            workspace -> {
              workspace.setSize(narrow);
              for (int pass = 0; pass < 6; pass++) layout(workspace);
            });
    var view = live.view();
    try {
      await(
          () ->
              edt(() ->
                  view.elementInspector().currentMembers() != null
                      && "bay.east"
                          .equals(
                              view.elementInspector().currentMembers().members().element().name())),
          () -> "The selection was not put back");
      await(() -> edt(view.view3dPane()::cameraFramed));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      assertFalse(edt(view.view3dPane()::cameraMoved), "The first view was placed as a move");
      assertNarrowPreviewContains(
          view,
          new PreviewExtent(4, -64, 4, 11, -55, 11),
          new PreviewExtent(13, -60, 13, 16, -59, 16));
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-restored-selection", view, narrow);
    } finally {
      live.close();
    }
  }

  /// With an empty design, the first camera fits the whole snapshot in the usable preview.
  @Test
  void theFirstViewOfAFreshSiteShowsItsWholeRegion() throws Exception {
    var fixture = fixture();
    // A fresh site has its declaration, no design file and nothing solved for one.
    Files.delete(FixtureSite.inAssembly(fixture.site(), "grade.ae"));
    Files.delete(FixtureSite.inAssembly(fixture.site(), "data/solved/grade.solved"));
    try (var store = Files.walk(FixtureSite.inAssembly(fixture.site(), "data/stores"))) {
      for (var file : store.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
    var narrow = new Dimension(1280, 900);
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine -> true,
            workspace -> {
              workspace.setSize(narrow);
              for (int pass = 0; pass < 6; pass++) layout(workspace);
            });
    var view = live.view();
    try {
      await(
          () -> live.engine().designCurrent() && live.engine().elements().isEmpty(),
          () ->
              "The engine did not check the empty design: "
                  + live.engine().state()
                  + " / "
                  + live.engine().elementsSnapshot()
                  + " / "
                  + live.engine().elements()
                  + " / "
                  + live.engine().diagnostics()
                  + " / "
                  + live.engine().completedDesignCheck());
      await(
          () -> edt(view.view3dPane()::cameraFramed),
          () ->
              "The first view was not framed: "
                  + edt(view.view3dPane()::camera)
                  + " / "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      await(
          () -> edt(() -> PreviewTestHooks.previewProgress(view.localScene()) == null),
          () ->
              "World preview did not settle: "
                  + edt(() -> PreviewTestHooks.previewProgress(view.localScene())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      assertFalse(edt(view.view3dPane()::cameraMoved), "The first view was placed as a move");
      assertNarrowPreviewContains(view, new PreviewExtent(0, -60, 0, 16, -60, 16));
      ReviewScreenshotTest.shootEveryTheme("view-first-3d-fresh-site", view, narrow);
    } finally {
      live.close();
    }
  }
}
