package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.JTabbedPane;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.schematic.Overlaps;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

/// The inspector shows the selected element whichever surface chose it, and sits outside the
/// preview.
class InspectorSelectionTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  private static DemoSite site() {
    return DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
  }

  private static WorkspaceView openWorkspace(DemoSite site) throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      views[0] = new WorkspaceView(site);
    });
    WorkspaceTestSupport.awaitLoaded(views[0]);
    return views[0];
  }

  private static void inWorkspace(DemoSite site, Consumer<WorkspaceView> check) throws Exception {
    var view = openWorkspace(site);
    SwingUtilities.invokeAndWait(() -> {
      try {
        check.accept(view);
      } finally {
        view.dispose();
      }
    });
  }

  private static ElementInspector inspector(Component view) {
    return descendants(view)
        .filter(ElementInspector.class::isInstance)
        .map(ElementInspector.class::cast)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void theEditorCaretReachesTheInspector() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var inspector = inspector(view);
          assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));
          view.reveal("old_shed");
          assertEquals("old_shed", InspectorTestHooks.shownElement(inspector));
        });
  }

  @Test
  void aClickInThePreviewReachesTheInspectorAndTheCaret() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var inspector = inspector(view);
          view.previewSlice().choose("platform_deck");
          assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));
          assertEquals("plots/east.ae:2", view.caretPlace());
          view.previewSlice().choose(null);
          assertNull(InspectorTestHooks.shownElement(inspector));
        });
  }

  @Test
  void selectingATreeElementInAnotherFileLinksSourcePreviewAndInspector() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var tree = siteTree(view);
          var target = SiteTreeTest.path(tree, "element:old_shed");
          tree.setSelectionPath(target);
          assertEquals("plots/yard.ae:2", view.caretPlace());
          assertEquals("old_shed", InspectorTestHooks.shownElement(inspector(view)));
          assertEquals("old_shed", view.previewSlice().selected());
          assertEquals(target, tree.getSelectionPath());

          view.reveal("fence_rent_line");
          assertEquals("plots/yard.ae:7", view.caretPlace());
          assertEquals(SiteTreeTest.path(tree, "element:fence_rent_line"), tree.getSelectionPath());

          // The yard tab remembers its old caret, but returning through Site has a new destination.
          view.reveal("platform_deck");
          var selections = new ArrayList<TreePath>();
          tree.addTreeSelectionListener(event -> selections.add(event.getNewLeadSelectionPath()));
          tree.setSelectionPath(target);
          assertEquals(List.of(target), selections);
          assertEquals("plots/yard.ae:2", view.caretPlace());
          assertEquals(target, tree.getSelectionPath());

          view.editorPanel().caret(4, 1);
          assertEquals(target, tree.getSelectionPath());
          var bounds = tree.getPathBounds(target);
          tree.dispatchEvent(
              new MouseEvent(
                  tree,
                  MouseEvent.MOUSE_PRESSED,
                  0,
                  0,
                  bounds.x,
                  bounds.y + bounds.height / 2,
                  1,
                  false,
                  MouseEvent.BUTTON1));
          assertEquals("plots/yard.ae:2", view.caretPlace());
          assertEquals(target, tree.getSelectionPath());
        });
  }

  @Test
  void selectingATreeElementOpensItsClosedFileWithoutSelectingTheInitialCaret() throws Exception {
    var view = openWorkspace(site());
    var selections = new ArrayList<TreePath>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var tree = siteTree(view);
        view.reveal("old_shed");
        assertTrue(view.editorPanel().closeCurrent());
        var target = SiteTreeTest.path(tree, "element:fence_rent_line");
        tree.addTreeSelectionListener(event -> selections.add(event.getNewLeadSelectionPath()));
        tree.setSelectionPath(target);
        assertEquals(target, tree.getSelectionPath());
      });
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        var tree = siteTree(view);
        var target = SiteTreeTest.path(tree, "element:fence_rent_line");
        assertEquals(List.of(target), selections);
        assertEquals(target, tree.getSelectionPath());
        assertEquals("plots/yard.ae:7", view.caretPlace());
        assertEquals("fence_rent_line", InspectorTestHooks.shownElement(inspector(view)));
        assertEquals("fence_rent_line", view.previewSlice().selected());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void selectingAnElementSwitchesFromSiteSettingsToTheElementTab() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var inspector = inspector(view);
          var tabs =
              (JTabbedPane)
                  descendants(inspector)
                      .filter(component -> "inspectorTabs".equals(component.getName()))
                      .findFirst()
                      .orElseThrow();
          tabs.setSelectedIndex(1);
          view.reveal("old_shed");
          assertEquals("Element", tabs.getTitleAt(tabs.getSelectedIndex()));

          tabs.setSelectedIndex(1);
          view.previewSlice().choose("platform_deck");
          assertEquals("Element", tabs.getTitleAt(tabs.getSelectedIndex()));

          tabs.setSelectedIndex(1);
          var tree = siteTree(view);
          tree.setSelectionPath(SiteTreeTest.path(tree, "element:old_shed"));
          assertEquals("Element", tabs.getTitleAt(tabs.getSelectedIndex()));
        });
  }

  @Test
  void browsingTheTreeKeepsThePreviewModeAndGoToLeavesOneWithoutPlaces() throws Exception {
    var site = site();
    inWorkspace(
        site,
        view -> {
          var tree = siteTree(view);
          for (var mode : List.of(ViewMode.RENDER, ViewMode.PROFILE)) {
            view.view3dPane().setMode(mode);
            tree.setSelectionPath(SiteTreeTest.path(tree, "element:old_shed"));
            assertEquals("old_shed", InspectorTestHooks.shownElement(inspector(view)));
            assertEquals(mode, view.view3dPane().mode());

            var deck =
                site.demoLsp().elements().stream()
                    .filter(element -> element.name().equals("platform_deck"))
                    .findFirst()
                    .orElseThrow();
            view.goToElement(deck);
            assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector(view)));
            assertEquals(ViewMode.SCENE, view.view3dPane().mode());
          }
        });
  }

  @Test
  void theTreeFileMarkFollowsUnsavedEditorChanges() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var tree = siteTree(view);
          var area =
              descendants(view)
                  .filter(RSyntaxTextArea.class::isInstance)
                  .map(RSyntaxTextArea.class::cast)
                  .filter(text -> text.getText().contains("cells platform_deck"))
                  .findFirst()
                  .orElseThrow();
          var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, area);
          var mark =
              descendants(tabs.getTabComponentAt(tabs.getSelectedIndex()))
                  .filter(c -> "unsavedDesignFile".equals(c.getName()))
                  .findFirst()
                  .orElseThrow();
          assertFalse(mark.isVisible(), "A finding on an opened file is not an edit");
          assertFalse(SiteTreeTest.item(SiteTreeTest.path(tree, "file:plots/east.ae")).unsaved());
          int originalEnd = area.getDocument().getLength();
          area.append("\n# unsaved note");
          assertTrue(mark.isVisible());
          assertTrue(SiteTreeTest.item(SiteTreeTest.path(tree, "file:plots/east.ae")).unsaved());
          area.replaceRange("", originalEnd, area.getDocument().getLength());
          assertFalse(mark.isVisible());
          assertFalse(SiteTreeTest.item(SiteTreeTest.path(tree, "file:plots/east.ae")).unsaved());
        });
  }

  /// Typing, then undoing every edit, leaves the buffer equal to the file and both unsaved marks
  /// gone. Undoing past a save is different: the buffer then differs from the saved file, and the
  /// mark rightly stays, which is what the slice 7 live check saw after ⌘S had saved a stray `3`.
  @Test
  void undoingEveryTypedEditClearsTheUnsavedMark() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var tree = siteTree(view);
          var area =
              descendants(view)
                  .filter(RSyntaxTextArea.class::isInstance)
                  .map(RSyntaxTextArea.class::cast)
                  .filter(text -> text.getText().contains("cells platform_deck"))
                  .findFirst()
                  .orElseThrow();
          var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, area);
          var mark =
              descendants(tabs.getTabComponentAt(tabs.getSelectedIndex()))
                  .filter(c -> "unsavedDesignFile".equals(c.getName()))
                  .findFirst()
                  .orElseThrow();
          var saved = area.getText();
          area.setCaretPosition(area.getText().indexOf("cells platform_deck"));
          for (var c : "x = \"a\" {".toCharArray()) {
            area.dispatchEvent(new KeyEvent(area, KeyEvent.KEY_TYPED, 0, 0, 0, c));
          }
          area.replaceSelection("\n");
          assertTrue(mark.isVisible());
          int undone = 0;
          while (view.unavailableReason("edit.undo") == null && undone++ < 100)
            view.run("edit.undo");
          assertEquals(saved, area.getText());
          assertFalse(mark.isVisible());
          assertFalse(SiteTreeTest.item(SiteTreeTest.path(tree, "file:plots/east.ae")).unsaved());
        });
  }

  private static JTree siteTree(WorkspaceView view) {
    return SiteTreeTest.tree(
        descendants(view)
            .filter(SiteTree.class::isInstance)
            .map(SiteTree.class::cast)
            .findFirst()
            .orElseThrow());
  }

  @Test
  void aConflictOpenedFromFindingsReachesTheInspector() throws Exception {
    var site = site();
    inWorkspace(
        site,
        view -> {
          var inspector = inspector(view);
          var snapshot = PreviewTestHooks.collect(site.demoLsp(), site.demoLsp().elements());
          // Two elements write the same cell, so the preview has a conflict to open.
          var overlap = new LanguageServer.Run(0, 0, 0, 1, "write", "stone");
          var cells = new HashMap<>(snapshot.cells());
          cells.put("old_shed", List.of(overlap));
          cells.put("east_approach", List.of(overlap));
          PreviewTestHooks.useSite(
              view.previewData(),
              PreviewTestHooks.complete(snapshot.elements(), cells),
              Overlaps.of(cells, List.of("old_shed")));
          var caret = view.caretPlace();
          assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));

          view.showConflict("old_shed");

          assertEquals("old_shed", InspectorTestHooks.shownElement(inspector));
          assertEquals("old_shed", view.previewSlice().selected());
          // Opening a conflict shows it; it does not move the caret.
          assertEquals(caret, view.caretPlace());
        });
  }

  @Test
  void thePreviewDoesNotContainTheInspector() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var preview =
              descendants(view).filter(View3dPane.class::isInstance).findFirst().orElseThrow();
          assertTrue(descendants(preview).noneMatch(ElementInspector.class::isInstance));
        });
  }

  @Test
  void theInspectorHasAViewActionBeforeTheAgent() throws Exception {
    inWorkspace(
        site(),
        view -> {
          var actions = view.viewPaneActions();
          assertTrue(actions.contains("view.inspector"));
          assertTrue(!actions.contains("view.schematic"));
          assertTrue(actions.indexOf("view.inspector") < actions.indexOf("view.agent"));
          assertNull(view.unavailableReason("view.inspector"));
          view.run("view.inspector");
        });
  }

  private static Stream<Component> descendants(Component component) {
    if (component instanceof Container container) {
      return Stream.concat(
          Stream.of(component),
          Stream.of(container.getComponents()).flatMap(InspectorSelectionTest::descendants));
    }
    return Stream.of(component);
  }
}
