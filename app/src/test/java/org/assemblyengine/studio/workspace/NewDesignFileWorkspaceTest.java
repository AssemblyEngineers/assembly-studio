package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordingLocalSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewDesignFileWorkspaceTest {
  private static final String ID = "file.new-design";
  private static final String EXAMPLE = "file.add-example-design";
  @TempDir Path root;
  private final StandIns standIns = new StandIns();

  private WorkspaceView open(DemoSite site) throws Exception {
    return open(site, standIns.prompts());
  }

  private WorkspaceView open(DemoSite site, WorkspacePrompts prompts) throws Exception {
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var mutations = new MutationRuns();
      view[0] =
          WorkspaceView.of(site)
              .mutationRuns(mutations)
              .prompts(prompts)
              .deliveries(standIns.deliveries())
              .build();
    });
    WorkspaceTestSupport.awaitLoaded(view[0]);
    return view[0];
  }

  /// Answers the dialog as a builder would: types `name` and presses Create.
  private static DesignFileWorkflow.CreateAsk typing(
      Path root, String name, List<String> suggestions) {
    return (suggested, blocked, io, created) -> {
      suggestions.add(suggested);
      var dialog =
          NewDesignFileDialog.createScaffold(
              root, suggested, blocked, NewDesignFileDialogTest.INLINE, created, file -> {});
      if (name != null) field(dialog).setText(name);
      dialog.primaryButton().doClick();
    };
  }

  @Test
  void theCommandCreatesTheFileListsItOpensItAndTellsTheEngine() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    var recording = RecordingLocalSite.open(root);
    var site = recording.site();
    var view = open(site);
    try {
      var suggestions = new ArrayList<String>();
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.unavailableReason(ID));
        standIns.newDesignFile.set(typing(site.root(), "platform", suggestions));
        view.run(ID);
        // The row is there at once, before any scan of the folder or event from its watcher.
        assertEquals(List.of(Path.of("site.ae"), Path.of("platform.ae")), site.designFiles());
        assertTrue(rows(view).contains("platform.ae"));
      });
      assertEquals(List.of(""), suggestions, "the File menu, palette and key suggest no name");
      WorkspaceTestSupport.awaitLoaded(view);
      var created = site.root().resolve("platform.ae");
      assertTrue(Files.isRegularFile(created));
      assertEquals(0, Files.size(created));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("platform.ae:1", view.caretPlace(), "the new file is the open tab");
        var tree = find(view, JTree.class);
        assertEquals("platform.ae", tree.getSelectionPath().getLastPathComponent().toString());
        assertEquals(List.of(Path.of("site.ae"), Path.of("platform.ae")), site.designFiles());
      });
      var reports = recording.reports();
      int told = reports.indexOf("watched CREATED platform.ae");
      int opened = reports.indexOf("open platform.ae []");
      assertTrue(told >= 0, "the engine is told of the new file: " + reports);
      assertTrue(opened > told, "and then receives its empty text: " + reports);

      // A folder in the name gets its own row, again without a refresh.
      SwingUtilities.invokeAndWait(() -> {
        standIns.newDesignFile.set(typing(site.root(), "plots/east.ae", suggestions));
        view.run(ID);
        assertTrue(rows(view).containsAll(List.of("plots", "east.ae")));
      });
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> assertEquals("plots/east.ae:1", view.caretPlace()));
      assertTrue(recording.reports().contains("watched CREATED plots/east.ae"));
      assertEquals(
          List.of(Path.of("site.ae"), Path.of("platform.ae"), Path.of("plots/east.ae")),
          DemoSite.scanFiles(site.root()),
          "a scan of the folder finds the same files");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void theSiteFolderIsReadAndWrittenOffTheEventThread() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    var site = DemoSite.openLocal(root);
    var view = open(site);
    try {
      var threads = new java.util.concurrent.CopyOnWriteArrayList<String>();
      var opened = new java.util.concurrent.CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        standIns.newDesignFile.set((suggested, blocked, io, created) -> {
          var watched =
              new NewDesignFileDialog.Io() {
                @Override
                public <T> void run(
                    java.util.function.Supplier<T> work, java.util.function.Consumer<T> done) {
                  io.run(
                      () -> {
                        threads.add(SwingUtilities.isEventDispatchThread() ? "event" : "worker");
                        return work.get();
                      },
                      result -> {
                        threads.add(SwingUtilities.isEventDispatchThread() ? "event" : "worker");
                        done.accept(result);
                        opened.countDown();
                      });
                }
              };
          var dialog =
              NewDesignFileDialog.createScaffold(
                  site.root(), suggested, blocked, watched, created, file -> {});
          field(dialog).setText("platform");
          dialog.primaryButton().doClick();
        });
        view.run(ID);
      });
      assertTrue(opened.await(10, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(List.of("worker", "event"), threads);
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> assertEquals("platform.ae:1", view.caretPlace()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void theExampleCommandPublishesTheWrittenFileAndReservesSiteWorkUntilDelivery() throws Exception {
    Files.writeString(
        root.resolve("site.ae"), "site demo { bounds = { min = [3, 4, 5] max = [4, 9, 5] } }\n");
    var recording = RecordingLocalSite.open(root);
    var view = open(recording.site());
    var delivered = new CompletableFuture<Void>();
    var file = Path.of("plots/floor.ae");
    try {
      SwingUtilities.invokeAndWait(() -> {
        standIns.newDesignFileDialog.set(dialog -> {
          assertEquals("example.ae", field(dialog).getText());
          field(dialog).setText(file.toString());
          dialog.primaryButton().doClick();
          assertFalse(dialog.primaryButton().isEnabled());
          assertTrue(view.editorPanel().writes().pending());
          assertExampleWorkGuards(view);
          view.editorPanel().writes().whenIdle(() -> delivered.complete(null));
        });
        view.run(EXAMPLE);
      });
      delivered.get(10, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      var text = Files.readString(root.resolve(file));
      assertTrue(text.contains("box = { min = [3, 4, 5] max = [4, 4, 5] }"), text);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("plots/floor.ae:1", view.caretPlace());
        assertTrue(rows(view).contains("floor.ae"));
      });
      var reports = recording.reports();
      int listed = reports.indexOf("watched CREATED plots/floor.ae");
      assertTrue(listed >= 0, reports::toString);
      assertTrue(reports.indexOf("open plots/floor.ae [" + text + "]") > listed, reports::toString);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private void assertExampleWorkGuards(WorkspaceView view) {
    view.requestClose(() -> fail("the site still has queued work"), () -> {});
    view.prepareQuit(prepared -> assertNull(prepared), () -> fail("quit during a site write"));
    view.formatSession()
        .reserve(
            root,
            admission -> {
              assertNull(admission.reservation());
              assertTrue(admission.refusal().startsWith("Wait for site and file operations"));
            });
  }

  @Test
  void cancellingOrARefusedNameChangesNothing() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    Files.writeString(root.resolve("platform.ae"), "cells platform {}\n");
    var recording = RecordingLocalSite.open(root);
    var site = recording.site();
    var view = open(site);
    try {
      var before = recording.reports();
      SwingUtilities.invokeAndWait(() -> {
        String place = view.caretPlace();
        standIns.newDesignFile.set((suggested, blocked, io, created) -> {
          var dialog =
              NewDesignFileDialog.createScaffold(
                  site.root(),
                  suggested,
                  blocked,
                  NewDesignFileDialogTest.INLINE,
                  created,
                  file -> {});
          field(dialog).setText("deck");
          dialog.closeButton().doClick();
        });
        view.run(ID);
        standIns.newDesignFile.set(typing(site.root(), "platform", new ArrayList<>()));
        view.run(ID);
        assertEquals(place, view.caretPlace());
        assertEquals(List.of(Path.of("site.ae"), Path.of("platform.ae")), site.designFiles());
        assertFalse(rows(view).contains("deck.ae"));
      });
      try (var files = Files.list(site.root())) {
        assertEquals(
            List.of("platform.ae", "site.ae"),
            files.map(file -> file.getFileName().toString()).sorted().toList());
      }
      assertEquals("cells platform {}\n", Files.readString(site.root().resolve("platform.ae")));
      assertEquals(before, recording.reports(), "the engine is told nothing");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void askingAgainWhileTheDialogIsOpenOpensNoSecondOne() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    var site = DemoSite.openLocal(root);
    // With no answer about the name, the window shows its own dialog, which the test answers.
    var given = standIns.prompts();
    var view =
        open(
            site,
            new WorkspacePrompts(
                given.closeSite(),
                given.reloadUnsaved(),
                given.saveConflict(),
                given.verificationClose(),
                given.followUpRead(),
                given.moveBlock(),
                null,
                given.newDesignFileDialog(),
                given.renameDialog(),
                given.fileDialog(),
                given.saveFailure(),
                given.reloadFailure()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        // Kept open, as a dialog is while its builder reads a finding that offers the command.
        var shown = new ArrayList<DialogScaffold>();
        standIns.newDesignFileDialog.set(shown::add);
        view.run(ID);
        assertEquals(1, shown.size());
        view.run(EXAMPLE);
        view.run(ID);
        assertEquals(1, shown.size(), "the open dialog is the only one");
        assertFalse(shown.getFirst().dismissed());

        // Once it closes the command asks again.
        shown.getFirst().closeButton().doClick();
        view.run(EXAMPLE);
        assertEquals(2, shown.size());
        assertEquals("example.ae", field(shown.get(1)).getText());
        view.run(ID);
        assertEquals(2, shown.size());
        shown.get(1).closeButton().doClick();
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aFileThatCouldNotBeTakenBackIsListedAndNotOpened() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    var recording = RecordingLocalSite.open(root);
    var site = recording.site();
    var view = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        String place = view.caretPlace();
        var deliveries = new ArrayList<Runnable>();
        // Makes the file, holds its result back, and refuses the work that would remove it,
        // as the site's worker does while its files are locked for formatting.
        var refusing =
            new NewDesignFileDialog.Io() {
              @Override
              public <T> void run(
                  java.util.function.Supplier<T> work, java.util.function.Consumer<T> done) {
                if (!deliveries.isEmpty()) throw new IllegalStateException("locked");
                T result = work.get();
                deliveries.add(() -> done.accept(result));
              }
            };
        standIns.newDesignFile.set((suggested, blocked, io, created) ->
            view.askNewDesignFile(suggested, blocked, refusing, created));
        standIns.newDesignFileDialog.set(dialog -> {
          field(dialog).setText("platform");
          dialog.primaryButton().doClick();
          dialog.closeButton().doClick();
        });
        view.run(ID);
        assertFalse(rows(view).contains("platform.ae"));
        deliveries.getFirst().run();

        assertTrue(Files.isRegularFile(root.resolve("platform.ae")), "the file stays");
        assertTrue(rows(view).contains("platform.ae"), "and the tree lists it");
        assertEquals(List.of(Path.of("site.ae"), Path.of("platform.ae")), site.designFiles());
        assertEquals(place, view.caretPlace(), "nobody asked for it, so it is not opened");
      });
      assertTrue(recording.reports().contains("watched CREATED platform.ae"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void theSiteTreeMenuOffersItAndStartsInTheRowsFolder() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    Files.createDirectories(root.resolve("plots"));
    Files.writeString(root.resolve("plots/east.ae"), "");
    Files.createDirectories(root.resolve("data/roads"));
    Files.writeString(root.resolve("data/roads/curve.txt"), "0 0\n");
    var site = DemoSite.openLocal(root);
    var view = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var suggestions = new ArrayList<String>();
        standIns.newDesignFile.set((suggested, blocked, io, created) -> suggestions.add(suggested));
        var jtree = find(view, JTree.class);
        var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
        for (var key :
            List.of(
                "root",
                "file:site.ae",
                "directory:plots",
                "file:plots/east.ae",
                "file:data/roads/curve.txt")) {
          var menu = tree.menuFor(SiteTreeTest.path(jtree, key));
          var texts = new ArrayList<String>();
          JMenuItem create = null;
          for (Component part : menu.getComponents()) {
            if (part instanceof JPopupMenu.Separator) texts.add("-");
            if (!(part instanceof JMenuItem item)) continue;
            texts.add(item.getText());
            if (ID.equals(item.getClientProperty("studio.actionId"))) create = item;
          }
          // Creation and housekeeping come last on a file, and a folder's own path is copied after
          // them, since a folder has no primary command of its own.
          var expected =
              switch (key.substring(0, key.indexOf(':') + 1)) {
                case "file:" ->
                    List.of(
                        "Open file",
                        "-",
                        "Copy relative path",
                        "-",
                        "New design file…",
                        "Refresh site files");
                case "directory:" ->
                    List.of("New design file…", "Refresh site files", "-", "Copy relative path");
                default -> List.of("New design file…", "Refresh site files");
              };
          assertEquals(expected, texts, key);
          create.doClick();
        }
        // A row under data starts with no folder, since no design file can go there.
        assertEquals(List.of("", "", "plots/", "plots/", ""), suggestions);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aRightClickUnderTheLastRowOpensTheSitesMenuAndStartsInTheSiteFolder() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    Files.createDirectories(root.resolve("plots"));
    Files.writeString(root.resolve("plots/east.ae"), "");
    var site = DemoSite.openLocal(root);
    var view = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var suggestions = new ArrayList<String>();
        standIns.newDesignFile.set((suggested, blocked, io, created) -> suggestions.add(suggested));
        var jtree = find(view, JTree.class);
        var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
        var shown = new ArrayList<JPopupMenu>();
        tree.menuDisplayForTest((menu, x, y) -> shown.add(menu));
        jtree.setSize(240, 600);
        var last = jtree.getRowBounds(jtree.getRowCount() - 1);
        assertEquals(
            "east.ae",
            jtree.getPathForRow(jtree.getRowCount() - 1).getLastPathComponent().toString());
        var below = new java.awt.Point(20, last.y + last.height + 40);
        assertTrue(below.y < jtree.getHeight());
        assertEquals(jtree.getPathForRow(0), tree.menuRowAt(below));
        // On a row the menu is still that row's.
        var onLast = new java.awt.Point(last.x + 2, last.y + 2);
        assertEquals(jtree.getPathForRow(jtree.getRowCount() - 1), tree.menuRowAt(onLast));

        jtree.dispatchEvent(
            new java.awt.event.MouseEvent(
                jtree,
                java.awt.event.MouseEvent.MOUSE_PRESSED,
                0,
                0,
                below.x,
                below.y,
                1,
                true,
                java.awt.event.MouseEvent.BUTTON3));
        assertEquals(1, shown.size(), "the right click opens a menu");
        var menu = shown.getFirst();
        assertEquals("Actions for " + site.name(), menu.getAccessibleContext().getAccessibleName());
        var texts = new ArrayList<String>();
        for (Component part : menu.getComponents())
          if (part instanceof JMenuItem item) texts.add(item.getText());
        assertEquals(List.of("New design file…", "Refresh site files"), texts);
        ((JMenuItem) menu.getComponent(0)).doClick();
        assertEquals(List.of(""), suggestions, "the site's menu starts in the site folder");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void theRecordedDemoDoesNotOfferIt() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
    var view = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Creating a design file requires a local site.", view.unavailableReason(ID));
        var asked = new ArrayList<String>();
        standIns.newDesignFile.set((suggested, blocked, io, created) -> asked.add(suggested));
        view.run(ID);
        assertTrue(asked.isEmpty());
        var jtree = find(view, JTree.class);
        var tree = (SiteTree) SwingUtilities.getAncestorOfClass(SiteTree.class, jtree);
        // The demo's root has no command that applies to it, so it has no menu at all.
        var menu = tree.menuFor(SiteTreeTest.path(jtree, "root"));
        if (menu != null)
          for (Component part : menu.getComponents())
            if (part instanceof JMenuItem item)
              assertFalse(ID.equals(item.getClientProperty("studio.actionId")));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aScanThatStartedBeforeTheFileExistedCannotUnlistIt() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
    var site = DemoSite.openLocal(root);
    var early = site.discoverDesignFiles(() -> List.of(Path.of("site.ae")));
    var file = Path.of("platform.ae");
    Files.writeString(site.root().resolve(file), "");
    site.addDesignFile(file);
    site.addDesignFile(file);
    site.publishDesignFiles(early);
    assertEquals(List.of(Path.of("site.ae"), file), site.designFiles());
    // A scan that starts afterwards is the truth again, as when the file is deleted outside Studio.
    Files.delete(site.root().resolve(file));
    site.publishDesignFiles(site.discoverDesignFiles());
    assertEquals(List.of(Path.of("site.ae")), site.designFiles());
  }

  private static List<String> rows(WorkspaceView view) {
    var names = new ArrayList<String>();
    var root = (DefaultMutableTreeNode) find(view, JTree.class).getModel().getRoot();
    root.depthFirstEnumeration().asIterator().forEachRemaining(row -> names.add(row.toString()));
    return names;
  }

  private static JTextField field(Container root) {
    for (var field : all(root, JTextField.class, new ArrayList<>()))
      if (NewDesignFileDialog.FIELD.equals(field.getName())) return field;
    throw new AssertionError("Missing the name field");
  }

  private static <T> List<T> all(Component component, Class<T> type, List<T> found) {
    if (type.isInstance(component)) found.add(type.cast(component));
    if (component instanceof Container container)
      for (Component child : container.getComponents()) all(child, type, found);
    return found;
  }

  private static <T> T find(Component component, Class<T> type) {
    var found = all(component, type, new ArrayList<>());
    if (found.isEmpty()) throw new AssertionError("Missing " + type.getSimpleName());
    return found.getFirst();
  }
}
