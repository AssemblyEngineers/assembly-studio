package org.assemblyengine.studio.workspace;

import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.preview.PreviewPresentation;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;

/// Owns the view portion of one site's remembered state on the event thread. SiteMemory merges it
/// with server and command choices and queues the resulting snapshots in order.
final class WorkspacePresentation {
  /// The frame offers live geometry once placed. Headless and unplaced views leave it absent.
  private record WindowBounds(
      Supplier<Rectangle> bounds, Supplier<List<WindowPlacement.Screen>> screens) {
    SiteState.@Nullable Window snapshot(SiteState.@Nullable Window previous) {
      var now = WindowPlacement.remembered(bounds.get(), screens.get());
      // An iconified or off-screen window keeps its last usable place.
      return now == null ? previous : now;
    }
  }

  private final @Nullable SiteMemory memory;
  private final SiteState.Tabs tabs;
  private final EditorPanel editor;
  private final RememberedSelection selection;
  private final PreviewPresentation preview;
  private @Nullable WindowBounds window;

  WorkspacePresentation(
      @Nullable SiteMemory memory,
      SiteState.Tabs tabs,
      EditorPanel editor,
      RememberedSelection selection,
      PreviewPresentation preview) {
    this.memory = memory;
    this.tabs = tabs;
    this.editor = editor;
    this.selection = selection;
    this.preview = preview;
  }

  boolean reopensTabs() {
    return !tabs.open().isEmpty();
  }

  /// Restore the in-memory view before the window is offered to the builder. Source reads still
  /// finish asynchronously, so captures keep the last complete tab list until they settle.
  void restore(DockHost dock) {
    if (memory == null) return;
    var saved = memory.saved();
    if (saved.view() != null) selection.prepare(saved.view().selection(), tabs);
    else if (saved.region() != null && preview.localScene() != null) dock.focusPane("view3d");
    preview.restore(saved);
    // Kept apart from the view a named layout carries, so applying a layout leaves it alone.
    preview.pane().restoreHiddenOverlays(saved.hiddenOverlays());
    preview.pane().onOverlaySwitch(this::changed);
    preview.observe(this::changed);
    editor.onPlaceChanged(this::changed);
    memory.begin(this::snapshot);
    editor.restore(
        tabs,
        () -> {
          if (!memory.saving()) return;
          selection.restoreElement();
          changed();
        });
  }

  private SiteState snapshot(SiteState base) {
    var places = editor.rememberedPlaces(base.tabs());
    var bounds = window == null ? base.window() : window.snapshot(base.window());
    return preview
        .snapshot(base, selection.snapshot())
        .withTabs(places)
        .withWindow(bounds)
        .withHiddenOverlays(preview.pane().hiddenOverlays());
  }

  void changed() {
    if (memory != null) memory.changed();
  }

  @Nullable Rectangle savedWindowBounds(List<WindowPlacement.Screen> screens) {
    return memory == null ? null : WindowPlacement.restored(memory.saved().window(), screens);
  }

  void windowPlaced(Supplier<Rectangle> bounds, Supplier<List<WindowPlacement.Screen>> screens) {
    window = new WindowBounds(bounds, screens);
    changed();
  }

  void windowChanged() {
    if (window != null) changed();
  }

  Map<String, Object> layoutView() {
    return SiteStateStore.layoutView(preview.snapshot(SiteState.empty(), null));
  }

  void applyLayoutView(Map<String, @Nullable Object> state) {
    // Named layouts can carry the preview, but never the target of source or Inspector actions.
    var saved = SiteStateStore.readLayoutView(state);
    if (saved.view() != null) {
      preview.restore(saved);
      changed();
    }
  }

  void close() {
    if (memory != null) memory.close();
    selection.supersede();
  }
}
