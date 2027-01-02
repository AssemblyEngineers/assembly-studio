package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.plan.PlanBrowser;
import org.assemblyengine.studio.workspace.plan.PlanPane;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.plan.ReceiptSummary;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceDemoPlansTest {
  private static final Path SITE =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");
  private static final String PLAN = "p-6078b9ce6df0ac89";
  private static final String RECEIPT = "r-000000000001";

  @Test
  void plansHistoryAndPaletteActionsReuseOnePaneWithoutLosingEditorWork() throws Exception {
    var catalog = SiteArtifacts.read(SITE);
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(DemoSite.open(SITE));
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      await(() ->
          view.unavailableReason("go.newest-plan") == null
              && view.unavailableReason("go.newest-receipt") == null);
      var pane = onEdt(() -> component(view, PlanPane.class));
      var editor = onEdt(() -> component(view, EditorPanel.class));
      var edited =
          onEdt(() -> {
            var editorTabs = component(editor, JTabbedPane.class);
            var buffer = component(editorTabs.getSelectedComponent(), RSyntaxTextArea.class);
            buffer.append("\nlocal unsaved edit while inspecting plans");
            assertSavedFilesHaveOneEntryPoint(view);
            view.run("view.plan");
            view.selectStoredPlan(PLAN);
            return buffer.getText();
          });
      await(() ->
          PLAN.equals(pane.selectedPlanId())
              && !pane.material().canCancel()
              && view.previewData().isPlanAvailable());
      SwingUtilities.invokeAndWait(() -> {
        assertSame(
            pane, assertInstanceOf(JTabbedPane.class, pane.getParent()).getSelectedComponent());
        var text = InspectorTestHooks.text(pane.material());
        assertTrue(text.contains("not item requirements or current world state"));
        for (String count :
            new String[] {
              "Cells to write: 453",
              "minecraft:stone_bricks: 112",
              "minecraft:smooth_stone: 253",
              "minecraft:spruce_fence: 56",
              "minecraft:polished_andesite: 32",
              "Cells to confirm: 72",
              "Conflicting cells: 35"
            }) {
          assertTrue(text.contains(count), text);
        }
        assertEquals("Plan", pane.getAccessibleContext().getAccessibleName());
        assertTrue(view.previewData().isPlanAvailable());
        view.run("view.material");
        var tabs = component(pane, JTabbedPane.class);
        assertEquals("Material", tabs.getTitleAt(tabs.getSelectedIndex()));
        view.run("plan.show-history");
        openChange(named(pane, "appliedChanges", JList.class), RECEIPT);
      });
      await(() -> PlanTestHooks.isReceiptShowing(pane));
      SwingUtilities.invokeAndWait(() -> {
        assertSame(
            pane, assertInstanceOf(JTabbedPane.class, pane.getParent()).getSelectedComponent());
        assertEquals("Plan, applied change", pane.getAccessibleContext().getAccessibleName());
        assertNotNull(view.unavailableReason("view.material"));
        assertTrue(component(pane, ReceiptSummary.class).isVisible());
        assertEquals(edited, editor.currentText());
        CommandPaletteTest.chooseWithoutShortcut(view, "go.newest-plan");
      });
      await(() ->
          !PlanTestHooks.isReceiptShowing(pane)
              && catalog.plans().getFirst().id().equals(pane.selectedPlanId()));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Plan", pane.getAccessibleContext().getAccessibleName());
        CommandPaletteTest.chooseWithoutShortcut(view, "go.newest-receipt");
        assertEquals("Plan, applied change", pane.getAccessibleContext().getAccessibleName());
        assertEquals(edited, editor.currentText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Saved files share the Plan pane, so the View menu and action registry need no separate
  /// entries.
  private static void assertSavedFilesHaveOneEntryPoint(WorkspaceView view) {
    assertNull(component(view, PlanBrowser.class));
    assertTrue(
        Actions.all().stream()
            .noneMatch(action -> {
              var id = action.id();
              return id.equals("view.plans") || id.equals("view.receipts");
            }));
    var menuBar = MenuBars.build(view);
    for (int i = 0; i < menuBar.getMenuCount(); i++) {
      var menu = menuBar.getMenu(i);
      if (menu.getText().equals("View")) {
        assertTrue(
            Arrays.stream(menu.getMenuComponents())
                .filter(JMenuItem.class::isInstance)
                .map(JMenuItem.class::cast)
                .noneMatch(
                    item -> "Receipts".equals(item.getText()) || "Plans".equals(item.getText())));
      }
    }
  }

  /// Selects the applied change `id` and presses Return on it.
  private static void openChange(JList<?> changes, String id) {
    for (int index = 0; index < changes.getModel().getSize(); index++) {
      if (PlanTestHooks.changeId(changes.getModel().getElementAt(index)).equals(id)) {
        changes.setSelectedIndex(index);
        var key = changes.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        changes
            .getActionMap()
            .get(key)
            .actionPerformed(new ActionEvent(changes, ActionEvent.ACTION_PERFORMED, "open"));
        return;
      }
    }
    fail("Missing applied change: " + id);
  }

  @Test
  void showsSelectedPlansAndReceiptsAtBothWorkspaceSizesInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      var view =
          onEdt(() -> {
            StudioTheme.install(theme);
            return new WorkspaceView(DemoSite.open(SITE));
          });
      try {
        WorkspaceTestSupport.awaitLoaded(view);
        await(() ->
            view.unavailableReason("go.newest-plan") == null
                && view.unavailableReason("go.newest-receipt") == null);
        var pane = onEdt(() -> component(view, PlanPane.class));
        for (var size : List.of(new Dimension(1440, 900), new Dimension(960, 640))) {
          SwingUtilities.invokeAndWait(() -> {
            view.setSize(size);
            view.doLayout();
            component(view, DockArea.class).doLayout();
            view.run("scene.mode-plan");
            view.selectStoredPlan(PLAN);
          });
          await(() -> PLAN.equals(pane.selectedPlanId()) && !PlanTestHooks.isReceiptShowing(pane));
          onEdt(pane::refreshRenders).get(5, TimeUnit.SECONDS);
          var suffix = size.width == 960 ? "-minimum" : "";
          ReviewScreenshotTest.shoot("site-plan-workspace" + suffix, theme, view, size);
          SwingUtilities.invokeAndWait(() -> view.run("go.newest-receipt"));
          await(() ->
              PlanTestHooks.isReceiptShowing(pane)
                  && !named(pane, "receiptRollback", JButton.class)
                      .getToolTipText()
                      .startsWith("Reading"));
          ReviewScreenshotTest.shoot("site-receipt-workspace" + suffix, theme, view, size);
        }
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static <T extends Component> T named(Component root, String name, Class<T> type) {
    if (name.equals(root.getName())) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends Component> T component(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = component(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// A render command of another form than Studio's own still says it finished, and never reads a
  /// plan or a view it does not name.
  @Test
  void aFinishedRenderOfAnotherFormSaysOnlyThatItFinished() {
    var other = new Invocation(SITE.resolve("ae"), SITE, List.of("render", PLAN));
    assertEquals(
        "Render finished. It shows in Render and under Renders in the Plan pane.",
        PlanTestHooks.renderSentence(List.of(other)));
    assertEquals(
        "Render finished: 2 views. They show in Render and under Renders in the Plan pane.",
        PlanTestHooks.renderSentence(List.of(other, other)));
  }

  /// The status bar identifies the finished render after the Render form closes.
  @Test
  void aFinishedRenderSaysWhatItDrewAndWhereItShows() throws Exception {
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(DemoSite.open(SITE));
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var ae = SITE.resolve("ae");
      var both =
          List.of(
              RenderGeneration.invocation(ae, SITE, PLAN, "assets.zip", "iso", "change"),
              RenderGeneration.invocation(ae, SITE, PLAN, "assets.zip", "top", "change"));
      var said =
          Map.of(
              both,
              "Render finished: 2 views of plan p-6078b9ce. They show in Render and under Renders"
                  + " in the Plan pane.",
              both.subList(1, 2),
              "Render finished: the top view of plan p-6078b9ce. It shows in Render and under"
                  + " Renders in the Plan pane.");
      for (var commands : List.of(both, both.subList(1, 2))) {
        var entry =
            CommandTestHooks.submitBatch(
                new LocalCommandRuns(),
                "renderAll",
                commands,
                new LocalCommandRuns.BatchRun() {
                  public List<Invocation> invocations() {
                    return commands;
                  }

                  public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                    return new RenderBatch.Result(List.of(), false, false);
                  }

                  public void cancel() {}
                },
                15_000,
                () -> null);
        await(() -> !entry.running());
        SwingUtilities.invokeAndWait(() -> view.commandResultAction(entry));
        await(() -> statusTexts(view.statusBar()).contains(said.get(commands)));
        // Completion stays visible until another result replaces it or the builder dismisses it.
        assertTrue(onEdt(() -> view.statusBar().hasAction("status.dismiss")));
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A completion message belongs to one plan version and clears when that version is superseded.
  @Test
  void aResultNamingAPlanLeavesOnceThePlanIsDeletedOrReplaced(@TempDir Path temp) throws Exception {
    var copy = WorkspaceTestSupport.copyDemoSite(temp, "neotrains-east");
    var other = "p-b2c9f0a440a1e064";
    var plans = copy.resolve(".ae/plans");
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(DemoSite.open(copy));
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var said =
          "Render finished: the iso view of plan p-6078b9ce. It shows in Render and under Renders"
              + " in the Plan pane.";
      render(view, copy, PLAN);
      await(() -> view.statusBar().message().equals(said));
      refreshSavedFiles(view);
      refreshSavedFiles(view);
      assertEquals(said, onEdt(() -> view.statusBar().message()), "an unchanged plan lost it");

      // A newer plan takes its place.
      var newer = plans.resolve("p-00000000000000aa");
      Files.createDirectories(newer);
      for (var name : List.of("manifest.json", "order.json", "registry.json"))
        Files.copy(plans.resolve(PLAN).resolve(name), newer.resolve(name));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a newer plan left it");
      assertFalse(onEdt(() -> view.statusBar().hasAction("status.dismiss")));

      // The plan is written again.
      render(view, copy, other);
      await(() -> view.statusBar().message().contains("plan p-b2c9f0a4."));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().contains("plan p-b2c9f0a4.")));
      var manifest = plans.resolve(other).resolve("manifest.json");
      Files.setLastModifiedTime(
          manifest, FileTime.from(Files.getLastModifiedTime(manifest).toInstant().plusSeconds(60)));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a rewritten plan left it");

      // The plan is deleted.
      render(view, copy, PLAN);
      await(() -> view.statusBar().message().equals(said));
      try (var files = Files.walk(plans.resolve(PLAN))) {
        for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
      }
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a deleted plan left it");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void render(WorkspaceView view, Path site, String plan) throws Exception {
    var commands =
        List.of(
            RenderGeneration.invocation(
                site.resolve("ae"), site, plan, "assets.zip", "iso", "change"));
    var entry =
        CommandTestHooks.submitBatch(
            new LocalCommandRuns(),
            "renderAll",
            commands,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return commands;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                return new RenderBatch.Result(List.of(), false, false);
              }

              public void cancel() {}
            },
            15_000,
            () -> null);
    await(() -> !entry.running());
    SwingUtilities.invokeAndWait(() -> view.commandResultAction(entry));
  }

  /// Refresh site files, and waits until the saved files it reads are read.
  private static void refreshSavedFiles(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("file.refresh-site"));
    await(() ->
        !view.statusBar().message().equals("Refreshing site files")
            && !view.loading()
            && view.statusBar().actionLabel("file.cancel-refresh") == null);
  }

  private static String statusTexts(Component root) {
    var text = new StringBuilder();
    if (root instanceof JLabel label && label.getText() != null) text.append(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(' ').append(statusTexts(child));
    return text.toString();
  }

  private static void await(BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!onEdt(ready::getAsBoolean)) {
      if (System.nanoTime() > deadline) fail("Artifact did not appear");
      Thread.sleep(10);
    }
  }

  private static <T> T onEdt(Supplier<T> operation) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> result.set(operation.get()));
    return result.get();
  }
}
