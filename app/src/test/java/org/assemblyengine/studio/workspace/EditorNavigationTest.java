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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorNavigationTest {
  @TempDir Path directory;

  @Test
  void aSingleOpenedFileHasAVisibleTabAndNoUnsavedChanges() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site {\r\n}\r\n");
    var panel = panel();
    try {
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        var tabs = find(panel, JTabbedPane.class);
        tabs.setSize(480, 320);
        tabs.doLayout();
        assertEquals(1, tabs.getTabCount());
        assertTrue(tabs.getBoundsAt(0).height > 0);
        assertFalse(panel.dirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void aMissingDesignFileReportsAPlainHeadlineAndDoesNotOpenATab() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site {\n}\n");
    var site = DemoSite.openLocal(directory);
    var panel = new AtomicReference<EditorPanel>();
    var failure = new java.util.concurrent.CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(
          new EditorPanel(
              site,
              text -> {
                if (text.contains("missing.ae")) failure.complete(text);
              },
              ignored -> null));
      panel.get().open(Path.of("missing.ae"), 1, 1);
    });
    try {
      assertEquals("Studio couldn't open missing.ae.", failure.get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> assertNull(panel.get().currentFile()));
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::dispose);
    }
  }

  @Test
  void historyRestoresCaretReopensClosedFilesAndBranches() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "first line\nsecond line\n");
    Files.writeString(directory.resolve("other.ae"), "other line\n");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> panel.caret(2, 4));
      open(panel, Path.of("other.ae"));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.goBack());
        assertEquals(Path.of("site.ae"), panel.currentFile());
        assertEquals(14, area(panel).getCaretPosition());
        assertTrue(panel.goForward());
        assertTrue(panel.closeCurrent());
      });
      var reopened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (Path.of("other.ae").equals(panel.currentFile()) && !panel.isBusy())
            reopened.countDown();
        });
        assertTrue(panel.goForward());
      });
      assertTrue(reopened.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.goBack());
        panel.open(Path.of("site.ae"), 1, 3);
        assertFalse(panel.canGoForward());
        assertTrue(panel.goBack());
        assertEquals(14, area(panel).getCaretPosition());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void goToLineMovesTheCaretReportsPlainErrorsAndRecordsHistory() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "first line\nsecond line\n\nlast");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      SwingUtilities.invokeAndWait(() -> assertFalse(panel.canGoToLine()));
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.canGoToLine());
        assertNull(panel.goToLine("2"));
        assertEquals(11, area(panel).getCaretPosition());
        assertNull(panel.goToLine(" 2:4 "));
        assertEquals(14, area(panel).getCaretPosition());
        assertNull(panel.goToLine("1:11"));
        assertEquals(10, area(panel).getCaretPosition());
        assertNull(panel.goToLine("4:"));
        assertEquals(24, area(panel).getCaretPosition());

        var caret = area(panel).getCaretPosition();
        assertEquals("Line 5 is out of range. Enter a number from 1 to 4.", panel.goToLine("5"));
        assertEquals("Line 0 is out of range. Enter a number from 1 to 4.", panel.goToLine("0"));
        assertEquals(
            "Line 99999999999999999999 is out of range. Enter a number from 1 to 4.",
            panel.goToLine("99999999999999999999"));
        assertEquals(
            "Column 13 is out of range for line 1. Enter a column from 1 to 11.",
            panel.goToLine("1:13"));
        assertEquals(
            "Column 0 is out of range for line 1. Enter a column from 1 to 11.",
            panel.goToLine("1:0"));
        for (var text : new String[] {"", "  ", "abc", "-3", "2:x", "1:2:3"}) {
          assertEquals(
              "Enter a line number, or a line and column such as 12:4.",
              panel.goToLine(text),
              text);
        }
        assertEquals(caret, area(panel).getCaretPosition());

        assertTrue(panel.goBack());
        assertEquals(10, area(panel).getCaretPosition());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void tabSwitchSupersedesPendingHistoryReopen() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site\n");
    Files.writeString(directory.resolve("other.ae"), "other\n");
    Files.writeString(directory.resolve("third.ae"), "third\n");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      open(panel, Path.of("site.ae"));
      open(panel, Path.of("other.ae"));
      open(panel, Path.of("third.ae"));
      var finished = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.goBack());
        assertTrue(panel.goBack());
        assertTrue(panel.closeCurrent());
        assertEquals(Path.of("other.ae"), panel.currentFile());
        panel.onStateChanged(() -> {
          if (!panel.isBusy()) finished.countDown();
        });
        assertTrue(panel.goBack());
        assertTrue(panel.isBusy());
        assertTrue(panel.selectPath(Path.of("third.ae")));
      });
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Path.of("third.ae"), panel.currentFile());
        assertTrue(panel.goBack());
        assertEquals(Path.of("other.ae"), panel.currentFile());
        assertTrue(panel.goForward());
        assertEquals(Path.of("third.ae"), panel.currentFile());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void closingLastTabDisablesNavigationUntilAFileIsOpened() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site\n");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.closeCurrent());
        assertFalse(panel.canGoBack());
        assertFalse(panel.canGoForward());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void concurrentOpenRequestsLoadAllTabsAndIgnoreDuplicateRequests() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site\n");
    Files.writeString(directory.resolve("other.ae"), "other\n");
    Files.writeString(directory.resolve("third.ae"), "third\n");
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = ref.get();
    try {
      var finished = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (!panel.isBusy()) finished.countDown();
        });
        panel.open(Path.of("site.ae"));
        panel.open(Path.of("other.ae"));
        panel.open(Path.of("third.ae"));
        panel.open(Path.of("third.ae"));
      });
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(3, find(panel, JTabbedPane.class).getTabCount());
        assertEquals(Path.of("third.ae"), panel.currentFile());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void diagnosticUsesDirtyTextAndPreservesNavigationOnRefusal() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "original\n");
    var panel = panel();
    try {
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        area(panel).setText("dirty\ntext");
        area(panel).setCaretPosition(2);
        for (var target :
            new DiagnosticLocation[] {
              new DiagnosticLocation(Path.of("site.ae"), 3, 1, 0),
              new DiagnosticLocation(Path.of("site.ae"), 1, 7, 6),
              new DiagnosticLocation(Path.of("site.ae"), 1, 1, 6)
            }) {
          var result = new AtomicReference<EditorPanel.DiagnosticNavigation>();
          panel.openDiagnostic(target, result::set);
          assertEquals(EditorPanel.DiagnosticNavigation.INVALID, result.get());
          assertEquals(2, area(panel).getCaretPosition());
          assertEquals(1, find(panel, JTabbedPane.class).getTabCount());
          assertFalse(panel.canGoBack());
        }
        var result = new AtomicReference<EditorPanel.DiagnosticNavigation>();
        panel.openDiagnostic(new DiagnosticLocation(Path.of("site.ae"), 2, 5, 4), result::set);
        assertEquals(EditorPanel.DiagnosticNavigation.OPENED, result.get());
        assertEquals(10, area(panel).getCaretPosition());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void diagnosticValidatesClosedFileBeforeOpening() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site\n");
    Files.writeString(directory.resolve("other.ae"), "ab\r\n😀x\n");
    var panel = panel();
    try {
      open(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> area(panel).setCaretPosition(2));
      for (var target :
          new DiagnosticLocation[] {
            new DiagnosticLocation(Path.of("other.ae"), 4, 1, 0),
            new DiagnosticLocation(Path.of("other.ae"), 1, 4, 3),
            new DiagnosticLocation(Path.of("other.ae"), 2, 1, 4)
          }) {
        assertEquals(EditorPanel.DiagnosticNavigation.INVALID, navigate(panel, target));
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(Path.of("site.ae"), panel.currentFile());
          assertEquals(2, area(panel).getCaretPosition());
          assertEquals(1, find(panel, JTabbedPane.class).getTabCount());
          assertFalse(panel.canGoBack());
        });
      }
      assertEquals(
          EditorPanel.DiagnosticNavigation.OPENED,
          navigate(panel, new DiagnosticLocation(Path.of("other.ae"), 2, 3, 3)));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Path.of("other.ae"), panel.currentFile());
        assertEquals(area(panel).getText().indexOf("😀") + 2, area(panel).getCaretPosition());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  @Test
  void deliveredLateDiagnosticCannotOverrideNewSelectionOrDisposedPanel() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site\n");
    Files.writeString(directory.resolve("other.ae"), "other\n");
    Files.writeString(directory.resolve("third.ae"), "third\n");
    var panel = panel();
    var queue = new LinkedBlockingQueue<Runnable>();
    var callbacks = new AtomicInteger();
    try {
      open(panel, Path.of("site.ae"));
      open(panel, Path.of("other.ae"));
      SwingUtilities.invokeAndWait(() -> {
        panel.diagnosticDeliveryForTest(queue::add);
        panel.openDiagnostic(
            new DiagnosticLocation(Path.of("third.ae"), 1, 1, 1),
            ignored -> callbacks.incrementAndGet());
      });
      var delivery = queue.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivery);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.selectPath(Path.of("site.ae")));
        delivery.run();
        assertEquals(Path.of("site.ae"), panel.currentFile());
        assertEquals(2, find(panel, JTabbedPane.class).getTabCount());
        assertEquals(0, callbacks.get());
        panel.openDiagnostic(
            new DiagnosticLocation(Path.of("third.ae"), 1, 1, 1),
            ignored -> callbacks.incrementAndGet());
      });
      var afterDispose = queue.poll(5, TimeUnit.SECONDS);
      assertNotNull(afterDispose);
      SwingUtilities.invokeAndWait(() -> {
        panel.dispose();
        afterDispose.run();
        assertEquals(0, callbacks.get());
        assertEquals(0, find(panel, JTabbedPane.class).getTabCount());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private EditorPanel panel() throws Exception {
    var site = DemoSite.openLocal(directory);
    var ref = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    return ref.get();
  }

  private static EditorPanel.DiagnosticNavigation navigate(
      EditorPanel panel, DiagnosticLocation target) throws Exception {
    var finished = new CountDownLatch(1);
    var result = new AtomicReference<EditorPanel.DiagnosticNavigation>();
    SwingUtilities.invokeAndWait(() ->
        panel.openDiagnostic(
            target,
            value -> {
              result.set(value);
              finished.countDown();
            }));
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    return result.get();
  }

  private static void open(EditorPanel panel, Path file) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (file.equals(panel.currentFile()) && !panel.isBusy()) opened.countDown();
      });
      panel.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
  }

  private static RSyntaxTextArea area(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    return find(tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
