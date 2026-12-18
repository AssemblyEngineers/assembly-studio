package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Escape in the drawer returns to the editor or preview that last had the keys, and to the editor
/// when that surface is closed or nothing has had them yet.
class WorkFocusTest {
  /// A focus manager whose permanent focus owner a test sets, which a headless run can't do.
  private static final class Focus extends DefaultKeyboardFocusManager {
    void move(Component owner) {
      setGlobalPermanentFocusOwner(owner);
    }
  }

  /// The dock calls the focus moves go through; everything else is unused here.
  private static final class Dock implements DockHost {
    final Set<String> closed = new HashSet<>();
    String focused;

    @Override
    public void focusPane(String id) {
      focused = id;
    }

    @Override
    public boolean isOpen(String id) {
      return !closed.contains(id);
    }

    @Override
    public JComponent component() {
      throw new UnsupportedOperationException();
    }

    @Override
    public PaneLayout.Sizes sizes() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void sizes(PaneLayout.Sizes sizes) {}

    @Override
    public boolean toggleBottom() {
      return false;
    }

    @Override
    public boolean bottomExpanded() {
      return false;
    }

    @Override
    public void revealPreview() {}

    @Override
    public void resetLayout() {}

    @Override
    public void toggleLeft() {}

    @Override
    public void showPane(String id) {}

    @Override
    public String selectedTaskPane() {
      return null;
    }

    @Override
    public void dispose() {}
  }

  private final KeyboardFocusManager original =
      KeyboardFocusManager.getCurrentKeyboardFocusManager();
  private final Focus focus = new Focus();
  private final Dock dock = new Dock();
  private final PaneRegistry panes = new PaneRegistry();
  private final JTextField source = new JTextField();
  private final JTextField preview = new JTextField();
  private final JPanel drawer = new JPanel();
  private final List<Component> told = new ArrayList<>();
  private WorkFocus work;

  @BeforeEach
  void install() {
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    panes.register(pane("editor", PaneRegion.CENTER, source));
    panes.register(pane("view3d", PaneRegion.RIGHT, preview));
    panes.register(pane("findings", PaneRegion.BOTTOM, drawer));
    work = new WorkFocus(panes, dock, told::add);
    work.install();
  }

  @AfterEach
  void restore() {
    work.close();
    KeyboardFocusManager.setCurrentKeyboardFocusManager(original);
  }

  @Test
  void escapeInTheDrawerReturnsToThePreviewThatLastHadTheKeys() {
    focus.move(preview);
    focus.move(drawer);

    escape();

    assertEquals("view3d", dock.focused);
    assertEquals(List.of(preview, drawer), told);
  }

  @Test
  void escapeFallsBackToTheEditorWhenTheLastSurfaceIsClosed() {
    escape();
    assertEquals("editor", dock.focused);

    focus.move(preview);
    dock.closed.add("view3d");
    escape();
    assertEquals("editor", dock.focused);
  }

  @Test
  void afterCloseEscapeDoesNothingAndFocusIsNoLongerFollowed() {
    work.close();
    focus.move(preview);
    escape();

    assertNull(dock.focused);
    assertEquals(List.of(), told);
  }

  private void escape() {
    drawer
        .getActionMap()
        .get("studio.returnToWork")
        .actionPerformed(new ActionEvent(drawer, ActionEvent.ACTION_PERFORMED, "escape"));
  }

  private static PaneSpec pane(String id, PaneRegion region, JComponent component) {
    return new PaneSpec(id, id, "pane", region, 0, false, false, null, component);
  }
}
