package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteArtifactReadsTest {
  private static final String PLAN = "a".repeat(64);
  private static final String RECEIPT = "r-000000000001";
  private final List<String> shown = new ArrayList<>();
  private final CompletableFuture<String> result = new CompletableFuture<>();
  private DemoSite site;
  private final StandIns standIns = new StandIns();
  private SiteArtifactReads reads;

  @BeforeEach
  void open(@TempDir Path root) throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    site = DemoSite.openLocal(root);
    var mutations = new MutationRuns();
    reads =
        new SiteArtifactReads(
            site, new LocalCommandRuns(mutations.ownership()), mutations, standIns.deliveries());
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      reads.close();
      site.lsp().close();
    });
  }

  @Test
  void openingAReceiptSupersedesThePlanEvenWhenItsCallbackIsAlreadyQueued() throws Exception {
    // Both requests run in one event. A fast read cannot publish between the two.
    SwingUtilities.invokeAndWait(() -> {
      reads.plan(PLAN, plan -> show("plan"), result::completeExceptionally);
      assertTrue(reads.readingPlan());
      reads.receipt(RECEIPT, receipt -> show("receipt"), result::completeExceptionally);
      assertFalse(reads.readingPlan());
    });
    assertOnly("receipt");
  }

  @Test
  void aBackgroundReceiptRefreshCannotReplaceThePlanChosenAfterIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      reads.receipt(RECEIPT, receipt -> show("receipt"), result::completeExceptionally);
      reads.plan(PLAN, plan -> show("plan"), result::completeExceptionally);
      assertTrue(reads.readingPlan());
    });
    assertOnly("plan");
  }

  @Test
  void disposalRetiresBothTheListingAndTheSelectedItem() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      reads.refresh(
          null,
          SiteState.empty(),
          null,
          site::discoverEditorFiles,
          catalog -> show("catalog"),
          result::completeExceptionally);
      reads.plan(PLAN, plan -> show("plan"), result::completeExceptionally);
      assertTrue(reads.scanning());
      assertTrue(reads.readingPlan());
      reads.close();
      reads.plan(PLAN, plan -> show("closed"), result::completeExceptionally);
      assertFalse(reads.scanning());
      assertFalse(reads.readingPlan());
      assertFalse(result.isDone());
    });
  }

  @Test
  void aCompletedCatalogCannotPublishAfterClose() throws Exception {
    var ready = new LinkedBlockingQueue<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      standIns.catalog.set(ready::add);
      reads.refresh(
          null,
          SiteState.empty(),
          null,
          site::discoverEditorFiles,
          catalog -> show("catalog"),
          result::completeExceptionally);
    });
    var late = ready.poll(10, TimeUnit.SECONDS);
    assertNotNull(late);
    SwingUtilities.invokeAndWait(() -> {
      reads.close();
      late.run();
      assertFalse(reads.scanning());
      assertFalse(result.isDone());
    });
  }

  @Test
  void acceptingACatalogRetiresAQueuedSupplementalReadForTheSameSnapshot() throws Exception {
    var ready = new LinkedBlockingQueue<Runnable>();
    String selector = "0123456789abcdef".repeat(4);
    SwingUtilities.invokeAndWait(() -> {
      CommandTestHooks.tickDelivery(reads, ready::add);
      reads.snapshotTick(selector, (id, facts) -> show("old tick"));
    });
    var late = ready.poll(10, TimeUnit.SECONDS);
    assertNotNull(late);
    SwingUtilities.invokeAndWait(() -> {
      reads.clearSnapshotTick();
      reads.snapshotTick(selector, (id, facts) -> show("current tick"));
      late.run();
    });
    var current = ready.poll(10, TimeUnit.SECONDS);
    assertNotNull(current);
    SwingUtilities.invokeAndWait(current);
    assertOnly("current tick");
  }

  private void show(String kind) {
    shown.add(kind);
    result.complete(kind);
  }

  private void assertOnly(String expected) throws Exception {
    assertEquals(expected, result.get(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(List.of(expected), shown);
      assertFalse(reads.readingPlan());
    });
  }
}
