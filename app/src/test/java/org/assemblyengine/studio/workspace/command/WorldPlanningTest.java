package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldPlanningTest {
  private static final String ID = "p-0123456789abcdef";
  private static final String HASH = "a".repeat(64);
  private static final String DATA = "bay/data/shape.bin";
  private static final String SOLVED = "bay/data/solved/shape.solved";
  private static final String TABLE = ".ae-world/bindings/bay.json";
  private static final String START =
      "{\"event\":\"started\",\"command\":\"plan\",\"snapshot\":\"abc\",\"registry\":\"def\"}\n";
  private static final String END =
      "{\"event\":\"finished\",\"plan_id\":\""
          + ID
          + "\",\"path\":\".ae-world/plans/"
          + ID
          + "\",\"findings\":[]}\n";

  @TempDir Path root;
  private SiteScope scope;
  private final PlanDesignInputs inputs = new PlanDesignInputs("sha256:" + HASH, List.of(DATA));

  @BeforeEach
  void prepare() throws IOException {
    root = root.toRealPath();
    Files.createDirectories(root.resolve(".ae-world/bindings"));
    Files.createDirectories(root.resolve("bay/data/solved"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(root.resolve("world.ae"), "world hall {}");
    Files.writeString(root.resolve("bay/assembly.ae"), "assembly bay {}");
    Files.writeString(root.resolve("bay/floor.ae"), "floor");
    Files.writeString(root.resolve(DATA), "shape");
    Files.writeString(root.resolve("world.lock"), "{\"components\":{},\"libraries\":{}}");
    var point = new WorldInspection.Point(0, 0, 0);
    var assembly = new WorldInspection.Assembly("bay", "minecraft:overworld", point, point);
    scope =
        new SiteScope(
            root, new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), assembly, null));
  }

  @Test
  void commandsRequireTheInspectedAssemblyAndWorldPlanStore() throws IOException {
    var invocation =
        PlanGeneration.invocation(root.resolve("ae"), root, "abc", "def", "4", scope.world());
    assertEquals(
        List.of(
            "--json",
            "plan",
            "--snapshot",
            "abc",
            "--registry",
            "def",
            "--assembly",
            "bay",
            "--stage",
            "4"),
        invocation.arguments());
    assertTrue(new PlanGeneration().run(invocation).summary().contains("Invalid"));
    assertTrue(
        new PlanGeneration(scope.inspection())
            .run(PlanGeneration.invocation(root.resolve("ae"), root, "abc", "def", "4"))
            .summary()
            .contains("Invalid"));
    assertInstanceOf(
        PlanEvents.Finished.class, PlanEvents.parse(START + END, 0, "abc", "def", scope.world()));
    assertInstanceOf(PlanEvents.Invalid.class, PlanEvents.parse(START + END, 0, "abc", "def"));
    assertInstanceOf(
        PlanEvents.Invalid.class,
        PlanEvents.parse(START + END.replace(".ae-world", ".ae"), 0, "abc", "def", scope.world()));
    var manifest =
        Files.createDirectories(root.resolve(".ae-world/manifests")).resolve(HASH + ".json");
    Files.writeString(manifest, "{}");
    var defaults = CommandDefaults.load(scope, null, null, null, Set.of(CommandForm.PLAN), false);
    assertTrue(defaults.labels().get(HASH).contains("Full fetch"));
    assertEquals(
        new org.assemblyengine.studio.settings.SiteState.Region("minecraft:overworld", 0, 0, 1, 1),
        defaults.regions().current());
    assertNotNull(
        CommandForm.PLAN.readTarget(new CommandTarget(root, ID, null), defaults).refusal());
    assertNotNull(CommandForm.APPLY.readTarget(null, defaults).refusal());
    assertNotNull(CommandForm.RENDER.recheck(new CommandTarget(scope, ID, null)));
    assertTrue(
        new CommandTarget(scope, ID, null)
            .affectedBy(
                CommandForm.PLAN, root.resolve(".ae-world/history/legacy/plans").resolve(ID)));
  }

  @Test
  void launchesOnlyAfterInspectingTheFrozenEngineAndCheckingSettlement() throws IOException {
    var executable =
        Files.writeString(
            root.resolve("ae"),
            """
            #!/bin/sh
            test "$LC_ALL" = C || exit 2
            echo "$*" >> log
            case "$*" in
              'world inspect --json') cat inspection ;;
              '--json plan --snapshot abc --registry def --assembly bay --stage 4') cat result ;;
              *) exit 2 ;;
            esac
            """);
    assertTrue(executable.toFile().setExecutable(true));
    String inspection =
        """
        {"assemblies":[{"bounds":{"max":[0,0,0],"min":[0,0,0]},"dimension":"minecraft:overworld","name":"bay"}],\
        "engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world",\
        "operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
        """;
    var file = Files.writeString(root.resolve("inspection"), inspection);
    Files.writeString(root.resolve("result"), START + END);
    var reviewed = PlanGeneration.invocation(executable, root, "abc", "def", "4", scope.world());
    var command = reviewed.with(Engine.of(executable));
    var result = new PlanGeneration(scope.inspection()).run(command);
    var plan = assertInstanceOf(CommandReport.Plan.class, result.observation());
    assertEquals(ID, assertInstanceOf(PlanEvents.Finished.class, plan.result()).planId());
    var log = root.resolve("log");
    assertEquals(
        List.of("world inspect --json", String.join(" ", command.arguments())),
        Files.readAllLines(log));
    Files.delete(log);
    assertTrue(new PlanGeneration(scope.inspection()).run(reviewed).summary().contains("Invalid"));
    assertTrue(new PlanGeneration().run(command).summary().contains("Invalid"));
    assertTrue(Files.notExists(log));
    Files.writeString(
        file,
        inspection
            .replace(
                "\"operation\":null,\"path\":\"world.ae\"",
                "\"operation\":\"index\",\"path\":\".ae-world/ownership/pending.json\"")
            .replace("\"settlement\":null", "\"settlement\":\"ae world settle\""));
    assertTrue(
        new PlanGeneration(scope.inspection()).run(command).summary().contains("ae world settle"));
    Files.writeString(file, inspection.replace("\"name\":\"bay\"", "\"name\":\"other\""));
    assertTrue(new PlanGeneration(scope.inspection()).run(command).summary().contains("Invalid"));
    assertEquals(List.of("world inspect --json", "world inspect --json"), Files.readAllLines(log));
  }

  @Test
  void openingFailuresPreserveThePathAndReasonWithoutAStart() {
    String failure =
        """
        {"event":"failed","fault":{"kind":"io","message":"The world has no assembly named bay.","path":"world.ae"}}
        """;
    var parsed = PlanEvents.parse(failure, 1, "abc", "def", scope.world());
    assertEquals(
        new PlanEvents.OpeningFailure("world.ae", "The world has no assembly named bay."), parsed);
    assertInstanceOf(
        PlanEvents.OpeningFailure.class, PlanEvents.parse(failure, 4, "abc", "def", scope.world()));
    assertInstanceOf(PlanEvents.Invalid.class, PlanEvents.parse(failure, 1, "abc", "def"));
    assertInstanceOf(
        PlanEvents.Invalid.class, PlanEvents.parse(failure, 0, "abc", "def", scope.world()));
    assertInstanceOf(
        PlanEvents.Invalid.class, PlanEvents.parse(END, 0, "abc", "def", scope.world()));
    assertInstanceOf(
        PlanEvents.Invalid.class,
        PlanEvents.parse(START + failure, 1, "abc", "def", scope.world()));
  }

  @Test
  void verifiesTheWholeLockedLibraryAndItsNamedData() throws Exception {
    var manifest =
        "[[\"data/kits/wall.aekit\",\"sha256:%s\"],[\"library.json\",\"sha256:%s\"],[\"panel.ae\",\"sha256:%s\"]]"
            .formatted(hash("kit wall {}"), hash("{\"uses\":[]}"), hash("cells panel {}"));
    var digest = hash(manifest);
    var library = Path.of(".ae-world/libraries", digest);
    var kit = library.resolve("data/kits/wall.aekit");
    Files.createDirectories(root.resolve(kit).getParent());
    Files.writeString(root.resolve(kit), "kit wall {}");
    Files.writeString(root.resolve(library).resolve("library.json"), "{\"uses\":[]}");
    var design = root.resolve(library).resolve("panel.ae");
    Files.writeString(design, "cells panel {}");
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + digest + "\"}}");
    var named = new PlanDesignInputs("sha256:" + HASH, List.of(kit.toString(), DATA));
    var before = DesignFingerprint.prepare(scope, null);
    var fingerprint = DesignFingerprint.read(scope, named);
    assertEquals(fingerprint, before.settle(root, named));
    var plan =
        new SiteArtifacts.Plan(ID, Instant.EPOCH, false, true, HASH, HASH, null, HASH, null, named);
    var affected = new PlanInputScope(scope.world(), List.of(), List.of(plan));
    assertEquals(Set.of(ID), affected.affected(root, List.of(design)));
    Files.writeString(design, "cells changed {}");
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, named));
    Files.writeString(design, "cells panel {}");
    Files.writeString(root.resolve(library).resolve("extra.ae"), "cells added {}");
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, named));
    Files.delete(root.resolve(library).resolve("extra.ae"));
    Files.writeString(root.resolve(kit), "kit other {}");
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, named));
  }

  private static String hash(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void onlyAnExactWorldRunCanConfirmTheCurrentDesign() throws IOException {
    var plan =
        new SiteArtifacts.Plan(
            ID, Instant.EPOCH, false, true, HASH, HASH, null, HASH, null, inputs);
    var saved =
        new SiteState.Planned(
            ID, DesignFingerprint.read(scope, inputs), 1, HASH, HASH, inputs.manifestFingerprint());
    assertTrue(PlanDesignMatches.readWorld(scope, List.of(plan), null).matches().isEmpty());
    assertEquals(PlanDesignMatch.CONFIRMED, match(plan, saved));
    var historical =
        new SiteArtifacts.Plan(
            ID, Instant.EPOCH, false, true, HASH, HASH, null, HASH, null, inputs, true);
    assertNull(PlanDesignMatches.readWorld(scope, List.of(historical), saved).preferred());
    for (var name : List.of("world.ae", "bay/assembly.ae", "world.lock", "bay/floor.ae", DATA)) {
      var file = root.resolve(name);
      var original = Files.readString(file);
      Files.writeString(
          file, name.equals("world.lock") ? original.replace("{}", "{ }") : original + " ");
      assertEquals(PlanDesignMatch.CHANGED, match(plan, saved), name);
      Files.writeString(file, original);
    }
    Files.writeString(root.resolve("bay/new.ae"), "new");
    assertEquals(PlanDesignMatch.CHANGED, match(plan, saved));
    Files.delete(root.resolve("bay/new.ae"));
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{},\"libraries\":{\"sample\":\"sha256:" + HASH + "\"}}");
    assertEquals(PlanDesignMatch.UNREADABLE, match(plan, saved));
    var affected =
        new PlanInputScope(scope.world(), List.of(Path.of("bay/floor.ae")), List.of(plan));
    for (var name : List.of("world.ae", "bay/assembly.ae", "world.lock", "bay/new.ae", TABLE, DATA))
      assertEquals(Set.of(ID), affected.affected(root, List.of(Path.of(name))), name);
    assertEquals(
        Set.of(),
        affected.affected(root, List.of(Path.of("ae.lock"), Path.of("bay/data/other.bin"))));
  }

  private PlanDesignMatch match(SiteArtifacts.Plan plan, SiteState.Planned saved) {
    return PlanDesignMatches.readWorld(scope, List.of(plan), saved).matches().get(ID);
  }

  @Test
  void solvedDataRequiresAConsistentBindingAndInventory() throws IOException {
    var solved = new PlanDesignInputs(inputs.manifestFingerprint(), List.of(SOLVED));
    Files.writeString(root.resolve(SOLVED), "abc");
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, solved));
    String binding =
        "{\"data/solved/shape.solved\":{\"bindings\":[[\"bay.floor\",\"shape\"]],"
            + "\"file\":\"sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\"}}";
    Files.writeString(root.resolve(TABLE), binding);
    var fingerprint = DesignFingerprint.read(scope, solved);
    Files.writeString(root.resolve(TABLE), binding.replace("bay.floor", "bay.other"));
    assertTrue(!fingerprint.equals(DesignFingerprint.read(scope, solved)));
    Files.writeString(root.resolve(TABLE), binding.replace("bay.floor", "foreign.floor"));
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, solved));
    Files.writeString(root.resolve(TABLE), binding);
    Files.writeString(root.resolve("bay/data/solved/extra.solved"), "abc");
    assertThrows(IOException.class, () -> DesignFingerprint.read(scope, solved));
  }
}
