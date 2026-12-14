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
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceDemoPlansTest {
  private static final Path SITE =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");
  private static final String PLAN = "p-6078b9ce6df0ac89";
  private static final String RECEIPT = "r-000000000001";

  @Test
  void planRecordsAndPaletteActionsReuseOnePaneWithoutLosingEditorWork() throws Exception {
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
      var records = onEdt(() -> component(pane.records, JList.class));
      var editor = onEdt(() -> component(view, EditorPanel.class));
      var edited =
          onEdt(() -> {
            var editorTabs = component(editor, JTabbedPane.class);
            var buffer = component(editorTabs.getSelectedComponent(), RSyntaxTextArea.class);
            buffer.append("\nlocal unsaved edit while inspecting plans");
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
                        .noneMatch(item ->
                            "Receipts".equals(item.getText()) || "Plans".equals(item.getText())));
              }
            }
            view.run("view.plan");
            select(records, PLAN);
            return buffer.getText();
          });
      await(() -> PLAN.equals(pane.selectedPlanId()) && !pane.material().canCancel());
      SwingUtilities.invokeAndWait(() -> {
        assertSame(
            pane, assertInstanceOf(JTabbedPane.class, pane.getParent()).getSelectedComponent());
        var text = pane.material().text();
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
        select(records, RECEIPT);
      });
      await(pane::isReceiptShowing);
      SwingUtilities.invokeAndWait(() -> {
        assertSame(
            pane, assertInstanceOf(JTabbedPane.class, pane.getParent()).getSelectedComponent());
        assertEquals("Plan, selected receipt", pane.getAccessibleContext().getAccessibleName());
        assertNotNull(view.unavailableReason("view.material"));
        assertTrue(component(pane, ReceiptSummary.class).isVisible());
        assertEquals(edited, editor.currentText());
        CommandPaletteTest.chooseWithoutShortcut(view, "go.newest-plan");
      });
      await(() ->
          !pane.isReceiptShowing()
              && catalog.plans().getFirst().id().equals(pane.selectedPlanId()));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Plan", pane.getAccessibleContext().getAccessibleName());
        CommandPaletteTest.chooseWithoutShortcut(view, "go.newest-receipt");
        assertEquals("Plan, selected receipt", pane.getAccessibleContext().getAccessibleName());
        assertEquals(edited, editor.currentText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void select(JList<?> records, String id) {
    for (int index = 0; index < records.getModel().getSize(); index++) {
      if (records.getModel().getElementAt(index) instanceof PlanList.Row row
          && row.id().equals(id)) {
        records.clearSelection();
        records.setSelectedIndex(index);
        return;
      }
    }
    fail("Missing record: " + id);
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
        for (var size : java.util.List.of(new Dimension(1440, 900), new Dimension(960, 640))) {
          SwingUtilities.invokeAndWait(() -> {
            view.setSize(size);
            view.doLayout();
            component(view, DockArea.class).doLayout();
            view.run("scene.mode-plan");
            select(component(pane.records, JList.class), PLAN);
          });
          await(() -> PLAN.equals(pane.selectedPlanId()) && !pane.isReceiptShowing());
          onEdt(pane::refreshRenders).get(5, TimeUnit.SECONDS);
          var suffix = size.width == 960 ? "-minimum" : "";
          ReviewScreenshotTest.shoot("site-plan-workspace" + suffix, theme, view, size);
          SwingUtilities.invokeAndWait(() -> view.run("go.newest-receipt"));
          await(() ->
              pane.isReceiptShowing()
                  && !component(component(pane, ReceiptSummary.class), JButton.class)
                      .getToolTipText()
                      .startsWith("Reading"));
          ReviewScreenshotTest.shoot("site-receipt-workspace" + suffix, theme, view, size);
        }
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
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
    var other =
        new org.assemblyengine.studio.cli.Invocation(
            SITE.resolve("ae"), SITE, java.util.List.of("render", PLAN));
    assertEquals(
        "Render finished. It shows in Render and under Renders in the Plan pane.",
        WorkspaceView.renderFinished(java.util.List.of(other)));
    assertEquals(
        "Render finished: 2 views. They show in Render and under Renders in the Plan pane.",
        WorkspaceView.renderFinished(java.util.List.of(other, other)));
  }

  /// Journey 12: the Render form closed when the render finished, and nothing on screen said so.
  /// The status bar says what was drawn and where to see it, until the builder dismisses it.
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
          java.util.List.of(
              org.assemblyengine.studio.cli.RenderGeneration.invocation(
                  ae, SITE, PLAN, "assets.zip", "iso", "change"),
              org.assemblyengine.studio.cli.RenderGeneration.invocation(
                  ae, SITE, PLAN, "assets.zip", "top", "change"));
      var said =
          java.util.Map.of(
              both,
              "Render finished: 2 views of plan p-6078b9ce. They show in Render and under Renders"
                  + " in the Plan pane.",
              both.subList(1, 2),
              "Render finished: the top view of plan p-6078b9ce. It shows in Render and under"
                  + " Renders in the Plan pane.");
      for (var commands : java.util.List.of(both, both.subList(1, 2))) {
        var entry =
            new LocalCommandRuns()
                .submitBatch(
                    "renderAll",
                    commands,
                    new LocalCommandRuns.BatchRun() {
                      public java.util.List<org.assemblyengine.studio.cli.Invocation>
                          invocations() {
                        return commands;
                      }

                      public org.assemblyengine.studio.cli.RenderBatch.Result run(
                          LocalCommandRuns.Entry progress) {
                        return new org.assemblyengine.studio.cli.RenderBatch.Result(
                            java.util.List.of(), false, false);
                      }

                      public void cancel() {}
                    },
                    15_000,
                    () -> null);
        await(() -> !entry.running());
        SwingUtilities.invokeAndWait(() -> view.commandResultAction(entry));
        await(() -> statusTexts(view.statusBar()).contains(said.get(commands)));
        // Journey 13: it was gone within seconds. It stays until replaced or dismissed.
        assertTrue(onEdt(() -> view.statusBar().hasAction("status.dismiss")));
      }
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Review of journey 13: "Render finished: … plan p-…" and "Plan created with 2 findings." stayed
  /// after the plan they name was deleted or replaced. The result holds while the plan does, and is
  /// taken back once it is deleted, written again, or a newer plan has come.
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
      java.nio.file.Files.createDirectories(newer);
      for (var name : java.util.List.of("manifest.json", "order.json", "registry.json"))
        java.nio.file.Files.copy(plans.resolve(PLAN).resolve(name), newer.resolve(name));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a newer plan left it");
      assertFalse(onEdt(() -> view.statusBar().hasAction("status.dismiss")));

      // The plan is written again.
      render(view, copy, other);
      await(() -> view.statusBar().message().contains("plan p-b2c9f0a4."));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().contains("plan p-b2c9f0a4.")));
      var manifest = plans.resolve(other).resolve("manifest.json");
      java.nio.file.Files.setLastModifiedTime(
          manifest,
          java.nio.file.attribute.FileTime.from(
              java.nio.file.Files.getLastModifiedTime(manifest).toInstant().plusSeconds(60)));
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a rewritten plan left it");

      // The plan is deleted.
      render(view, copy, PLAN);
      await(() -> view.statusBar().message().equals(said));
      try (var files = java.nio.file.Files.walk(plans.resolve(PLAN))) {
        for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList())
          java.nio.file.Files.delete(file);
      }
      refreshSavedFiles(view);
      assertTrue(onEdt(() -> view.statusBar().message().isEmpty()), "a deleted plan left it");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void render(WorkspaceView view, Path site, String plan) throws Exception {
    var commands =
        java.util.List.of(
            org.assemblyengine.studio.cli.RenderGeneration.invocation(
                site.resolve("ae"), site, plan, "assets.zip", "iso", "change"));
    var entry =
        new LocalCommandRuns()
            .submitBatch(
                "renderAll",
                commands,
                new LocalCommandRuns.BatchRun() {
                  public java.util.List<org.assemblyengine.studio.cli.Invocation> invocations() {
                    return commands;
                  }

                  public org.assemblyengine.studio.cli.RenderBatch.Result run(
                      LocalCommandRuns.Entry progress) {
                    return new org.assemblyengine.studio.cli.RenderBatch.Result(
                        java.util.List.of(), false, false);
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
