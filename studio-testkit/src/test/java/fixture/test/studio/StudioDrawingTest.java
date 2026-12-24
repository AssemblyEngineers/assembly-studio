package fixture.test.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.OptionalDouble;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// What the test extension draws, checked with no Studio and no display. It sits in the module's
/// package so that it can use only what the testkit makes public, as another module's test would.
class StudioDrawingTest {
  private final FakeStudioContext context = new FakeStudioContext();
  private final Studio module = new Studio();

  @BeforeEach
  void start() throws Exception {
    onEdt(() -> module.start(context));
  }

  @AfterEach
  void close() throws Exception {
    onEdt(() -> {
      module.close();
      context.close();
    });
  }

  private static void onEdt(Runnable task) throws InterruptedException, InvocationTargetException {
    SwingUtilities.invokeAndWait(task);
  }

  @Test
  void theClearanceOverlayHasItsLabelAndASupportToPick() throws Exception {
    onEdt(() -> {
      assertEquals(List.of("guide", "clearance"), context.overlayIds());
      var clearance = context.readOverlay("clearance");
      assertEquals(
          List.of("2.5 blocks clear"),
          clearance.primitives().stream()
              .filter(Viewport.Label.class::isInstance)
              .map(item -> ((Viewport.Label) item).text())
              .toList());
      assertEquals(
          List.of("Show the support"),
          clearance.primitives().stream()
              .filter(Viewport.Pickable.class::isInstance)
              .map(item -> ((Viewport.Pickable) item).description())
              .toList());
      assertEquals(
          List.of("Clearance", "Opening", "Support"),
          clearance.legend().stream().map(Viewport.LegendEntry::label).toList());
      context.pickOverlayItem("clearance", "Show the support");
      assertEquals(new Workspace.Point(10.5, 5.5, 6.5), context.camera().current().target());
    });
  }

  @Test
  void theProfileHasFourSupportsWithOneLeftOut() throws Exception {
    onEdt(() -> {
      var markers = context.readProfile("terrain-section").markers();
      assertEquals(4, markers.size());
      assertEquals(
          List.of("P3"),
          markers.stream()
              .filter(marker -> marker.state() == ProfileSource.MarkerState.SKIPPED)
              .map(ProfileSource.Marker::label)
              .toList());
      assertEquals(List.of("terrain-section"), context.shownProfileIds());
      context.pickProfileMarker("terrain-section", "p3");
      assertEquals(OptionalDouble.of(9), context.readProfile("terrain-section").selectedAt());
      assertEquals(
          List.of(new Jobs.Box(new Jobs.Cell(10, 1, 12), new Jobs.Cell(10, 8, 12))),
          context.framedCells());
    });
  }
}
