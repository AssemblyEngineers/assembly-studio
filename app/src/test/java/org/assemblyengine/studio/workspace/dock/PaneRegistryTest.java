package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import org.junit.jupiter.api.Test;

class PaneRegistryTest {
  private static PaneSpec spec(String id, PaneRegion region, int order) {
    return new PaneSpec(id, id, "tree", region, order, true, true, null, new JPanel());
  }

  @Test
  void rejectsASecondPaneWithTheSameId() {
    var registry = new PaneRegistry();
    registry.register(spec("a", PaneRegion.LEFT, 0));
    assertThrows(
        IllegalArgumentException.class, () -> registry.register(spec("a", PaneRegion.RIGHT, 0)));
  }

  @Test
  void regionsListPanesByOrderNotRegistration() {
    var registry = new PaneRegistry();
    registry.register(spec("second", PaneRegion.RIGHT, 1));
    registry.register(spec("first", PaneRegion.RIGHT, 0));
    assertEquals(
        List.of("first", "second"),
        registry.inRegion(PaneRegion.RIGHT).stream().map(PaneSpec::id).toList());
  }

  @Test
  void defaultLayoutNeedsAPaneInEveryRegion() {
    var registry = new PaneRegistry();
    registry.register(spec("site", PaneRegion.LEFT, 0));
    registry.register(spec("editor", PaneRegion.CENTER, 0));
    assertThrows(IllegalStateException.class, registry::defaultLayout);
    registry.register(spec("findings", PaneRegion.BOTTOM, 0));
    // The right holds only a pin or a contribution, so it may start empty.
    assertTrue(registry.defaultLayout().right().isEmpty());
    registry.register(spec("schematic", PaneRegion.RIGHT, 0));
    registry.register(spec("agent", PaneRegion.RIGHT, 1));
    var layout = registry.defaultLayout();
    assertEquals(2, layout.in(PaneRegion.RIGHT).size());
    assertEquals("editor", layout.center().getFirst().id());
  }

  @Test
  void viewMenuListsRegisteredActionsWithoutGivingRightPanesARailEntry() {
    var registry = new PaneRegistry();
    var site =
        new PaneSpec(
            "site", "Site", "tree", PaneRegion.LEFT, 0, true, true, "view.site", new JPanel());
    var agent =
        new PaneSpec(
            "agent", "Agent", "agent", PaneRegion.RIGHT, 0, true, true, "view.agent", new JPanel());
    registry.register(site);
    registry.register(agent);
    assertTrue(registry.stripeEntries().isEmpty());
    var extension = spec("extension", PaneRegion.LEFT, 1);
    registry.register(extension);
    assertEquals(List.of(site, extension), registry.stripeEntries());
    assertEquals(List.of("view.site", "view.agent"), registry.viewActions());
  }

  @Test
  void removalNotifiesSubscribersWithoutRemovingOtherPanes() {
    var registry = new PaneRegistry();
    registry.register(spec("existing", PaneRegion.CENTER, 0));
    var changes = new ArrayList<String>();
    var unsubscribe =
        registry.subscribe(
            new PaneRegistry.Listener() {
              @Override
              public void added(PaneSpec pane) {
                changes.add("added:" + pane.id());
                assertEquals(pane, registry.find(pane.id()));
              }

              @Override
              public void removed(PaneSpec pane) {
                changes.add("removed:" + pane.id());
                assertNull(registry.find(pane.id()));
              }
            });
    assertTrue(changes.isEmpty(), "Subscriptions deliver future changes only.");
    registry.register(
        new PaneSpec(
            "extension.fixture.pane",
            "Extension",
            "tree",
            PaneRegion.RIGHT,
            10,
            true,
            true,
            "view.extension",
            new JPanel()));
    assertEquals(List.of("added:extension.fixture.pane"), changes);
    assertTrue(registry.remove("extension.fixture.pane"));
    assertFalse(registry.remove("extension.fixture.pane"));
    assertEquals(
        List.of("added:extension.fixture.pane", "removed:extension.fixture.pane"), changes);
    assertTrue(registry.viewActions().isEmpty());
    assertEquals(List.of("existing"), registry.panes().stream().map(PaneSpec::id).toList());
    unsubscribe.run();
    unsubscribe.run();
    registry.register(spec("later", PaneRegion.LEFT, 0));
    registry.remove("later");
    assertEquals(2, changes.size());
  }
}
