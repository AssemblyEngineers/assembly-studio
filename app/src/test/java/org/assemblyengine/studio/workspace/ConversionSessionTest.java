package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.WorldConversion.Layout;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConversionSessionTest {
  @TempDir Path directory;

  @Test
  void previewOnlyRestoresTheWindowItActuallyClosed() {
    var settings = new StudioPreferences(directory.resolve("preferences"));
    var reopened = new ArrayList<Layout>();
    var layout = new Layout(directory, "hall", null);
    var site = new WorldInspection.Convertible("hall", "Convert first.");
    var writers = new WorkspaceWriters();
    new ConversionSession(
            settings, CompletableFuture.completedFuture(false), writers, reopened::add)
        .reopen(layout, site);
    assertTrue(reopened.isEmpty());
    new ConversionSession(settings, CompletableFuture.completedFuture(true), writers, reopened::add)
        .reopen(layout, site);
    assertEquals(List.of(layout), reopened);
  }

  @Test
  void recentlyClosedWindowsRetainTheirWritersAcrossReplacement() throws Exception {
    var writers = new WorkspaceWriters();
    var old = new CompletableFuture<Void>();
    var next = new CompletableFuture<Void>();
    var other = new CompletableFuture<Void>();
    writers.track(directory, old);
    writers.track(directory, next);
    writers.track(directory.resolve("other"), other);
    next.complete(null);
    assertFalse(writers.awaiting(directory).isDone());
    old.complete(null);
    writers.awaiting(directory).get(5, TimeUnit.SECONDS);
    assertFalse(other.isDone());
    var settings = new StudioPreferences(directory.resolve("preferences"));
    var closed = CompletableFuture.completedFuture(false);
    var session = new ConversionSession(settings, closed, writers, layout -> {});
    session.closeAndWait(directory);
    writers.track(directory, CompletableFuture.failedFuture(new IOException("Unconfirmed exit")));
    assertThrows(IOException.class, () -> session.closeAndWait(directory));
  }
}
