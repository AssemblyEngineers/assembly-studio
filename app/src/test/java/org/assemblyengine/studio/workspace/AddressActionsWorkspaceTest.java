package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// An action at a design address whose element the Inspector has not loaded waits for it, and runs
/// once, only on the element it was asked at.
class AddressActionsWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final ShapeId BOX = new ShapeId("box", -1, null);
  private static final String COUNT = "test.count";
  private static final String OTHER = "test.other";

  private final AtomicInteger counted = new AtomicInteger();
  private final AtomicInteger other = new AtomicInteger();
  private WorkspaceView view;

  @BeforeEach
  void open() throws Exception {
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")));
        });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> {
      view.siteActions()
          .register(SiteActions.SiteAction.of(COUNT, "Count", counted::incrementAndGet));
      view.siteActions()
          .register(SiteActions.SiteAction.of(OTHER, "Other", other::incrementAndGet));
      // The demo opens on platform_deck. Start on the approach road, which sits in its own
      // design file, so that an action at platform_deck has to wait for its members.
      view.reveal("east_approach");
    });
    settle();
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void aWaitingActionRunsOnceTheInspectorHasItsElement() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("east_approach", InspectorTestHooks.shownElement(view.elementInspector()));
      view.runAt(new DesignAddress("platform_deck", BOX), COUNT);
      assertEquals(0, counted.get(), "The members are still loading");
    });
    settle();
    assertEquals(1, counted.get());
    assertEquals(BOX, onEdt(view.elementInspector()::currentAddress));

    // Once run, it is spent: going away and coming back does not run it again.
    SwingUtilities.invokeAndWait(() -> view.reveal("old_shed"));
    settle();
    SwingUtilities.invokeAndWait(() -> view.reveal("platform_deck"));
    settle();
    assertEquals(
        "platform_deck", onEdt(() -> InspectorTestHooks.shownElement(view.elementInspector())));
    assertEquals(1, counted.get());
  }

  @Test
  void aWaitingActionIsDroppedWhenTheSelectionMovesFirst() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.runAt(new DesignAddress("platform_deck", BOX), COUNT);
      // Another element with a box of its own, picked before the first one's members arrive.
      view.previewSlice().choose("old_shed");
    });
    settle();
    assertEquals("old_shed", onEdt(() -> InspectorTestHooks.shownElement(view.elementInspector())));
    assertEquals(0, counted.get(), "while on old_shed");
    SwingUtilities.invokeAndWait(() -> view.reveal("platform_deck"));
    settle();
    assertEquals(0, counted.get());
  }

  @Test
  void aNewerActionReplacesTheWaitingOne() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.runAt(new DesignAddress("platform_deck", BOX), COUNT);
      view.runAt(new DesignAddress("platform_deck", BOX), OTHER);
    });
    settle();
    assertEquals(0, counted.get());
    assertEquals(1, other.get());
  }

  private static void settle() throws Exception {
    for (int turn = 0; turn < 10; turn++) SwingUtilities.invokeAndWait(() -> {});
  }

  private static <T> T onEdt(Callable<T> read) throws Exception {
    var result = new Object[1];
    var failure = new Exception[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        result[0] = read.call();
      } catch (Exception thrown) {
        failure[0] = thrown;
      }
    });
    if (failure[0] != null) throw failure[0];
    @SuppressWarnings("unchecked")
    var typed = (T) result[0];
    return typed;
  }
}
