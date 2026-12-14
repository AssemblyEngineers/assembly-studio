package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Every divider in the workspace can be dragged at the default window size.
///
/// A pane whose minimum is its toolbar's full width pins its divider, which looks like a divider
/// that does nothing.
class DividersTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  /// Four dock splits, including the preview above the tools and Run under the editor.
  private static final int SPLIT_COUNT = 4;

  /// The least travel, in pixels, that counts as a divider the user can drag.
  private static final int MINIMUM_ROOM = 100;

  @Test
  void everyDividerHasRoomToMove() throws Exception {
    var splits = new ArrayList<JSplitPane>();
    var views = new org.assemblyengine.studio.workspace.WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      views[0] = new Screens(ROOT).workspaceView(ROOT.resolve("demo/sites/neotrains-east"));
    });
    WorkspaceTestSupport.awaitLoaded(views[0]);
    SwingUtilities.invokeAndWait(() -> {
      var view = views[0];
      view.setSize(1440, 870);
      layout(view);
      view.run("view.runs");
      layout(view);
      collect(view, splits);
    });
    assertEquals(SPLIT_COUNT, splits.size(), "the workspace's splits");
    for (var split : splits) {
      int room = split.getMaximumDividerLocation() - split.getMinimumDividerLocation();
      assertTrue(
          room >= MINIMUM_ROOM,
          "a divider between " + names(split) + " moves only " + room + " px");
    }
    SwingUtilities.invokeAndWait(views[0]::dispose);
  }

  private static String names(JSplitPane split) {
    return split.getLeftComponent().getClass().getSimpleName()
        + " and "
        + split.getRightComponent().getClass().getSimpleName();
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        layout(child);
      }
    }
  }

  private static void collect(Component component, List<JSplitPane> out) {
    if (component instanceof JSplitPane split) {
      out.add(split);
    }
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        collect(child, out);
      }
    }
  }
}
