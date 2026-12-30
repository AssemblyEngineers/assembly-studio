package org.assemblyengine.studio.workspace.dock;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.LayoutFocusTraversalPolicy;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.CommandPalette;
import org.jspecify.annotations.Nullable;

/// What the workspace asks of whichever host places its panes: the split-pane [DockArea] with no
/// display, or ModernDocking in a real window.
public interface DockHost {
  /// The component the workspace adds to its window.
  JComponent component();

  default LayoutStore arrangementStore(LayoutStore store) {
    return store;
  }

  default boolean sidebarSelected(String id) {
    return false;
  }

  default void selectedShape(boolean selected) {}

  PaneLayout.Sizes sizes();

  void sizes(PaneLayout.Sizes sizes);

  /// The sizes a person has chosen in this window, by a divider, a layout reset or an applied
  /// arrangement. The others in [#sizes()] are defaults or fits, which never replace remembered
  /// ones.
  default Set<PaneLayout.Size> chosenSizes() {
    return Set.of();
  }

  /// Starts the host's own per-site restore, when its saved arrangement already includes sizes.
  /// Hosts that return false use the shared sizes file.
  default boolean reopenLayout() {
    return false;
  }

  /// A keyboard resize owns the visible dividers until it is kept or canceled.
  default void paneResizeStarted() {}

  /// Returns what puts the sizes and the choices back as they are now.
  default Runnable snapshot() {
    return () -> {};
  }

  /// Runs `action` now, or once the pointer lets go of the divider it holds, for what would
  /// otherwise move that divider under it. One action waits at a time.
  default void whenDividersFree(Runnable action) {
    action.run();
  }

  default void togglePane(String id) {
    if (id.equals(focusedPane())) {
      closePane(id);
      focusPane("editor");
    } else focusPane(id);
  }

  /// Gives the bottom region the center column's whole height, or gives the center its share back.
  ///
  /// @return whether the bottom region is now expanded
  boolean toggleBottom();

  /// Whether the bottom region has the center column to itself.
  boolean bottomExpanded();

  /// Restores the preview's space and brings the center 3D view forward.
  void revealPreview();

  /// Makes the editor visible before the workspace focuses a particular source location.
  default void revealEditor() {
    showPane("editor");
    // A drawer can still occupy the work area when the window is too short to split it.
    if (bottomExpanded()) hideDrawer();
  }

  /// The placement a late source jump would change, and the pane the user was working in.
  record SourceJumpState(
      PaneFocus focus,
      @Nullable String task,
      @Nullable String drawer,
      @Nullable String maximized,
      WorkArea workArea) {
    /// The pane that had keyboard focus, and whether it was in a window of its own.
    public record PaneFocus(@Nullable String pane, boolean floating) {}

    record WorkArea(boolean sourceOpen, boolean previewOpen, boolean drawerExpanded) {}
  }

  default SourceJumpState sourceJumpState() {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var owner = keys.getPermanentFocusOwner();
    var active = keys.getActiveWindow();
    if (owner == null && active != null) owner = active.getMostRecentFocusOwner();
    var pane = paneContaining(CommandPalette.focusBeforePalette(owner));
    if (pane == null) pane = focusedPane();
    return new SourceJumpState(
        new SourceJumpState.PaneFocus(pane, pane != null && isFloating(pane)),
        selectedTaskPane(),
        selectedDrawerPane(),
        maximizedPane(),
        new SourceJumpState.WorkArea(isOpen("editor"), isOpen("view3d"), bottomExpanded()));
  }

  /// The pane that owns a control, including controls in a detached pane.
  default @Nullable String paneContaining(@Nullable Component control) {
    return null;
  }

  /// Restores the default layout without changing what the panes show.
  void resetLayout();

  /// Shows or hides the left region.
  void toggleLeft();

  /// Refreshes the title when a pane shows a different kind of content.
  default void paneTitleChanged(String id) {}

  /// Brings a registered pane to the front of its region, docking it again if it was closed.
  void showPane(String id);

  /// The pane in front of the task slot while the slot shows, independently of keyboard focus.
  @Nullable String selectedTaskPane();

  /// The pane in front of the drawer while it is open, or null.
  default @Nullable String selectedDrawerPane() {
    return null;
  }

  /// Hides the task slot. Its pane comes back in front the next time it opens.
  default void hideTaskSlot() {}

  /// Closes the drawer. Its tabs come back the next time one of them is shown.
  default void hideDrawer() {}

  /// What a rail button does: shows its pane, or hides the task slot or drawer when the pane is
  /// already in front there, putting focus back in the editor.
  ///
  /// @return whether the press hid the pane
  default boolean railPressed(PaneSpec spec) {
    if (spec.region() == PaneRegion.LEFT && spec.id().equals(selectedTaskPane())) {
      hideTaskSlot();
      focusPane("editor");
      return true;
    }
    if (spec.region() == PaneRegion.BOTTOM && spec.id().equals(selectedDrawerPane())) {
      hideDrawer();
      focusPane("editor");
      return true;
    }
    return false;
  }

  /// Releases whatever the host registered outside its own component.
  void dispose();

  /// Why this host cannot move, float, close or save panes now, or null when it can. Focus and
  /// cycling work in every host, so they do not read this.
  default @Nullable String arrangeUnavailable() {
    return "Pane arrangement is not available in this window.";
  }

  /// The id of the pane that has keyboard focus, or the one that last had it, or null.
  default @Nullable String focusedPane() {
    return null;
  }

  /// Brings a pane forward, reopening it if it was closed, and puts keyboard focus in it.
  default void focusPane(String id) {
    showPane(id);
  }

  /// Whether the pane is in a window, docked or floating, as opposed to closed.
  default boolean isOpen(String id) {
    return true;
  }

  /// Whether the pane is in a window of its own.
  default boolean isFloating(String id) {
    return false;
  }

  /// The id of the pane that has its window's whole area to itself, or null.
  default @Nullable String maximizedPane() {
    return null;
  }

  /// Calls the listener, on the event thread, after the arrangement changed by a way other than the
  /// window's own actions, such as a pane maximized from its header. The host that has no such way
  /// never calls it.
  default void onArrangementChanged(Runnable listener) {}

  /// The ids of the panes that were closed, the most recently closed first.
  default List<String> closedPanes() {
    return List.of();
  }

  /// Docks the pane into a region of the main window, as a tab when the region has a pane.
  default void movePane(String id, PaneRegion region) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Moves the pane into a window of its own.
  default void floatPane(String id) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Docks a floating pane back into its default region.
  default void dockPane(String id) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Calls `closed` on the event thread with the id of each pane that is closed, once it is gone.
  /// Moving or maximizing a pane doesn't close it.
  default void onPaneClosed(Consumer<String> closed) {}

  /// Calls `opened` on the event thread with the id of each pane that comes back into a window. A
  /// pane that was only moved is reported too.
  default void onPaneOpened(Consumer<String> opened) {}

  /// Closes the pane. It comes back with [#showPane(String)].
  default void closePane(String id) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Gives the pane its window's whole area.
  default void maximizePane(String id) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Gives a maximized pane its share back.
  default void restorePane(String id) {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Captures pane placement and properties on the event thread.
  default LayoutStore.Layout captureLayout() throws IOException {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Applies a saved layout on the event thread, without reading the filesystem.
  default void applyLayout(LayoutStore.Layout layout) throws IOException {
    throw new IllegalStateException(arrangeUnavailable());
  }

  /// Puts keyboard focus on the first thing in a pane that takes it.
  static void focusIn(JComponent pane) {
    var first = new LayoutFocusTraversalPolicy().getFirstComponent(pane);
    (first == null ? pane : first).requestFocusInWindow();
  }

  /// The host for a window that is about to open: ModernDocking when there is a display and the
  /// process's one docking instance is free, otherwise the split-pane host.
  static DockHost create(PaneRegistry registry, ActionContext actions) {
    if (!GraphicsEnvironment.isHeadless()) {
      var docking = DockingHost.tryCreate(registry, actions);
      if (docking != null) return docking;
    }
    return new DockArea(registry, actions);
  }
}
