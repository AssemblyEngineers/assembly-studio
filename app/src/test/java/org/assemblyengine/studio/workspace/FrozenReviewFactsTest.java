package org.assemblyengine.studio.workspace;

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
  @Test
  void stagedRollbackShowsTheTotalAndReceiptsInExecutionOrder(@TempDir Path temporary)
      throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    Path fixture = Path.of("src/test/resources/mutation-evidence");
    copyTree(fixture.resolve("receipt/applied-staged/receipts"), site.resolve("receipts"));
    copyTree(fixture.resolve("index/merged-staged/index"), site.resolve("index"));
    Path executable = Files.writeString(root.resolve("ae"), "fixture");
    assertTrue(executable.toFile().setExecutable(true));
    Path config =
        Files.writeString(
            root.resolve("servers.json"),
            "{\"sandbox\":{\"key\":\"fixture-only\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var review =
        MutationReview.capture(
            MutationReview.Mode.ROLLBACK_STAGED,
            executable,
            site,
            config,
            "sandbox",
            "r-000000000001");

    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var facts = new FrozenReviewFacts();
      facts.showReview(review, "", "", "", "File modified recorded", "", "", new JButton(), null);
      var rows = rowText((Container) facts.getComponent(0));
      assertEquals(
          List.of(
              "Scope", "3 cells across 2 stages",
              "Stage 2", "r-2 · 1 cells",
              "Stage 1", "r-1 · 2 cells",
              "Afterwards",
                  "Each stage gets a rollback receipt. The stages are rolled back last first.",
              "Target receipt", "r-000000000001",
              "Original server", "sandbox",
              "Receipt file", "File modified recorded"),
          rows.subList(0, 14));
    });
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
