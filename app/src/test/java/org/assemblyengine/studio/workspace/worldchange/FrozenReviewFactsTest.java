package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FrozenReviewFactsTest {
  private static final Path FIXTURE = Path.of("src/test/resources/mutation-evidence");

  @Test
  void stagedRollbackShowsTheTotalAndReceiptsInExecutionOrder(@TempDir Path temporary)
      throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    copyTree(FIXTURE.resolve("receipt/applied-staged/receipts"), site.resolve("receipts"));
    copyTree(FIXTURE.resolve("index/merged-staged/index"), site.resolve("index"));
    var review = review(root, site, MutationReview.Mode.ROLLBACK_STAGED, "r-000000000001");

    SwingUtilities.invokeAndWait(() -> {
      var rows = rowsFor(review);
      assertEquals(
          List.of(
              "Original Apply scope", "3 cells across 2 stages",
              "Stage 2", "r-2 · 1 cell",
              "Stage 1", "r-1 · 2 cells"),
          rows.subList(0, 6));
      assertEquals("Reversal request", rows.get(6));
      assertTrue(rows.get(7).startsWith("The engine determines the request during rollback."));
      assertEquals("World read", rows.get(8));
      assertTrue(
          rows.get(9)
              .contains(
                  "The optional world read lets Results compare cells requested for reversal"));
      assertTrue(rows.get(9).contains("original block states recorded by the rollback"));
      assertTrue(rows.get(9).contains("Cells left alone have a separate count."));
      assertTrue(rows.get(11).contains("starts with the last stage"));
    });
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
      var rows = rowsFor(review);
      assertEquals("Roll back the Apply on sandbox.", FrozenReviewFacts.heading(review));
      assertEquals(
          "Studio will ask sandbox to put back the blocks replaced by applied change r-000000000003.",
          FrozenReviewFacts.effect(review));
      // The lead names the receipt as the row under it does, by the id the command takes.
      assertEquals("r-000000000003", rows.get(rows.indexOf("Applied change") + 1));
      assertEquals(List.of("Original Apply scope", "0 cells"), rows.subList(0, 2));
      var request = rows.get(rows.indexOf("Reversal request") + 1);
      assertTrue(request.startsWith("0 cells requested for reversal."));
      assertTrue(request.contains("The original Apply made no cell request."));
      assertTrue(request.contains("ownership records"));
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
      var rows = rowsFor(review);
      assertEquals(List.of("Original Apply scope", "1 cell"), rows.subList(0, 2));
      assertTrue(rows.stream().noneMatch(text -> text.equals("Writes") || text.equals("Clears")));
      assertTrue(rows.get(rows.indexOf("Reversal request") + 1).contains("during rollback"));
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

  private static List<String> rowsFor(MutationReview review) {
    StudioTheme.install(Theme.LIGHT);
    var facts = new FrozenReviewFacts();
    facts.showReview(review, "", "", "", "File modified recorded", "", "", new JButton(), null);
    var effect = Prose.class.cast(find(facts, "mutationEffect"));
    assertEquals(FrozenReviewFacts.effect(review), effect.getText(), "the effect leads the review");
    return rowText((Container) facts.getComponent(0));
  }

  private static java.awt.Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested && find(nested, name) != null)
        return find(nested, name);
    }
    return null;
  }

  private static List<String> rowText(Container rows) {
    var text = new ArrayList<String>();
    for (var component : rows.getComponents()) {
      if (component instanceof JLabel label) text.add(label.getText());
      else if (component instanceof Prose value) text.add(value.getText());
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
