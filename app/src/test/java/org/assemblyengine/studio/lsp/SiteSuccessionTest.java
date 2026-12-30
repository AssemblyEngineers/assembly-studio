package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SiteSuccessionTest {
  private static final Path SITE = Path.of("/sites/one");
  private static final Path OTHER = Path.of("/sites/two");

  /// A process the test closes and ends by hand.
  private static final class Peer implements SiteSuccession.Member {
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private volatile boolean closing;

    Peer close() {
      closing = true;
      return this;
    }

    void end() {
      ended.complete(null);
    }

    @Override
    public boolean closing() {
      return closing;
    }

    @Override
    public CompletableFuture<Void> ended() {
      return ended;
    }

    @Override
    public Process process() {
      return null;
    }
  }

  @Test
  void enterReturnsOnlyClosedPeersOfTheSiteThatHaveNotEnded() {
    var succession = new SiteSuccession();
    var closed = new Peer();
    var inUse = new Peer();
    var ended = new Peer();
    var elsewhere = new Peer();
    succession.enter(SITE, closed);
    succession.enter(SITE, inUse);
    succession.enter(SITE, ended);
    succession.enter(OTHER, elsewhere);
    closed.close();
    ended.close().end();
    elsewhere.close();

    var next = new Peer();
    assertEquals(List.of(closed), succession.enter(SITE, next));
  }

  @Test
  void anEndedProcessLeavesAndAnEmptySiteIsRemoved() {
    var succession = new SiteSuccession();
    var first = new Peer();
    var second = new Peer();
    succession.enter(SITE, first);
    succession.enter(SITE, second);
    first.close().end();
    assertTrue(succession.holds(SITE));
    second.close().end();
    assertFalse(succession.holds(SITE));
    assertEquals(List.of(), succession.enter(SITE, new Peer()));
  }

  @Test
  void conversionWaitsOnlyForUnfinishedWritersOfTheSelectedSite() throws Exception {
    var succession = new SiteSuccession();
    var selected = new Peer();
    var unrelated = new Peer();
    succession.enter(SITE, selected);
    succession.enter(OTHER, unrelated.close());
    assertFalse(succession.awaitSite(SITE, Duration.ZERO));
    var release = new CompletableFuture<Void>();
    var started = new CompletableFuture<Void>();
    selected
        .ended()
        .thenRun(() -> {
          started.complete(null);
          release.join();
        });
    var completion = Thread.startVirtualThread(selected::end);
    try {
      started.get(5, TimeUnit.SECONDS);
      assertTrue(succession.holds(SITE));
      assertTrue(succession.awaitSite(SITE, Duration.ZERO));
      assertFalse(succession.awaitSite(OTHER, Duration.ZERO));
    } finally {
      release.complete(null);
      completion.join();
      unrelated.end();
    }
  }

  @Test
  void awaitClosedWaitsOnlyForClosedProcesses() {
    var succession = new SiteSuccession();
    var inUse = new Peer();
    var closed = new Peer();
    succession.enter(SITE, inUse);
    succession.enter(OTHER, closed);
    closed.close();
    assertFalse(succession.awaitClosed(Duration.ofMillis(20)));
    closed.end();
    assertTrue(succession.awaitClosed(Duration.ofMillis(20)), "a process still in use is no wait");
  }
}
