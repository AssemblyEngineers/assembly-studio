package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.serve.Point;
import org.junit.jupiter.api.Test;

/// A survey's box on the drawing tools: what it gives back, and every way the drawing can close.
class SurveyBoxDrawingTest {
  private final List<Jobs.Box> drawn = new ArrayList<>();
  private final List<String> abandoned = new ArrayList<>();

  // Plants: a box whose corners are not put in order, a drawing that closes unheard, one that the
  // job takes down and hears of again, or one left up after its job has gone.
  @Test
  void aDrawingEndsInABoxOrIsGivenUpOnce() throws Exception {
    var channel =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", ".."))
                .resolve("fixtures/test-extension/recordings"));
    try (var ui = onEdt(() -> new ToolPanelHarness(channel))) {
      awaitState(() -> !ui.panel.loading(), "recorded tool catalog");
      var session = ui.panel.session();

      // Drawn from the far corner, so that each axis has to be put in order.
      SwingUtilities.invokeAndWait(() -> {
        draw(ui);
        session.addCell(new Point(8, 4, 8));
        session.addCell(new Point(2, 4, 4));
        session.setHeight(9, true);
        session.commit();
      });
      awaitState(() -> !drawn.isEmpty(), "the drawn box");
      assertEquals(new Jobs.Cell(2, 4, 4), drawn.getFirst().min());
      assertEquals(new Jobs.Cell(8, 9, 8), drawn.getFirst().max());
      assertEquals(List.of(), abandoned);

      SwingUtilities.invokeAndWait(() -> {
        draw(ui);
        ui.panel.run("tools.cancel");
        assertNull(session.hostDraft());
        assertEquals(List.of("given up"), abandoned);

        // Its own job takes it down, and is not told of it as well.
        var takeDown = draw(ui);
        takeDown.run();
        assertNull(session.hostDraft());
        assertEquals(List.of("given up"), abandoned);

        // Taking down a drawing that has gone leaves the next one alone.
        draw(ui);
        takeDown.run();
        assertNotNull(session.hostDraft());
        var refused = assertThrows(ExtensionCalls.Refusal.class, () -> draw(ui));
        assertEquals(session.unavailableReason("begin"), refused.getMessage());
      });
      assertEquals(1, drawn.size());
    }
  }

  private Runnable draw(ToolPanelHarness ui) {
    return ui.panel.surveyBox().draw("Survey", drawn::add, () -> abandoned.add("given up"));
  }
}
