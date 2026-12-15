package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SiteListenersTest {
  private static final Path SITE = Path.of("first", "site").toAbsolutePath();

  @Test
  void closingAnOldRegistrationAgainKeepsANewerRegistrationOfTheSameListener() {
    var listeners = new SiteListeners<Runnable>();
    var calls = new AtomicInteger();
    Runnable listener = calls::incrementAndGet;
    var first = listeners.add(SITE, listener);
    first.run();
    assertEquals(0, listeners.size());
    var second = listeners.add(SITE, listener);
    var third = listeners.add(SITE, listener);
    first.run();
    second.run();
    second.run();
    assertEquals(1, listeners.size());
    listeners.publish(SITE, Runnable::run);
    assertEquals(1, calls.get());
    third.run();
    assertEquals(0, listeners.size());
  }

  @Test
  void deliveryUsesAnUnlockedSiteSnapshotAndIsolatesObservers() {
    var listeners = new SiteListeners<Runnable>();
    var calls = new ArrayList<String>();
    listeners.add(
        SITE,
        () -> {
          throw new IllegalStateException("Observer failed");
        });
    listeners.add(
        SITE,
        () -> {
          assertFalse(Thread.holdsLock(listeners));
          calls.add("first");
          listeners.add(SITE, () -> calls.add("added"));
        });
    listeners.add(SITE, () -> calls.add("second"));
    listeners.add(Path.of("second", "site").toAbsolutePath(), () -> calls.add("other site"));
    listeners.publish(SITE, Runnable::run);
    assertEquals(List.of("first", "second"), calls);
    calls.clear();
    listeners.publish(SITE, Runnable::run);
    assertEquals(List.of("first", "second", "added"), calls);
  }
}
