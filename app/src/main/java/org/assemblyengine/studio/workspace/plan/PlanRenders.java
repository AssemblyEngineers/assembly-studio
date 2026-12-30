package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import javax.swing.AbstractButton;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.jspecify.annotations.Nullable;

/** Only small thumbnails survive decoding. Full sized images belong to the preview. */
public final class PlanRenders extends StudioPanel {
  private record Tile(
      RenderInspection.Entry entry,
      @Nullable ImageIcon icon,
      RenderImage.@Nullable Status imageStatus,
      @Nullable String detail) {
    String problemText() {
      String view = viewName(entry.view());
      String kind = imageName(entry.image());
      if (entry instanceof RenderInspection.Failed)
        return "Render failed: " + view + " (" + kind + ").";
      // Only a tile without an icon has a problem, and then its render's read gave a status.
      return switch (Objects.requireNonNull(imageStatus)) {
        case ABSENT -> "The " + view + " render image is missing (" + kind + ").";
        case UNREADABLE -> "Studio couldn’t read the " + view + " render (" + kind + ").";
        default -> "Studio couldn’t open the " + view + " render (" + kind + ").";
      };
    }
  }

  private record Scan(List<Tile> tiles, RenderInspection.Status status, @Nullable String problem) {
    @Nullable String listProblem(boolean rendering) {
      return switch (status) {
        case ABSENT, UNVERIFIED -> null;
        case PENDING -> rendering ? null : "The saved renders are not ready to open.";
        case UNREADABLE -> "Studio couldn’t read the saved render list.";
        case MALFORMED -> "The saved render list isn’t valid. Render again to replace it.";
        case UNSUPPORTED -> "Studio doesn’t support this saved render list.";
        case PARTIAL -> "Some saved render files are missing.";
        case REFUSED -> "Studio couldn’t open the saved render list.";
      };
    }
  }

  private final Path site;
  private final Runnable openRenderForm;
  private final JPanel gallery =
      new StudioPanel(new GridLayout(0, 2, StudioTheme.px("space-6"), StudioTheme.px("space-6")));
  private final JPanel entries = Ui.column(StudioTheme.px("space-6"));
  private final Map<RenderInspection.Rendered, ImageIcon> cache = new HashMap<>();
  private final Map<JButton, String> renderForms = new LinkedHashMap<>();
  private final Map<String, Disclosure> disclosures = new HashMap<>();
  private @Nullable WorldFormat world;
  private @Nullable RenderOpener open;
  private @Nullable String id;
  private @Nullable SwingWorker<Scan, Void> worker;
  private LocalCommandRuns.@Nullable Entry renderRun;
  private Scan shown = new Scan(List.of(), RenderInspection.Status.ABSENT, null);
  private @Nullable String renderUnavailable;

  PlanRenders(Path site, Runnable openRenderForm) {
    super(new BorderLayout(0, StudioTheme.px("space-6")));
    this.site = site;
    this.openRenderForm = openRenderForm;
    setOpaque(false);
    gallery.setOpaque(false);
    add(Ui.title("Renders"), BorderLayout.NORTH);
    add(Ui.column(StudioTheme.px("space-6"), gallery, entries), BorderLayout.CENTER);
    setVisible(false);
  }

  public void useWorld(@Nullable WorldFormat world) {
    this.world = world;
  }

  public void onOpen(BiConsumer<String, String> callback) {
    open = (view, image, moved) -> callback.accept(view, image);
  }

  /// Opens the image a tile shows. `moved` names the moved-camera slot of the view and image.
  public void onOpen(RenderOpener callback) {
    open = callback;
  }

  @FunctionalInterface
  public interface RenderOpener {
    void open(String view, String image, boolean moved);
  }

  public void activeRun(LocalCommandRuns.@Nullable Entry run) {
    if (renderRun == run && (run == null || !run.cancellationRequested())) return;
    renderRun = run;
    if (id != null) present(shown);
  }

  private LocalCommandRuns.@Nullable Entry activeRunForPlan() {
    return id != null
            && renderRun != null
            && renderRun.running()
            && id.equals(renderRun.invocation.arguments().get(2))
        ? renderRun
        : null;
  }

  boolean canStopRender() {
    var run = activeRunForPlan();
    return run != null && !run.cancellationRequested();
  }

  void stopRender() {
    stopRender(activeRunForPlan());
  }

  private void stopRender(LocalCommandRuns.@Nullable Entry run) {
    if (run == null || run != activeRunForPlan() || run.cancellationRequested()) return;
    run.cancel(false);
    present(shown);
  }

  boolean canRetrySavedRenders() {
    if (id == null) return false;
    return switch (shown.status()) {
      case ABSENT -> false;
      case PENDING -> activeRunForPlan() == null;
      case UNVERIFIED -> shown.tiles().stream().anyMatch(tile -> canRetryImage(tile.imageStatus()));
      case UNREADABLE, MALFORMED, UNSUPPORTED, REFUSED, PARTIAL -> true;
    };
  }

  private static boolean canRetryImage(RenderImage.@Nullable Status status) {
    return status == RenderImage.Status.UNREADABLE || status == RenderImage.Status.REFUSED;
  }

  void setRetryUnavailable(@Nullable String reason) {
    renderUnavailable = reason;
    if (renderForms.isEmpty()) return;
    var activeViews = activeViews(activeRunForPlan());
    renderForms.forEach(
        (button, view) -> updateRenderAvailability(button, activeViews.contains(view)));
  }

  private void updateRenderAvailability(JButton button, boolean viewRunning) {
    var reason = viewRunning ? "This render is already running." : renderUnavailable;
    Buttons.block(button, reason);
  }

  void clear() {
    id = null;
    if (worker != null) worker.cancel(true);
    worker = null;
    cache.clear();
    renderForms.clear();
    disclosures.clear();
    shown = new Scan(List.of(), RenderInspection.Status.ABSENT, null);
    gallery.removeAll();
    entries.removeAll();
    setVisible(false);
  }

  CompletableFuture<Void> showPlan(String next) {
    if (!next.equals(id)) {
      clear();
      id = next;
      if (activeRunForPlan() != null) present(shown);
    }
    return refresh();
  }

  CompletableFuture<Void> refresh() {
    if (worker != null) worker.cancel(true);
    if (id == null || site == null) return CompletableFuture.completedFuture(null);
    String plan = id;
    var selectedWorld = world;
    Map<RenderInspection.Rendered, ImageIcon> retained =
        canRetrySavedRenders() ? Map.of() : Map.copyOf(cache);
    int width = StudioTheme.px("dock-overlay-width") / 3;
    var done = new CompletableFuture<Void>();
    worker =
        new SwingWorker<>() {
          @Override
          protected Scan doInBackground() {
            var inspection =
                selectedWorld == null
                    ? RenderInspection.inspect(site, plan)
                    : RenderInspection.inspect(selectedWorld, plan);
            if (inspection.status() != RenderInspection.Status.UNVERIFIED)
              return new Scan(List.of(), inspection.status(), inspection.reason());

            var views = new LinkedHashMap<String, RenderInspection.Rendered>();
            var result = new ArrayList<Tile>();
            for (var entry : inspection.entries()) {
              if (entry instanceof RenderInspection.Rendered r) {
                // A moved camera is its own tile, never a replacement for the default one.
                String key = r.view() + (r.camera() == null ? "" : ".camera");
                if (r.image().equals("change")) views.put(key, r);
                else views.putIfAbsent(key, r);
              } else if (entry instanceof RenderInspection.Failed failed) {
                var finding = failed.finding();
                result.add(
                    new Tile(
                        failed,
                        null,
                        null,
                        finding.code() + " (" + finding.cause() + ")\n" + finding.message()));
              }
            }
            for (var r : views.values()) {
              if (isCancelled()) break;
              var icon = retained.get(r);
              if (icon == null) {
                var read =
                    selectedWorld == null
                        ? RenderImage.read(site, plan, r)
                        : RenderImage.read(selectedWorld, plan, r);
                if (read.image() == null) {
                  result.add(new Tile(r, null, read.status(), read.reason()));
                  continue;
                }
                icon = thumbnail(read.image(), width);
              }
              result.add(new Tile(r, icon, null, null));
            }
            return new Scan(result, inspection.status(), null);
          }

          @Override
          protected void done() {
            try {
              if (isCancelled() || this != worker) return;
              var next = get();
              if (!shown.equals(next)) present(shown = next);
            } catch (ExecutionException e) {
              shown =
                  new Scan(
                      List.of(), RenderInspection.Status.UNREADABLE, String.valueOf(e.getCause()));
              present(shown);
              done.completeExceptionally(e.getCause());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } finally {
              done.complete(null);
            }
          }
        };
    worker.execute();
    return done;
  }

  private static ImageIcon thumbnail(BufferedImage source, int width) {
    var image =
        new BufferedImage(
            width,
            Math.max(1, (int) Math.round(width * (double) source.getHeight() / source.getWidth())),
            BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      graphics.drawImage(source, 0, 0, image.getWidth(), image.getHeight(), null);
    } finally {
      graphics.dispose();
      source.flush();
    }
    return new ImageIcon(image);
  }

  private static Set<String> activeViews(LocalCommandRuns.@Nullable Entry run) {
    if (run == null) return Set.of();
    var views = new LinkedHashSet<String>();
    for (var invocation : run.invocations) views.add(invocation.arguments().get(6));
    return views;
  }

  private void present(Scan scan) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    String focused =
        focus != null && SwingUtilities.isDescendingFrom(focus, this) ? focus.getName() : null;
    var expanded = clearPresentation();
    var active = activeRunForPlan();
    var activeViews = activeViews(active);
    for (var tile : scan.tiles()) {
      if (tile.icon() != null) addThumbnail(tile);
      else entries.add(problemTile(tile, activeViews.contains(tile.entry().view()), expanded));
    }
    if (active != null) entries.add(progress(active, activeViews));
    String listProblem = scan.listProblem(active != null);
    if (listProblem != null) entries.add(listProblemRow(scan, listProblem, expanded));
    gallery.setVisible(gallery.getComponentCount() > 0);
    entries.setVisible(entries.getComponentCount() > 0);
    setVisible(gallery.isVisible() || entries.isVisible());
    revalidate();
    repaint();
    restoreFocus(focused);
  }

  private Set<String> clearPresentation() {
    gallery.removeAll();
    entries.removeAll();
    cache.clear();
    renderForms.clear();
    var expanded = new HashSet<String>();
    disclosures.forEach((name, disclosure) -> {
      if (disclosure.toggle().isSelected()) expanded.add(name);
    });
    disclosures.clear();
    return expanded;
  }

  private void addThumbnail(Tile tile) {
    var entry = (RenderInspection.Rendered) tile.entry();
    cache.put(entry, tile.icon());
    String view = viewName(entry.view());
    // The short view name fits below the picture. The tooltip and accessible name keep the action.
    String label = Character.toUpperCase(view.charAt(0)) + view.substring(1);
    var button =
        previewButton(entry.camera() == null ? label : label + ", moved camera", entry, false);
    button.setFont(StudioTheme.font("ui-small"));
    button.setIcon(tile.icon());
    button.setHorizontalTextPosition(SwingConstants.CENTER);
    button.setVerticalTextPosition(SwingConstants.BOTTOM);
    gallery.add(button);
  }

  private JComponent problemTile(Tile tile, boolean viewRunning, Set<String> expanded) {
    var entry = tile.entry();
    String headline = tile.problemText();
    var action =
        canRetryImage(tile.imageStatus())
            ? rereadButton("renderImageRetry:" + entry.filename())
            : renderFormButton(entry, viewRunning);
    var preview =
        previewButton(
            entry instanceof RenderInspection.Failed ? "Open render finding" : "Open render",
            entry,
            true);
    var problem = Prose.small(headline, "warning-text");
    problem.setName("renderTileProblem:" + entry.filename());
    return Ui.column(
        StudioTheme.px("space-4"),
        problem,
        Ui.row(StudioTheme.px("space-6"), action, preview),
        // A failed render and an unreadable image each come with their text.
        details(
            "renderDetails:" + entry.filename(), Objects.requireNonNull(tile.detail()), expanded));
  }

  private JComponent listProblemRow(Scan scan, String text, Set<String> expanded) {
    boolean pending = scan.status() == RenderInspection.Status.PENDING;
    var problem = Prose.small(text, pending ? "text-secondary" : "warning-text");
    problem.setName("renderListProblem");
    var row =
        Ui.column(StudioTheme.px("space-4"), problem, Ui.row(0, rereadButton("retrySavedRenders")));
    // Every list problem comes from a read that gave its reason.
    if (!pending)
      row.add(details("renderListDetails", Objects.requireNonNull(scan.problem()), expanded));
    return row;
  }

  private void restoreFocus(@Nullable String focused) {
    // Once a list retry succeeds, send focus to the first image if the retry control disappeared.
    AbstractButton restore = focused == null ? null : focusTarget(this, focused);
    if (restore == null && "retrySavedRenders".equals(focused) && gallery.isVisible())
      restore = (AbstractButton) gallery.getComponent(0);
    if (restore != null && restore.isEnabled()) restore.requestFocusInWindow();
  }

  private JComponent progress(LocalCommandRuns.Entry run, Set<String> views) {
    String text =
        run.cancellationRequested()
            ? "Stopping render"
            : views.size() == 1
                ? "Rendering " + viewName(views.iterator().next())
                : "Rendering " + views.size() + " views";
    var progress = Prose.small(text, "text-secondary");
    progress.setName("renderProgress");
    if (run.cancellationRequested()) return progress;
    var stop = Buttons.secondary("Stop", Buttons.Height.COMPACT);
    stop.setName("stopRenderRun");
    stop.setActionCommand("plan.stop-render");
    stop.getAccessibleContext().setAccessibleName("Stop render");
    stop.addActionListener(event -> stopRender(run));
    return Ui.column(StudioTheme.px("space-4"), progress, Ui.row(0, stop));
  }

  private JComponent details(String name, String diagnostic, Set<String> expanded) {
    var details = (Disclosure) ProblemDetails.disclosure(name, diagnostic);
    details.toggle().getAccessibleContext().setAccessibleName("Render details");
    if (expanded.contains(name)) details.setExpanded(true);
    disclosures.put(name, details);
    return details;
  }

  private static @Nullable AbstractButton focusTarget(Container parent, String name) {
    for (var child : parent.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof AbstractButton button && name.equals(button.getName())) return button;
      if (child instanceof Container container) {
        var nested = focusTarget(container, name);
        if (nested != null) return nested;
      }
    }
    return null;
  }

  private JButton rereadButton(String name) {
    var button = Buttons.secondary("Retry", Buttons.Height.COMPACT);
    button.setName(name);
    button.setActionCommand("plan.retry-renders");
    button.addActionListener(event -> refresh());
    return button;
  }

  private JButton renderFormButton(RenderInspection.Entry entry, boolean viewRunning) {
    var button = Buttons.secondary("Render…", Buttons.Height.COMPACT);
    button.setName("renderRetry:" + entry.filename());
    button.setActionCommand("plan.render");
    button.addActionListener(event -> openRenderForm.run());
    renderForms.put(button, entry.view());
    updateRenderAvailability(button, viewRunning);
    return button;
  }

  private JButton previewButton(String text, RenderInspection.Entry entry, boolean link) {
    var button =
        link
            ? Buttons.link(text, Buttons.Height.COMPACT)
            : Buttons.secondary(text, Buttons.Height.COMPACT);
    button.setName("renderOpen:" + entry.filename());
    button.setActionCommand("scene.mode-render");
    var action = entry instanceof RenderInspection.Failed ? "Open render finding" : "Open render";
    var description = action + ": " + viewName(entry.view()) + ", " + imageName(entry.image());
    button.setToolTipText(description);
    button.getAccessibleContext().setAccessibleName(description);
    button.setEnabled(open != null);
    button.addActionListener(e -> {
      if (open != null) open.open(entry.view(), entry.image(), entry.camera() != null);
    });
    return button;
  }

  private static String viewName(String view) {
    return view.equals("iso") ? "isometric" : view;
  }

  private static String imageName(String image) {
    return switch (image) {
      case "before" -> "Before";
      case "after" -> "After";
      case "change" -> "Changes";
      default -> throw new IllegalArgumentException("Unknown render image: " + image);
    };
  }
}
