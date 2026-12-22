package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;

/// Explore leads with the tools that run now and folds the rest under one label.
class ExploreFoldTest {
  private static final String FIRST = "extension.fixture.action.first";
  private static final String SECOND = "extension.fixture.action.second";

  @Test
  void reasonsThatNameALocalSiteShareOneLabel() {
    assertEquals(
        "Needs a local site (2)",
        ExploreFold.label(
            List.of("Creating a design file requires a local site.", "Open a local site first.")));
  }

  @Test
  void oneSharedReasonNamesTheFoldWithoutItsPeriod() {
    assertEquals(
        "Select an element first (2)",
        ExploreFold.label(List.of("Select an element first.", "Select an element first.")));
  }

  @Test
  void differentReasonsGetTheGeneralLabel() {
    assertEquals(
        "Not available now (2)",
        ExploreFold.label(List.of("Open a local site first.", "Select an element to frame.")));
  }

  @Test
  void blockedToolsFoldBelowReadyOnesAndSearchStillFindsThem() throws Exception {
    var view = onEdt(ExploreFoldTest::openExplore);
    try {
      onEdt(() -> {
        view.siteActions()
            .register(
                SiteAction.of(FIRST, "Fixture first", () -> {})
                    .availableWhen(() -> "Open a local site first."));
        view.siteActions()
            .register(
                SiteAction.of(SECOND, "Fixture second", () -> {})
                    .availableWhen(() -> "Fixture second requires a local site."));
        return null;
      });
      onEdt(() -> {
        var explore = find(view, Explore.class, null);
        var fold = find(explore, JToggleButton.class, "exploreUnavailable");
        assertNotNull(fold, "blocked tools are folded");
        assertFalse(fold.isSelected(), "the fold starts closed");
        assertTrue(fold.isFocusable(), "the fold is reachable by keyboard");
        assertNull(find(explore, JButton.class, FIRST));
        var ready = find(explore, JButton.class, "go.element");
        assertTrue(Buttons.acts(ready));
        assertTrue(order(ready) < order(fold), "ready tools come first");

        fold.doClick(0);
        var first = find(explore, JButton.class, FIRST);
        assertNotNull(first);
        assertTrue(order(fold) < order(first), "folded tools sit under the fold");
        assertEquals(
            "Open a local site first.",
            find(explore, JTextComponent.class, FIRST + ".reason").getText());
        assertEquals(
            "Fixture second requires a local site.",
            find(explore, JTextComponent.class, SECOND + ".reason").getText());
        // The sample's Frame selection waits for a selection, not a site, so the causes differ.
        assertTrue(fold.getText().startsWith(ExploreFold.MIXED), fold.getText());

        fold.doClick(0);
        assertNull(find(explore, JButton.class, FIRST));
        find(explore, JTextField.class, null).setText("fixture first");
        assertNotNull(find(explore, JButton.class, FIRST), "search finds a folded tool");
        assertNull(find(explore, JToggleButton.class, "exploreUnavailable"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static int order(Component row) {
    return row.getParent().getComponentZOrder(row);
  }

  private static WorkspaceView openExplore() {
    StudioTheme.install(Theme.DARK);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      var view = new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east")));
      view.run("studio.explore");
      return view;
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }
}
