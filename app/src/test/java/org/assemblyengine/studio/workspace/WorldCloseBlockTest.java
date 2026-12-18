package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.junit.jupiter.api.Test;

/// A site that can't close says what holds it and offers the way to that command.
class WorldCloseBlockTest {
  private static final Path SITE = Path.of("/sites/yard").toAbsolutePath().normalize();

  static {
    // The status bar reads its fonts from the theme when it is built.
    StudioTheme.install(Theme.DARK);
  }

  private final SiteCommandOwnership ownership = new SiteCommandOwnership(path -> path);
  private final StatusBar status = new StatusBar();
  private final AtomicInteger recoveries = new AtomicInteger();
  private final AtomicInteger runsShown = new AtomicInteger();
  private final WorldCloseBlock block =
      new WorldCloseBlock(
          SITE,
          new LocalCommandRuns(ownership),
          new MutationRuns(ownership),
          status,
          () -> null,
          entry -> runsShown.incrementAndGet(),
          recoveries::incrementAndGet);

  @Test
  void aLeaseNoCommandOwnsAsksToWaitAndOffersNothing() {
    assertNotNull(ownership.acquire(SITE));

    block.show();

    assertEquals("A command is using this site. Wait for it to finish.", status.message());
    assertNull(status.actionLabel("server.recovery"));
    assertNull(status.actionLabel("view.runs"));
  }

  @Test
  void aWorldCommandNotConfirmedStoppedOffersTheSavedResults() {
    block.show();

    assertEquals(
        "Studio can’t close this site until it can confirm the world command has stopped.",
        status.message());
    assertEquals("Inspect saved command results", status.actionLabel("server.recovery"));
    status.runAction("server.recovery");
    assertEquals(1, recoveries.get());
  }

  @Test
  void withNoLocalCommandHoldingTheSiteThereIsNoRunToShow() {
    assertFalse(block.showLocalRun());
    assertEquals(0, runsShown.get());
    assertTrue(status.message() == null || status.message().isEmpty());
  }
}
