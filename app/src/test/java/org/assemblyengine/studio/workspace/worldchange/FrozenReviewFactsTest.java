package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.artifacts.ApplyRequestSize;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.RollbackScope;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrozenReviewFactsTest {
  private static final Path FIXTURE = Path.of("src/test/resources/mutation-evidence");

  @Test
  void promisesARollbackOnlyWhereStudioCanOfferOne() {
    assertEquals("Available afterwards.", FrozenReviewFacts.rollback(true, false));
    assertTrue(FrozenReviewFacts.rollback(true, true).startsWith("Studio can’t offer it"));
    assertTrue(FrozenReviewFacts.rollback(true, true).contains("ae rollback"));
    assertTrue(FrozenReviewFacts.rollback(false, true).startsWith("Studio can’t undo this."));
  }

  @Test
  void anApplyPastWhatAReviewChecksPromisesNoRollback(@TempDir Path temporary) throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(
        Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    Files.writeString(site.resolve("site.ae"), "site one_box {}\n");
    // A review checks 50,000 entries, so the record this apply adds would be past them. It reads
    // neither of the two stores that are named by their contents.
    long read;
    try (var walk = Files.walk(site)) {
      read =
          walk.filter(path -> !path.equals(site))
              .filter(path -> !path.startsWith(site.resolve(".ae/snapshots")))
              .filter(path -> !path.startsWith(site.resolve(".ae/registry")))
              .count();
    }
    while (read++ < 49_998) Files.createDirectory(site.resolve("held-" + read));
    var review = review(root, site, MutationReview.Mode.APPLY, "p-49bcd844612d72ac");
    SwingUtilities.invokeAndWait(() -> {
      var rows = rowText(factsFor(review));
      assertTrue(rows.get(rows.indexOf("Roll back") + 1).startsWith("Studio can’t offer it"));
    });
  }

  @Test
  void stagedRollbackShowsTheTotalAndReceiptsInExecutionOrder(@TempDir Path temporary)
      throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(FIXTURE.resolve("receipt/applied-staged/receipts"), site.resolve("receipts"));
    copyTree(FIXTURE.resolve("index/merged-staged/index"), site.resolve("index"));
    var review = review(root, site, MutationReview.Mode.ROLLBACK_STAGED, "r-000000000001");

    SwingUtilities.invokeAndWait(() -> {
      var facts = factsFor(review);
      assertEquals("Roll back 2 stages on sandbox?", FrozenReviewFacts.heading(review));
      assertTrue(effect(facts).contains("replaced in minecraft:overworld: up to 3 cells."));
      assertEquals(
          List.of(
              "Server",
              "sandbox, marked as a sandbox",
              "Stages",
              "2, last stage first.",
              "Left alone"),
          rowText(facts).subList(0, 5));
      var exact = rowText(facts.details());
      assertEquals(
          List.of("Stage 2", "r-2 · 1 cell", "Stage 1", "r-1 · 2 cells"),
          exact.subList(exact.indexOf("Stage 2"), exact.indexOf("Stage 2") + 4));
      var read = exact.get(exact.indexOf("World read") + 1);
      assertTrue(read.contains("original block states recorded by the rollback"));
      assertTrue(read.contains("Cells left alone have a separate count."));
    });
  }

  @Test
  void theConfirmationShowsTheSizeOfAnApplyNearTheMostTheServerTakes(@TempDir Path temporary)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(256, 100, 100);
    var review =
        MutationTestRuns.reviewAtTheMostBytes(
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            StagedOperationFixture.SERVER,
            plan.id());
    var said = new FrozenReviewFacts.Said(null, "", "", "", "", "", "", null);
    var words = new ArrayList<String>();

    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var facts = new FrozenReviewFacts();
      facts.showReview(review, said, new JButton());
      collect(facts, words);
    });

    assertTrue(words.contains("Size"), words.toString());
    assertTrue(
        words.contains(FrozenReviewFacts.closeToTooLarge(review.requestSize())), words.toString());
  }

  private static void collect(Container root, List<String> words) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label) words.add(label.getText());
      if (child instanceof JTextComponent text) words.add(text.getText());
      if (child instanceof Container container) collect(container, words);
    }
  }

  @Test
  void anApplyCloseToTheMostTheServerTakesSaysSo() {
    assertEquals("", FrozenReviewFacts.closeToTooLarge(ApplyRequestSize.Result.FITS));
    assertEquals(
        "This plan is close to the most the server takes in one request, 64 MB. If the server"
            + " refuses it, plan it again with --stage.",
        FrozenReviewFacts.closeToTooLarge(
            new ApplyRequestSize.Result(ApplyRequestSize.Verdict.CLOSE_IN_BYTES, -1)));
    assertEquals(
        "Stage 2 is close to the most the server takes in one request, 64 MB. If the server refuses"
            + " it, plan it again with a smaller --stage.",
        FrozenReviewFacts.closeToTooLarge(
            new ApplyRequestSize.Result(ApplyRequestSize.Verdict.CLOSE_IN_BYTES, 1)));
  }

  @Test
  void aCountThatCannotBeGivenNamesTheStagesTooLargeToRead() {
    assertEquals(
        "The records don’t say how many cells.",
        FrozenReviewFacts.whyNoCount(scope(false, false, false)));
    assertEquals(
        "The record of stage 2 is too large for Studio to read, so it can’t say how many cells.",
        FrozenReviewFacts.whyNoCount(scope(false, true, false)));
    assertEquals(
        "The records of stages 1 and 3 are too large for Studio to read, so it can’t say how many"
            + " cells.",
        FrozenReviewFacts.whyNoCount(scope(true, false, true)));
    var many = new boolean[13];
    Arrays.fill(many, true);
    assertEquals(
        "The records of stages 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 and 3 more are too large for Studio"
            + " to read, so it can’t say how many cells.",
        FrozenReviewFacts.whyNoCount(scope(many)));
  }

  /// Stages in the order a rollback takes them, the last first.
  private static RollbackScope scope(boolean... tooLarge) {
    var stages = new ArrayList<RollbackScope.Stage>();
    for (int i = tooLarge.length - 1; i >= 0; i--)
      stages.add(
          new RollbackScope.Stage(
              "r-00000000000" + i % 10, OptionalLong.of(i), OptionalLong.empty(), tooLarge[i]));
    return new RollbackScope(stages, true);
  }

  @Test
  void noRequestApplyShowsZeroAndExplainsWhatTheRollbackCovers(@TempDir Path temporary)
      throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(
        Path.of("src/test/resources/contracts/receipt-store/applied-index-only/receipts"),
        site.resolve("receipts"));
    copyTree(FIXTURE.resolve("index/merged-index-only/index"), site.resolve("index"));
    var review = review(root, site, MutationReview.Mode.ROLLBACK, "r-000000000003");
    SwingUtilities.invokeAndWait(() -> {
      var facts = factsFor(review);
      assertEquals("Roll back applied change r-3 on sandbox?", FrozenReviewFacts.heading(review));
      assertEquals(
          "The original Apply made no cell request. This rollback is for the ownership records."
              + " The engine saves a record in the site site folder.",
          effect(facts));
      // The heading names the change as the rest of Studio does, and Details by the ID the command
      // takes.
      var exact = rowText(facts.details());
      assertEquals("r-000000000003", exact.get(exact.indexOf("Applied change") + 1));
    });
  }

  @Test
  void originalClearsAreNotPresentedAsRollbackClears(@TempDir Path temporary) throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(FIXTURE.resolve("receipt/applied-staged/receipts"), site.resolve("receipts"));
    copyTree(FIXTURE.resolve("index/merged-staged/index"), site.resolve("index"));
    var review = review(root, site, MutationReview.Mode.ROLLBACK, "r-000000000002");
    assertTrue(review.receiptMetadata().orElseThrow().clearedCells().orElseThrow() > 0);
    SwingUtilities.invokeAndWait(() -> {
      var facts = factsFor(review);
      assertTrue(effect(facts).contains("up to 1 cell."));
      var rows = rowText(facts);
      assertTrue(rows.stream().noneMatch(text -> text.equals("Writes") || text.equals("Clears")));
      assertTrue(rows.get(rows.indexOf("Left alone") + 1).startsWith("The engine leaves a cell"));
    });
  }

  private static MutationReview review(
      Path root, Path site, MutationReview.Mode mode, String receipt) throws Exception {
    Path executable = Files.writeString(root.resolve("ae"), "fixture");
    assertTrue(executable.toFile().setExecutable(true));
    Path config =
        Files.writeString(
            root.resolve("servers.json"),
            "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return MutationReview.capture(mode, executable, site, config, "sandbox", receipt);
  }

  /// Paths and IDs a builder does not weigh stay out of what the review opens with.
  @Test
  void theFactsOnShowLeaveOutPathsPortsAndFullIds(@TempDir Path temporary) throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(FIXTURE.resolve("receipt/applied-staged/receipts"), site.resolve("receipts"));
    copyTree(FIXTURE.resolve("index/merged-staged/index"), site.resolve("index"));
    var review = review(root, site, MutationReview.Mode.ROLLBACK, "r-000000000002");
    SwingUtilities.invokeAndWait(() -> {
      var facts = factsFor(review);
      var shown = String.join(" ", rowText(facts)) + effect(facts);
      for (var exact : List.of(root.toString(), "r-000000000002", "Loopback port")) {
        assertFalse(shown.contains(exact), exact);
        assertTrue(String.join(" ", rowText(facts.details())).contains(exact), exact);
      }
    });
  }

  private static FrozenReviewFacts factsFor(MutationReview review) {
    StudioTheme.install(Theme.LIGHT);
    var facts = new FrozenReviewFacts();
    facts.showReview(
        review,
        new FrozenReviewFacts.Said(null, "", "", "", "File modified recorded", "", "", null),
        new JButton());
    return facts;
  }

  private static String effect(FrozenReviewFacts facts) {
    return ((Prose) find(facts, "mutationEffect")).getText();
  }

  private static java.awt.Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested && find(nested, name) != null)
        return find(nested, name);
    }
    return null;
  }

  private static List<String> rowText(Container root) {
    var text = new ArrayList<String>();
    for (var component : root.getComponents()) {
      if (component instanceof JLabel label) text.add(label.getText());
      else if (component instanceof Prose value && value.getName() == null)
        text.add(value.getText());
      else if (component instanceof Container nested) text.addAll(rowText(nested));
    }
    return text;
  }

  private static void copyTree(Path source, Path target) throws IOException {
    try (var entries = Files.walk(source)) {
      for (Path entry : entries.toList()) {
        Path path = target.resolve(source.relativize(entry));
        if (Files.isDirectory(entry)) Files.createDirectories(path);
        else Files.copy(entry, path);
      }
    }
  }
}
