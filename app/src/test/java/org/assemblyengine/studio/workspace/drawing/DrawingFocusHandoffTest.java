package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;

/// Focus moves to the canvas while a drawing is open. A return still queued when the panel closes
/// asks for nothing.
class DrawingFocusHandoffTest {
  @Test
  void openingADrawingInPlanFocusesTheSliceViewAndClosingDropsTheQueuedReturn() throws Exception {
    var requests = new ArrayList<Component>();
    var afterClose = new AtomicInteger();
    var harness = new AtomicReference<ToolPanelHarness>();
    SwingUtilities.invokeAndWait(() -> {
      var ui = new ToolPanelHarness(recordedTools());
      harness.set(ui);
      ui.panel.focusRequest(requests::add);
      ui.view.setMode(ViewMode.PLAN);
      ui.panel.startDrawing(
          new ToolSession.HostDraft("Add pad", new ToolClient.Box(), List.of(), (p, d) -> {}));
      assertSame(ui.view.sliceView(), requests.getLast());

      ui.panel.run("tools.cancel");
      ui.panel.close();
      afterClose.set(requests.size());
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(afterClose.get(), requests.size(), "no focus request after the panel closed");
      harness.get().close();
    });
  }

  private static RecordedServe recordedTools() {
    return new RecordedServe(
        Path.of(System.getProperty("studio.root", ".."))
            .resolve("fixtures/test-extension/recordings"));
  }
}
