package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LanguageFetchRestartTest {
  private static final String INITIAL = "a".repeat(64);
  private static final String INTERRUPTED = "c".repeat(64);
  private static final String NEWEST = "b".repeat(64);
  private static final String BLOCK_LIST = "d".repeat(64);
  @TempDir Path temporary;

  @Test
  void aLateReplyFromBeforeRestartCannotReplaceANewerFetch() throws Exception {
    var site = Files.createDirectory(temporary.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.writeString(snapshots.resolve(INITIAL + ".json"), "{}");
    var log = temporary.resolve("serve.jsonl");
    var engine = StandInServe.install(temporary.resolve("engine"), temporary, log);
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    var foreground = new LinkedBlockingQueue<Runnable>();

    try (var session = new LanguageServerSession()) {
      var startup =
          EngineTestHooks.startup(
              site,
              session,
              preferences,
              WorkspaceEngine.fixed(engine),
              (path, reply) -> {},
              Runnable::run,
              foreground::add,
              message -> {});
      try {
        startup.begin();
        await(() -> INITIAL.equals(snapshot(session)), foreground);
        drain(foreground);

        var hold = Files.createFile(temporary.resolve("serve.jsonl.hold-c"));
        startup.fetched(INTERRUPTED, BLOCK_LIST);
        await(() -> logged(log, INTERRUPTED), foreground);

        // The next process is ready before Studio handles the retired request's completion.
        session.restart();
        Files.delete(hold);
        await(() -> INITIAL.equals(snapshot(session)), null);
        startup.fetched(NEWEST, null);
        await(() -> NEWEST.equals(snapshot(session)), null);
        drain(foreground);

        var chosen = new StudioPreferences.SiteContext(snapshot(session), null);
        assertEquals(NEWEST, EngineTestHooks.afterPendingFetch(startup, chosen).snapshot());
        assertEquals(NEWEST, snapshot(session));
        assertEquals(BLOCK_LIST, session.context().orElseThrow().registry().selector());
        assertTrue(preferences.siteContext(site).isEmpty());
      } finally {
        startup.close();
      }
    }
  }

  private static String snapshot(LanguageServerSession session) {
    return session.context().map(context -> context.snapshot().selector()).orElse(null);
  }

  private static boolean logged(Path log, String digest) {
    try {
      return Files.readString(log).contains(digest);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  private static void await(BooleanSupplier condition, LinkedBlockingQueue<Runnable> foreground)
      throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      if (foreground == null) {
        Thread.sleep(10);
      } else {
        var task = foreground.poll(10, TimeUnit.MILLISECONDS);
        if (task != null) task.run();
      }
    }
    assertTrue(condition.getAsBoolean(), "Timed out waiting for the engine");
  }

  private static void drain(LinkedBlockingQueue<Runnable> foreground) {
    Runnable task;
    while ((task = foreground.poll()) != null) task.run();
  }
}
