package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.LateProcess;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.WorldCreate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewWorldTest {
  private static final Point MIN = new Point(0, -1, 0);
  private static final Point MAX = new Point(15, 15, 15);
  private static final Point MAX_NETHER = new Point(4, 255, 20);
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

  private static final String CREATE =
      "world create hall --assembly bay --dimension minecraft:overworld --min 0,-1,0 --max 15,15,15 --json";
  private static final String PUBLISH =
      """
      mkdir .ae-world bay
      printf '%s' '{"features":[],"format":2,"world":"hall"}' > .ae-world/format.json
      cat > bay/assembly.ae <<'END'
      assembly bay {
        dimension = "minecraft:overworld"
        bounds = { min = [0, -1, 0] max = [15, 15, 15] }
      }
      END
      cat > world.ae <<'END'
      world hall {
        format = 2
        language = 1
      }
      END
      """;
  private static final String CONFIRM =
      "printf '%s\\n' '{\"assembly\":\"bay\",\"world\":\"hall\"}'";

  @TempDir Path temporary;

  private NewWorld world() throws IOException {
    return new NewWorld(temporary.toRealPath().resolve("First world"), "hall", BAY);
  }

  private Engine inspector(String command) throws IOException {
    return inspector("printf '%s' '" + EMPTY + "'", command);
  }

  private Engine inspector(String probe, String command) throws IOException {
    return engine(probe, PUBLISH + CONFIRM, command);
  }

  private Engine writer(String command) throws IOException {
    return engine("printf '%s' '" + EMPTY + "'", command, "touch ../inspected; exit 2");
  }

  private Engine engine(String probe, String create, String inspect) throws IOException {
    Path executable = temporary.resolve("ae");
    Files.writeString(
        executable,
        "#!/bin/sh\nset -eu\n"
            + "if [ \"$*\" = '"
            + CREATE
            + "' ]; then\n"
            + "[ -z \"$(ls -A)\" ]\n"
            + create
            + "\nexit\nfi\n"
            + "[ \"$*\" = 'world inspect --json' ]\n"
            + "if [ ! -f world.ae ]; then "
            + probe
            + "; exit; fi\n"
            + inspect);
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
                  bounds = { min = [0, -1, 0] max = [15, 15, 15] }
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
  void theEngineForOldSitesCannotOpenTheNewWorld() throws IOException {
    var runtime = TestEngine.oldSiteRuntime();
    assumeTrue(
        Files.isExecutable(runtime.resolve("ae")),
        "run :app:installOldSiteEngine, no Engine at " + runtime);
    var request = world();
    var creation = request.creation(Engine.of(runtime));
    var refusal = assertThrows(IOException.class, creation::create);
    assertTrue(refusal.getMessage().contains("world format 2"));
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void thePinnedEngineCreatesTheReviewedFiles() throws IOException {
    var request = world();
    var opened = request.creation(Engine.of(pinnedEngine())).create();
    assertEquals(BAY, opened.assembly());
    for (var file : request.files()) assertEquals(file.text(), Files.readString(file.path()));
  }

  @Test
  void thePinnedEnginesFormatterLeavesTheReviewedFilesAsTheyAre() throws Exception {
    var ae = pinnedEngine().resolve("ae").toString();
    var far = new Point(-29_999_984, -2_032, -29_999_984);
    var farther = new Point(-29_999_000, 2_031, -29_999_000);
    for (var assembly :
        List.of(
            BAY,
            new Assembly("nether_bay", "minecraft:the_nether", new Point(-3, 0, 10), MAX_NETHER),
            new Assembly("far_bay", "minecraft:overworld", far, farther))) {
      var request = new NewWorld(temporary.toRealPath().resolve(assembly.name()), "hall", assembly);
      for (var file : request.files()) {
        Files.createDirectories(file.path().getParent());
        Files.writeString(file.path(), file.text());
      }
      var process =
          new ProcessBuilder(ae, "--json", "fmt")
              .directory(request.root().toFile())
              .redirectErrorStream(true)
              .start();
      var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(0, process.waitFor(), output);
      assertTrue(output.contains("\"rewritten\":[]"), "canonical already: " + output);
      for (var file : request.files()) assertEquals(file.text(), Files.readString(file.path()));
    }
  }

  private static Path pinnedEngine() {
    var runtime = TestEngine.runtime();
    assumeTrue(
        Files.isExecutable(runtime.resolve("ae")),
        "run :app:installEngine, no Engine at " + runtime);
    return runtime;
  }

  @Test
  void theReviewedCommandUsesTheActualValuesAndRequiresCreationPermission() throws IOException {
    var assembly = new Assembly("shed", "test:lower", new Point(-9, -8, -7), new Point(4, 5, 6));
    assertEquals(
        "world create yard --assembly shed --dimension test:lower --min -9,-8,-7 --max 4,5,6 --json",
        String.join(" ", WorldCreate.arguments("yard", assembly)));
    var engine = matching();
    var root = Files.createDirectory(world().root());
    var invocation =
        new Invocation(engine.executable(), root, WorldCreate.arguments("hall", BAY), engine);
    var result = new ProcessRunner(1024).run(invocation);
    assertTrue(result instanceof ProcessRunner.StartupFailure);
    assertFalse(Files.exists(root.resolve("world.ae")));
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
  void aWriterWithLiveChildrenCannotConfirmOrCleanUpTheNewWorld() throws IOException {
    var request = world();
    try (var process = new LateProcess("{\"assembly\":\"bay\",\"world\":\"hall\"}\n")) {
      var creation = request.new Creation(matching(), null, process.runner());
      var failure = assertThrows(IOException.class, creation::create);
      assertTrue(failure.getMessage().contains("may still be running"));
      assertTrue(Files.isDirectory(request.root()));
      assertTrue(failure.getSuppressed()[0].getMessage().contains(request.root().toString()));
    }
  }

  @Test
  void cancelBeforeWritingLeavesNoWorld() throws IOException {
    var request = world();
    var first = request.creation(matching());
    first.cancel();
    assertThrows(InterruptedIOException.class, first::create);
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void cancellationDuringCreationRetainsUnconfirmedFilesAndReportsTheFolder() throws Exception {
    var request = world();
    var marker = temporary.resolve("creating");
    var engine = writer("printf partial > world.ae\ntouch ../creating\nexec sleep 12\n");
    var stopped = cancelWhenStarted(request.creation(engine), marker);
    assertEquals("partial", Files.readString(request.root().resolve("world.ae")));
    assertTrue(stopped.getSuppressed()[0].getMessage().contains(request.root().toString()));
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
    return cancelWhenStarted(creation, marker);
  }

  private NewWorld.Cancelled cancelWhenStarted(NewWorld.Creation creation, Path marker)
      throws Exception {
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
  void failedOrMalformedCreationNeverStartsInspection() throws IOException {
    var request = world();
    for (var command :
        List.of(
            "printf '%s\\n' '{\"error\":\"refused\"}'; exit 1",
            "exit 2",
            "exit 4",
            "echo malformed",
            CONFIRM.replace("hall", "other"),
            CONFIRM.replace("bay", "shed"),
            CONFIRM + "; echo unexpected >&2",
            CONFIRM + "; exit 1",
            CONFIRM.replace("%s\\n", "%s"),
            CONFIRM)) {
      assertThrows(IOException.class, () -> request.creation(writer(command)).create());
      assertFalse(Files.exists(request.root()));
      assertFalse(Files.exists(temporary.resolve("inspected")));
    }
  }

  @Test
  void unconfirmedOrChangedFilesSurviveAndAreReported() throws IOException {
    for (var command :
        List.of(
            "mkdir bay; printf incomplete > bay/assembly.ae; exit 4",
            PUBLISH + "exit 1",
            PUBLISH + CONFIRM.replace("hall", "other"),
            PUBLISH + "printf changed > bay/assembly.ae\n" + CONFIRM,
            PUBLISH + "printf foreign > keep\n" + CONFIRM,
            PUBLISH + "rm world.ae\n" + CONFIRM)) {
      var request =
          new NewWorld(
              Files.createTempDirectory(temporary, "case").toRealPath().resolve("world"),
              "hall",
              BAY);
      var failure =
          assertThrows(IOException.class, () -> request.creation(writer(command)).create());
      assertTrue(failure.getSuppressed()[0].getMessage().contains(request.root().toString()));
      assertTrue(Files.exists(request.root().resolve("bay/assembly.ae")));
      assertFalse(Files.exists(request.root().resolveSibling("inspected")));
    }
  }

  @Test
  void cancelDuringCapabilityCheckLeavesDestinationAbsent() throws Exception {
    var request = world();
    var marker = temporary.resolve("probing");
    var creation = request.creation(inspector("touch '" + marker + "'; exec sleep 12", "exit 2"));
    var stopped = cancelWhenStarted(creation, marker);
    assertEquals(0, stopped.getSuppressed().length);
    assertFalse(Files.exists(request.root()));
  }

  @Test
  void unsupportedEngineCannotStartPublication() throws IOException {
    var request = world();
    for (var probe : List.of("malformed", EMPTY.replace("[2]", "[1]"), INSPECTION)) {
      var creation = request.creation(inspector("printf '%s' '" + probe + "'", "exit 2"));
      var failure = assertThrows(IOException.class, creation::create);
      assertTrue(failure.getMessage().contains("world format 2"));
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
    var moved = request.root().resolveSibling("moved");
    var engine =
        writer(
            PUBLISH
                + "mv '../First world' ../moved\n"
                + "mkdir '../First world'\n"
                + "printf other > '../First world/keep'\n"
                + CONFIRM);
    var failure = assertThrows(IOException.class, () -> request.creation(engine).create());
    assertTrue(failure.getSuppressed()[0].getMessage().contains(request.root().toString()));
    assertEquals("other", Files.readString(request.root().resolve("keep")));
    assertTrue(Files.exists(moved.resolve(".ae-world/format.json")));
    assertFalse(Files.exists(request.root().resolve("world.ae")));
  }
}
