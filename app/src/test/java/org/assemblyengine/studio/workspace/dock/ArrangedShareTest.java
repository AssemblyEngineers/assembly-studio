package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.andrewauclair.moderndocking.layouts.ApplicationLayout;
import io.github.andrewauclair.moderndocking.layouts.DockingSimplePanelNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import io.github.andrewauclair.moderndocking.layouts.WindowLayout;
import java.util.List;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ArrangedShareTest {
  private PaneLayout panes;

  @BeforeEach
  void readPanes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder")).defaultLayout();
    });
  }

  @Test
  void onlyAShareOfTheSplitIsRead() {
    assertEquals(.4, ArrangedShare.read(arrangement(.4), panes));
    for (double share : List.of(0., 1., -.5, 1.5, Double.NaN))
      assertEquals(
          Double.NaN, ArrangedShare.read(arrangement(share), panes), "a share of " + share);
  }

  @Test
  void noChosenShareLeavesTheArrangementAsItWas() {
    var arrangement = arrangement(.4);
    var root = arrangement.getMainFrameLayout().getRootNode();
    ArrangedShare.write(null, arrangement, panes, Double.NaN);
    assertSame(root, arrangement.getMainFrameLayout().getRootNode());
    assertEquals(.4, ArrangedShare.read(arrangement, panes));
  }

  private static ApplicationLayout arrangement(double share) {
    var pair =
        new DockingSplitPanelNode(
            null, pane("editor"), pane("view3d"), JSplitPane.HORIZONTAL_SPLIT, share, "");
    return new ApplicationLayout(new WindowLayout(pair));
  }

  private static DockingSimplePanelNode pane(String id) {
    return new DockingSimplePanelNode(null, id, "Pane", "", id, id);
  }
}
