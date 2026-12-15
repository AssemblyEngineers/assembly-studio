package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.event.FocusEvent;
import java.nio.file.Path;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class AllFindingsDetailTest {
  @Test
  void drawerPreservesScrollOnResizeAndStartsEachFindingAtTheTop() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var findings = new AllFindings(site, new LocalCommandRuns(), finding -> {}, run -> {});
      findings.present(finding ->
          new DesignMessage(
              DesignMessage.Kind.FINDING,
              "Review " + finding.name(),
              "Check the design and review the reported cells. ".repeat(32),
              new DesignMessage.Action(DesignMessages.GO_TO_SOURCE, "Go to source", () -> {})));
      findings.refresh();
      var pane = findings.pane(() -> {});
      pane.setSize(540, 180);
      layout(pane);

      var message = component(pane, DesignMessagePanel.class);
      var details = component(message, JToggleButton.class);
      var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, message);
      var scrollbar = ((JScrollPane) viewport.getParent()).getVerticalScrollBar();
      int listeners = details.getFocusListeners().length;
      scrollbar.setValue(scrollbar.getMaximum());
      int scrolled = viewport.getViewPosition().y;
      assertTrue(scrolled > 0);

      pane.setSize(520, 180);
      layout(pane);
      assertEquals(scrolled, viewport.getViewPosition().y);
      assertEquals(listeners, details.getFocusListeners().length);
      for (var listener : details.getFocusListeners())
        listener.focusGained(new FocusEvent(details, FocusEvent.FOCUS_GAINED));
      var bounds =
          SwingUtilities.convertRectangle(
              details.getParent(), details.getBounds(), viewport.getView());
      assertTrue(viewport.getViewRect().contains(bounds));

      scrollbar.setValue(scrollbar.getMaximum());
      component(pane, JList.class).setSelectedIndex(1);
      layout(pane);
      assertNotSame(message, component(pane, DesignMessagePanel.class));
      assertEquals(0, viewport.getViewPosition().y);
    });
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container container) layout(container);
  }
}
