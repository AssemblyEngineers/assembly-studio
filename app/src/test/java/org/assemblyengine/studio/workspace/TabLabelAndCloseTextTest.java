package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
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
  void theCloseQuestionShowsRelativePathsAndKeepsTheKitOnlyCase() throws Exception {
    var root = Path.of("/work/rail-yard");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var standIns = new StandIns();
      var dialogs = new DocumentDialogs(null, standIns.prompts());
      standIns.fileDialog.set((title, dialog) -> {
        assertEquals("Close site", title);
        assertEquals("/work/rail-yard", text(dialog, "documentSitePath"));
        assertEquals("plots/post.ae\nplatform.ae", text(dialog, "unsavedPaths"));
        dialog.closeButton().doClick(0);
      });
      assertEquals(
          2,
          dialogs.askCloseSite(
              "Close site",
              root,
              List.of(root.resolve("plots/post.ae"), Path.of("platform.ae")),
              false));
      standIns.fileDialog.set((_, dialog) -> {
        assertEquals("/work/rail-yard", text(dialog, "documentSitePath"));
        assertEquals("A kit has unsaved painting.", text(dialog, "unsavedKitPainting"));
        assertNull(ExtensionUiFixture.named(dialog, "unsavedPaths"));
        dialog.closeButton().doClick(0);
      });
      dialogs.askCloseSite("Close site", root, List.of(), true);
    });
  }

  @Test
  void aSingleFileFailureNamesItsSiteAndTargetWithoutABatchList() throws Exception {
    var east = Path.of("/east/rail-yard");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var details =
          DocumentDialogs.saveFailureDetails(east, east.resolve("plots/post.ae"), List.of());
      assertEquals("/east/rail-yard", text(details, "documentSitePath"));
      assertEquals("plots/post.ae", text(details, "failedSavePath"));
      assertNull(ExtensionUiFixture.named(details, "unsavedPaths"));
    });
  }

  private static String text(Component root, String name) {
    return ((JTextComponent) ExtensionUiFixture.named(root, name)).getText();
  }
}
