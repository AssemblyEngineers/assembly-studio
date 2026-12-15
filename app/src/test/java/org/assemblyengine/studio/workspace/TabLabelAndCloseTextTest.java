package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Tab labels distinguish files that share a name. Close and save prompts identify the site by path
/// and name the files with unsaved changes.
class TabLabelAndCloseTextTest {
  @Test
  void duplicateNamesShowTheShortestDistinguishingParents() {
    var a = Path.of("/s/line_07/sector_15/piers.ae");
    var b = Path.of("/s/line_07/sector_14/piers.ae");
    var c = Path.of("/s/line_06/sector_15/piers.ae");
    var site = Path.of("/s/site.ae");
    assertEquals(
        List.of(
            "line_07/sector_15/piers.ae",
            "sector_14/piers.ae",
            "line_06/sector_15/piers.ae",
            "site.ae"),
        EditorPanel.uniqueLabels(List.of(a, b, c, site)));
    // Closing one makes the others shorter again, and the remaining labels stay distinct.
    assertEquals(
        List.of("sector_15/piers.ae", "sector_14/piers.ae"),
        EditorPanel.uniqueLabels(List.of(a, b)));
    assertEquals(List.of("piers.ae"), EditorPanel.uniqueLabels(List.of(a)));
  }

  @Test
  void theCloseQuestionNamesTheSiteItsPathAndEachUnsavedFile() {
    var root = Path.of("/work/rail-yard");
    var text =
        WorkspaceView.closeQuestion(
            root, List.of(root.resolve("plots/post.ae"), root.resolve("platform.ae")), false);
    assertTrue(text.startsWith("Save changes in rail-yard before closing it?"), text);
    assertTrue(text.contains("/work/rail-yard"), text);
    assertTrue(text.contains("2 files have unsaved changes:"), text);
    assertTrue(text.contains("plots/post.ae") && text.contains("platform.ae"), text);
    var other = WorkspaceView.closeQuestion(Path.of("/other/rail-yard"), List.of(), true);
    assertTrue(other.contains("/other/rail-yard"), "equal folder names are told apart by path");
    assertTrue(other.contains("A kit has unsaved painting."));
  }

  @Test
  void aFailedSaveNamesItsSiteByPathAndWhatIsStillUnsavedThere() {
    var east = Path.of("/east/rail-yard");
    var text =
        WorkspaceView.saveFailureText(
            east,
            east.resolve("plots/post.ae"),
            List.of(east.resolve("plots/post.ae"), east.resolve("platform.ae")));
    assertTrue(
        text.startsWith(
            "Studio couldn’t save plots/post.ae in rail-yard. Your edits are still open."),
        text);
    assertTrue(text.contains("/east/rail-yard"), "two sites named rail-yard are told apart");
    assertTrue(text.contains("Still unsaved here:\nplots/post.ae\nplatform.ae"), text);
    var single = WorkspaceView.saveFailureText(east, east.resolve("platform.ae"), List.of());
    assertFalse(single.contains("Still unsaved"), single);
  }
}
