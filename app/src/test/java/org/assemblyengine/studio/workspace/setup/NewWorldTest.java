package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewWorldTest {
  private static final Point MIN = new Point(0, -1, 0);
  private static final Point MAX = new Point(15, 15, 15);
  private static final Assembly BAY = new Assembly("bay", "minecraft:overworld", MIN, MAX);
  private static final String INSPECTION =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],\
      "engine":{"features":[],"read":[2],"write":[2]},"features":[],\
      "kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
      """;

  private static final String EMPTY =
      """
      {"assemblies":[],"engine":{"features":[],"read":[2],"write":[2]},"features":[],\
      "kind":"invalid","operation":null,"path":"world.ae","reason":"Missing header","settlement":null,"world":null}
      """;

  @TempDir Path temporary;

  private NewWorld world() throws IOException {
    return new NewWorld(temporary.toRealPath().resolve("First world"), "hall", BAY);
  }

  private Engine inspector(String command) throws IOException {
    return inspector("printf '%s' '" + EMPTY + "'", command);
  }

  private Engine inspector(String probe, String command) throws IOException {
    Path executable = temporary.resolve("ae");
    Files.writeString(
        executable,
        "#!/bin/sh\nset -eu\n[ \"$*\" = 'world inspect --json' ]\n"
            + "if [ ! -f world.ae ]; then "
            + probe
            + "; exit; fi\n"
            + command);
    assertTrue(executable.toFile().setExecutable(true));
    return Engine.of(executable);
  }

  private Engine matching() throws IOException {
    return inspector("printf '%s' '" + INSPECTION + "'");
  }

  @Test
  void reviewAndPublicationContainOnlyTheThreeMandatoryFiles() throws IOException {
    var request = world();
    Path root = request.root();
    assertEquals(
        List.of(
            new NewWorld.File(
                root.resolve(".ae-world/format.json"),
                "{\"features\":[],\"format\":2,\"world\":\"hall\"}"),
            new NewWorld.File(
                root.resolve("bay/assembly.ae"),
                """
                assembly bay {
                  dimension = "minecraft:overworld"
                  bounds = {
                    min = [0, -1, 0]
                    max = [15, 15, 15]
                  }
                }
                """),
            new NewWorld.File(
                root.resolve("world.ae"),
                """
                world hall {
                  format = 2
                  language = 1
                }
                """)),
        request.files());
    assertFalse(Files.exists(root));
    var creation = request.creation(matching());
    var opened = creation.create();
    assertEquals(root, opened.format().root());
    assertEquals("hall", opened.format().world());
    assertEquals(BAY, opened.assembly());
    assertThrows(IllegalStateException.class, creation::create);
    for (var file : request.files()) assertEquals(file.text(), Files.readString(file.path()));
    try (var paths = Files.walk(root)) {
      assertEquals(6, paths.count());
    }
  }

  @Test
  void thePinnedLegacyEngineCannotOpenTheNewWorld() throws IOException {
    var runtime = TestEngine.runtime();
    assumeTrue(runtime.endsWith("9fc6bcc4c27d2eb00dce095c9c89d367d05639c3"));
    assumeTrue(Files.isExecutable(runtime.resolve("ae")));
    var request = world();
    var creation = request.creation(Engine.of(runtime));
    var refusal = assertThrows(IOException.class, creation::create);
    assertTrue(refusal.getMessage().contains("world format 2"));
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void refusesBadNamesDimensionsAndInvertedBoxesBeforeCreatingAnything() throws IOException {
    var root = world().root();
    for (var name : List.of("", "Bay", "3bay", "../bay", "bay.ae", "bay\n")) {
      assertThrows(IllegalArgumentException.class, () -> new NewWorld(root, name, BAY));
      var assembly = new Assembly(name, BAY.dimension(), MIN, MAX);
      assertThrows(IllegalArgumentException.class, () -> new NewWorld(root, "hall", assembly));
    }
    for (var name : List.of("shared", "index", "receipts")) {
      var reserved = new Assembly(name, BAY.dimension(), MIN, MAX);
      assertThrows(IllegalArgumentException.class, () -> new NewWorld(root, "hall", reserved));
      assertEquals(name, new NewWorld(root, name, BAY).world());
    }
    for (var dimension : List.of("overworld", "test:", "a:b:c", "a:\"b", "a:" + "b".repeat(255))) {
      assertThrows(IllegalArgumentException.class, () -> new Assembly("bay", dimension, MIN, MAX));
    }
    for (var corner : List.of(new Point(16, 0, 0), new Point(0, 16, 0), new Point(0, 0, 16))) {
      assertThrows(
          IllegalArgumentException.class, () -> new Assembly("bay", BAY.dimension(), corner, MAX));
    }
    assertFalse(Files.exists(root));
  }

  @Test
  void refusesExistingFoldersAliasesAndNestedWorlds() throws IOException {
    var request = world();
    var engine = matching();
    Path root = Files.createDirectory(request.root());
    assertThrows(IOException.class, () -> request.creation(engine).create());
    assertTrue(Files.isDirectory(root));
    var alias = new NewWorld(root.resolveSibling("first world"), "hall", BAY);
    assertThrows(IOException.class, () -> alias.creation(engine).create());
    var nested = new NewWorld(root.resolve("next"), "hall", BAY);
    Files.writeString(root.resolve("world.ae"), "existing");
    assertThrows(IOException.class, () -> nested.creation(engine).create());
    assertFalse(Files.exists(nested.root()));
    assertEquals("existing", Files.readString(root.resolve("world.ae")));
  }

  @Test
  void cancelBeforeWritingAndDuringPublicationLeavesNoWorld() throws Exception {
    var request = world();
    var first = request.creation(matching());
    first.cancel();
    assertThrows(InterruptedIOException.class, first::create);
    assertFalse(Files.exists(request.root()));
    var second = request.creation(matching());
    var steps =
        new Steps() {
          @Override
          public void forceFile(Path path) {
            second.cancel();
          }
        };
    ScopedValue.where(DurableFiles.STEPS, steps)
        .run(() -> assertThrows(InterruptedIOException.class, second::create));
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void cancellingInspectionDistinguishesCleanRemovalFromRetainedFiles() throws Exception {
    var request = world();
    var clean = cancelDuringInspection(request, "");
    assertEquals(0, clean.getSuppressed().length);
    assertFalse(Files.exists(request.root()));
    var retained = cancelDuringInspection(request, "printf changed > bay/assembly.ae\n");
    assertEquals("changed", Files.readString(request.root().resolve("bay/assembly.ae")));
    for (var file : request.files())
      assertTrue(retained.getSuppressed()[0].getMessage().contains(file.path().toString()));
  }

  private NewWorld.Cancelled cancelDuringInspection(NewWorld request, String edit)
      throws Exception {
    var marker = temporary.resolve("inspecting");
    Files.deleteIfExists(marker);
    var creation = request.creation(inspector(edit + "touch ../inspecting\nexec sleep 12\n"));
    var result =
        CompletableFuture.supplyAsync(
            () -> assertThrows(NewWorld.Cancelled.class, creation::create));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(10);
      assertTrue(Files.exists(marker));
    } finally {
      creation.cancel();
    }
    return result.get(5, TimeUnit.SECONDS);
  }

  @Test
  void failedPublicationRemovesOnlyItsOwnFiles() throws Exception {
    var request = world();
    var creation = request.creation(matching());
    var steps =
        new Steps() {
          @Override
          public void forceFile(Path path) throws IOException {
            if (path.endsWith("assembly.ae")) {
              Files.writeString(request.root().resolve("world.ae"), "someone else");
              throw new IOException("disk full");
            }
          }
        };
    ScopedValue.where(DurableFiles.STEPS, steps)
        .run(() -> assertThrows(IOException.class, creation::create));
    assertEquals("someone else", Files.readString(request.root().resolve("world.ae")));
    assertFalse(Files.exists(request.root().resolve("bay")));
    assertFalse(Files.exists(request.root().resolve(".ae-world")));
  }

  @Test
  void cancelDuringCapabilityCheckLeavesDestinationAbsent() throws Exception {
    var request = world();
    var marker = temporary.resolve("probing");
    var creation = request.creation(inspector("touch '" + marker + "'; exec sleep 12", "exit 2"));
    var result =
        CompletableFuture.supplyAsync(
            () -> assertThrows(NewWorld.Cancelled.class, creation::create));
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(10);
      assertTrue(Files.exists(marker));
    } finally {
      creation.cancel();
    }
    assertEquals(0, result.get(5, TimeUnit.SECONDS).getSuppressed().length);
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void unsupportedEngineCannotStartPublication() throws IOException {
    var request = world();
    for (var probe : List.of("malformed", EMPTY.replace("[2]", "[1]"), INSPECTION)) {
      var creation = request.creation(inspector("printf '%s' '" + probe + "'", "exit 2"));
      var steps =
          new Steps() {
            @Override
            public void forceFile(Path path) {
              throw new AssertionError("Unexpected publication of " + path);
            }
          };
      ScopedValue.where(DurableFiles.STEPS, steps)
          .run(() -> {
            var failure = assertThrows(IOException.class, creation::create);
            assertTrue(failure.getMessage().contains("world format 2"));
          });
      assertFalse(Files.exists(request.root()));
    }
  }

  @Test
  void oldEngineAndWrongInspectionCannotOpenOrLeaveAnUnchangedWorld() throws IOException {
    var request = world();
    for (var command :
        List.of(
            "exit 2",
            "echo malformed",
            "printf '%s' '" + INSPECTION.replace("15,15,15", "14,15,15") + "'")) {
      var creation = request.creation(inspector(command));
      assertThrows(IOException.class, creation::create);
      assertFalse(Files.exists(request.root()));
    }
  }

  @Test
  void aChangedHeaderSurvivesAnInspectionFailure() throws IOException {
    var request = world();
    var creation =
        request.creation(
            inspector("printf 'changed' > bay/assembly.ae\nprintf '%s' '" + INSPECTION + "'"));
    assertThrows(IOException.class, creation::create);
    assertEquals("changed", Files.readString(request.root().resolve("bay/assembly.ae")));
    assertTrue(Files.exists(request.root().resolve("world.ae")));
    assertTrue(Files.exists(request.root().resolve(".ae-world/format.json")));
  }

  @Test
  void replacingTheFolderDuringPublicationNeverDeletesItsReplacement() throws IOException {
    var request = world();
    var creation = request.creation(matching());
    var moved = request.root().resolveSibling("moved");
    var steps =
        new Steps() {
          @Override
          public void forceFile(Path path) throws IOException {
            Files.move(request.root(), moved);
            Files.createDirectory(request.root());
            Files.writeString(request.root().resolve("keep"), "other");
          }
        };
    ScopedValue.where(DurableFiles.STEPS, steps)
        .run(() -> assertThrows(IOException.class, creation::create));
    assertEquals("other", Files.readString(request.root().resolve("keep")));
    assertTrue(Files.exists(moved.resolve(".ae-world/format.json")));
    assertFalse(Files.exists(request.root().resolve("world.ae")));
  }

  private abstract static class Steps implements DurableFiles.Steps {
    @Override
    public void move(Path temporary, Path target, CopyOption... options) {
      throw new AssertionError();
    }

    @Override
    public void forceFolder(Path folder) {
      throw new AssertionError();
    }
  }
}
