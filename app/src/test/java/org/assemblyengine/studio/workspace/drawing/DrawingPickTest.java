package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.StationGesture.Phase;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

/// The prompt's button for picking, on the real tool panel with a tool that also takes points.
class DrawingPickTest {
  private static final Point FIRST = new Point(1, 4, 6);

  @Test
  void theButtonStartsPickingAndThenGoes() throws Exception {
    try (var bench = added()) {
      assertTrue(offered(bench));
      bench.edt(() -> pickButton(bench).doClick(0));
      assertNotNull(onEdt(() -> pickList(bench)), "The pick is open");
      assertEquals("Preview selection", onEdt(() -> bench.finish().getText()));
      assertFalse(offered(bench));
      assertEquals(0, bench.worker.count("ae/tool/pick"), "Nothing is sent until the preview");
    }
  }

  @Test
  void aPlacedPointTakesTheOfferAwayUntilItIsRemoved() throws Exception {
    try (var bench = added()) {
      bench.click(FIRST);
      assertEquals("Finish this drawing first.", refusal(bench));
      assertFalse(offered(bench));
      bench.edt(() -> bench.ui.run("tools.draw-remove"));
      assertNull(refusal(bench));
      assertTrue(offered(bench));
    }
  }

  /// An existing element keeps the pick it was made with, so pointing at stations on it leaves the
  /// action free until a span is on its way to the worker.
  @Test
  void stationPointingOffersPickingUntilASpanIsSent() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.worker.lineAtBegin = true;
      bench.begin(tool("span"));
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals(Phase.FROM, bench.phase());
      assertNull(refusal(bench));
      assertTrue(offered(bench));
      bench.worker.holdRanges = true;
      bench.clickStation(101);
      bench.clickStation(104);
      assertEquals(Phase.SENDING, bench.phase());
      assertNotNull(refusal(bench));
      assertFalse(offered(bench));
    }
  }

  private static StationBench added() throws Exception {
    var bench = new StationBench(ViewMode.PLAN);
    var tool = tool();
    bench.worker.offer(tool);
    bench.edt(
        () -> bench.ui.panel.session().scratch(tool, "ends.ae", "test_carry", "carry_1", null));
    return bench;
  }

  private static ToolClient.ToolInfo tool(String... ranges) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        List.of(new ToolClient.PickSpec("piece", List.of("test_piece"), 0, 1)),
        Arrays.stream(ranges).map(ToolClient.RangeSpec::new).toList(),
        Optional.of(new ToolClient.Sequence(2, 16, false)));
  }

  private static String refusal(StationBench bench) throws Exception {
    return onEdt(() -> bench.ui.unavailableReason("tools.pick"));
  }

  private static boolean offered(StationBench bench) throws Exception {
    return onEdt(() -> pickButton(bench).isVisible());
  }

  private static AbstractButton pickButton(StationBench bench) {
    return StationBench.all(bench.ui.view, AbstractButton.class).stream()
        .filter(button -> "drawingPick".equals(button.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static JList<?> pickList(StationBench bench) {
    return StationBench.all(bench.ui.view, JList.class).stream()
        .filter(list -> SwingUtilities.getAncestorOfClass(DrawingPrompt.class, list) != null)
        .findFirst()
        .orElse(null);
  }
}
