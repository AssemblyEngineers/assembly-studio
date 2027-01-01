package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.extensions.ExtensionFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Every adapter that refuses a command before it runs leaves one line about it in the log.
class AdapterRefusalLogTest {
  private static final String SERVER = "private-server";
  private static final String PLAN = "p-0123456789abcdef";

  @TempDir Path site;
  private Path root;

  private interface Command {
    void run(Path executable, WorldInspection.World world) throws Exception;
  }

  private record Case(String words, Command command) {}

  /// A world is read only under a folder reached by no link.
  @BeforeEach
  void resolveTheFolder() throws Exception {
    site = site.toRealPath();
    root = site.resolve("world");
  }

  private List<Case> cases() {
    var config = site.resolve("servers.json");
    return List.of(
        new Case(
            "plan",
            (ae, world) ->
                new PlanGeneration(world)
                    .run(
                        PlanGeneration.invocation(ae, root, "a1", "b2", "1", world.format())
                            .inWorld(world))),
        new Case(
            "receipt note",
            (ae, world) ->
                new ReceiptNote()
                    .run(
                        ReceiptNote.invocation(
                            ae,
                            root,
                            PLAN,
                            "inspector",
                            List.of(".ae-world/plans/" + PLAN + "/renders/iso.after.png"),
                            false,
                            world))),
        new Case(
            "render",
            (ae, world) ->
                new RenderGeneration()
                    .run(
                        RenderGeneration.invocation(ae, root, PLAN, "assets", "view", "after")
                            .inWorld(world))),
        new Case(
            "check",
            (ae, world) ->
                new CheckEvidence()
                    .run(
                        CheckEvidence.invocation(ae, root, "r-000000000001", "a1").inWorld(world))),
        new Case(
            "apply",
            (ae, world) ->
                new ApplyDryRun()
                    .run(ApplyDryRun.invocation(ae, root, config, SERVER, PLAN).inWorld(world))),
        new Case(
            "fetch registry",
            (ae, world) ->
                new FetchRegistry()
                    .run(FetchRegistry.invocation(ae, root, config, SERVER).inWorld(world))));
  }

  @Test
  void aCommandWhoseProgramIsNotThereIsRefusedInOneLine() throws Exception {
    var world = ExtensionFixtures.world(ExtensionFixtures.copy(root));
    var missing = site.resolve("no-such-program");
    for (var tried : cases()) {
      var log = new CapturedLog();

      tried.command().run(missing, world);

      var entries = log.from(CommandLog.class);
      assertEquals(1, entries.size(), () -> tried.words() + ": " + entries);
      var entry = entries.getFirst();
      assertTrue(entry.contains(" WARN "), entry);
      assertTrue(
          entry.contains(
              "ae "
                  + tried.words()
                  + " was refused by Studio: executable must be an absolute regular executable"
                  + " file."),
          entry);
      assertFalse(entry.contains(SERVER), entry);
    }
  }

  @Test
  void aCommandRefusedWhileStudioPreparesItIsLoggedInOneLine() throws Exception {
    var world = ExtensionFixtures.world(ExtensionFixtures.copy(root));
    var executable = Files.writeString(site.resolve("ae"), "#!/bin/sh\nexit 0\n");
    assertTrue(executable.toFile().setExecutable(true));
    for (var tried : cases()) {
      var log = new CapturedLog();

      tried.command().run(executable, world);

      var entries = log.from(CommandLog.class);
      assertEquals(1, entries.size(), () -> tried.words() + ": " + entries);
      var entry = entries.getFirst();
      assertTrue(entry.contains(" WARN "), entry);
      assertTrue(entry.contains("ae " + tried.words() + " was refused by Studio"), entry);
      assertFalse(entry.contains(SERVER), entry);
    }
  }

  @Test
  void whatTheCallerAlreadyKnowsDecidesTheOneLine() throws Exception {
    var log = new CapturedLog();
    var invocation = new Invocation(site.resolve("ae"), site, List.of("--json", "apply", SERVER));
    var lifecycle = ProcessRunner.Lifecycle.notLaunched();
    var failure = new IllegalArgumentException("quoted reply");

    CommandLog.failed(invocation, null, failure, true);
    CommandLog.failed(
        invocation, new ProcessRunner.Nonzero(2, SERVER, SERVER, lifecycle), failure, false);
    CommandLog.failed(
        invocation, new ProcessRunner.Completed("out", "errors", lifecycle), failure, false);
    CommandLog.unverified(invocation);

    var entries = log.from(CommandLog.class);
    assertEquals(3, entries.size(), entries::toString);
    var text = log.text();
    assertTrue(entries.get(0).contains(" INFO "), entries::toString);
    assertTrue(entries.get(0).endsWith("ae apply was cancelled before it started"), () -> text);
    assertTrue(entries.get(1).contains(" WARN "), entries::toString);
    assertTrue(entries.get(1).contains("ae apply completed, but Studio could not use"), () -> text);
    assertTrue(entries.get(2).contains(" WARN "), entries::toString);
    assertTrue(entries.get(2).contains("could not verify the outcome"), () -> text);
    assertFalse(text.contains("quoted reply"), () -> text);
  }
}
