package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.FileTabs;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// The context menus of the window's rows, in the recorded demo. Each menu lists its commands in
/// the same group order: the row's primary command, then other places it can be seen, then edits,
/// then copies, then creation and housekeeping. A command that never applies to the row is left
/// out, and one that applies but cannot run now stays and says why.
class RowMenusTest {
  private WorkspaceView view;

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  private WorkspaceView demo() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = WorkspaceView.of(site).build();
    });
    WorkspaceTestSupport.awaitLoaded(view);
    return view;
  }

  @Test
  void siteTreeRowsListTheirCommandsInGroupOrder() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var jtree = WorkspaceTestSupport.component(view, JTree.class);
      var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
      var element = firstElement(jtree);
      var ids = ContextMenus.ids(tree.menuFor(element));
      // Only an element with a finding offers to open it.
      var finding =
          ids.contains("finding.open-element")
              ? List.of("finding.open-element", "-")
              : List.<String>of();
      var expected = new ArrayList<String>();
      expected.addAll(
          List.of(
              "element.open-in-editor",
              "-",
              "go.select-element-in-preview",
              "view.show-selection",
              "view.inspector",
              "-",
              "edit.rename-element",
              "-"));
      expected.addAll(finding);
      expected.add("element.copy-name");
      assertEquals(expected, ids);

      // The demo hides creating and refreshing files, so a file keeps only its own commands.
      assertEquals(
          List.of("file.open-design", "-", "file.copy-relative-path"),
          ContextMenus.ids(tree.menuFor(SiteTreeTest.path(jtree, "file:plots/east.ae"))));
      assertNull(tree.menuFor(SiteTreeTest.path(jtree, "root")), "no command applies to it");
    });
  }

  @Test
  void anItemThatCannotRunNowStaysAndSaysWhy() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var jtree = WorkspaceTestSupport.component(view, JTree.class);
      var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
      var rename = item(tree.menuFor(firstElement(jtree)), "edit.rename-element");
      assertFalse(rename.isEnabled());
      assertEquals("Renaming elements requires a local site.", rename.getToolTipText());
      assertEquals("Rename element…", rename.getText());
    });
  }

  @Test
  void aRightClickSelectsTheRowBeforeItsMenuOpens() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var jtree = WorkspaceTestSupport.component(view, JTree.class);
      var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
      var shown = new ArrayList<JPopupMenu>();
      tree.menuDisplayForTest((menu, x, y) -> shown.add(menu));
      jtree.setSize(240, 600);
      var east = SiteTreeTest.path(jtree, "file:plots/east.ae");
      var yard = SiteTreeTest.path(jtree, "file:plots/yard.ae");
      jtree.expandPath(yard.getParentPath());
      jtree.setSelectionPath(east);
      var row = jtree.getPathBounds(yard);
      jtree.dispatchEvent(
          new MouseEvent(
              jtree,
              MouseEvent.MOUSE_PRESSED,
              0,
              0,
              row.x + 2,
              row.y + 2,
              1,
              true,
              MouseEvent.BUTTON3));
      assertEquals(yard, jtree.getSelectionPath());
      assertEquals(1, shown.size());
      assertEquals("file.open-design", ContextMenus.ids(shown.getFirst()).getFirst());
      var keys = jtree.getInputMap().get(KeyStroke.getKeyStroke("shift F10"));
      assertNotNull(keys, "Shift+F10 opens the focused row's menu");
      assertEquals(keys, jtree.getInputMap().get(KeyStroke.getKeyStroke("CONTEXT_MENU")));
    });
  }

  @Test
  void aTabMenuClosesMovesFindsAndReloadsItsFile() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      editor.open(Path.of("plots/east.ae"));
      editor.open(Path.of("plots/yard.ae"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      var tabs = (FileTabs) editor.paneHeader();
      int last = editor.openTabs().size() - 1;
      tabs.setSelectedIndex(last);
      var menu = editor.tabMenu(last);
      assertEquals(
          List.of(
              "file.close-tab",
              "file.close-other-tabs",
              "file.close-tabs-right",
              "-",
              "file.move-tab-left",
              "file.move-tab-right",
              "-",
              "file.copy-relative-path",
              "file.show-in-site-tree",
              "-",
              "file.reload"),
          ContextMenus.ids(menu));
      var right = item(menu, "file.close-tabs-right");
      assertFalse(right.isEnabled());
      assertEquals("No file is open to the right of this one.", right.getToolTipText());
      assertTrue(item(menu, "file.close-other-tabs").isEnabled());
      assertTrue(item(menu, "file.show-in-site-tree").isEnabled());

      // A right click on another tab makes it the one the menu acts on.
      tabs.setSize(900, tabs.getPreferredSize().height);
      layOut(tabs);
      var bounds = tabs.getBoundsAt(0);
      tabs.dispatchEvent(
          new MouseEvent(
              tabs,
              MouseEvent.MOUSE_PRESSED,
              0,
              0,
              bounds.x + bounds.width / 2,
              bounds.y + bounds.height / 2,
              1,
              true,
              MouseEvent.BUTTON3));
      assertEquals(0, tabs.getSelectedIndex());
      assertNotNull(tabs.getInputMap().get(KeyStroke.getKeyStroke("shift F10")));
    });
  }

  @Test
  void theSourceMenuOnAnElementOffersToRenameItBesideSelectingIt() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("plots/east.ae")));
    SwingUtilities.invokeAndWait(() -> {
      var panel = view.editorPanel();
      var editor = panel.selectedEditor();
      var root = editor.area().getDocument().getDefaultRootElement();
      for (int line = 0; line < root.getElementCount(); line++) {
        int offset = root.getElement(line).getStartOffset();
        var ids = ContextMenus.ids(panel.contextMenuAt(editor, offset, new java.awt.Point()));
        int select = ids.indexOf("go.select-element-in-preview");
        if (select < 0) continue;
        assertEquals("edit.rename-element", ids.get(select + 1), ids.toString());
        // Rename acts on the selected element, which follows the caret, so the click moves it.
        assertEquals(offset, editor.area().getCaretPosition());
        return;
      }
      throw new AssertionError("no line of east.ae declares an element");
    });
  }

  @Test
  void showInSiteTreeSelectsTheTabsFileRow() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("plots/yard.ae")));
    SwingUtilities.invokeAndWait(() -> {
      var jtree = WorkspaceTestSupport.component(view, JTree.class);
      jtree.clearSelection();
      view.run("file.show-in-site-tree");
      assertEquals(SiteTreeTest.path(jtree, "file:plots/yard.ae"), jtree.getSelectionPath());
    });
  }

  @Test
  void aFindingRowOpensShowsCopiesAndExplains() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var findings = view.allFindings();
      findings.refresh();
      var list = find(FindingsTestHooks.surface(findings), JList.class);
      assertTrue(list.getModel().getSize() > 0, "the demo has findings");
      list.setSelectedIndex(0);
      // The demo cannot review fixes, so that group never shows here.
      assertEquals(
          List.of(
              "finding.open-selected",
              "scene.show-finding",
              "-",
              "finding.copy",
              "-",
              "help.findings"),
          ContextMenus.ids(findings.menuForSelected()));
    });
  }

  @Test
  void planAndReceiptRowsOfferWhatAppliesToThem() throws Exception {
    demo();
    SwingUtilities.invokeAndWait(() -> {
      var records = view.planPane().records;
      var list = find(records, JList.class);
      int plan = -1;
      int receipt = -1;
      for (int i = 0; i < list.getModel().getSize(); i++) {
        var row = list.getModel().getElementAt(i).toString();
        if (plan < 0 && row.contains("receipt=false")) plan = i;
        if (receipt < 0 && row.contains("receipt=true")) receipt = i;
      }
      assertTrue(plan >= 0, "the demo lists a plan");
      list.setSelectedIndex(plan);
      // Compare and Render need a local site, and Apply and Roll back stay in the pane.
      assertEquals(
          List.of("plan.show-in-preview", "-", "plan.copy-id"),
          ContextMenus.ids(records.menuForSelected()));
      if (receipt >= 0) {
        list.setSelectedIndex(receipt);
        assertEquals(List.of("plan.copy-id"), ContextMenus.ids(records.menuForSelected()));
      }
    });
  }

  @Test
  void aRunRowOffersStopWhileRunningAndAlwaysCopyAndClear() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var log = new RunLog();
      var pane = new RunPane(log);
      var commands = new CommandBindings();
      log.bind(commands);
      pane.bind(commands);
      var ran = new ArrayList<String>();
      pane.attachActions(
          new ActionContext() {
            @Override
            public void run(String id) {
              ran.add(id);
              commands.dispatch(id, null, null);
            }

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}

            @Override
            public String unavailableReason(String id) {
              return commands.unavailableReason(id);
            }
          });
      var run = log.start("Fetch snapshot", "ae fetch --server main", () -> {});
      log.select(run);
      var list = find(pane, JList.class);
      list.setSelectedIndex(0);
      assertEquals(
          List.of("run.cancel", "-", "run.copy-command", "-", "run.clear-finished"),
          ContextMenus.ids(pane.menuForSelected()));
      var clear = item(pane.menuForSelected(), "run.clear-finished");
      assertFalse(clear.isEnabled());
      assertEquals("No finished runs to clear.", clear.getToolTipText());

      run.finishWithUnknownOutcome();
      assertEquals(
          List.of("run.copy-command", "-", "run.clear-finished"),
          ContextMenus.ids(pane.menuForSelected()),
          "a finished run cannot be stopped");
    });
  }

  private static javax.swing.tree.TreePath firstElement(JTree tree) {
    for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
    for (int row = 0; row < tree.getRowCount(); row++) {
      var path = tree.getPathForRow(row);
      var node = (javax.swing.tree.DefaultMutableTreeNode) path.getLastPathComponent();
      if (((SiteTree.Item) node.getUserObject()).key().startsWith("element:")) return path;
    }
    throw new AssertionError("the demo has no element row");
  }

  private static void layOut(Component component) {
    component.doLayout();
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) layOut(child);
  }

  private static JMenuItem item(JPopupMenu menu, String id) {
    for (var part : menu.getComponents())
      if (part instanceof JMenuItem item && id.equals(item.getClientProperty("studio.actionId")))
        return item;
    throw new AssertionError("no " + id + " in " + ContextMenus.ids(menu));
  }

  private static <T extends Component> T find(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
