package org.assemblyengine.studio.workspace;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.workspace.plan.PlanRenders;

/// Connects a saved-render tile to the render panel. The moved flag must travel the whole way, or a
/// moved-camera tile opens the default image of the same view and image.
public final class RenderOpening {
  private RenderOpening() {}

  /// Builds the handler for a tile click. `move` runs the change the way preview commands do, and
  /// `showRenders` switches the preview to render mode.
  public static PlanRenders.RenderOpener opener(
      Consumer<Runnable> move, Runnable showRenders, Supplier<RenderPanel> panel) {
    // The panel is read at click time because the preview creates it after the plan pane.
    return (view, image, moved) ->
        move.accept(() -> {
          showRenders.run();
          panel.get().selectRender(view, image, moved);
        });
  }
}
