package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JobPreviewsTest {
  private static final String JOB = "ab".repeat(32);
  private static final byte[] SOLVED = {0, -1, 5};
  @TempDir Path site;
  private Path source;
  private Path destination;
  private JobPreviews previews;

  @BeforeEach
  void prepare() throws Exception {
    source = Files.createDirectories(site.resolve(".ae/jobs/" + JOB)).resolve("solution");
    Files.write(source, SOLVED);
    destination = Files.createDirectories(site.resolve("data/solved")).resolve("cut.result");
    previews = new JobPreviews(site);
    previews.started(
        JOB, "test.module", 0, new JobClient.Binding("cut.ae", "cut", java.util.Set.of("result")));
  }

  private JobClient.Result result(Path from, Path to) {
    var move =
        new WorkspaceEdit.SolvedFile(
            from.toUri().toString(),
            to.toUri().toString(),
            site.resolve("cut.ae").toUri().toString(),
            null,
            "sha256:" + "a".repeat(64),
            null,
            "sha256:740e24b3f14ab43807d4608a08f03f82a611abed85d4f692d8a557cddc1f66a9");
    return new JobClient.Result(
        JOB,
        JobClient.Outcome.DONE,
        List.of(site.relativize(from).toString()),
        new JobClient.Report("Solved.", List.of()),
        Optional.of(new WorkspaceEdit(List.of(move))),
        Optional.empty());
  }

  @Test
  void readsOnlyTheOwnedMoveBeforeAndDuringReview() throws Exception {
    var result = result(source, destination);
    var data = ui(() -> previews.offer("test.module", result, 0));
    assertArrayEquals(SOLVED, data.read(3));
    assertThrows(IOException.class, () -> data.read(2));
    assertThrows(IllegalArgumentException.class, () -> data.read(-1));
    Files.move(source, destination);
    assertThrows(IOException.class, () -> data.read(3));
    var decisions = new ArrayList<String>();
    ui(() -> {
      data.onDecision(decisions::add);
      previews.reviewing(data, result.edit().orElseThrow());
      return null;
    });
    assertThrows(IOException.class, () -> data.read(3));
    Files.write(destination, new byte[] {2, 2, 2});
    assertThrows(IOException.class, () -> data.read(3));
    ui(() -> {
      var owner = previews.origin(JOB, 0);
      previews.decide(JOB, owner, "rejected");
      previews.decide(JOB, owner, "accepted");
      return null;
    });
    assertEquals(List.of("rejected"), decisions);
    assertFalse(ui(data::pending));
    assertThrows(IllegalStateException.class, () -> data.read(3));
  }

  // Plant: asking every offer for a solved file leaves a survey's result with nothing to review.
  @Test
  void aSurveysResultIsOfferedWithNoSolvedFileAndASolvesIsNot() throws Exception {
    var note =
        new WorkspaceEdit.DataFile(
            source.toUri().toString(),
            site.resolve("data/notes/read.txt").toUri().toString(),
            "sha256:" + "a".repeat(64));
    var result =
        new JobClient.Result(
            JOB,
            JobClient.Outcome.DONE,
            List.of(site.relativize(source).toString()),
            new JobClient.Report("Surveyed.", List.of()),
            Optional.of(new WorkspaceEdit(List.of(note))),
            Optional.empty());
    ui(() -> {
      assertNull(previews.offer("test.module", result, 0), "a solve with no solved file");
      previews.surveyStarted(JOB, "test.module", 0, "copy_style");
      var data = previews.offer("test.module", result, 0);
      assertNotNull(data);
      assertTrue(data.pending());
      return null;
    });
  }

  @Test
  void aWorldSurveyOffersOnlyAssemblyLocalDataAndRevokesItOnDecision() throws Exception {
    var root = Files.createTempDirectory(site, "world").toRealPath();
    var folder = ".ae-world/jobs/" + JOB + "/";
    Files.createDirectories(root.resolve(folder));
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    var point = new WorldInspection.Point(0, 0, 0);
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly("bay", "minecraft:overworld", point, point),
            null);
    var scoped = new JobPreviews(new SiteScope(root, world));
    var staged = Files.write(root.resolve(folder + "data-0"), SOLVED);
    var file =
        new WorkspaceEdit.DataFile(
            staged.toUri().toString(),
            root.resolve("bay/data/sample.bin").toUri().toString(),
            "sha256:740e24b3f14ab43807d4608a08f03f82a611abed85d4f692d8a557cddc1f66a9");
    var guard = new WorkspaceEdit.SurveyGuard(JOB, "sha256:" + "b".repeat(64));
    var result =
        new JobClient.Result(
            JOB,
            JobClient.Outcome.DONE,
            List.of(folder + "data-0", folder + "survey.json"),
            new JobClient.Report("Surveyed.", List.of()),
            Optional.of(new WorkspaceEdit(List.of(file, guard))),
            Optional.empty(),
            "{}");
    var data =
        ui(() -> {
          scoped.surveyStarted(JOB, "test.module", 0, "sample");
          return scoped.offer("test.module", result, 0);
        });
    assertEquals(List.of("data/sample.bin"), data.files());
    assertArrayEquals(SOLVED, data.read("data/sample.bin", 3));
    assertThrows(IllegalArgumentException.class, () -> data.read("bay/data/sample.bin", 3));
    Files.writeString(staged, "changed");
    assertThrows(IOException.class, () -> data.read("data/sample.bin", 3));
    var events = new ArrayList<String>();
    ui(() -> {
      data.onDecision(events::add);
      scoped.decide(JOB, scoped.origin(JOB, 0), "accepted");
      assertFalse(data.pending());
      events.add("published");
      return null;
    });
    assertEquals(List.of("published", "accepted"), ui(() -> List.copyOf(events)));
  }

  @Test
  void aDelayedDecisionCannotRetireTheNextRunWithTheSameId() throws Exception {
    var first = previews.origin(JOB, 0);
    ui(() -> {
      previews.started(JOB, first.component(), first.generation(), first.binding());
      var next = previews.offer(first.component(), result(source, destination), first.generation());
      previews.decide(JOB, first, "rejected");
      assertTrue(next.pending());
      assertNotSame(first, previews.origin(JOB, 0));
      return null;
    });
  }

  @Test
  void foreignMovesAndLinksDoNotGrantAReadAndReplacementInvalidatesOnlyOnce() throws Exception {
    var foreign = result(site.resolve(".ae/jobs/" + "ff".repeat(32) + "/other"), destination);
    var denied = ui(() -> previews.offer("test.module", foreign, 0));
    assertThrows(IOException.class, () -> denied.read(3));
    var result = result(source, destination);
    var data = ui(() -> previews.offer("test.module", result, 0));
    Files.move(source, destination);
    Files.createSymbolicLink(source, destination);
    assertThrows(IOException.class, () -> data.read(3));
    var decisions = new ArrayList<String>();
    ui(() -> {
      data.onDecision(decisions::add);
      var next = previews.offer("test.module", result, 0);
      next.onDecision(decisions::add);
      next.release();
      previews.discardAll();
      return null;
    });
    assertEquals(List.of("discarded"), decisions);
    assertThrows(IllegalStateException.class, () -> data.read(3));
  }

  private static <T> T ui(Callable<T> body) throws Exception {
    var task = new FutureTask<>(body);
    EventQueue.invokeAndWait(task);
    return task.get();
  }
}
