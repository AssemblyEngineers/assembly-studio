package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class View3dFrameDeliveryTest {
  @Test
  void theNewestHeldFrameIsPresentedWhenUpdatingEnds() throws Exception {
    var pane = openPane();
    try {
      var sink = frameSink(pane);
      sink.frame(frame(pane, false));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.hasFrame(), "a startup frame can arrive before the renderer is assigned");
        assertFalse(pane.showsEmptyState());
        pane.updating(true);
      });

      sink.frame(frame(pane, false));
      sink.frame(frame(pane, true));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.showsEmptyState(), "the last shown scene stays through the update");
        pane.updating(false);
        assertTrue(pane.showsEmptyState(), "ending the update admits the newest held frame");
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void aQueuedReadbackAndALateReadbackCannotInstallAfterClose() throws Exception {
    var pane = openPane();
    try {
      var sink = frameSink(pane);
      var mailbox = frameMailbox(pane);
      var queued = frame(pane, false);
      SwingUtilities.invokeAndWait(() -> {
        sink.frame(queued);
        pane.close();
      });
      sink.frame(frame(pane, false));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.hasFrame());
        assertNull(mailbox.take());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void graphicsFailureDrainsAReadbackHeldDuringAnUpdate() throws Exception {
    var pane = openPane();
    try {
      var sink = frameSink(pane);
      var mailbox = frameMailbox(pane);
      sink.frame(frame(pane, false));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.showsEmptyState());
        pane.updating(true);
      });
      sink.frame(frame(pane, true));
      sink.failed(new IllegalStateException("fixture graphics failure"));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(pane.failure());
        assertNull(mailbox.take());
      });
      sink.frame(frame(pane, false));
      SwingUtilities.invokeAndWait(() -> assertNull(mailbox.take()));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static View3dPane openPane() throws Exception {
    var open =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          var pane = new View3dPane(new TestScene(), ignored -> {});
          pane.setSize(420, 280);
          View3dPaneTest.layoutAfresh(pane);
          return pane;
        });
    SwingUtilities.invokeAndWait(open);
    return open.get();
  }

  // Use the production sink with synthetic readbacks so the event thread needs no graphics driver.
  private static RenderThread.Sink frameSink(View3dPane pane) throws ReflectiveOperationException {
    var type = Class.forName(View3dPane.class.getName() + "$FrameSink");
    var constructor = type.getDeclaredConstructor(View3dPane.class);
    constructor.setAccessible(true);
    return (RenderThread.Sink) constructor.newInstance(pane);
  }

  private static FrameMailbox frameMailbox(View3dPane pane) throws ReflectiveOperationException {
    var mailbox = View3dPane.class.getDeclaredField("frameMailbox");
    mailbox.setAccessible(true);
    return (FrameMailbox) mailbox.get(pane);
  }

  private static RenderThread.Frame frame(View3dPane pane, boolean empty)
      throws ReflectiveOperationException {
    var frame = new RenderThread.Frame();
    var params = RenderThread.Frame.class.getDeclaredField("params");
    params.setAccessible(true);
    params.set(
        frame,
        new RenderThread.Params(
            pane.camera(), RenderThread.NO_CUT, 420, 280, 1, 0, 0, 0, 0, List.of()));
    var isEmpty = RenderThread.Frame.class.getDeclaredField("empty");
    isEmpty.setAccessible(true);
    isEmpty.setBoolean(frame, empty);
    return frame;
  }
}
