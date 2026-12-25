package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneResize;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/// What a person changes while the desk's remembered arrangement is still being read.
class StudioDeskLateReadTest {
  @TempDir Path temporary;
  private Path site;
  private StudioPreferences preferences;

  @BeforeEach
  void makeSite() throws IOException {
    site = Files.createDirectory(temporary.resolve("rail-yard")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
  }

  @AfterEach
  void finishWrites() throws Exception {
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(5, TimeUnit.SECONDS);
  }

  @Test
  void hidingAPaneKeepsTheRestAsRemembered() throws Exception {
    remember();
    try (var current = open()) {
      current.run("view.site");
      current.deliver();
      assertDesk(current, changed("active", null));
    }
    assertSaved(changed("active", null));
  }

  @Test
  void hidingThePreviewKeepsItHidden() throws Exception {
    remember(changed("preview", true));
    try (var current = open()) {
      edt(() -> {
        current.desk().closePane("view3d");
        return null;
      });
      current.deliver();
      assertDesk(current, changed("preview", false));
    }
  }

  @Test
  void aMovedPaneStaysWhereItWasMoved() throws Exception {
    remember();
    try (var current = open()) {
      edt(() -> {
        current.desk().movePane("annotations", PaneRegion.BOTTOM);
        current.desk().closePane("annotations");
        return null;
      });
      current.deliver();
      // The remembered arrangement has the pane on the right, where it is pinned.
      var expected = changed("locations", Map.of("annotations", "BOTTOM"));
      expected.put("output", null);
      expected.put("pinned", null);
      assertDesk(current, expected);
    }
  }

  @Test
  void aChangeOfTheTaskInFrontKeepsTheRestAsRemembered() throws Exception {
    remember();
    try (var current = open()) {
      current.run("view.plan");
      current.deliver();
      assertDesk(current, changed("active", "plan"));
    }
  }

  @Test
  void aKeyboardResizeKeepsTheRestAsRemembered() throws Exception {
    remember();
    int stepped;
    try (var current = open()) {
      current.run("window.resize-panes");
      current.key(KeyEvent.VK_RIGHT);
      current.key(KeyEvent.VK_ENTER);
      stepped = edt(() -> current.desk().sizes().left());
      current.deliver();
      assertDesk(current, changed("left", stepped));
    }
  }

  @Test
  void closingBeforeTheReadEndsKeepsTheFile() throws Exception {
    remember();
    var before = Files.readAllBytes(lastFile());
    try (var untouched = open()) {
      untouched.quiet();
    }
    assertKept(before);
    try (var changed = open()) {
      changed.run("view.site");
      changed.run("studio.source");
    }
    assertKept(before);
  }

  @Test
  void aResetIsSavedThoughTheReadIsStillOut() throws Exception {
    remember();
    var chosen = new LinkedHashMap<String, Object>();
    try (var current = open()) {
      current.run("window.reset-layout");
      chosen.putAll(edt(() -> current.desk().snapshot(false)));
    }
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertSaved(chosen);
  }

  @Test
  void aResetAfterTheReadRanOutOfTimeIsSaved() throws Exception {
    remember();
    var chosen = new LinkedHashMap<String, Object>();
    try (var current = open()) {
      current.awaitStatus("Studio couldn’t read the layout for this site.");
      current.run("window.reset-layout");
      chosen.putAll(edt(() -> current.desk().snapshot(false)));
    }
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertSaved(chosen);
  }

  @Test
  void aPaneHiddenAfterTheReadRanOutOfTimeKeepsTheFile() throws Exception {
    remember();
    var before = Files.readAllBytes(lastFile());
    try (var current = open()) {
      current.awaitStatus("Studio couldn’t read the layout for this site.");
      current.run("view.site");
    }
    assertKept(before);
  }

  @Test
  void leavingAKeyboardResizeWithEscapeIsNoChange() throws Exception {
    remember();
    try (var current = open()) {
      current.run("window.resize-panes");
      current.key(KeyEvent.VK_RIGHT);
      current.key(KeyEvent.VK_ESCAPE);
      current.deliver();
      assertDesk(current, remembered());
    }
    assertSaved(remembered());
  }

  @Test
  void eachDividerKeepsItsOwnSize() throws Exception {
    remember();
    for (int moved = 0; moved < 4; moved++) {
      try (var current = open()) {
        current.run("view.runs");
        current.run("view.inspector");
        current.run("window.resize-panes");
        for (int i = 0; i < moved; i++) current.key(KeyEvent.VK_TAB);
        var before = edt(current.desk()::sizes);
        var across = edt(current::dividerRunsUpAndDown);
        current.key(across ? KeyEvent.VK_LEFT : KeyEvent.VK_UP);
        current.key(KeyEvent.VK_ENTER);
        var stepped = edt(current.desk()::sizes);
        assertNotEquals(before, stepped);
        current.deliver();
        var expected = changed("output", "run");
        if (stepped.left() != before.left()) expected.put("left", stepped.left());
        if (stepped.right() != before.right()) expected.put("right", stepped.right());
        if (stepped.bottom() != before.bottom()) expected.put("drawer", stepped.bottom());
        if (Double.compare(stepped.editor(), before.editor()) != 0)
          expected.put("editor", stepped.editor());
        // The Inspector was already on the right or in the task slot, as the width has it.
        expected.remove("active");
        expected.remove("pinned");
        assertDesk(current, expected);
      }
      remember();
    }
  }

  @Test
  void aDoubleClickedDividerKeepsItsDefault() throws Exception {
    remember();
    try (var current = open()) {
      var untouched = edt(current.desk()::sizes);
      current.pointer(MouseEvent.MOUSE_CLICKED, 2);
      current.deliver();
      assertDesk(current, changed("left", untouched.left()));
    }
  }

  @Test
  void aPaneShownStaysWhereItIs() throws Exception {
    remember();
    try (var current = open()) {
      current.run("view.annotations");
      current.deliver();
      var expected = changed("active", "annotations");
      expected.put("locations", Map.of());
      expected.remove("pinned");
      assertDesk(current, expected);
    }
  }

  @Test
  void aRememberedFloatingPaneDoesNotDisplaceAChosenOne() throws Exception {
    remember(changed("floating", List.of("run")));
    try (var untouched = open()) {
      untouched.deliver();
      assertDesk(untouched, changed("output", "run"));
    }
    remember(changed("floating", List.of("run")));
    try (var current = open()) {
      current.run("view.findings");
      current.deliver();
      assertDesk(current, remembered());
    }
  }

  @Test
  void aMaximizedPaneStaysAndStaysShown() throws Exception {
    remember();
    try (var preview = open()) {
      preview.run("studio.preview");
      preview.deliver();
      assertEquals("view3d", edt(preview.desk()::maximizedPane));
      var expected = changed("preview", true);
      expected.put("last", "view3d");
      assertDesk(preview, expected);
    }
    remember(changed("floating", List.of("run")));
    try (var source = open()) {
      source.run("studio.source");
      source.deliver();
      assertEquals("editor", edt(source.desk()::maximizedPane));
    }
  }

  @Test
  void returningFromInspectingGoesToTheRememberedArrangement() throws Exception {
    remember();
    try (var current = open()) {
      current.run("studio.inspect");
      var inspecting = edt(() -> current.desk().snapshot(false));
      current.deliver();
      var during = changed("preview", true);
      for (var field : List.of("active", "pinned", "output", "last"))
        during.put(field, inspecting.get(field));
      assertDesk(current, during);
      current.run("studio.restore-work");
      var back = remembered();
      assertDesk(current, back);
    }
  }

  @Test
  void resettingTheLayoutBeforeTheReadEndsTakesNothingFromIt() throws Exception {
    remember();
    var defaults = new LinkedHashMap<String, Object>();
    try (var current = open()) {
      current.run("window.reset-layout");
      defaults.putAll(edt(() -> current.desk().snapshot(false)));
      current.deliver();
      assertDesk(current, defaults);
    }
    assertEquals(null, defaults.get("output"));
    assertSaved(defaults);
  }

  @Test
  void aLayoutOpenedBeforeTheReadEndsIsNotAddedTo() throws Exception {
    remember();
    try (var current = open()) {
      var named = edt(() -> current.desk().snapshot(false));
      named.put("output", "run");
      edt(() -> {
        current.desk().applyLayout(DeskLayouts.encode(named));
        return null;
      });
      current.deliver();
      assertDesk(current, named);
    }
  }

  @Test
  void whatStudioArrangesByItselfChoosesNothing() throws Exception {
    remember();
    try (var building = open(desk -> desk.showPane("run"))) {
      building.deliver();
      assertDesk(building, remembered());
    }
    remember();
    try (var resized = open()) {
      edt(() -> {
        resized.view().setSize(1000, 700);
        layout(resized.view());
        resized.view().setSize(1440, 900);
        layout(resized.view());
        return null;
      });
      resized.deliver();
      assertDesk(resized, remembered());
    }
  }

  @Test
  void aChosenDrawerStaysWhenARememberedProfilePanelArrivesLater() throws Exception {
    // One that floated comes back in front of the drawer, whatever the drawer field names.
    remember(changed("floating", List.of(WorkspacePanes.PROFILE)));
    try (var current = open()) {
      current.run("view.runs");
      current.deliver();
      edt(() -> {
        var panel =
            new PaneSpec(
                WorkspacePanes.PROFILE,
                "Profile",
                "run",
                PaneRegion.BOTTOM,
                9,
                true,
                true,
                null,
                new JPanel());
        current.view().extensionPanes().register(panel);
        return null;
      });
      assertDesk(current, changed("output", "run"));
    }
  }

  @Test
  void readingTheRememberedArrangementDropsNoOtherRead() throws Exception {
    // A dialog's read is dropped when the desk's revision moves under it. Shared sizes and a pane
    // that was floating are what would move it.
    var shared = new PaneLayout.Sizes(318, 380, .47, .34);
    new LayoutStore(sharedFile()).saveSizes(shared).get(5, TimeUnit.SECONDS);
    assertRevisionStays();
    remember(changed("floating", List.of("run")));
    assertRevisionStays();
  }

  private void assertRevisionStays() throws Exception {
    try (var current = open()) {
      var before = edt(current.desk()::revision);
      current.deliver();
      assertEquals(before, edt(current.desk()::revision));
    }
  }

  @Test
  void aReadThatEndsUnderAHeldDividerWaitsForTheRelease() throws Exception {
    remember();
    try (var current = open()) {
      current.pointer(MouseEvent.MOUSE_PRESSED, 1);
      current.deliver();
      assertEquals(null, edt(() -> current.desk().snapshot(false).get("output")));
      current.pointer(MouseEvent.MOUSE_RELEASED, 1);
      assertDesk(current, remembered());
    }
  }

  @Test
  void aReadThatEndsDuringAKeyboardResizeWaitsForItsEnd() throws Exception {
    remember();
    try (var kept = open()) {
      kept.run("window.resize-panes");
      kept.deliver();
      assertEquals(null, edt(() -> kept.desk().snapshot(false).get("output")));
      kept.key(KeyEvent.VK_RIGHT);
      var stepped = edt(() -> kept.desk().snapshot(false).get("output"));
      assertEquals(null, stepped);
      kept.key(KeyEvent.VK_ENTER);
      var left = edt(() -> kept.desk().sizes().left());
      assertNotEquals(318, left);
      assertDesk(kept, changed("left", left));
    }
    remember();
    try (var put = open()) {
      put.run("window.resize-panes");
      put.deliver();
      put.key(KeyEvent.VK_RIGHT);
      put.key(KeyEvent.VK_ESCAPE);
      assertDesk(put, remembered());
    }
  }

  @Test
  void aWindowClosedWhileTheReadWaitsKeepsTheFile() throws Exception {
    remember();
    var before = Files.readAllBytes(lastFile());
    try (var current = open()) {
      current.run("view.site");
      current.pointer(MouseEvent.MOUSE_PRESSED, 1);
      current.deliver();
    }
    assertKept(before);
  }

  @Test
  void aFileThatCannotBeReadIsReplacedOnlyAfterAChange() throws Exception {
    Files.createDirectories(lastFile().getParent());
    Files.writeString(lastFile(), "not a layout");
    var before = Files.readAllBytes(lastFile());
    try (var untouched = open()) {
      untouched.deliver();
      untouched.awaitStatus("Studio couldn’t read the layout for this site.");
    }
    assertKept(before);
    var expected = new LinkedHashMap<String, Object>();
    try (var changed = open()) {
      changed.run("view.site");
      changed.deliver();
      expected.putAll(edt(() -> changed.desk().snapshot(false)));
    }
    assertSaved(expected);
  }

  @Test
  void aReadThatRunsOutOfTimeKeepsTheFile() throws Exception {
    remember();
    var before = Files.readAllBytes(lastFile());
    try (var current = open()) {
      current.run("view.site");
      // The read is never run, so its deadline is what ends it.
      current.awaitStatus("Studio couldn’t read the layout for this site.");
    }
    assertKept(before);
  }

  @Test
  void theSharedSizesFillOnlyWhatWasNotChosen() throws Exception {
    var shared = new PaneLayout.Sizes(318, 380, .47, .34);
    new LayoutStore(sharedFile()).saveSizes(shared).get(5, TimeUnit.SECONDS);
    try (var early = open()) {
      early.run("window.resize-panes");
      early.key(KeyEvent.VK_RIGHT);
      early.key(KeyEvent.VK_ENTER);
    }
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertFalse(Files.exists(lastFile()));
    try (var current = open()) {
      current.run("window.resize-panes");
      current.key(KeyEvent.VK_RIGHT);
      current.key(KeyEvent.VK_ENTER);
      current.run("view.site");
      var left = edt(() -> current.desk().sizes().left());
      current.deliver();
      assertEquals(new PaneLayout.Sizes(left, 380, .47, .34), edt(current.desk()::sizes));
      assertEquals(null, edt(() -> current.desk().snapshot(false).get("active")));
    }
  }

  /// The dialog's own reads go on as they did: the remembered arrangement arriving drops neither.
  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aNamedLayoutOpensThoughTheReadEndsMeanwhile() throws Exception {
    remember();
    var named = changed("output", "run");
    saveNamed("Detail", named);
    try (var current = shown()) {
      SwingUtilities.invokeLater(() -> current.view().run("studio.open-arrangement"));
      await("the names are asked for", () -> !current.window().reads().isEmpty());
      current.deliver();
      assertDesk(current.window(), remembered());
      current.window().nextRead();
      current.accept("Open named layout");
      current.window().nextRead();
      assertDesk(current.window(), named);
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aNamedLayoutOpenedFromItsDialogBeforeTheReadEndsIsNotAddedTo() throws Exception {
    remember();
    var named = changed("output", "run");
    saveNamed("Detail", named);
    try (var current = shown()) {
      SwingUtilities.invokeLater(() -> current.view().run("studio.open-arrangement"));
      await("the names are asked for", () -> !current.window().reads().isEmpty());
      current.window().nextRead();
      current.accept("Open named layout");
      current.window().nextRead();
      current.deliver();
      assertDesk(current.window(), named);
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void escapeTakesBackADragMadeDuringAKeyboardResize() throws Exception {
    remember();
    try (var current = shown()) {
      current.window().run("window.resize-panes");
      current.drag(MouseEvent.MOUSE_PRESSED, 3);
      current.drag(MouseEvent.MOUSE_DRAGGED, 63);
      current.drag(MouseEvent.MOUSE_RELEASED, 3);
      current.window().key(KeyEvent.VK_ESCAPE);
      current.deliver();
      assertDesk(current.window(), remembered());
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aMovedPaneThatFloatsStaysInItsWindow() throws Exception {
    remember();
    try (var current = shown()) {
      var agent = edt(() -> current.view().extensionPanes().find("agent").component());
      edt(() -> {
        current.desk().movePane("agent", PaneRegion.RIGHT);
        current.desk().floatPane("agent");
        return null;
      });
      current.deliver();
      edt(() -> {
        assertTrue(current.desk().isFloating("agent"));
        assertNotSame(current.frame(), SwingUtilities.getWindowAncestor(agent));
        assertEquals("findings", current.desk().selectedDrawerPane());
        return null;
      });
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aDragKeepsThatSizeAndTheRest() throws Exception {
    remember();
    try (var current = shown()) {
      current.drag(MouseEvent.MOUSE_PRESSED, 3);
      current.drag(MouseEvent.MOUSE_DRAGGED, 63);
      current.drag(MouseEvent.MOUSE_RELEASED, 3);
      var left = edt(() -> current.desk().sizes().left());
      assertNotEquals(264, left);
      current.deliver();
      assertDesk(current.window(), changed("left", left));
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aReadThatEndsDuringADragWaitsForTheRelease() throws Exception {
    remember();
    try (var current = shown()) {
      current.drag(MouseEvent.MOUSE_PRESSED, 3);
      current.drag(MouseEvent.MOUSE_DRAGGED, 63);
      var left = edt(() -> current.desk().sizes().left());
      current.deliver();
      assertEquals(null, edt(() -> current.desk().snapshot(false).get("output")));
      current.drag(MouseEvent.MOUSE_RELEASED, 3);
      edt(() -> null);
      assertDesk(current.window(), changed("left", left));
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aDragBroughtBackChoosesNothing() throws Exception {
    remember();
    try (var current = shown()) {
      int from = edt(current::dividerX);
      current.drag(MouseEvent.MOUSE_PRESSED, 3);
      current.drag(MouseEvent.MOUSE_DRAGGED, 63);
      int moved = edt(current::dividerX) - from;
      assertNotEquals(0, moved);
      current.drag(MouseEvent.MOUSE_DRAGGED, 3 - moved);
      current.drag(MouseEvent.MOUSE_RELEASED, 3);
      current.deliver();
      assertDesk(current.window(), remembered());
    }
  }

  /// The window's width moves the Inspector and puts it in front again, since it had focus.
  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void anInspectorMovedByTheWidthChoosesNothing() throws Exception {
    remember();
    try (var current = shown()) {
      edt(() -> {
        current.frame().setSize(1800, 900);
        current.frame().toFront();
        current.frame().requestFocus();
        return null;
      });
      await("the Inspector is pinned", () -> current.view().inspectorPinned());
      edt(() -> {
        DockHost.focusIn(current.view().extensionPanes().find("inspector").component());
        return null;
      });
      await("the Inspector has focus", () -> "inspector".equals(current.desk().focusedPane()));
      edt(() -> {
        current.frame().setSize(1100, 900);
        return null;
      });
      await("the Inspector moved", () -> !current.view().inspectorPinned());
      current.deliver();
      assertEquals("agent", edt(() -> current.desk().snapshot(false).get("active")));
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aNamedLayoutOpenedWhileTheReadIsOutIsSaved() throws Exception {
    remember();
    var named = changed("output", "run");
    saveNamed("Detail", named);
    try (var current = shown()) {
      SwingUtilities.invokeLater(() -> current.view().run("studio.open-arrangement"));
      await("the names are asked for", () -> !current.window().reads().isEmpty());
      current.window().nextRead();
      current.accept("Open named layout");
      current.window().nextRead();
      assertDesk(current.window(), named);
    }
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertSaved(named);
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aDragAfterTheReadRanOutOfTimeKeepsTheFile() throws Exception {
    remember();
    var before = Files.readAllBytes(lastFile());
    try (var current = shown()) {
      current.window().awaitStatus("Studio couldn’t read the layout for this site.");
      var left = edt(() -> current.desk().sizes().left());
      current.drag(MouseEvent.MOUSE_PRESSED, 3);
      current.drag(MouseEvent.MOUSE_DRAGGED, 63);
      current.drag(MouseEvent.MOUSE_RELEASED, 3);
      assertNotEquals(left, edt(() -> current.desk().sizes().left()));
    }
    assertKept(before);
  }

  private Shown shown() throws Exception {
    var window = open();
    var frame =
        edt(() -> {
          var made = new JFrame("Desk late read test");
          made.setContentPane(window.view());
          made.setSize(1440, 900);
          made.setVisible(true);
          return made;
        });
    edt(() -> null);
    return new Shown(window, frame);
  }

  private static void await(String what, Callable<Boolean> done) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(done)) {
      assertTrue(System.nanoTime() < deadline, what);
      Thread.sleep(10);
    }
  }

  /// The desk records a drag only while the pointer's own event is being dispatched, so a drag goes
  /// through the event queue of a shown window.
  private record Shown(Window window, JFrame frame) implements AutoCloseable {
    StudioDesk desk() {
      return window.desk();
    }

    WorkspaceView view() {
      return window.view();
    }

    void deliver() throws Exception {
      window.deliver();
    }

    /// Takes the primary action of the dialog with this title, once it is up.
    void accept(String title) throws Exception {
      var found = new AtomicReference<DialogScaffold>();
      await(
          title,
          () -> {
            for (var child : frame.getOwnedWindows())
              if (child instanceof JDialog dialog
                  && dialog.isShowing()
                  && title.equals(dialog.getTitle())) found.set(DialogScaffold.contentOf(dialog));
            return found.get() != null;
          });
      edt(() -> {
        found.get().primaryButton().doClick(0);
        return null;
      });
    }

    int dividerX() {
      return ((BasicSplitPaneUI) PaneResize.dividers(desk()).getFirst().getUI())
          .getDivider()
          .getX();
    }

    void drag(int id, int x) throws Exception {
      edt(() -> {
        frame.validate();
        var split = PaneResize.dividers(desk()).getFirst();
        split.validate();
        var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
        Toolkit.getDefaultToolkit()
            .getSystemEventQueue()
            .postEvent(
                new MouseEvent(
                    divider,
                    id,
                    System.currentTimeMillis(),
                    InputEvent.BUTTON1_DOWN_MASK,
                    x,
                    50,
                    1,
                    false,
                    MouseEvent.BUTTON1));
        return null;
      });
      edt(() -> null);
    }

    @Override
    public void close() {
      window.close();
      try {
        SwingUtilities.invokeAndWait(frame::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }

  @Test
  void returningFromInspectingKeepsTheSharedSizes() throws Exception {
    var shared = new PaneLayout.Sizes(318, 380, .47, .34);
    new LayoutStore(sharedFile()).saveSizes(shared).get(5, TimeUnit.SECONDS);
    try (var current = open()) {
      current.run("studio.inspect");
      current.deliver();
      current.run("studio.restore-work");
      assertEquals(shared, edt(current.desk()::sizes));
    }
  }

  private void assertKept(byte[] before) throws Exception {
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertArrayEquals(before, Files.readAllBytes(lastFile()));
  }

  private static Map<String, Object> remembered() {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("active", "agent");
    fields.put("automatic", false);
    fields.put("output", "findings");
    fields.put("pinned", "annotations");
    fields.put("source", "editor");
    fields.put("preview", false);
    fields.put("last", "editor");
    fields.put("left", 318);
    fields.put("right", 380);
    fields.put("editor", .47);
    fields.put("drawer", .34);
    fields.put("locations", Map.of("annotations", "RIGHT"));
    fields.put("floating", List.of());
    return fields;
  }

  private static Map<String, Object> changed(String field, Object value) {
    var fields = remembered();
    fields.put(field, value);
    return fields;
  }

  private void remember() throws Exception {
    remember(remembered());
  }

  private void remember(Map<String, Object> fields) throws Exception {
    LayoutStore.flushWrites().get(5, TimeUnit.SECONDS);
    Files.createDirectories(lastFile().getParent());
    Files.write(lastFile(), DeskLayouts.encode(fields).input().readAllBytes());
  }

  private void saveNamed(String name, Map<String, Object> fields) throws Exception {
    var key = HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8));
    var shared = sharedFile();
    Files.write(
        shared.resolveSibling(shared.getFileName() + ".desk-named-" + key + ".xml"),
        DeskLayouts.encode(fields).input().readAllBytes());
  }

  private Path sharedFile() {
    return LayoutStore.forSite(preferences, site, "rail-yard").file();
  }

  private Path lastFile() {
    var shared = sharedFile();
    return shared.resolveSibling(shared.getFileName() + ".desk-last.xml");
  }

  private static void assertDesk(Window window, Map<String, Object> expected) throws Exception {
    assertFields(expected, edt(() -> window.desk().snapshot(false)));
  }

  private void assertSaved(Map<String, Object> expected) throws Exception {
    assertFields(expected, DeskLayouts.decode(new LayoutStore(lastFile()).read()));
  }

  private static void assertFields(Map<String, Object> expected, Map<String, Object> actual) {
    for (var entry : expected.entrySet()) {
      var found = actual.get(entry.getKey());
      var wanted = entry.getValue();
      if (wanted instanceof Number number && found instanceof Number other)
        assertEquals(number.doubleValue(), other.doubleValue(), 1e-9, entry.getKey());
      else assertEquals(wanted, found, entry.getKey());
    }
  }

  private Window open() throws Exception {
    return open(desk -> {});
  }

  /// @param building what Studio arranges before the desk starts its read
  private Window open(Consumer<StudioDesk> building) throws Exception {
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      var reads = new ArrayDeque<Runnable>();
      var previous = WorkspaceView.hostFactory;
      WorkspaceView.hostFactory =
          (panes, view) -> {
            var desk = new StudioDesk(panes, view, reads::add);
            building.accept(desk);
            return desk;
          };
      try {
        var view =
            WorkspaceView.of(DemoSite.openLocal(site))
                .changeTheme(theme -> {})
                .preferences(preferences)
                .build();
        view.setSize(1440, 900);
        layout(view);
        return new Window(view, (StudioDesk) view.dockHost(), reads.removeFirst(), reads);
      } finally {
        WorkspaceView.hostFactory = previous;
      }
    });
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container container) layout(container);
  }

  /// @param read the read of the remembered arrangement
  /// @param reads what the desk asked to read after it
  private record Window(WorkspaceView view, StudioDesk desk, Runnable read, Queue<Runnable> reads)
      implements AutoCloseable {
    void nextRead() throws Exception {
      edt(reads::remove).run();
      edt(() -> null);
    }

    void deliver() throws Exception {
      read.run();
      edt(() -> null);
    }

    void quiet() throws Exception {
      edt(() -> null);
    }

    /// Sends a pointer event to the divider of the task slot.
    void pointer(int id, int clicks) throws Exception {
      edt(() -> {
        var split = PaneResize.dividers(desk).getFirst();
        var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
        divider.dispatchEvent(
            new MouseEvent(
                divider,
                id,
                System.currentTimeMillis(),
                InputEvent.BUTTON1_DOWN_MASK,
                1,
                50,
                clicks,
                false,
                MouseEvent.BUTTON1));
        layout(view);
        return null;
      });
    }

    /// Whether the divider a keyboard resize starts on, or has tabbed to, moves left and right.
    boolean dividerRunsUpAndDown() {
      var label = find(view, "divider ");
      int chosen = Integer.parseInt(label.split("divider ", 2)[1].split(" ", 2)[0]);
      return PaneResize.dividers(desk).get(chosen - 1).getOrientation()
          == JSplitPane.HORIZONTAL_SPLIT;
    }

    void awaitStatus(String text) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (edt(() -> find(view, text)) == null) {
        assertTrue(System.nanoTime() < deadline, "no status: " + text);
        Thread.sleep(20);
      }
    }

    private static String find(Container root, String text) {
      for (var child : root.getComponents()) {
        if (child instanceof JLabel label
            && label.getText() != null
            && label.getText().contains(text)) return label.getText();
        if (child instanceof Container nested && find(nested, text) instanceof String found)
          return found;
      }
      return null;
    }

    void run(String action) throws Exception {
      edt(() -> {
        view.run(action);
        layout(view);
        return null;
      });
    }

    void key(int code) throws Exception {
      edt(() -> {
        var event = new KeyEvent(desk, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(event);
        layout(view);
        return null;
      });
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }

  private static <T> T edt(Callable<T> work) throws Exception {
    var task = new FutureTask<>(work);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
