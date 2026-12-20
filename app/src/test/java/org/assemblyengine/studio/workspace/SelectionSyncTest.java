package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.Screens;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Selection follows the editor's caret into the preview, and a preview choice back.
class SelectionSyncTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  private static WorkspaceView open() {
    StudioTheme.install(Theme.DARK);
    return new Screens(ROOT).workspaceView(ROOT.resolve("demo/sites/neotrains-east"));
  }

  @Test
  void movingTheCaretSelectsExactlyItsElementInTheTreeAndPreview() throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> views[0] = open());
    WorkspaceTestSupport.awaitLoaded(views[0]);
    SwingUtilities.invokeAndWait(() -> {
      var view = views[0];
      var tree = findTree(view);
      assertEquals("platform_deck", selectedElement(tree));
      assertEquals("platform_deck", view.previewSlice().selected());
      assertEquals(1, tree.getSelectionCount());
      view.editorPanel().caret(2, 7);
      assertEquals("platform_deck", selectedElement(tree));
      assertEquals("platform_deck", view.previewSlice().selected());
      assertEquals(1, tree.getSelectionCount());
      view.editorPanel().caret(1, 1);
      assertNull(view.previewSlice().selected());
      assertNull(selectedElement(tree));
      assertEquals("plots/east.ae", selectedFile(tree));
      // The approach road lives in its own design file, so revealing it moves the caret there.
      view.reveal("east_approach");
      assertEquals("east_approach", selectedElement(tree));
      assertEquals("east_approach", view.previewSlice().selected());
      assertEquals("plots/approach.ae", selectedFile(tree));
      assertEquals(1, tree.getSelectionCount());
      view.reveal("old_shed");
      assertEquals("old_shed", view.previewSlice().selected());
      assertEquals("plots/yard.ae:2", view.caretPlace());
      view.dispose();
    });
  }

  @Test
  void choosingInThePreviewPutsTheCaretOnTheBlock() throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> views[0] = open());
    WorkspaceTestSupport.awaitLoaded(views[0]);
    SwingUtilities.invokeAndWait(() -> {
      var view = views[0];
      view.previewSlice().choose("platform_deck");
      assertEquals("plots/east.ae:2", view.caretPlace());
      assertEquals("platform_deck", view.previewSlice().selected());
      assertEquals("platform_deck", selectedElement(findTree(view)));
      view.dispose();
    });
  }

  @Test
  void treeTracksNavigationAndRefreshPreservesCaretAndHistory() throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> views[0] = open());
    WorkspaceTestSupport.awaitLoaded(views[0]);
    SwingUtilities.invokeAndWait(() -> {
      var view = views[0];
      var tree = findTree(view);
      view.reveal("old_shed");
      assertEquals("plots/yard.ae", selectedFile(tree));
      assertEquals("plots/yard.ae:2", view.caretPlace());
      view.serverState(org.assemblyengine.studio.lsp.LanguageServer.State.READY);
      assertEquals("plots/yard.ae:2", view.caretPlace());
      assertEquals("plots/yard.ae", selectedFile(tree));
      view.run("go.back");
      assertEquals("plots/east.ae", selectedFile(tree));
      view.run("go.forward");
      assertEquals("plots/yard.ae:2", view.caretPlace());
      assertEquals("plots/yard.ae", selectedFile(tree));
      view.run("file.next-tab");
      assertEquals(view.caretPlace().split(":")[0], selectedFile(tree));
      for (int i = 0; i < 10 && !view.caretPlace().startsWith("null:"); i++) {
        view.run("file.close-tab");
      }
      assertEquals("null:0", view.caretPlace());
      assertNull(tree.getSelectionPath());
      assertNull(view.previewSlice().selected());
      view.dispose();
    });
  }

  private static JTree findTree(Component component) {
    if (component instanceof JTree tree) return tree;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = findTree(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static String selectedElement(JTree tree) {
    var declaration = SiteTreeTest.item(tree.getSelectionPath()).declaration();
    return declaration == null ? null : declaration.name();
  }

  private static String selectedFile(JTree tree) {
    var node = (DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent();
    return ((SiteTree.Item) node.getUserObject()).file().toString();
  }
}
