package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The window comparing two saved plans, of which a site has at most one open.
///
/// Asking to compare while one is open brings it forward and keeps its choices. Its Swap, Render
/// and Apply are also site actions, so the menus and the palette reach the open comparison, and
/// each says why it can't run while none is open. [#close] closes the window with the site.
public final class PlanComparison {
  private static final String NONE_OPEN = "Open a comparison of two saved plans first.";

  private final DemoSite site;
  private final SavedArtifactCatalog saved;
  private final ActionContext actions;
  private final Component parent;
  private final BiConsumer<CommandForm, PlanComparisonBrowser.PlanRead> open;
  private final BiFunction<CommandForm, PlanComparisonBrowser.PlanRead, @Nullable String> reason;
  private @Nullable PlanComparisonBrowser comparison;

  /// @param saved the published catalog, whose plans the pickers list
  /// @param actions what the comparison's own next step runs, such as Create plan
  /// @param parent the component the comparison window opens over
  /// @param open opens Render or Apply's review for the compared destination plan
  /// @param reason why Render or Apply can't open for the compared destination plan, or null
  public PlanComparison(
      DemoSite site,
      SavedArtifactCatalog saved,
      ActionContext actions,
      Component parent,
      BiConsumer<CommandForm, PlanComparisonBrowser.PlanRead> open,
      BiFunction<CommandForm, PlanComparisonBrowser.PlanRead, @Nullable String> reason) {
    this.site = site;
    this.saved = saved;
    this.actions = actions;
    this.parent = parent;
    this.open = open;
    this.reason = reason;
  }

  public void bind(SiteActions siteActions) {
    bind(siteActions, PlanComparisonBrowser.SWAP, "Swap compared plans");
    bind(siteActions, PlanComparisonBrowser.RENDER, "Render the destination plan…");
    bind(siteActions, PlanComparisonBrowser.APPLY, "Review applying the destination plan…");
  }

  /// The open comparison, or null when none is open.
  public @Nullable PlanComparisonBrowser active() {
    if (comparison == null || comparison.closed()) return null;
    var window = comparison.dialog();
    return window == null || window.isDisplayable() ? comparison : null;
  }

  /// Opens a comparison with `plan` as its destination, or brings the open one forward.
  public void open(String plan) {
    var active = active();
    if (active != null) {
      if (active.dialog() != null) active.dialog().toFront();
      return;
    }
    comparison =
        site.isDemo()
            ? new PlanComparisonBrowser(null)
            : PlanComparisonBrowser.local(new SiteScope(site), () -> saved.artifacts().plans());
    comparison.seed(null, plan);
    comparison.attachActions(actions);
    comparison.route(open, reason);
    if (!GraphicsEnvironment.isHeadless()) comparison.showWindow(parent);
  }

  public void close() {
    if (comparison == null) return;
    comparison.close();
    if (comparison.dialog() != null) comparison.dialog().dispose();
  }

  private void bind(SiteActions siteActions, String id, String name) {
    siteActions.register(
        SiteActions.SiteAction.of(
                id,
                name,
                () -> {
                  var current = active();
                  if (current != null) current.invoke(id);
                })
            .availableWhen(() -> {
              var current = active();
              return current == null ? NONE_OPEN : current.unavailable(id);
            }));
  }
}
