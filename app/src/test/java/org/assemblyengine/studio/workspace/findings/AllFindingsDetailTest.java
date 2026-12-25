package org.assemblyengine.studio.workspace.findings;

import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.DesignMessagePanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.junit.jupiter.api.Test;

class AllFindingsDetailTest {
  @Test
  void anUnchangedFindingKeepsItsFocusedDisclosureAndUsesTheLatestAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var findings = openFindings();
      var generation = new AtomicInteger();
      var invoked = new AtomicInteger();
      findings.present(finding -> {
        int current = generation.incrementAndGet();
        return message(finding.message(), () -> invoked.set(current), null);
      });
      findings.refresh();
      var pane = findings.pane(() -> {});
      var selected = findings.selectedFinding();
      var message = component(pane, DesignMessagePanel.class);
      var details = component(message, JToggleButton.class);
      var detached = new AtomicBoolean();
      details.addHierarchyListener(event -> {
        if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0) detached.set(true);
      });
      try (var focus = new Focus()) {
        assertFalse(details.isSelected());
        focus.grant(details);
        details.doClick(0);
        findings.refresh();
        assertEquals(selected, findings.selectedFinding());
        assertSame(message, component(pane, DesignMessagePanel.class));
        assertTrue(details.isSelected());
        assertTrue(details.isFocusOwner());
        assertFalse(detached.get());
        component(message, JButton.class).doClick(0);
        assertEquals(2, invoked.get());
      } finally {
        findings.close();
      }
    });
  }

  @Test
  void changedActionAvailabilityReplacesTheControlAndRetiresItsCallback() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var findings = openFindings();
      var invoked = new AtomicInteger();
      var checking = new AtomicBoolean();
      String reason = "Wait for the design check.";
      findings.present(finding ->
          message(finding.message(), invoked::incrementAndGet, checking.get() ? reason : null));
      findings.refresh();
      var pane = findings.pane(() -> {});
      var repair = component(component(pane, DesignMessagePanel.class), JButton.class);
      assertTrue(Buttons.acts(repair));
      try (var focus = new Focus()) {
        focus.grant(repair);
        checking.set(true);
        findings.refresh();
        var blocked = component(component(pane, DesignMessagePanel.class), JButton.class);
        BlockedButtons.assertInert(blocked);
        assertEquals(reason, blocked.getToolTipText());
        assertSame(findings.listFocusTarget(), focus.getFocusOwner());
        repair.doClick(0);
        blocked.doClick(0);
        assertEquals(0, invoked.get());
      } finally {
        findings.close();
      }
    });
  }

  @Test
  void aFindingThatLeftCellsOutSaysHowManyUnderItsDetails() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var findings = openFindings();
      try {
        var pane = findings.pane(() -> {});
        var list = component(pane, JList.class);
        var notes = new java.util.ArrayList<String>();
        for (int i = 0; i < list.getModel().getSize(); i++) {
          list.setSelectedIndex(i);
          unlisted(pane, notes);
        }
        // One finding of the recorded site names 16 cells and leaves 40 out.
        assertEquals(List.of("40 more cells are not listed."), notes.stream().distinct().toList());
      } finally {
        findings.close();
      }
    });
  }

  private static void unlisted(Component part, List<String> notes) {
    if ("findingUnlistedNote".equals(part.getName()))
      notes.add(((javax.swing.JTextArea) part).getText());
    if (part instanceof Container container)
      for (var child : container.getComponents()) unlisted(child, notes);
  }

  private static AllFindings openFindings() {
    StudioTheme.install(Theme.DARK);
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    return new AllFindings(site, new LocalCommandRuns(), finding -> {}, run -> {});
  }

  private static DesignMessage message(String title, Runnable run, String unavailable) {
    return new DesignMessage(
        DesignMessage.Kind.FINDING,
        title,
        "Check the design and review the reported cells.",
        new DesignMessage.Action(
            DesignMessages.GO_TO_SOURCE,
            "Go to source",
            run,
            "Open the design file.",
            unavailable));
  }

  private static final class Focus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    Focus() {
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public void grant(Component target) {
      setGlobalFocusOwner(target);
    }

    @Override
    public void close() {
      grant(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  @Test
  void drawerPreservesScrollOnResizeAndStartsEachFindingAtTheTop() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var findings = openFindings();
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
