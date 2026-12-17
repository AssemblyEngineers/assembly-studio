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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.FileNavigator;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteFileRefreshTest {
  @TempDir Path root;

  @Test
  void refreshPublishesCompleteDiscoveryAndFailureKeepsPriorSnapshot() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    Files.writeString(root.resolve("old.ae"), "old\n");
    var site = DemoSite.openLocal(root);
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(site);
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      SwingUtilities.invokeAndWait(() -> findEditor(view[0]).setText("unsaved edits"));
      Files.move(root.resolve("old.ae"), root.resolve("renamed.ae"));
      Files.writeString(root.resolve("added.ae"), "added\n");
      var completed = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        view[0].fileDiscoveryForTest(() -> DemoSite.scanFiles(site.root()), completed::countDown);
        view[0].run("file.refresh-site");
      });
      assertTrue(completed.await(10, TimeUnit.SECONDS));
      assertEquals(
          List.of(Path.of("site.ae"), Path.of("added.ae"), Path.of("renamed.ae")),
          site.designFiles());
      SwingUtilities.invokeAndWait(() -> {
        var tree = find(view[0], JTree.class);
        var rootNode = (DefaultMutableTreeNode) tree.getModel().getRoot();
        var rows = rootNode.depthFirstEnumeration().asIterator();
        var names = new java.util.ArrayList<String>();
        rows.forEachRemaining(row -> names.add(row.toString()));
        assertTrue(names.contains("added.ae"));
        assertTrue(names.contains("renamed.ae"));
        assertFalse(names.contains("old.ae"));
        assertEquals("site.ae", tree.getSelectionPath().getLastPathComponent().toString());
        var navigator =
            FileNavigator.createPicker(
                site.designFiles(),
                file -> {},
                null,
                new org.assemblyengine.studio.ui.QuickPicker.Recents(5));
        assertEquals(Path.of("added.ae"), navigator.rows().get(1));
        assertEquals(Path.of("renamed.ae"), navigator.rows().get(2));
      });
      // Every listing from here on fails, including any the site watcher starts. The listings
      // already under way finish first, so none of them can publish the deletion below.
      var failed = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() ->
          view[0].fileDiscoveryForTest(
              () -> {
                throw new IllegalStateException("failed");
              },
              failed::countDown));
      WorkspaceTestSupport.awaitLoaded(view[0]);
      Files.delete(root.resolve("added.ae"));
      SwingUtilities.invokeAndWait(() -> view[0].run("file.refresh-site"));
      assertTrue(failed.await(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view[0].unavailableReason("status.details"));
        assertFalse(view[0].statusBar().message().contains("IllegalStateException"));
      });
      assertTrue(site.designFiles().contains(Path.of("added.ae")));
      var retried = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        view[0].fileDiscoveryForTest(() -> DemoSite.scanFiles(site.root()), retried::countDown);
        view[0].run("file.refresh-site");
      });
      assertTrue(retried.await(10, TimeUnit.SECONDS));
      assertEquals(List.of(Path.of("site.ae"), Path.of("renamed.ae")), site.designFiles());
      SwingUtilities.invokeAndWait(
          () -> assertEquals("unsaved edits", findEditor(view[0]).getText()));
      assertEquals("site = {}\n", Files.readString(root.resolve("site.ae")));
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  @Test
  void aSlowListingNeverBringsBackAFileANewerListingFoundDeleted() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    Files.writeString(root.resolve("deleted.ae"), "deleted\n");
    var site = DemoSite.openLocal(root);
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(site);
    });
    var held = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var shownWhenFinished = new java.util.concurrent.atomic.AtomicReference<List<Path>>();
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      assertTrue(site.designFiles().contains(Path.of("deleted.ae")));
      // Refresh site files lists deleted.ae and is then held, as a slow disk would hold it.
      var first = new java.util.concurrent.atomic.AtomicBoolean(true);
      SwingUtilities.invokeAndWait(() -> {
        view[0].fileDiscoveryForTest(
            () -> {
              var files = DemoSite.scanFiles(site.root());
              if (first.getAndSet(false)) {
                held.countDown();
                while (release.getCount() != 0) {
                  try {
                    release.await();
                  } catch (InterruptedException ignored) {
                    // Only the test's release ends the hold.
                  }
                }
              }
              return files;
            },
            () -> {
              shownWhenFinished.set(site.designFiles());
              finished.countDown();
            });
        view[0].run("file.refresh-site");
      });
      assertTrue(held.await(10, TimeUnit.SECONDS));
      // The file is deleted, and the site watcher's newer listing publishes the deletion.
      Files.delete(root.resolve("deleted.ae"));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      while (site.designFiles().contains(Path.of("deleted.ae"))) {
        assertTrue(System.nanoTime() < deadline, "The site watcher never listed the deletion");
        Thread.sleep(50);
      }
      release.countDown();
      assertTrue(finished.await(10, TimeUnit.SECONDS));
      assertEquals(
          List.of(Path.of("site.ae")),
          shownWhenFinished.get(),
          "The held listing started first, so it never replaces the newer one");
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  @Test
  void cancelAbandonsOnlyThePendingDiscovery() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(root);
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(site);
    });
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      SwingUtilities.invokeAndWait(() -> {
        view[0].fileDiscoveryForTest(
            () -> {
              started.countDown();
              while (release.getCount() != 0) {
                try {
                  release.await();
                } catch (InterruptedException ignored) {
                  // A cancelled discovery can still finish without publishing its stale result.
                }
              }
              return List.of(Path.of("obsolete.ae"));
            },
            finished::countDown);
        view[0].run("file.refresh-site");
        assertTrue(view[0].statusBar().hasAction("file.cancel-refresh"));
      });
      assertTrue(started.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        view[0].run("file.cancel-refresh");
        assertNotNull(view[0].unavailableReason("file.cancel-refresh"));
        assertFalse(view[0].statusBar().hasAction("file.cancel-refresh"));
      });
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      assertEquals(List.of(Path.of("site.ae")), site.designFiles());
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  @Test
  void supersededAndDisposedScansCannotPublish() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var site = DemoSite.openLocal(root);
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(site);
    });
    WorkspaceTestSupport.awaitLoaded(view[0]);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var exited = new CountDownLatch(1);
    var latest = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      view[0].fileDiscoveryForTest(
          () -> {
            started.countDown();
            while (true) {
              try {
                release.await();
                break;
              } catch (InterruptedException ignored) {
                // Exercise a scanner that completes after cancellation.
              }
            }
            exited.countDown();
            return List.of(Path.of("obsolete.ae"));
          },
          () -> {});
      view[0].run("file.refresh-site");
    });
    assertTrue(started.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      view[0].fileDiscoveryForTest(() -> List.of(Path.of("new.ae")), latest::countDown);
      view[0].run("file.refresh-site");
    });
    assertTrue(latest.await(10, TimeUnit.SECONDS));
    release.countDown();
    assertTrue(exited.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(List.of(Path.of("new.ae")), site.designFiles());
    var closingStarted = new CountDownLatch(1);
    var closingRelease = new CountDownLatch(1);
    var closingExited = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      view[0].fileDiscoveryForTest(
          () -> {
            closingStarted.countDown();
            while (true) {
              try {
                closingRelease.await();
                break;
              } catch (InterruptedException ignored) {
                // Exercise completion after disposal.
              }
            }
            closingExited.countDown();
            return List.of(Path.of("closed.ae"));
          },
          () -> {});
      view[0].run("file.refresh-site");
    });
    assertTrue(closingStarted.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(view[0]::dispose);
    closingRelease.countDown();
    assertTrue(closingExited.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> view[0].run("file.refresh-site"));
    assertEquals(List.of(Path.of("new.ae")), site.designFiles());
  }

  private static RSyntaxTextArea findEditor(Component component) {
    return find(component, RSyntaxTextArea.class);
  }

  private static <T> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
