package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ReviewFileComparisonTest {
  @BeforeAll
  static void install() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// A file with no comparison says why: its own bytes, or a copy that is not there to read.
  @Test
  void aLostCopyIsNotCalledAFileThatIsNotText() throws Exception {
    assertEquals(
        "a.aekit was deleted. Studio couldn’t read its own stored copy, so it can’t show a"
            + " line-by-line comparison.",
        note(true));
    assertEquals(
        "a.aekit was deleted. This file isn’t text, so Studio can’t show a line-by-line"
            + " comparison.",
        note(false));
  }

  private static String note(boolean lost) throws Exception {
    var said = new String[1];
    SwingUtilities.invokeAndWait(() -> {
      var comparison = new ReviewFileComparison();
      comparison.select(
          new Review.FileDiff(
              "a.aekit", FileChange.Kind.DELETED, true, false, null, null, "deleted", lost));
      said[0] = find(comparison.body()).getText();
    });
    return said[0];
  }

  private static JTextComponent find(java.awt.Component component) {
    if (component instanceof JTextComponent text) return text;
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) {
        var found = find(child);
        if (found != null) return found;
      }
    return null;
  }
}
