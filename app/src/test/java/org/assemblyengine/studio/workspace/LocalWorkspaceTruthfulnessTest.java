package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.agent.AgentDiscovery;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.workspace.agent.AgentTestHooks;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LocalWorkspaceTruthfulnessTest {
  @TempDir Path temporaryDirectory;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void localToolbarAndAgentPanelDoNotClaimDemoState() throws Exception {
    var context = new FakeContext();
    context.commands.put("plan.render", "Choose inputs and review the command in Render view…");
    context.unavailable.put("server.apply", "Engine commands are unavailable for local sites.");
    var components = new AtomicReference<Component[]>();
    SwingUtilities.invokeAndWait(() -> {
      var toolbar = new WorkspaceToolbar("local-site", WorkspaceToolbar.Mode.LOCAL, context);
      var agent =
          AgentTestHooks.agentPanel(
              false,
              context,
              () -> new AgentDiscovery.Missing("No test agent", "Configure agent.command"));
      components.set(new Component[] {toolbar, agent});
    });

    var toolbar = (Container) components.get()[0];
    assertFalse(button(toolbar, "workspacePlanAgain").isVisible());
    assertFalse(button(toolbar, "workspaceRender").isVisible());
    assertFalse(button(toolbar, "workspaceApply").isVisible());
    assertNull(find(toolbar, JLabel.class, "workspaceGuidance"));
    BlockedButtons.assertInert(button((Container) components.get()[1], "agentSend"));
    BlockedButtons.assertInert(button((Container) components.get()[1], "agentCancel"));
    assertNull(find((Container) components.get()[1], JButton.class, "agentCloseSession"));
    assertFalse(text(toolbar).contains("sandbox-1"));
    assertFalse(text((Container) components.get()[1]).contains("east_approach"));
  }

  @Test
  void localSiteTreeSelectsSiteFileAndExplainsUnavailableData() throws Exception {
    var root = Files.createDirectory(temporaryDirectory.resolve("local-site"));
    Files.writeString(root.resolve("site.ae"), "site {}\n");
    var site = DemoSite.openLocal(root);
    var treeRef = new AtomicReference<SiteTree>();
    SwingUtilities.invokeAndWait(() ->
        treeRef.set(
            new SiteTree(
                site,
                WorkspaceToolbar.Mode.LOCAL,
                new SiteTree.FileActions(
                    ignored -> {},
                    ignored -> {},
                    ignored -> {},
                    ignored -> {},
                    Runnable::run,
                    null),
                ignored -> {})));

    var tree = findTree(treeRef.get());
    var selected = (DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent();
    assertEquals(Path.of("site.ae"), ((SiteTree.Item) selected.getUserObject()).file());
    var labels = treeLabels(tree);
    assertFalse(labels.contains("Components"));
    assertFalse(labels.contains("plans"));
    assertFalse(labels.contains("receipts"));
    assertFalse(labels.contains("Open receipts"));
  }

  @Test
  void recordedDemoTreeKeepsItsInitialSelectionAndData() throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
    var treeRef = new AtomicReference<SiteTree>();
    SwingUtilities.invokeAndWait(() ->
        treeRef.set(
            new SiteTree(
                site,
                WorkspaceToolbar.Mode.RECORDED_DEMO,
                new SiteTree.FileActions(
                    ignored -> {},
                    ignored -> {},
                    ignored -> {},
                    ignored -> {},
                    Runnable::run,
                    null),
                ignored -> {})));

    var tree = findTree(treeRef.get());
    var selected = (DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent();
    assertEquals(Path.of("plots/east.ae"), ((SiteTree.Item) selected.getUserObject()).file());
    var labels = treeLabels(tree);
    assertTrue(labels.contains("east.ae"));
    assertFalse(labels.contains("Unavailable for local sites."));
    var nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot()).depthFirstEnumeration();
    var plans = new ArrayList<SiteTree.Item>();
    while (nodes.hasMoreElements()) {
      var node = (DefaultMutableTreeNode) nodes.nextElement();
      if (node.getUserObject() instanceof SiteTree.Item item && item.icon().equals("plan")) {
        plans.add(item);
      }
    }
    assertTrue(plans.isEmpty());
  }

  @Test
  void recordedToolbarAndPreviewDataIdentifySamplesWithoutAConnectedAgent() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var root = Path.of(System.getProperty("studio.root", "."));
      var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
      var context = new FakeContext();
      var toolbar = new WorkspaceToolbar(site.name(), WorkspaceToolbar.Mode.RECORDED_DEMO, context);
      var agent = AgentTestHooks.agentPanel(true, context);
      var data = new PreviewData(site.lsp(), true);
      assertEquals(site.name(), button(toolbar, "workspaceSite").getText());
      assertFalse(text(toolbar).contains("Recorded session"));
      assertFalse(text(toolbar).contains("proposal waiting"));
      assertFalse(text(toolbar).contains("sandbox-1"));
      assertTrue(text(agent).contains("Recorded sample"));
      assertTrue(text(agent).contains("Simulated"));
      assertNotNull(agent.unavailableReason("agent.start"));
      assertEquals("Recorded demo cells", PreviewTestHooks.sourceLabel(data));
      assertFalse(PreviewTestHooks.sourceLabel(data).contains("LIVE FROM EDITOR"));
    });
  }

  @ParameterizedTest
  @EnumSource(
      value = LanguageServer.State.class,
      names = "UNAVAILABLE",
      mode = EnumSource.Mode.EXCLUDE)
  void recordedServiceStatesNeverClaimAnActualProcess(LanguageServer.State state) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var root = Path.of(System.getProperty("studio.root", "."));
      var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
      site.demoLsp().setState(state);
      var status = new ServerStatus(new FakeContext());
      var statusState = ServerStatus.state(site.lsp(), true, null);
      status.update(statusState);
      assertEquals("", status.control().getText());
      var details =
          EngineTestHooks.content(status, statusState, null, null, null, site.name(), false);
      assertTrue(text((Container) details).contains("recorded demo data"));
      assertFalse(text((Container) details).contains("ae serve"));
      var banner =
          EngineTestHooks.banners(site.lsp(), ignored -> {}, true).bannerFor(Path.of("site.ae"));
      if (banner != null) {
        var container = (Container) banner;
        assertTrue(text(container).contains("Recorded demo:"));
        assertFalse(text(container).contains("Completion and hover still work"));
        assertFalse(text(container).contains("Open server log"));
        if (state == LanguageServer.State.STOPPED) {
          var reset = findButtonWithText(container, "Reset recorded demo");
          assertNotNull(reset);
          reset.doClick();
          assertEquals(LanguageServer.State.READY, site.lsp().state());
        }
      }
    });
  }

  private static JButton findButtonWithText(Container root, String label) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && label.equals(button.getText())) return button;
      if (child instanceof Container container) {
        var found = findButtonWithText(container, label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JButton button(Container root, String name) {
    var result = find(root, JButton.class, name);
    assertNotNull(result, "Missing button " + name);
    return result;
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var component : root.getComponents()) {
      if (type.isInstance(component)
          && component instanceof JComponent child
          && (name == null || name.equals(child.getName()))) {
        return type.cast(component);
      }
      if (component instanceof Container container) {
        var result = find(container, type, name);
        if (result != null) return result;
      }
    }
    return null;
  }

  private static JTree findTree(Container root) {
    var tree = find(root, JTree.class, null);
    assertNotNull(tree);
    return tree;
  }

  private static List<String> treeLabels(JTree tree) {
    var labels = new ArrayList<String>();
    var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var nodes = root.depthFirstEnumeration();
    while (nodes.hasMoreElements()) {
      var node = (DefaultMutableTreeNode) nodes.nextElement();
      if (node.getUserObject() instanceof SiteTree.Item item) labels.add(item.text());
    }
    return labels;
  }

  private static String text(Container root) {
    var result = new StringBuilder();
    for (var component : root.getComponents()) {
      if (component instanceof AbstractButton button) {
        result.append(button.getText()).append(' ');
      } else if (component instanceof JLabel label) {
        result.append(label.getText()).append(' ');
      } else if (component instanceof JTextArea area) {
        result.append(area.getText()).append(' ');
      }
      if (component instanceof Container container) result.append(text(container));
    }
    return result.toString();
  }

  private static final class FakeContext implements ActionContext {
    private final Map<String, String> unavailable = new HashMap<>();
    private final Map<String, String> commands = new HashMap<>();

    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return commands.get(id);
    }

    @Override
    public void status(String text) {}

    @Override
    public String unavailableReason(String id) {
      return unavailable.get(id);
    }
  }
}
