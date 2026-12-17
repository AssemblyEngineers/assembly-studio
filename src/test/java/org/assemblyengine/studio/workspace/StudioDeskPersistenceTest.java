package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.event.ComponentEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudioDeskPersistenceTest {
  private static final PaneLayout.Sizes KEPT = new PaneLayout.Sizes(318, 380, .47, .34);
  private static final PaneLayout.Sizes FALLBACK = new PaneLayout.Sizes(280, 360, .61, .26);
  private static final Path FIRST_KIT = Path.of("Aa.kit");
  private static final Path SECOND_KIT = Path.of("BB.kit");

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
  void aClosedDeskCannotApplyItsLateReplyOrOverwriteTheArrangementOnReopen() throws Exception {
    saveArrangement();
    try (var closing = open()) {
      var untouched = edt(closing.desk()::sizes);
      edt(() -> {
        closing.view().dispose();
        return null;
      });
      try (var reopened = open()) {
        reopened.deliverLayout();
        closing.deliverLayout();
        assertEquals(untouched, edt(closing.desk()::sizes));
        assertEquals(KEPT, edt(reopened.desk()::sizes));
        assertEquals("findings", edt(reopened.desk()::selectedDrawerPane));
      }
    }
  }

  @Test
  void aLayoutActionDuringReopenWinsOverThePendingRead() throws Exception {
    saveArrangement();
    try (var current = open()) {
      edt(() -> {
        current.view().run("window.reset-layout");
        current.view().run("view.runs");
        return null;
      });
      current.deliverLayout();
      assertEquals(PaneLayout.Sizes.defaults(), edt(current.desk()::sizes));
      assertEquals("run", edt(current.desk()::selectedDrawerPane));
    }
    try (var reopened = open()) {
      reopened.deliverLayout();
      assertEquals(PaneLayout.Sizes.defaults(), edt(reopened.desk()::sizes));
      assertEquals("run", edt(reopened.desk()::selectedDrawerPane));
    }
  }

  @Test
  void sharedSizesMigrateOnlyUntilTheDeskHasAnArrangement() throws Exception {
    try (var current = open()) {
      var shared = edt(current.view()::workspaceLayouts);
      shared.saveSizes(FALLBACK).get(5, TimeUnit.SECONDS);
      current.deliverLayout();
      assertEquals(FALLBACK, edt(current.desk()::sizes));
      edt(() -> {
        current.desk().sizes(KEPT);
        return null;
      });
    }
    try (var reopened = open()) {
      reopened.deliverLayout();
      assertEquals(KEPT, edt(reopened.desk()::sizes));
    }
  }

  @Test
  void reopeningWideKeepsAnInspectorPinSavedWhileCompact() throws Exception {
    try (var compact = open()) {
      compact.deliverLayout();
      edt(() -> {
        compact.view().run("view.pin-inspector");
        assertTrue(compact.view().inspectorPinned());
        compact.view().setSize(960, 640);
        layout(compact.view());
        var resized = new ComponentEvent(compact.desk(), ComponentEvent.COMPONENT_RESIZED);
        for (var listener : compact.desk().getComponentListeners())
          listener.componentResized(resized);
        assertFalse(compact.view().inspectorPinned());
        compact.view().run("view.inspector");
        assertEquals("inspector", compact.desk().selectedTaskPane());
        return null;
      });
    }
    try (var wide = open()) {
      // The compact arrangement arrives after the pin has already fitted the wider window.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!edt(wide.view()::inspectorPinned)) {
        assertTrue(System.nanoTime() < deadline, "The stored Inspector pin did not arrive");
        Thread.sleep(5);
      }
      wide.deliverLayout();
      assertTrue(edt(() -> wide.desk().isOpen("inspector")));
      assertEquals("site", edt(wide.desk()::selectedTaskPane));
      assertEquals("inspector", edt(() -> wide.desk().snapshot(false).get("pinned")));
    }
  }

  @Test
  void lossyKitKeysLeaveOtherPlacementsIntactAndNeverTargetEitherDocument() throws Exception {
    Files.writeString(site.resolve(FIRST_KIT), "First kit\n");
    Files.writeString(site.resolve(SECOND_KIT), "Second kit\n");
    var legacy = legacyKitKey(FIRST_KIT);
    assertEquals(legacy, legacyKitKey(SECOND_KIT));
    try (var window = open()) {
      window.deliverLayout();
      var layout = edt(() -> legacyArrangement(window.desk(), legacy));
      apply(window, layout);
      assertTrue(edt(() -> window.view().kitPanes().editors().isEmpty()));

      var offer =
          edt(() ->
              window
                  .view()
                  .kitPanes()
                  .offer("fixture.kits", "Kits", () -> Optional.of(new KitFormat())));
      edt(() -> offer.open(FIRST_KIT)).get(5, TimeUnit.SECONDS);
      edt(() -> offer.open(SECOND_KIT)).get(5, TimeUnit.SECONDS);
      apply(window, layout);
      edt(() -> {
        assertKitPlacement(window, legacy);
        return null;
      });
    }
  }

  private static LayoutStore.Layout legacyArrangement(StudioDesk desk, String legacy) {
    var fields = desk.snapshot(false);
    fields.put("locations", Map.of(legacy, "CENTER", "annotations", "RIGHT"));
    fields.put("source", legacy);
    fields.put("pinned", "annotations");
    fields.put("output", "findings");
    fields.put("floating", List.of(legacy));
    return DeskLayouts.encode(fields);
  }

  private static void apply(DeskWindow window, LayoutStore.Layout layout) throws Exception {
    edt(() -> {
      window.desk().applyLayout(layout);
      assertEquals("annotations", window.desk().snapshot(false).get("pinned"));
      assertEquals("findings", window.desk().selectedDrawerPane());
      assertEquals("editor", window.desk().snapshot(false).get("source"));
      return null;
    });
  }

  private void assertKitPlacement(DeskWindow window, String legacy) throws IOException {
    var kits = window.view().kitPanes().editors();
    assertEquals(
        List.of(site.resolve(FIRST_KIT).toRealPath(), site.resolve(SECOND_KIT).toRealPath()),
        kits.stream().map(editor -> editor.file()).toList());
    var ids =
        window.view().extensionPanes().panes().stream()
            .filter(pane -> pane.id().startsWith("kit."))
            .map(PaneSpec::id)
            .toList();
    assertEquals(2, ids.size());
    assertNotEquals(ids.getFirst(), ids.getLast());
    assertFalse(ids.contains(legacy));
    assertEquals(Map.of("annotations", "RIGHT"), window.desk().snapshot(false).get("locations"));
    assertEquals(List.of(), window.desk().snapshot(false).get("floating"));
  }

  private static String legacyKitKey(Path relative) {
    return "kit." + Integer.toHexString(relative.toString().hashCode());
  }

  private static final class KitFormat implements Contributions.KitFormat {
    @Override
    public String extension() {
      return "kit";
    }

    @Override
    public Contributions.Kit read(String text) {
      return new Contributions.Kit(
          List.of(), List.of(new Contributions.Section("Deck", 1, 1, 1, List.of(""))));
    }

    @Override
    public String write(String original, Contributions.Kit kit) {
      return original;
    }
  }

  private void saveArrangement() throws Exception {
    try (var current = open()) {
      current.deliverLayout();
      edt(() -> {
        current.view().run("view.findings");
        current.desk().sizes(KEPT);
        return null;
      });
    }
  }

  private DeskWindow open() throws Exception {
    return edt(() -> {
      StudioTheme.install(Theme.DARK);
      var reads = new ArrayDeque<Runnable>();
      var previous = WorkspaceView.hostFactory;
      WorkspaceView.hostFactory = (panes, view) -> new StudioDesk(panes, view, reads::add);
      try {
        var view =
            WorkspaceView.of(DemoSite.openLocal(site))
                .changeTheme(theme -> {})
                .preferences(preferences)
                .build();
        view.setSize(1440, 900);
        layout(view);
        return new DeskWindow(view, (StudioDesk) view.dockHost(), reads.removeFirst());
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

  private record DeskWindow(WorkspaceView view, StudioDesk desk, Runnable read)
      implements AutoCloseable {
    void deliverLayout() throws Exception {
      read.run();
      edt(() -> null);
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
