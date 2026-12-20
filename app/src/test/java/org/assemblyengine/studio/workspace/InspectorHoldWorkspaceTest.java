package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;

/// In a whole window, a held Inspector keeps its element while the caret moves, and each kind of
/// deliberate pick replaces it.
class InspectorHoldWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  @Test
  void pinningHoldsTheElementAndPicksReplaceIt() throws Exception {
    inWorkspace(view -> {
      var inspector = inspector(view);
      assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));
      assertTrue(view.isActionSelected("view.inspector-follow"));
      assertEquals("Pin the Inspector first.", view.unavailableReason("view.inspector-follow"));

      view.run("view.pin-inspector");
      assertFalse(view.isActionSelected("view.inspector-follow"));
      assertNull(view.unavailableReason("view.inspector-follow"));
      view.reveal("old_shed");
      assertEquals("old_shed", view.selectedElementForTest());
      assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));

      // A click in the preview is a pick, as are the Site tree, Go to and opening a finding.
      view.previewSlice().choose("east_approach");
      assertEquals("east_approach", InspectorTestHooks.shownElement(inspector));
      view.reveal("old_shed");
      assertEquals("east_approach", InspectorTestHooks.shownElement(inspector));
    });
  }

  @Test
  void aPinnedInspectorCanFollowAndUnpinningFollowsAtOnce() throws Exception {
    inWorkspace(view -> {
      var inspector = inspector(view);
      view.run("view.pin-inspector");
      view.reveal("old_shed");
      assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));

      // Kept open but following the caret, for as long as the builder wants.
      view.run("view.inspector-follow");
      assertTrue(view.isActionSelected("view.inspector-follow"));
      assertEquals("old_shed", InspectorTestHooks.shownElement(inspector));
      view.run("view.inspector-follow");
      view.reveal("platform_deck");
      assertEquals("old_shed", InspectorTestHooks.shownElement(inspector));

      view.pinInspector(false);
      assertTrue(inspector.following());
      assertEquals("platform_deck", InspectorTestHooks.shownElement(inspector));
      assertEquals("Pin the Inspector first.", view.unavailableReason("view.inspector-follow"));
    });
  }

  @Test
  void followingAndFramingAreRegisteredWithKeys() {
    for (var id : new String[] {"view.inspector-follow", "annotations.frame"}) {
      var action = Actions.get(id);
      assertFalse(action.name().isBlank(), id);
      assertFalse(action.keyText().isEmpty(), id);
    }
  }

  private static void inWorkspace(Consumer<WorkspaceView> check) throws Exception {
    var views = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      views[0] = new WorkspaceView(DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")));
    });
    WorkspaceTestSupport.awaitLoaded(views[0]);
    SwingUtilities.invokeAndWait(() -> {
      try {
        check.accept(views[0]);
      } finally {
        views[0].dispose();
      }
    });
  }

  private static ElementInspector inspector(Component view) {
    return descendants(view)
        .filter(ElementInspector.class::isInstance)
        .map(ElementInspector.class::cast)
        .findFirst()
        .orElseThrow();
  }

  private static Stream<Component> descendants(Component component) {
    if (component instanceof Container container)
      return Stream.concat(
          Stream.of(component),
          Stream.of(container.getComponents()).flatMap(InspectorHoldWorkspaceTest::descendants));
    return Stream.of(component);
  }
}
