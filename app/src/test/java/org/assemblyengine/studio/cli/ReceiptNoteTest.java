package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptNoteTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String RENDER = ".ae/plans/" + PLAN + "/renders/iso.after.png";
  @TempDir Path temp;

  @Test
  void buildsFixedArgumentsAndRejectsInvalidInputs() {
    assertEquals(
        List.of("--json", "receipt", "note", PLAN, "--by", "alice", "--render", RENDER),
        ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, "alice", List.of(RENDER)).arguments());
    for (List<String> renders :
        List.of(
            List.<String>of(),
            List.of(RENDER, RENDER),
            List.of(RENDER.replace("iso", "Other")),
            List.of(RENDER.replace(PLAN, "p-1111111111111111"))))
      assertThrows(
          IllegalArgumentException.class,
          () -> ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, "alice", renders));
  }

  @Test
  void inspectorNamesMatchTheEngineInspectionRecordGrammar() {
    for (String by : List.of("a", "fixture-review", "site_lead2", "a-" + "0".repeat(62))) {
      assertTrue(ReceiptNote.isInspectorName(by), by);
      assertEquals(
          by,
          ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, by, List.of(RENDER))
              .arguments()
              .get(5));
    }
    for (String by :
        List.of("", "Fixture review", "a b", " a", "a\n", "aé", "1a", "-a", "_a", "a".repeat(65))) {
      assertFalse(ReceiptNote.isInspectorName(by), by);
      assertThrows(
          IllegalArgumentException.class,
          () -> ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, by, List.of(RENDER)));
    }
    assertFalse(ReceiptNote.isInspectorName(null));
  }

  @Test
  void rejectsForgedArgumentsBeforeStarting() throws Exception {
    Path executable = temp.resolve("ae");
    Path marker = temp.resolve("marker");
    Files.writeString(executable, "#!/bin/sh\ntouch '" + marker + "'\n");
    executable.toFile().setExecutable(true);
    var forged =
        new Invocation(
            executable,
            temp,
            List.of(
                "--json",
                "receipt",
                "note",
                PLAN,
                "--by",
                "alice",
                "--render",
                RENDER,
                "--render",
                RENDER));
    assertTrue(new ReceiptNote().run(forged).summary().contains("Invalid"));
    assertFalse(Files.exists(marker));
  }

  @Test
  void preservesEvidenceAndMarksRecordUnverified() {
    String stream =
        "{\"event\":\"started\",\"command\":\"receipt note\",\"plan_id\":\""
            + PLAN
            + "\"}\n"
            + "{\"event\":\"finished\",\"plan_id\":\""
            + PLAN
            + "\",\"path\":\".ae/reviews/"
            + PLAN
            + ".json\"}\n";
    var report =
        ReceiptNote.report(
            new ProcessRunner.Completed(stream, "diagnostic", ProcessLifecycleFixtures.exited()),
            PLAN);
    assertTrue(report.summary().contains("does not prove"));
    assertFalse(report.summary().contains("partially changed"));
    assertEquals(stream, report.stdout());
    assertEquals("diagnostic", report.stderr());
    assertTrue(
        ReceiptNote.report(
                new ProcessRunner.Nonzero(1, stream, "error", ProcessLifecycleFixtures.exited()),
                PLAN)
            .summary()
            .contains("The engine returned an unreadable result"));
    var cancelled =
        ReceiptNote.report(
            new ProcessRunner.Cancelled(
                new ProcessRunner.Evidence(OptionalInt.of(3), new byte[] {'o'}, new byte[] {'e'}),
                ProcessLifecycleFixtures.exited()),
            PLAN);
    assertEquals("o", cancelled.stdout());
    assertEquals("e", cancelled.stderr());
    assertTrue(cancelled.summary().contains("exit 3"));
    assertTrue(cancelled.summary().contains("inspection record may have been partially changed"));
    assertTrue(
        ReceiptNote.report(
                new ProcessRunner.Nonzero(3, "bad", "error", ProcessLifecycleFixtures.exited()),
                PLAN)
            .summary()
            .contains("Inspect it before retrying"));
    assertFalse(new ReceiptNote().run(null).summary().contains("partially changed"));
  }

  @Test
  void rollbackNotePutsTheFlagBeforeByAndAcceptsOnlyNamedBeforeImages() {
    String before = ".ae/plans/" + PLAN + "/renders/side_view.before.png";
    assertEquals(
        List.of(
            "--json", "receipt", "note", PLAN, "--rollback", "--by", "alice", "--render", before),
        ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, "alice", List.of(before), true)
            .arguments());
    for (String render :
        List.of(
            before.replace("before", "after"),
            before.replace("side_view", "Side"),
            before.replace(PLAN, "p-1111111111111111")))
      assertThrows(
          IllegalArgumentException.class,
          () -> ReceiptNote.invocation(Path.of("/ae"), temp, PLAN, "alice", List.of(render), true));
    assertEquals(
        List.of(
            "--json",
            "receipt",
            "note",
            PLAN,
            "--by",
            "alice",
            "--render",
            before.replace("before", "after")),
        ReceiptNote.invocation(
                Path.of("/ae"), temp, PLAN, "alice", List.of(before.replace("before", "after")))
            .arguments());
  }

  @Test
  void rollbackNoteEventsNameTheRollbackRecord() {
    String stream =
        "{\"event\":\"started\",\"command\":\"receipt note\",\"plan_id\":\""
            + PLAN
            + "\"}\n{\"event\":\"finished\",\"plan_id\":\""
            + PLAN
            + "\",\"path\":\".ae/reviews/"
            + PLAN
            + ".rollback.json\"}\n";
    assertInstanceOf(
        ReceiptNoteEvents.Finished.class, ReceiptNoteEvents.parse(stream, 0, PLAN, true));
    assertInstanceOf(
        ReceiptNoteEvents.Invalid.class, ReceiptNoteEvents.parse(stream, 0, PLAN, false));
  }
}
