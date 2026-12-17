package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.RenderThread.Frame;
import org.junit.jupiter.api.Test;

class View3dFrameDeliveryTest {
  @Test
  void theNewestHeldFrameIsPresentedWhenUpdatingEnds() throws Exception {
    var delivery = openPane();
    var pane = delivery.pane();
    var sink = delivery.sink();
    var shown = frame(pane, false);
    var superseded = frame(pane, false);
    try {
      sink.frame(shown);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.hasFrame(), "a startup frame can arrive before the renderer is assigned");
        assertFalse(pane.showsEmptyState());
        pane.updating(true);
      });

      sink.frame(superseded);
      sink.frame(frame(pane, true));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.showsEmptyState(), "the last shown scene stays through the update");
        pane.updating(false);
        assertTrue(pane.showsEmptyState(), "ending the update admits the newest held frame");
        assertEquals(List.of(superseded, shown), delivery.recycled());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void aQueuedReadbackAndALateReadbackCannotInstallAfterClose() throws Exception {
    var delivery = openPane();
    var pane = delivery.pane();
    var queued = frame(pane, false);
    var late = frame(pane, false);
    try {
      SwingUtilities.invokeAndWait(() -> {
        delivery.sink().frame(queued);
        pane.close();
        pane.close();
      });
      delivery.sink().frame(late);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.hasFrame());
        assertNull(delivery.mailbox().take());
        assertEquals(List.of(queued, late), delivery.recycled());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void graphicsFailureDrainsAReadbackHeldDuringAnUpdate() throws Exception {
    var delivery = openPane();
    var pane = delivery.pane();
    var sink = delivery.sink();
    var shown = frame(pane, false);
    var held = frame(pane, true);
    var late = frame(pane, false);
    try {
      sink.frame(shown);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.showsEmptyState());
        pane.updating(true);
      });
      sink.frame(held);
      sink.failed(new IllegalStateException("fixture graphics failure"));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(pane.failure());
        assertNull(delivery.mailbox().take());
      });
      sink.frame(late);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(delivery.mailbox().take());
        assertEquals(List.of(held, shown, late), delivery.recycled());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void closingWhileUpdatingDropsTheHeldFrameAndALateOne() throws Exception {
    var delivery = openPane();
    var pane = delivery.pane();
    var held = frame(pane, false);
    var late = frame(pane, false);
    try {
      delivery.sink().frame(frame(pane, false));
      SwingUtilities.invokeAndWait(() -> {
        pane.updating(true);
      });
      delivery.sink().frame(held);
      SwingUtilities.invokeAndWait(pane::close);
      delivery.sink().frame(late);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.hasFrame());
        assertNull(delivery.mailbox().take());
        assertTrue(delivery.recycled().containsAll(List.of(held, late)));
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  // The frame on screen is heap pixels only. Its pool belongs to the renderer that close stops, so
  // the pane lets it go rather than hand it to a thread that will draw no more.
  @Test
  void closeTakesTheShownFrameOffScreenAndALateFrameGoesBackToThePool() throws Exception {
    var delivery = openPane();
    var pane = delivery.pane();
    var shown = frame(pane, false);
    var late = frame(pane, false);
    try {
      delivery.sink().frame(shown);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.hasFrame());
        pane.close();
        assertFalse(pane.hasFrame(), "nothing is painted from a closed pane");
      });
      delivery.sink().frame(late);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(pane.hasFrame(), "a late frame cannot install after close");
        assertNull(delivery.mailbox().take());
        assertEquals(List.of(late), delivery.recycled());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private record Delivery(
      View3dPane pane, FrameMailbox mailbox, RenderThread.Sink sink, List<Frame> recycled) {}

  // Use the production sink with synthetic readbacks so the event thread needs no graphics driver.
  private static Delivery openPane() throws Exception {
    var open =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          var pane = new View3dPane(new TestScene(), ignored -> {});
          pane.setSize(420, 280);
          View3dPaneTest.layoutAfresh(pane);
          var mailbox = frameMailbox(pane);
          var recycled = new ArrayList<Frame>();
          return new Delivery(pane, mailbox, mailbox.attach(recycled::add), recycled);
        });
    SwingUtilities.invokeAndWait(open);
    return open.get();
  }

  private static FrameMailbox frameMailbox(View3dPane pane) throws ReflectiveOperationException {
    var mailbox = View3dPane.class.getDeclaredField("frameMailbox");
    mailbox.setAccessible(true);
    return (FrameMailbox) mailbox.get(pane);
  }

  private static Frame frame(View3dPane pane, boolean empty) throws ReflectiveOperationException {
    var frame = new Frame();
    var params = Frame.class.getDeclaredField("params");
    params.setAccessible(true);
    params.set(
        frame,
        new RenderThread.Params(
            pane.camera(), RenderThread.NO_CUT, 420, 280, 1, 0, 0, 0, 0, List.of()));
    var isEmpty = Frame.class.getDeclaredField("empty");
    isEmpty.setAccessible(true);
    isEmpty.setBoolean(frame, empty);
    return frame;
  }
}
