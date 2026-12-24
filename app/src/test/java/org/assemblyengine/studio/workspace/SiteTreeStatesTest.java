package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SiteTreeTest.path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the Site pane keeps across engine restarts, and what it says when it has nothing to list.
class SiteTreeStatesTest {
  /// An engine whose state and element list the test sets, as a restart would.
  private static final class Engine {
    volatile LanguageServer.State state = LanguageServer.State.READY;
    volatile List<LanguageServer.Element> elements = List.of();
    volatile Optional<LanguageServer.CheckStop> stop = Optional.empty();
    volatile List<LanguageServer.Diagnostic> findings = List.of();

    LanguageServer language() {
      var unavailable = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> state;
                    case "elements", "shownElements" -> elements;
                    case "checkStop" -> stop;
                    case "diagnostics" -> findings;
                    default -> method.invoke(unavailable, args);
                  });
    }
  }

  private static LanguageServer.Element element(String name, int line) {
    return new LanguageServer.Element(
        name,
        "cells",
        "kernel",
        "walkways.ae",
        line,
        line + 1,
        new LanguageServer.Box(0, 64, 0, 3, 64, 3));
  }

  private static DemoSite site(Path directory, Engine engine, List<String> files) throws Exception {
    for (var file : files) {
      var parent = directory.resolve(file).getParent();
      if (parent != null) Files.createDirectories(parent);
      Files.writeString(directory.resolve(file), "cells ramp {}\n");
    }
    return DemoSiteFixture.localWithFakeLanguage(
        directory, engine.language(), files.stream().map(Path::of).toList());
  }

  private static SiteTree tree(Path directory, Engine engine, List<String> files) throws Exception {
    return tree(site(directory, engine, files));
  }

  private static SiteTree tree(DemoSite site) {
    var view = new SiteTree(site, WorkspaceToolbar.Mode.LOCAL, noActions(), ignored -> {});
    view.refresh();
    return view;
  }

  private static SiteTree.FileActions noActions() {
    return new SiteTree.FileActions(
        ignored -> {}, ignored -> {}, ignored -> {}, ignored -> {}, Runnable::run, null);
  }

  @Test
  void aKitsErrorsAreCountedOnItsRow(@TempDir Path directory) throws Exception {
    var engine = new Engine();
    engine.findings =
        List.of(
            new LanguageServer.Diagnostic(
                "data/kits/wall.aekit", 0, 0, 1, 1, "AE0001", "", "", "A finding."));
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, List.of("site.ae", "data/kits/wall.aekit"));
        var row = path(SiteTreeTest.tree(view), "file:data/kits/wall.aekit");

        assertEquals("1", SiteTreeTest.item(row).note());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void expansionAndSelectionSurviveAnEngineRestartThatListsNoElementsForAWhile(
      @TempDir Path directory) throws Exception {
    var engine = new Engine();
    engine.elements = List.of(element("ramp", 0), element("landing", 3));
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, List.of("site.ae", "walkways.ae"));
        var tree = SiteTreeTest.tree(view);
        var file = path(tree, "file:walkways.ae");
        tree.expandPath(file);
        view.selectElement("landing", Path.of("walkways.ae"));
        assertEquals(path(tree, "element:landing"), tree.getSelectionPath());

        engine.state = LanguageServer.State.RELOADING;
        engine.elements = List.of();
        view.refresh();
        assertEquals(path(tree, "file:walkways.ae"), tree.getSelectionPath());

        engine.state = LanguageServer.State.READY;
        engine.elements = List.of(element("ramp", 0), element("landing", 3));
        view.refresh();
        assertTrue(tree.isExpanded(path(tree, "file:walkways.ae")), "the file stays open");
        assertEquals(path(tree, "element:landing"), tree.getSelectionPath());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void scrollPositionSurvivesARebuildThatAddsAFile(@TempDir Path directory) throws Exception {
    var engine = new Engine();
    var files = new ArrayList<String>();
    for (int i = 0; i < 60; i++) files.add("area/file%02d.ae".formatted(i));
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var site = site(directory, engine, files);
        var view = tree(site);
        var scroll = (JScrollPane) view.body().getComponent(0);
        scroll.setSize(300, 200);
        scroll.doLayout();
        scroll.getViewport().setSize(300, 200);
        var tree = SiteTreeTest.tree(view);
        tree.setSize(tree.getPreferredSize());
        scroll.getViewport().setViewPosition(new Point(0, 400));
        int before = scroll.getViewport().getViewPosition().y;
        assertTrue(before > 0);
        Files.writeString(directory.resolve("area/zzz.ae"), "cells x {}\n");
        site.publishDesignFiles(site.discoverDesignFiles());
        view.refresh();
        assertEquals(before, scroll.getViewport().getViewPosition().y);
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void aSiteWithNoFilesSaysSoAndOffersANewDesignFile(@TempDir Path directory) throws Exception {
    var engine = new Engine();
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, List.of());
        assertEquals("This site has no files yet.", view.statusTextForTest());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void loadingEmptyAndNoDesignAreDistinct(@TempDir Path directory) throws Exception {
    var engine = new Engine();
    engine.state = LanguageServer.State.RELOADING;
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, List.of("site.ae"));
        var loading = view.statusTextForTest();
        assertNotNull(loading);
        assertTrue(loading.contains("Loading"), loading);

        engine.state = LanguageServer.State.READY;
        view.refresh();
        var empty = view.statusTextForTest();
        assertTrue(empty.contains("no elements"), empty);

        engine.elements = List.of(element("ramp", 0));
        view.refresh();
        assertNull(view.statusTextForTest());

        engine.state = LanguageServer.State.STOPPED;
        view.refresh();
        assertNull(view.statusTextForTest(), "last known elements stay listed without a banner");
        assertFalse(loading.equals(empty));
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void theMenuKeyOpensTheRowMenuLikeShiftF10(@TempDir Path directory) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var tree = SiteTreeTest.tree(tree(directory, new Engine(), List.of("site.ae")));
        assertEquals(
            tree.getInputMap().get(KeyStroke.getKeyStroke("shift F10")),
            tree.getInputMap().get(KeyStroke.getKeyStroke("CONTEXT_MENU")));
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void followingAnotherPaneNeitherScrollsNorExpandsWhenTheRowIsAlreadyShown(@TempDir Path directory)
      throws Exception {
    var engine = new Engine();
    engine.elements = List.of(element("ramp", 0), element("landing", 3));
    var files = new ArrayList<String>();
    for (int i = 0; i < 40; i++) files.add("area/file%02d.ae".formatted(i));
    files.add("walkways.ae");
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, files);
        var scroll = (JScrollPane) view.body().getComponent(0);
        scroll.setSize(300, 200);
        scroll.doLayout();
        var tree = SiteTreeTest.tree(view);
        tree.setSize(tree.getPreferredSize());
        var folder = path(tree, "directory:area");
        tree.collapsePath(folder);
        tree.expandPath(path(tree, "file:walkways.ae"));
        scroll.getViewport().setViewPosition(new Point(0, 0));
        var before = scroll.getViewport().getViewPosition();

        view.selectElement("ramp", Path.of("walkways.ae"));
        assertEquals(path(tree, "element:ramp"), tree.getSelectionPath());
        assertEquals(before, scroll.getViewport().getViewPosition());
        assertFalse(tree.isExpanded(folder), "an unrelated folder stays as arranged");
        assertFalse(tree.isFocusOwner());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void aPausedEngineIsNotBlamedOnFindingsUnlessThereAreSome(@TempDir Path directory)
      throws Exception {
    var engine = new Engine();
    engine.state = LanguageServer.State.PAUSED;
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        var view = tree(directory, engine, List.of("site.ae"));
        assertEquals(
            "No elements to list. The engine paused the check and has not said why.",
            view.statusTextForTest());

        engine.stop =
            Optional.of(
                new LanguageServer.CheckStop(
                    "The check ran out of time. Run it again.", null, true));
        view.refresh();
        assertEquals("The check ran out of time. Run it again.", view.statusTextForTest());

        engine.stop = Optional.empty();
        engine.findings =
            List.of(
                new LanguageServer.Diagnostic(
                    "site.ae", 0, 0, 1, 1, "e", "e", "", "bad", null, "", "", "", true, "", null,
                    null));
        view.refresh();
        assertTrue(view.statusTextForTest().contains("has findings"), view.statusTextForTest());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test
  void statusLinesInEveryThemeAtNormalAndNarrowWidths(@TempDir Path directory) throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    var states = new LinkedHashMap<String, List<String>>();
    states.put("no-files", List.of());
    states.put("loading", List.of("site.ae"));
    for (var theme : Theme.values()) {
      for (var entry : states.entrySet()) {
        var engine = new Engine();
        engine.state = LanguageServer.State.RELOADING;
        var root = Files.createDirectories(directory.resolve(theme.id() + entry.getKey()));
        for (int width : new int[] {StudioTheme.px("dock-navigation-width"), 180}) {
          SwingUtilities.invokeAndWait(() -> {
            try {
              StudioTheme.install(theme);
              var view = tree(root, engine, entry.getValue());
              view.setSize(width, 260);
              layoutAll(view);
              var statusBar = SiteTreeTest.statusBar(view);
              assertTrue(statusBar.isVisible());
              assertTrue(statusBar.getY() + statusBar.getHeight() <= view.getHeight(), "fits");
              var image = new BufferedImage(width, 260, BufferedImage.TYPE_INT_RGB);
              var g = image.createGraphics();
              view.printAll(g);
              g.dispose();
              ImageIO.write(
                  image,
                  "png",
                  output
                      .resolve(
                          "site-status-" + entry.getKey() + "-" + theme.id() + "-" + width + ".png")
                      .toFile());
            } catch (Exception e) {
              throw new AssertionError(e);
            }
          });
        }
      }
    }
  }

  private static void layoutAll(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layoutAll(child);
    }
  }
}
