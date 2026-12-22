package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.accessibility.AccessibleContext;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteTreeTest {
  @Test
  void documentSymbolsWithoutColumnAttributionRequireAUniqueDeclaration(@TempDir Path directory)
      throws Exception {
    var file = Path.of("site.ae");
    var source =
        Files.writeString(
            directory.resolve(file), "cells first {} cells second {}\ncells alone {}\n");
    var rows =
        List.of(
            symbol(source, "first", 0, 0),
            symbol(source, "second", 0, 15),
            symbol(source, "alone", 1, 0));
    var site =
        DemoSiteFixture.localWithFakeLanguage(directory, pausedWithSymbols(rows), List.of(file));
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var tree = authoringTree(site, fileActions(ignored -> {}), ignored -> {});
          tree.refresh();
          return tree;
        });
    try {
      awaitState(() -> "alone".equals(view.declarationAt(file, 1)), "the document symbols");
      SwingUtilities.invokeAndWait(() -> assertNull(view.declarationAt(file, 0)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static Map<String, Object> symbol(Path file, String name, long line, long start) {
    return Map.of(
        "name",
        name,
        "location",
        Map.of(
            "uri", file.toUri().toString(),
            "range",
                Map.of(
                    "start", Map.of("line", line, "character", start),
                    "end", Map.of("line", line, "character", start + name.length() + 9))));
  }

  private static LanguageServer pausedWithSymbols(List<Map<String, Object>> symbols) {
    var unavailable = new UnavailableLanguageServer();
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.PAUSED;
                  case "request" -> CompletableFuture.completedFuture(symbols);
                  default -> method.invoke(unavailable, args);
                });
  }

  @Test
  void synchronizationAndRefreshDoNotOpenFiles() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var site =
          DemoSite.open(
              Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
      var opened = new ArrayList<Path>();
      var siteTree =
          new SiteTree(
              site, WorkspaceToolbar.Mode.RECORDED_DEMO, fileActions(opened::add), ignored -> {});
      var tree = tree(siteTree);
      siteTree.selectFile(Path.of("plots/yard.ae"));
      siteTree.refresh();
      assertEquals(0, opened.size());
      siteTree.selectFile(Path.of("missing.ae"));
      assertNull(tree.getSelectionPath());
      siteTree.selectFile(null);
      for (int row = 0; row < tree.getRowCount(); row++) {
        if (tree.getPathForRow(row).getLastPathComponent().toString().equals("east.ae")) {
          tree.setSelectionRow(row);
          break;
        }
      }
      assertEquals(List.of(Path.of("plots/east.ae")), opened);
    });
  }

  @Test
  void refreshPreservesCollapsedFoldersAndSelectionWhileFilesChange(@TempDir Path directory)
      throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    Files.createDirectory(directory.resolve("components"));
    Files.writeString(directory.resolve("components/old.ae"), "old = {}\n");
    var site = DemoSite.openLocal(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened = new ArrayList<Path>();
      var view =
          new SiteTree(site, WorkspaceToolbar.Mode.LOCAL, fileActions(opened::add), ignored -> {});
      view.setDeclaredComponents(List.of("roads"));
      view.refresh();
      var tree = tree(view);
      var directoryPath = path(tree, "directory:components");
      var groupPath = path(tree, "group:components");
      tree.expandPath(groupPath);
      tree.collapsePath(directoryPath);
      tree.setSelectionPath(directoryPath);
      site.publishDesignFiles(
          site.discoverDesignFiles(() ->
              List.of(
                  Path.of("site.ae"), Path.of("components/new.ae"), Path.of("new-folder/new.ae"))));
      view.refresh();
      assertFalse(tree.isExpanded(path(tree, "directory:components")));
      assertTrue(tree.isExpanded(path(tree, "group:components")));
      assertEquals(
          "directory:components",
          ((SiteTree.Item)
                  ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent())
                      .getUserObject())
              .key());
      assertFalse(tree.isExpanded(path(tree, "directory:new-folder")));
      assertEquals(List.of(), opened);
      tree.collapsePath(
          new TreePath(((DefaultMutableTreeNode) tree.getModel().getRoot()).getPath()));
      view.refresh();
      assertFalse(
          tree.isExpanded(
              new TreePath(((DefaultMutableTreeNode) tree.getModel().getRoot()).getPath())));
      tree.expandPath(new TreePath(((DefaultMutableTreeNode) tree.getModel().getRoot()).getPath()));
      assertTrue(tree.isExpanded(path(tree, "group:components")));
      assertFalse(tree.isExpanded(path(tree, "directory:components")));
      assertEquals(List.of(), opened);
    });
  }

  @Test
  void aCollapsedDesignFileShowsItsSelectedElementOnTheFileRow(@TempDir Path directory)
      throws Exception {
    var site = authoringSite(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened = new ArrayList<Path>();
      var view = authoringTree(site, fileActions(opened::add), ignored -> {});
      var tree = tree(view);
      var file = Path.of("walkways.ae");
      var filePath = path(tree, "file:walkways.ae");
      tree.collapsePath(filePath);
      view.selectElement("landing", file);
      assertFalse(tree.isExpanded(filePath));
      assertEquals(filePath, tree.getSelectionPath());

      view.refresh();
      filePath = path(tree, "file:walkways.ae");
      assertFalse(tree.isExpanded(filePath));
      assertEquals(filePath, tree.getSelectionPath());

      tree.expandPath(filePath);
      assertEquals(path(tree, "element:landing"), tree.getSelectionPath());
      tree.collapsePath(filePath);
      assertEquals(filePath, tree.getSelectionPath());
      assertTrue(opened.isEmpty());
    });
  }

  @Test
  void aDeepFolderSitsUnderTheNearestFolderWithFilesAndSaysOnlyTheRestOfItsPath(
      @TempDir Path directory) throws Exception {
    for (var file :
        List.of("site.ae", "districts/north/quay.ae", "districts/north/phase/two/planting.ae")) {
      var path = directory.resolve(file);
      Files.createDirectories(path.getParent());
      Files.writeString(path, "cells " + path.getFileName().toString().split("\\.")[0] + " {}\n");
    }
    var site = DemoSite.openLocal(directory);
    try (var session = (LanguageServerSession) site.lsp()) {
      assertFalse(session.connected());
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var tree = tree(authoringTree(site, fileActions(ignored -> {}), ignored -> {}));
        var outer = path(tree, "directory:" + Path.of("districts/north"));
        var inner = path(tree, "directory:" + Path.of("districts/north/phase/two"));
        assertEquals(outer, inner.getParentPath());
        assertEquals(Path.of("districts/north").toString(), item(outer).text());
        assertEquals(Path.of("phase/two").toString(), item(inner).text());
        assertEquals(
            Path.of("districts/north/phase/two").toString(),
            item(inner).description(),
            "a screen reader still hears the whole path");
        Assertions.assertThrows(
            AssertionError.class, () -> path(tree, "directory:districts"), "it holds no files");
      });
    }
  }

  @Test
  void accessibleElementGeometryFollowsItsFileRow(@TempDir Path directory) throws Exception {
    var site = authoringSite(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = authoringTree(site, fileActions(ignored -> {}), ignored -> {});
      var tree = tree(view);
      var file = path(tree, "file:walkways.ae");
      var element = path(tree, "element:landing");
      tree.collapsePath(file);

      var accessible = accessibleRow(tree, element);
      var component = accessible.getAccessibleComponent();
      assertNull(component.getSize(), "a collapsed element has no size");
      assertNull(component.getBounds());
      assertNull(component.getLocation());

      tree.expandPath(file);
      var bounds = tree.getPathBounds(element);
      var parentBounds = tree.getPathBounds(file);
      assertEquals(bounds.getSize(), component.getSize());
      bounds.translate(-parentBounds.x, -parentBounds.y);
      assertEquals(bounds, component.getBounds());
      assertEquals(item(element).description(), accessible.getAccessibleName());
    });
  }

  private static AccessibleContext accessibleRow(JTree tree, TreePath path) {
    var context = tree.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
    var model = tree.getModel();
    for (int i = 1; i < path.getPathCount(); i++) {
      int index = model.getIndexOfChild(path.getPathComponent(i - 1), path.getPathComponent(i));
      context = context.getAccessibleChild(index).getAccessibleContext();
    }
    return context;
  }

  @Test
  void localComponentsShowTheConnectedEngineComponents() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view =
          new SiteTree(
              site, WorkspaceToolbar.Mode.LOCAL, fileActions(ignored -> {}), ignored -> {});
      var tree = tree(view);
      var group = (DefaultMutableTreeNode) path(tree, "group:components").getLastPathComponent();
      assertEquals(site.lsp().components().size(), group.getChildCount());
      var component = site.lsp().components().getFirst();
      var row = (SiteTree.Item) ((DefaultMutableTreeNode) group.getChildAt(0)).getUserObject();
      assertEquals(component.id(), row.text());
      assertTrue(row.description().contains(component.id() + " " + component.version()));
    });
  }

  @Test
  void localComponentsAreHiddenWhenNoComponentsAreReportedOrDeclared(@TempDir Path directory)
      throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(directory);
    try (var session = (LanguageServerSession) site.lsp()) {
      assertFalse(session.connected());
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var invoked = new ArrayList<String>();
        var view =
            new SiteTree(
                site, WorkspaceToolbar.Mode.LOCAL, fileActions(ignored -> {}), invoked::add);
        var tree = tree(view);
        Assertions.assertThrows(AssertionError.class, () -> path(tree, "group:components"));
        view.setDeclaredComponents(List.of("roads", "blocks"));
        view.refresh();
        var group = (DefaultMutableTreeNode) path(tree, "group:components").getLastPathComponent();
        assertEquals(2, group.getChildCount());
        var row = (SiteTree.Item) ((DefaultMutableTreeNode) group.getChildAt(0)).getUserObject();
        assertEquals("roads", row.text());
        assertEquals("Listed for this site", row.note());
        assertTrue(invoked.isEmpty());
      });
    }
  }

  @Test
  void elementsCarryExtentsAndFindingMarksOnTheirOwnRows(@TempDir Path directory) throws Exception {
    var site = authoringSite(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = authoringTree(site, fileActions(ignored -> {}), ignored -> {});
      var tree = tree(view);
      var file = path(tree, "file:walkways.ae");
      assertEquals(file, path(tree, "element:ramp").getParentPath());
      assertEquals("5 × 1 × 5", item(path(tree, "element:ramp")).note());
      assertNull(item(path(tree, "element:ramp")).finding());
      assertEquals(SiteTree.FindingMark.ERROR, item(path(tree, "element:path_turn")).finding());
      assertTrue(item(path(tree, "element:path_turn")).description().contains("has an error"));
      assertEquals("2", item(file).note());
      assertEquals(SiteTree.FindingMark.ERROR, item(file).finding());
      assertNull(item(path(tree, "file:site.ae")).finding());
      var ramp = path(tree, "element:ramp");
      var renderer = tree.getCellRenderer();
      var stamp =
          (JLabel)
              renderer.getTreeCellRendererComponent(
                  tree,
                  file.getLastPathComponent(),
                  false,
                  true,
                  false,
                  tree.getRowForPath(file),
                  false);
      var icon = stamp.getIcon();
      view.refresh();
      assertSame(
          file.getLastPathComponent(), path(tree, "file:walkways.ae").getLastPathComponent());

      view.setDirtyFiles(List.of(Path.of("walkways.ae")));
      var edited = item(path(tree, "file:walkways.ae"));
      assertTrue(edited.unsaved());
      assertEquals("walkways.ae, unsaved changes, 2 findings", edited.description());
      assertSame(ramp.getLastPathComponent(), path(tree, "element:ramp").getLastPathComponent());
      renderer.getTreeCellRendererComponent(
          tree, ramp.getLastPathComponent(), false, false, true, tree.getRowForPath(ramp), false);
      renderer.getTreeCellRendererComponent(
          tree, file.getLastPathComponent(), false, true, false, tree.getRowForPath(file), false);
      assertSame(icon, stamp.getIcon(), "Painting another row does not discard the parsed SVG");
      view.setDirtyFiles(List.of());
      assertFalse(item(path(tree, "file:walkways.ae")).unsaved());
    });
  }

  @Test
  void selectingALaterElementStillRevealsItsSource(@TempDir Path directory) throws Exception {
    var site = authoringSite(directory);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var revealed = new ArrayList<LanguageServer.Element>();
      var opened = new ArrayList<Path>();
      var view =
          authoringTree(
              site,
              new SiteTree.FileActions(
                  opened::add, ignored -> {}, revealed::add, ignored -> {}, Runnable::run, null),
              ignored -> {});
      var tree = tree(view);
      assertNull(item(path(tree, "element:lookout")).note());

      tree.setSelectionPath(path(tree, "element:rail_east"));
      assertEquals(
          List.of("rail_east"), revealed.stream().map(LanguageServer.Element::name).toList());
      view.selectElement("rail_east", Path.of("walkways.ae"));
      view.refresh();
      assertEquals(path(tree, "element:rail_east"), tree.getSelectionPath());
      assertEquals(1, revealed.size());
      view.selectElement(null, Path.of("walkways.ae"));
      assertEquals(path(tree, "file:walkways.ae"), tree.getSelectionPath());
    });
  }

  @Test
  void menuCommandsActOnTheRowTheMenuWasOpenedFor() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened = new ArrayList<Path>();
      var copied = new ArrayList<Path>();
      var actions = new ArrayList<String>();
      var view =
          authoringTree(
              site,
              new SiteTree.FileActions(
                  opened::add, copied::add, ignored -> {}, ignored -> {}, Runnable::run, null),
              actions::add);
      var tree = tree(view);
      var east = Path.of("plots/east.ae");
      var yard = Path.of("plots/yard.ae");
      var menu = view.menuFor(path(tree, "file:" + yard));
      view.selectFile(east);

      var binding = tree.getInputMap().get(KeyStroke.getKeyStroke("shift F10"));
      assertTrue(tree.getActionMap().get(binding).isEnabled());
      // The menu opens on its first command: the row's name is already on the row it points at.
      assertEquals(
          List.of("file.open-design", "-", "file.copy-relative-path", "-", "file.refresh-site"),
          ContextMenus.ids(menu));
      var open = (JMenuItem) menu.getComponent(0);
      var copy = (JMenuItem) menu.getComponent(2);
      var refresh = (JMenuItem) menu.getComponent(4);
      assertEquals("Open file", open.getText());
      assertEquals("Copy relative path", copy.getText());
      assertEquals("Refresh site files", refresh.getText());
      open.doClick();
      copy.doClick();
      refresh.doClick();
      assertEquals(List.of(yard), opened);
      assertEquals(List.of(yard), copied);
      assertEquals(List.of("file.refresh-site"), actions);
      assertEquals(path(tree, "file:" + east), tree.getSelectionPath());
      view.run("file.copy-relative-path");
      assertEquals(List.of(yard, east), copied);
    });
  }

  static DemoSite authoringSite(Path directory) throws IOException {
    var site = Files.createDirectories(directory.resolve("sites/riverside"));
    var replies = Files.createDirectories(directory.resolve("lsp/riverside/states")).getParent();
    Files.writeString(site.resolve("site.ae"), "site riverside {}\n");
    var names = List.of("ramp", "path_turn", "landing", "rail_east", "lookout");
    var source = new StringBuilder();
    var elements = new ArrayList<String>();
    for (int i = 0; i < names.size(); i++) {
      var name = names.get(i);
      var box = i == names.size() - 1 ? "null" : "{\"min\": [-2, 64, 10], \"max\": [2, 64, 14]}";
      source.append("cells ").append(name).append(" {\n}\n\n");
      elements.add(
          """
          {"name":"%s","kind":"cells","component":"kernel","path":"walkways.ae",
           "range":{"start":{"line":%d,"character":0},"end":{"line":%d,"character":1}},
           "box":%s}
          """
              .formatted(name, 3 * i, 3 * i + 1, box));
    }
    Files.writeString(site.resolve("walkways.ae"), source);
    Files.writeString(
        replies.resolve("elements.json"), "{\"elements\":[" + String.join(",", elements) + "]}");
    Files.writeString(replies.resolve("registry.json"), "{\"components\":[]}");
    Files.writeString(replies.getParent().resolve("catalog.json"), "{\"findings\":{}}");
    Files.writeString(
        replies.resolve("states/ready.json"),
        """
        {"files":[{"uri":"walkways.ae","diagnostics":[
          {"range":{"start":{"line":4,"character":0},"end":{"line":4,"character":1}},
           "severity":1,"code":"test-error","message":"A design error","data":{}},
          {"range":{"start":{"line":2,"character":0},"end":{"line":2,"character":0}},
           "severity":2,"code":"test-warning","message":"A file warning","data":{}}
        ]}]}
        """);
    return DemoSite.open(site);
  }

  static SiteTree authoringTree(
      DemoSite site, SiteTree.FileActions fileActions, Consumer<String> action) {
    return new SiteTree(site, WorkspaceToolbar.Mode.LOCAL, fileActions, action);
  }

  static SiteTree.Item item(TreePath path) {
    return (SiteTree.Item) ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
  }

  private static SiteTree.FileActions fileActions(Consumer<Path> open) {
    return new SiteTree.FileActions(
        open, ignored -> {}, ignored -> {}, ignored -> {}, Runnable::run, null);
  }

  static Component statusBar(SiteTree site) {
    return site.body().getComponent(1);
  }

  static JTree tree(SiteTree site) {
    var scroll = (JScrollPane) site.body().getComponent(0);
    return (JTree) scroll.getViewport().getView();
  }

  static TreePath path(JTree tree, String key) {
    var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var nodes = root.depthFirstEnumeration();
    while (nodes.hasMoreElements()) {
      var node = (DefaultMutableTreeNode) nodes.nextElement();
      if (((SiteTree.Item) node.getUserObject()).key().equals(key))
        return new TreePath(node.getPath());
    }
    throw new AssertionError("Missing tree key " + key);
  }

  @Test
  void longElementNamesKeepBothEndsSoSiblingsStayDistinct() {
    var metrics = new JLabel().getFontMetrics(StudioTheme.font("ui-body"));
    var names = List.of("platform_east_leg_nw", "platform_east_leg_ne", "platform_east_leg_sw");
    int room = metrics.stringWidth("platform_east") + metrics.stringWidth("…");
    var shown = names.stream().map(name -> SiteTree.middle(name, metrics, room)).toList();
    for (var text : shown) {
      assertTrue(text.contains("…"), text);
      assertTrue(metrics.stringWidth(text) <= room, text);
      assertTrue(text.startsWith("plat"), text);
    }
    assertEquals(names.size(), shown.stream().distinct().count(), shown.toString());
    assertEquals("site", SiteTree.middle("site", metrics, room));
  }

  @Test
  void anElementsExtentGivesWayBeforeItsName() {
    var metrics = new JLabel().getFontMetrics(StudioTheme.font("code-small"));
    int name = metrics.stringWidth("platform_deck");
    int extent = metrics.stringWidth("32 × 1 × 9");
    int clearance = StudioTheme.px("space-8");
    assertTrue(SiteTree.extentFits("platform_deck", metrics, name + clearance + extent, extent));
    assertFalse(
        SiteTree.extentFits("platform_deck", metrics, name + clearance + extent - 1, extent));
  }

  /// A name that only touches its size note reads as one run of text, so the note gives way until
  /// the gap between them is a full step of spacing.
  @Test
  void anElementsExtentKeepsAGapFromItsName() {
    var metrics = new JLabel().getFontMetrics(StudioTheme.font("code-small"));
    int name = metrics.stringWidth("platform_deck");
    int extent = metrics.stringWidth("32 × 1 × 9");
    assertFalse(SiteTree.extentFits("platform_deck", metrics, name + extent, extent));
  }
}
