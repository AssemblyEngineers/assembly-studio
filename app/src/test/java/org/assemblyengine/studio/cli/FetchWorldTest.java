package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FetchWorldTest {
  private static final String DIGEST = "a".repeat(64);
  @TempDir Path temp;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  private Engine engine(String snapshotOutput, String registryOutput) throws IOException {
    var log = temp.resolve("log");
    var executable = temp.resolve("ae");
    Files.writeString(
        executable,
        "#!/bin/sh\necho \"$3\" >> '"
            + log
            + "'\ncase \"$3\" in\n  snapshot) printf '%s' '"
            + snapshotOutput
            + "' ;;\n  registry) printf '%s' '"
            + registryOutput
            + "' ;;\nesac\n");
    assertTrue(executable.toFile().setExecutable(true));
    return new Engine(executable.toAbsolutePath().normalize());
  }

  private static final String SNAPSHOT_OK =
      "{\"event\":\"started\",\"command\":\"fetch snapshot\",\"server\":\"main\"}\n"
          + "{\"event\":\"finished\",\"path\":\".ae/manifests/"
          + DIGEST
          + ".json\"}\n";
  private static final String REGISTRY_OK =
      "{\"event\":\"started\",\"command\":\"fetch registry\",\"server\":\"main\"}\n"
          + "{\"event\":\"finished\",\"path\":\".ae/registry/"
          + DIGEST
          + ".json\"}\n";

  private List<Invocation> commands(Engine engine) {
    return FetchWorld.invocations(
        engine,
        temp,
        machine.resolve("servers.json"),
        "main",
        "minecraft:overworld",
        "0,0,100,100");
  }

  @Test
  void buildsTheSnapshotThenTheRegistryWithExactArguments() throws IOException {
    var commands = commands(engine("", ""));
    assertEquals(
        List.of(
            "--json",
            "fetch",
            "snapshot",
            "--servers",
            machine.resolve("servers.json").toString(),
            "--server",
            "main",
            "--dimension",
            "minecraft:overworld",
            "--region",
            "0,0,100,100"),
        commands.get(0).arguments());
    assertEquals(
        List.of(
            "--json",
            "fetch",
            "registry",
            "--servers",
            machine.resolve("servers.json").toString(),
            "--server",
            "main"),
        commands.get(1).arguments());
    assertEquals(temp, commands.get(0).directory());
    assertDoesNotThrow(() -> FetchWorld.validate(commands));
  }

  @Test
  void refusesAnythingButOneSnapshotThenOneRegistryOfTheSameServer() throws IOException {
    var commands = commands(engine("", ""));
    assertThrows(
        IllegalArgumentException.class,
        () -> FetchWorld.validate(List.of(commands.get(1), commands.get(0))));
    assertThrows(
        IllegalArgumentException.class, () -> FetchWorld.validate(List.of(commands.get(0))));
    var other =
        FetchRegistry.invocation(
            commands.get(1).engine(), temp, machine.resolve("servers.json"), "other");
    assertThrows(
        IllegalArgumentException.class, () -> FetchWorld.validate(List.of(commands.get(0), other)));
    var extra = new ArrayList<>(commands.get(0).arguments());
    extra.addAll(List.of("--region", "1,1,1,1"));
    var tampered =
        new Invocation(commands.get(0).executable(), temp, extra, commands.get(0).engine());
    assertThrows(
        IllegalArgumentException.class,
        () -> FetchWorld.validate(List.of(tampered, commands.get(1))));
  }

  @ParameterizedTest
  @CsvSource({
    "overworld, minecraft:overworld",
    "minecraft:overworld, minecraft:overworld",
    "custom:overworld, custom:overworld"
  })
  void suppliesTheReviewedDimensionInComparisonForm(String written, String expected)
      throws IOException {
    var engine = engine("", "");
    var pair =
        FetchWorld.invocations(
            engine, temp, machine.resolve("servers.json"), "main", written, "0,0,100,100");

    assertEquals(expected, FetchWorld.reviewedDimension(pair, engine.executable(), temp, "main"));
  }

  @Test
  void refusesAReviewedDimensionFromAnInvalidPairOrADifferentTarget() throws IOException {
    var engine = engine("", "");
    var pair = commands(engine);
    var snapshot = pair.getFirst();
    var arguments = new ArrayList<>(snapshot.arguments());
    arguments.set(arguments.indexOf("--dimension"), "--region");
    var malformed = new Invocation(engine.executable(), temp, arguments, engine);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FetchWorld.reviewedDimension(
                List.of(malformed, pair.getLast()), engine.executable(), temp, "main"));
    assertThrows(
        IllegalArgumentException.class,
        () -> FetchWorld.reviewedDimension(pair, engine.executable(), temp, "other"));
  }

  @Test
  void runsBothInOrderAndReportsEachStoredFile() throws IOException {
    var commands = commands(engine(SNAPSHOT_OK, REGISTRY_OK));
    var result = new FetchWorld(commands).run();
    assertEquals(
        List.of(RenderBatch.Status.RENDERED, RenderBatch.Status.RENDERED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertEquals(List.of("snapshot", "registry"), Files.readAllLines(temp.resolve("log")));
    assertTrue(result.children().get(0).report().summary().contains(DIGEST));
    assertEquals(
        CommandReport.Fetch.stored(".ae/manifests/" + DIGEST + ".json"),
        result.children().get(0).report().observation());
    assertTrue(
        ((CommandReport.Fetch) result.children().get(1).report().observation())
            .path()
            .startsWith(".ae/registry/"));
    assertTrue(result.children().get(1).report().summary().startsWith("Block list saved"));
  }

  @Test
  void changedConfigurationPreventsTheFirstReviewedRead() throws Exception {
    var commands = reviewedCommands();
    Files.writeString(machine.resolve("servers.json"), "replacement");
    var result = new FetchWorld(commands).run();

    assertEquals(
        List.of(RenderBatch.Status.STOPPED, RenderBatch.Status.NOT_STARTED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertTrue(
        result.children().getFirst().report().summary().contains("servers file has changed"));
    assertFalse(Files.exists(temp.resolve("log")));
  }

  @Test
  void registryAndItsRetryRecheckTheReviewedTargetAfterSnapshot() throws Exception {
    var commands = reviewedCommands();
    var result =
        new FetchWorld(commands)
            .run((snapshot, done, total) -> {
              if (!snapshot)
                assertDoesNotThrow(
                    () -> Files.writeString(machine.resolve("servers.json"), "replacement"));
            });

    assertEquals(
        List.of(RenderBatch.Status.RENDERED, RenderBatch.Status.STOPPED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertTrue(result.children().getLast().report().summary().contains("servers file has changed"));
    assertNull(result.children().getLast().report().observation());

    var retry = new FetchWorld(commands).resumeRegistry(commands.getLast());
    assertTrue(retry.summary().contains("servers file has changed"));
    assertNull(retry.observation());
    assertEquals(List.of("snapshot"), Files.readAllLines(temp.resolve("log")));

    Files.writeString(machine.resolve("servers.json"), "{}");
    var restored = new FetchWorld(commands).resumeRegistry(commands.getLast());
    assertEquals(
        CommandReport.Fetch.stored(".ae/registry/" + DIGEST + ".json"), restored.observation());
    assertEquals(List.of("snapshot", "registry"), Files.readAllLines(temp.resolve("log")));
  }

  @Test
  void reviewedPairMustCarryTheSameTargetOnBothCommands() throws Exception {
    var commands = reviewedCommands();
    var registryWithoutTarget = commands(commands.getLast().engine()).getLast();
    assertThrows(
        IllegalArgumentException.class,
        () -> new FetchWorld(List.of(commands.getFirst(), registryWithoutTarget)));
  }

  private List<Invocation> reviewedCommands() throws Exception {
    temp = temp.toRealPath();
    machine = machine.toRealPath();
    var engine = engine(SNAPSHOT_OK, REGISTRY_OK);
    var config = Files.writeString(machine.resolve("servers.json"), "{}");
    var target = new MutationReview.ReadTarget(digest(engine.executable()), digest(config));
    return commands(engine).stream().map(command -> command.withReadTarget(target)).toList();
  }

  private static String digest(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  @Test
  void reportsEngineTileCountsThenTheUnmeasuredBlockListStage() throws IOException {
    String output =
        SNAPSHOT_OK.replace(
            "{\"event\":\"finished\"",
            "{\"event\":\"progress\",\"done\":1}\n"
                + "{\"event\":\"progress\",\"done\":3,\"total\":5}\n"
                + "{\"event\":\"progress\",\"done\":5,\"total\":5}\n"
                + "{\"event\":\"finished\"");
    var fetch = new FetchWorld(commands(engine(output, REGISTRY_OK)));
    record Stage(boolean snapshot, long done, long total) {}
    var stages = new ArrayList<Stage>();
    var result = fetch.run((snapshot, done, total) -> stages.add(new Stage(snapshot, done, total)));
    assertEquals(
        List.of(
            new Stage(true, 0, 0),
            new Stage(true, 3, 5),
            new Stage(true, 5, 5),
            new Stage(false, 0, 0)),
        stages);
    assertTrue(
        result.children().stream()
            .allMatch(child -> child.status() == RenderBatch.Status.RENDERED));
  }

  @Test
  void doesNotFetchTheRegistryWhenTheSnapshotIsNotStored() throws IOException {
    var commands = commands(engine("not events\n", REGISTRY_OK));
    var result = new FetchWorld(commands).run();
    assertEquals(
        List.of(RenderBatch.Status.STOPPED, RenderBatch.Status.NOT_STARTED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertNull(result.children().get(1).report());
    assertEquals(List.of("snapshot"), Files.readAllLines(temp.resolve("log")));
  }

  @Test
  void aBatchRunsOnlyOnce() throws IOException {
    var world = new FetchWorld(commands(engine(SNAPSHOT_OK, REGISTRY_OK)));
    world.run();
    assertThrows(IllegalStateException.class, world::run);
  }

  @Test
  void aStoredFetchNamesOnlyAFileTheStoreHolds() {
    for (var kind : List.of("snapshots", "manifests", "registry"))
      assertTrue(CommandReport.Fetch.stored(".ae/" + kind + "/" + DIGEST + ".json").stored());
    assertFalse(CommandReport.Fetch.NOT_STORED.stored());
    for (var path :
        List.of(
            "",
            ".ae/plans/" + DIGEST + ".json",
            ".ae/manifests/" + DIGEST.substring(1) + ".json",
            ".ae/manifests/" + DIGEST.toUpperCase() + ".json",
            "../.ae/manifests/" + DIGEST + ".json",
            ".ae/manifests/" + DIGEST + ".json\n"))
      assertThrows(IllegalArgumentException.class, () -> CommandReport.Fetch.stored(path), path);
  }
}
