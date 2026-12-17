package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Switching between 3D, Top and Side keeps the place the builder was looking at.
class PlaceCarryTest {
  /// A wide slab of cells, so no cut or frame is clamped by the design's size.
  private static final class Slab implements SliceSource {
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    @Override
    public Slice slice(Plane plane, int at, int limit) {
      var runs = new ArrayList<CellRun>();
      for (int row = 0; row < 120; row += 4)
        runs.add(
            plane == Plane.LAYER
                ? new CellRun(
                    0, at, row, 200, CellRun.Kind.WRITE, List.of("slab"), "minecraft:stone")
                : new CellRun(
                    0, row, at, 200, CellRun.Kind.WRITE, List.of("slab"), "minecraft:stone"));
      return new Slice(runs, false);
    }

    @Override
    public Optional<Extent> extent() {
      return Optional.of(new Extent(0, 60, 0, 200, 90, 120));
    }

    @Override
    public int nearest(Plane plane, int middle) {
      return middle;
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  @BeforeEach
  void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static View3dPane pane() throws Exception {
    var holder = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      holder[0] = new View3dPane(new TestScene(), text -> {});
      holder[0].setSize(900, 600);
      layoutAll(holder[0]);
      holder[0].useSlices(new Slab());
    });
    return holder[0];
  }

  private static void layoutAll(java.awt.Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      action.run();
    });
  }

  @Test
  void topOpensOnTheLayerAndAreaTheCameraLookedAt() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.goTo(new Coordinates(150.0, 72.5, 40.0));
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        var view = pane.slicePane().view();
        assertEquals(72, view.layerY());
        var bounds = view.drawingBounds();
        var middle = view.placementCell(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        assertTrue(Math.abs(middle.x() - 150) <= 3, "x was " + middle.x());
        assertTrue(Math.abs(middle.z() - 40) <= 3, "z was " + middle.z());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void sideOpensOnTheSectionTheCameraLookedAt() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.goTo(new Coordinates(150.0, 72.5, 40.0));
        pane.setMode(ViewMode.ELEVATION);
        layoutAll(pane);
        assertEquals(40, pane.slicePane().view().sectionZ());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void aSliceTheBuilderLeftComesBackAsTheyLeftItWhenTheCameraDidNotMove() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.goTo(new Coordinates(150.0, 72.5, 40.0));
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        pane.slicePane().view().setLayerY(80);
        pane.setMode(ViewMode.SCENE);
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        assertEquals(80, pane.slicePane().view().layerY(), "the layer the builder chose");
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void leavingASliceUntouchedLeavesTheCameraExactlyWhereItWas() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.goTo(new Coordinates(150.0, 72.5, 40.0));
        var camera = pane.camera();
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        pane.setMode(ViewMode.SCENE);
        assertEquals(camera, pane.camera());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void fittingTheSceneIsNotAChoiceOfPlace() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        pane.slicePane().view().setLayerY(66);
        pane.setMode(ViewMode.SCENE);
        pane.moveTo(new Camera(150, 80.5, 40, 0, Math.toRadians(40), 50));
        pane.setMode(ViewMode.PLAN);
        assertEquals(66, pane.slicePane().view().layerY());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void showInViewExplainsAnElementWithNoPlaceInsteadOfSayingItIsInView() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.selectElement("ghost", null);
        pane.designFacts(
            org.assemblyengine.studio.lsp.DesignState.Facts.empty()
                .withEngine(org.assemblyengine.studio.lsp.DesignState.Engine.CHECKING));
        assertEquals(
            "Where ghost is isn't known yet. The engine is still checking the design.",
            pane.selectionFramingUnavailable());
        pane.designFacts(org.assemblyengine.studio.lsp.DesignState.Facts.empty());
        assertEquals(
            "The engine reports no cells or outline for ghost, so there is nothing to show.",
            pane.selectionFramingUnavailable());
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void goingToAPlaceIsAChoiceOfPlaceAndAFitIsNot() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.goToPlace(new Camera(150, 80.5, 40, 0, Math.toRadians(40), 50));
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        assertEquals(80, pane.slicePane().view().layerY(), "Show in view style move carries");
        pane.setMode(ViewMode.SCENE);
        pane.moveTo(new Camera(150, 70.5, 40, 0, Math.toRadians(40), 50));
        pane.setMode(ViewMode.PLAN);
        layoutAll(pane);
        assertEquals(80, pane.slicePane().view().layerY(), "an automatic move does not");
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void aSliceThatWasNeverLaidOutWaitsForItsSizeInsteadOfFittingAtZero() throws Exception {
    var holder = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      holder[0] = new View3dPane(new TestScene(), text -> {});
      holder[0].useSlices(new Slab());
      holder[0].goToPlace(new Camera(150, 72.5, 40, 0, Math.toRadians(40), 50));
      holder[0].setMode(ViewMode.PLAN);
    });
    try {
      onEdt(() -> {
        holder[0].setSize(900, 600);
        layoutAll(holder[0]);
        var view = holder[0].slicePane().view();
        assertEquals(72, view.layerY());
        var bounds = view.drawingBounds();
        var middle = view.placementCell(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        assertTrue(Math.abs(middle.x() - 150) <= 3, "x was " + middle.x());
      });
    } finally {
      onEdt(holder[0]::close);
    }
  }
}
