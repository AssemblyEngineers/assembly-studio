package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// A slot's answer reaches only the form that asked for it, and nothing arrives after the window
/// closes. The first read is held so each test can change the slots while it runs.
@Timeout(15)
class FormSlotsTest {
  @TempDir Path site;
  private final CountDownLatch reading = new CountDownLatch(1);
  private final CountDownLatch release = new CountDownLatch(1);
  private final List<String> deliveries = new ArrayList<>();
  private FormSlots slots;

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @AfterEach
  void close() throws Exception {
    release.countDown();
    if (slots != null) SwingUtilities.invokeAndWait(slots::close);
  }

  private FormSlots slots() {
    var first = new boolean[] {true};
    var reads =
        CommandTestHooks.formReads(
            forms -> {
              boolean hold = first[0];
              first[0] = false;
              return () -> {
                if (hold) {
                  reading.countDown();
                  release.await();
                }
                return CommandFixture.recorded(site, Map.of());
              };
            },
            (failure, retry) -> deliveries.add("failed"));
    return new FormSlots(reads, new StatusBar(), (form, id, result) -> null, id -> {});
  }

  /// Releases the held read and waits until a later read, which runs after it, has answered.
  private void releaseAndSettle() throws Exception {
    var settled = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> slots.request(CommandForm.FETCH, null, selection -> settled.countDown()));
    release.countDown();
    assertTrue(settled.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {});
  }

  @Test
  void aReadForAFormThatClosesIsDropped() throws Exception {
    var form = new FakeForm("open");
    SwingUtilities.invokeAndWait(() -> {
      slots = slots();
      slots.track(CommandForm.PLAN, form, () -> deliveries.add("left"));
      slots.request(CommandForm.PLAN, null, selection -> deliveries.add("answered"));
    });
    assertTrue(reading.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(form::closeByPerson);
    releaseAndSettle();
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of("left"), deliveries));
  }

  @Test
  void aRefreshForAFormClosedAndOpenedAgainWhileReadingReachesNeither() throws Exception {
    var old = new FakeForm("old");
    var reopened = new FakeForm("reopened");
    SwingUtilities.invokeAndWait(() -> {
      slots = slots();
      slots.track(CommandForm.PLAN, old, () -> {});
      slots.refresh();
    });
    assertTrue(reading.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      // The old form's closing event is still queued when the new one takes the slot.
      old.displayable = false;
      slots.track(CommandForm.PLAN, reopened, () -> {});
    });
    releaseAndSettle();
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of(), deliveries));
  }

  @Test
  void closingTheWindowDuringAReadDropsItsAnswer() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      slots = slots();
      slots.request(CommandForm.PLAN, null, selection -> deliveries.add("answered"));
    });
    assertTrue(reading.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(slots::closeReads);
    release.countDown();
    // A closed read publishes nothing, so wait for the event queue rather than a later answer.
    Thread.sleep(200);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of(), deliveries));
  }

  private final class FakeForm implements FormSlots.Shown {
    private final String name;
    private final List<Runnable> closed = new ArrayList<>();
    private boolean displayable = true;

    FakeForm(String name) {
      this.name = name;
    }

    void closeByPerson() {
      displayable = false;
      closed.forEach(Runnable::run);
    }

    @Override
    public boolean displayable() {
      return displayable;
    }

    @Override
    public void toFront() {}

    @Override
    public Container content() {
      return null;
    }

    @Override
    public void refreshDefaults(CommandDefaults defaults) {
      deliveries.add("refreshed " + name);
    }

    @Override
    public void close() {
      displayable = false;
    }

    @Override
    public void whenClosed(Runnable closed) {
      this.closed.add(closed);
    }
  }
}
