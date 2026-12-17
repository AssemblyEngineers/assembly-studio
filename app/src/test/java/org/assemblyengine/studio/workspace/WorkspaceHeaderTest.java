package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class WorkspaceHeaderTest {
  @Test
  void fallbackNamesTabbedPanesOnlyInTheDockIncludingTheDrawer() throws Exception {
    var workspace = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      workspace[0] =
          new WorkspaceView(
              DemoSite.open(
                  Path.of(System.getProperty("studio.root", "."))
                      .resolve("demo/sites/neotrains-east")));
    });
    try {
      WorkspaceTestSupport.awaitLoaded(workspace[0]);
      SwingUtilities.invokeAndWait(() -> {
        var panes = workspace[0].extensionPanes();
        for (String id :
            new String[] {
              "site", "plan", "inspector", "agent", "review", "annotations", "run", "findings"
            }) {
          var spec = panes.find(id);
          var pane = spec.component();
          var tabs = assertInstanceOf(JTabbedPane.class, pane.getParent());
          assertEquals(spec.title(), tabs.getTitleAt(tabs.indexOfComponent(pane)));
          assertEquals(
              0, titleLabels(pane, spec.title()), spec.title() + " uses its dock tab title");
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(workspace[0]::dispose);
    }
  }

  private static int titleLabels(Component component, String title) {
    // The conversation names who is speaking above each reply, and that name is "Agent" too.
    if ("agentSpeaker".equals(component.getName())) return 0;
    int count = component instanceof JLabel label && title.equals(label.getText()) ? 1 : 0;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) count += titleLabels(child, title);
    }
    return count;
  }
}
