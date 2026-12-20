package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderCameraRunsTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String BUSY = "Another command is using this site";

  @TempDir Path temp;

  @Test
  void aMoveAfterACancelWaitsForTheOldRunToLetGoOfTheSite() throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    var archive = Files.writeString(temp.resolve("assets.zip"), "archive");
    var ae = temp.resolve("ae");
    // A stand-in engine that takes a while, as a render does, and exits when it is killed.
    Files.writeString(ae, "#!/bin/sh\nexec sleep 30\n");
    Files.setPosixFilePermissions(ae, PosixFilePermissions.fromString("rwxr-xr-x"));
    var ownership = new SiteCommandOwnership();
    var runs =
        new RenderCameraRuns(site, () -> Optional.of(Engine.of(ae)), () -> archive, ownership);
    var moved = new Camera(15, 0, 100, new RenderInspection.Position(0, 0, 0));

    var first = CompletableFuture.supplyAsync(() -> runs.run(PLAN, "iso", "after", archive, moved));
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!ownership.blocked(site) && System.nanoTime() < until) Thread.sleep(20);
    assertTrue(
        ownership.blocked(site),
        "the first run holds the site: " + (first.isDone() ? first.get().summary() : "running"));

    runs.cancel();
    var second =
        CompletableFuture.supplyAsync(() -> runs.run(PLAN, "iso", "after", archive, moved));
    // The second run starts once the first has let go, and then holds the site in its turn.
    until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var firstResult = first.get(10, TimeUnit.SECONDS);
    assertFalse(firstResult.rendered());
    Thread.sleep(200);
    assertFalse(second.isDone() && second.get().summary().contains(BUSY), "no busy refusal");
    runs.cancel();
    var secondResult = second.get(10, TimeUnit.SECONDS);
    assertFalse(secondResult.summary().contains(BUSY), secondResult.summary());
  }
}
