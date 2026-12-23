package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/// The queue for a preview with no size, over a pane that says when it is on screen.
class PreviewWaitTest {
  private final List<String> ran = new ArrayList<>();
  private final Pane pane = new Pane();
  private final PreviewWait wait = new PreviewWait(pane);

  @Test
  void waitingChangesRunInOrderOnceThePaneHasASize() throws Exception {
    edt(() -> {
      assertTrue(wait.unsized());
      wait.add(() -> ran.add("3d"), () -> ran.add("3d dropped"));
      wait.add(() -> ran.add("top"), () -> ran.add("top dropped"));
      assertTrue(wait.holding());
    });
    Thread.sleep(200);
    edt(() -> {
      assertEquals(List.of(), ran, "nothing runs at size zero");
      pane.setSize(400, 300);
    });

    until(() -> !ran.isEmpty());
    edt(() -> {
      assertEquals(List.of("3d", "top"), ran);
      assertFalse(wait.holding());
    });
  }

  @Test
  void aPaneHiddenBeforeItHasASizeDropsWhatWasWaiting() throws Exception {
    edt(() -> {
      wait.add(() -> ran.add("made"), () -> ran.add("dropped"));
      pane.showing = false;
    });

    until(() -> !ran.isEmpty());
    edt(() -> {
      pane.showing = true;
      pane.setSize(400, 300);
    });
    Thread.sleep(200);
    edt(() -> assertEquals(List.of("dropped"), ran));
  }

  @Test
  void aChangeMadeByAWaitingOneDoesNotQueueBehindTheRest() throws Exception {
    edt(() -> {
      wait.add(() -> ran.add(wait.holding() ? "queued" : "part of it"), () -> {});
      wait.add(() -> ran.add("next"), () -> {});
      pane.setSize(400, 300);
    });

    until(() -> ran.size() == 2);
    edt(() -> assertEquals(List.of("part of it", "next"), ran));
  }

  private static void edt(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  private void until(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var met = new boolean[1];
    while (!met[0]) {
      edt(() -> met[0] = condition.getAsBoolean());
      assertTrue(System.nanoTime() < deadline, "the queue did not move");
      Thread.sleep(10);
    }
  }

  /// A pane is on screen only inside a window, which a headless run has none of.
  private static final class Pane extends JPanel {
    private boolean showing = true;

    @Override
    public boolean isShowing() {
      return showing;
    }
  }
}
